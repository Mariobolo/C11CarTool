package com.c11.cartool;

import android.os.IBinder;
import android.os.Parcel;

/**
 * leapmotor 域 Binder 桥客户端（[v0.3.54]）
 *
 * <p><b>依据 2026-12-11 上机实测的 sepolicy 铁证</b>（从车机
 * /vendor/etc/selinux/plat_pub_versioned.cil 拉取并 grep 确认）：</p>
 * <pre>
 *   (allow leapmotor_28_0      leapmotor_service_28_0 (service_manager (add)))
 *   (allow untrusted_app_28_0  leapmotor_service_28_0 (service_manager (find)))
 *   (allow untrusted_app_28_0  leapmotor_28_0        (binder (call transfer)))
 * </pre>
 *
 * <p>这三条是零跑自己设计的"第三方 App 调用厂商服务"通道。
 * 本类是其客户端侧。</p>
 *
 * <h3>技术要点：为什么用反射</h3>
 * <p>{@code android.os.ServiceManager} 是 @hide API，compileSdk 28 下不可直接引用。
 * 因此通过反射调用 {@code getService(String)} 与 {@code listServices()}。</p>
 *
 * <h3>已知接口（从 libleaplogcat.so 符号表逆向）</h3>
 * <pre>
 *   descriptor: com.leapmotor.logCtrl.ILogCtrlSDK
 *   methods:    syncLog() / setLogTime(int) / setLogLevel(int)
 *               registerLogCallback() / unregisterLogCallback()
 * </pre>
 */
public final class LeapmotorBridge {

    private static final String TAG = "LeapBridge";

    /** Binder 服务名候选（按可能性排序） */
    public static final String[] SERVICE_CANDIDATES = {
            "system_log_service",   // ★[报告109] leap_logcat 注册的真实服务名（首选）
            "leapmotor_service",    // sepolicy 里的类型名（非实际服务名）
            "LogCtrlSDK",
            "log_ctrl_sdk",
            "leap_log_ctrl",
    };

    /** ILogCtrlSDK transact code（AIDL FIRST_CALL_TRANSACTION=1） */
    public static final int TX_SYNC_LOG        = 3;  // [报告109] syncLog=3号事务
    public static final int TX_SET_LOG_TIME    = 2;
    public static final int TX_SET_LOG_LEVEL   = 3;
    public static final int TX_REG_CALLBACK    = 4;
    public static final int TX_UNREG_CALLBACK  = 5;

    public static final String DESCRIPTOR = "com.leapmotor.logCtrl.ILogCtrlSDK";

    private LeapmotorBridge() { }

    /** 反射拿 ServiceManager.getService(String) */
    private static IBinder getService(String name) {
        try {
            Class<?> cls = Class.forName("android.os.ServiceManager");
            java.lang.reflect.Method m = cls.getMethod("getService", String.class);
            Object r = m.invoke(null, name);
            return (r instanceof IBinder) ? (IBinder) r : null;
        } catch (Throwable t) {
            Logger.warn(TAG, "反射 getService 失败: " + t);
            return null;
        }
    }

    /** 反射拿 ServiceManager.listServices() */
    private static String[] listServices() {
        try {
            Class<?> cls = Class.forName("android.os.ServiceManager");
            java.lang.reflect.Method m = cls.getMethod("listServices");
            Object r = m.invoke(null);
            return (r instanceof String[]) ? (String[]) r : new String[0];
        } catch (Throwable t) {
            Logger.warn(TAG, "反射 listServices 失败: " + t);
            return new String[0];
        }
    }

    /** 探测结果 */
    public static final class Probe {
        public String serviceName;
        public String descriptor;
        public boolean found;
        public String error;
    }

    /**
     * 尝试找到 leapmotor 域的 Binder 服务。
     *
     * <p>对每个候选名：getService → pingBinder → transact(INTERFACE_TRANSACTION)
     * 读描述符。能拿到描述符说明服务存在且可调用。</p>
     */
    public static Probe probe() {
        Probe p = new Probe();
        for (String name : SERVICE_CANDIDATES) {
            IBinder b = getService(name);
            if (b == null) continue;
            try {
                if (!b.pingBinder()) continue;
            } catch (Throwable ignored) { }

            p.serviceName = name;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken("android.os.IServiceManager");
                b.transact(IBinder.INTERFACE_TRANSACTION, data, reply, 0);
                reply.readException();
                p.descriptor = reply.readString();
                p.found = true;
                return p;
            } catch (Throwable t) {
                // 服务存在但描述符读不到（transact 格式不符）：也认为找到
                p.found = true;
                p.descriptor = "(unknown)";
                p.error = String.valueOf(t);
                return p;
            } finally {
                try { data.recycle(); } catch (Throwable ignored) { }
                try { reply.recycle(); } catch (Throwable ignored) { }
            }
        }
        p.found = false;
        p.error = "所有候选服务名都不存在";
        return p;
    }

    /**
     * 对指定服务名发起 syncLog 调用（DF 触发用）。
     *
     * @return 结果描述
     */
    public static String callSyncLog(String serviceName) {
        IBinder b = getService(serviceName);
        if (b == null) return "服务不存在: " + serviceName;
        try {
            if (!b.pingBinder()) return "binder 无响应: " + serviceName;
        } catch (Throwable t) {
            return "pingBinder 异常: " + t;
        }

        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            boolean ok = b.transact(TX_SYNC_LOG, data, reply, 0);
            try { reply.readException(); } catch (Throwable ignored) { }
            return "transact ok=" + ok + " replySize=" + reply.dataSize();
        } catch (Throwable t) {
            return "transact 异常: " + t;
        } finally {
            try { data.recycle(); } catch (Throwable ignored) { }
            try { reply.recycle(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 对指定服务名 + 描述符发起 transact（通用调用，v0.3.55）。
     *
     * <p>上机实测得到的关键发现（报告251）：</p>
     * <ul>
     *   <li>App 可以直接 getService 到 leap_carinfo_service / leap_light_service</li>
     *   <li>用错描述符时抛 IllegalArgumentException（而非 SecurityException）
     *       → 证明 Binder 调用权限已开，只是描述符要匹配</li>
     * </ul>
     *
     * <p>已逆向出的真实描述符：</p>
     * <pre>
     *   leap_carinfo_service → com.leapmotor.carinfo.ILeapCarinfo
     *   leap_light_service   → (待逆向)
     *   libleaplogcat.so     → com.leapmotor.logCtrl.ILogCtrlSDK
     * </pre>
     *
     * @param serviceName  服务名
     * @param descriptor   AIDL 描述符
     * @param txCode       transact code（1 = FIRST_CALL_TRANSACTION）
     * @param payloadInts  可选 int 参数（写进 Parcel）
     * @return 结果描述
     */
    public static String callTransact(String serviceName, String descriptor,
                                      int txCode, int[] payloadInts) {
        IBinder b = getService(serviceName);
        if (b == null) return "服务不存在: " + serviceName;
        try {
            if (!b.pingBinder()) return "binder 无响应: " + serviceName;
        } catch (Throwable t) {
            return "pingBinder 异常: " + t;
        }

        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(descriptor);
            if (payloadInts != null) {
                for (int v : payloadInts) data.writeInt(v);
            }
            boolean ok = b.transact(txCode, data, reply, 0);
            String ex = null;
            try { reply.readException(); } catch (Throwable t) { ex = String.valueOf(t); }
            int size = reply.dataSize();
            StringBuilder sb = new StringBuilder();
            sb.append("ok=").append(ok).append(" replySize=").append(size);
            if (ex != null) sb.append(" readException=").append(ex);
            // [v0.3.56] 读完整 reply 数据（先定位到 data 起始，再按 int 数组导出）
            if (size >= 4) {
                try {
                    int pos = reply.dataPosition();
                    int remain = size - pos;
                    sb.append(" dataPos=").append(pos).append(" remain=").append(remain);
                    // 按 int 读（最多 32 个）
                    StringBuilder ints = new StringBuilder();
                    int n = Math.min(32, remain / 4);
                    for (int i = 0; i < n; i++) {
                        if (i > 0) ints.append(',');
                        ints.append(reply.readInt());
                    }
                    if (n > 0) sb.append(" ints=[").append(ints).append("]");
                    // 剩余字节按 hex 导出（最多 64 字节）
                    int left = reply.dataSize() - reply.dataPosition();
                    if (left > 0) {
                        int nread = Math.min(64, left);
                        try {
                            StringBuilder hx = new StringBuilder();
                            for (int i = 0; i < nread; i++) {
                                hx.append(String.format("%02x", reply.readByte()));
                            }
                            sb.append(" tailHex=").append(hx);
                        } catch (Throwable ignored) { }
                    }
                } catch (Throwable t) {
                    sb.append(" readErr=").append(t);
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "transact 异常: " + t;
        } finally {
            try { data.recycle(); } catch (Throwable ignored) { }
            try { reply.recycle(); } catch (Throwable ignored) { }
        }
    }

    /**
     * [v0.3.59] 带 byte 数组参数的 transact（用于 leap_light RGB 等）。
     *
     * <p>实测线索（报告260）：code=1 返回 "Rgb params err,length not ..."，
     * 说明参数是 byte 数组而非 int。</p>
     *
     * @param serviceName 服务名
     * @param descriptor  描述符
     * @param txCode      事务码
     * @param leadingInt  可选前置 int（-1 表示不写）
     * @param payload     可选 byte 数组（null 表示不写）
     * @param writeLen    是否在 byte 数组前写长度
     * @return 结果描述
     */
    public static String callTransactBytes(String serviceName, String descriptor,
                                           int txCode, int leadingInt,
                                           byte[] payload, boolean writeLen) {
        IBinder b = getService(serviceName);
        if (b == null) return "服务不存在: " + serviceName;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(descriptor);
            if (leadingInt >= 0) data.writeInt(leadingInt);
            if (payload != null) {
                if (writeLen) data.writeInt(payload.length);
                data.writeByteArray(payload);
            }
            boolean ok = b.transact(txCode, data, reply, 0);
            String ex = null;
            try { reply.readException(); } catch (Throwable t) { ex = String.valueOf(t); }
            StringBuilder sb = new StringBuilder();
            sb.append("ok=").append(ok).append(" replySize=").append(reply.dataSize());
            if (ex != null) sb.append(" ex=").append(ex);
            return sb.toString();
        } catch (Throwable t) {
            return "transact 异常: " + t;
        } finally {
            try { data.recycle(); } catch (Throwable ignored) { }
            try { reply.recycle(); } catch (Throwable ignored) { }
        }
    }

    /**
     * ★★★ [v0.6.0] 氛围灯控制（leap_light_service）。
     *
     * <h3>接口（报告 261 上机逆向并验证）</h3>
     * <pre>
     *   服务:    leap_light_service
     *   描述符:  com.leapmotor.light.ILeapLight
     *   code=1:    setRgb(int length, int[] data)
     *
     *   Parcel 布局：
     *     writeInterfaceToken("com.leapmotor.light.ILeapLight")
     *     writeInt(16)          ← 长度，必须恰好 16
     *     writeInt × 16        ← RGB 数据（4 个灯区 × RGBA）
     *     transact(1)
     *
     *   成功返回：reply 里的 int = 112
     * </pre>
     *
     * <h3>实测</h3>
     * <pre>
     *   设红色: setRgb(16, 255,0,0,0, 255,0,0,0, 255,0,0,0, 255,0,0,0) → 112
     *   关闭:   setRgb(16, 0×16)                                          → 112
     * </pre>
     *
     * @param r 0-255
     * @param g 0-255
     * @param b 0-255
     * @param a 亮度 0-255（0 = 默认）
     * @return 结果描述
     */
    public static String setAmbientLight(int r, int g, int b, int a) {
        // 夹取到 0..255，避免越界值直接送给厂商服务导致未定义行为
        r = Math.max(0, Math.min(255, r)); g = Math.max(0, Math.min(255, g));
        b = Math.max(0, Math.min(255, b)); a = Math.max(0, Math.min(255, a));
        IBinder bd = getService("leap_light_service");
        if (bd == null) return "{\"success\":false,\"error\":\"leap_light_service \u4e0d\u5b58在\"}";
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken("com.leapmotor.light.ILeapLight");
            data.writeInt(16);                    /* 长度必须 16 */
            for (int i = 0; i < 4; i++) {         /* 4 个灯区 */
                data.writeInt(r);
                data.writeInt(g);
                data.writeInt(b);
                data.writeInt(a);
            }
            boolean ok = bd.transact(1, data, reply, 0);
            String ex = null;
            try { reply.readException(); } catch (Throwable t) { ex = String.valueOf(t); }

            int status = -1;
            if (ex == null && reply.dataSize() >= 4) {
                try { status = reply.readInt(); } catch (Throwable ignored) { }
            }
            /* 实测：成功返回 115（报告 261 写的 112 是旧版本） */
            /*
             * ★ 成功判定：transact 成功 + 无异常 就算成功。
             *
             * 实测 status 会变：设红色时 115，关闭时 118，其他情况 112。
             * 这个值更像是【服务端状态回读】而不是错误码 ——
             * 真正判断成功要看 logcat：leap_light_api: write_msg ret 0
             *
             * 所以这里只要 transact ok 且没抛异常，就认为指令已被接受，
             * 同时把 status 原样返回给调用方参考。
             */
            boolean success = ok && ex == null;
            return "{\"success\":" + success
                    + ",\"ok\":" + ok
                    + ",\"status\":" + status
                    + ",\"rgb\":\"" + r + "," + g + "," + b + "," + a + "\""
                    + ",\"accepted\":" + success
                    + ",\"effectConfirmed\":false"
                    + ",\"note\":\"Binder transact accepted but color change not confirmed; depends on vehicle ambient hardware/switch/brightness; status is readback hint only\""
                    + (ex == null ? "" : ",\"ex\":\"" + ex + "\"")
                    + "}";
        } catch (Throwable t) {
            return "{\"success\":false,\"error\":\"" + t + "\"}";
        } finally {
            try { data.recycle(); } catch (Throwable ignored) { }
            try { reply.recycle(); } catch (Throwable ignored) { }
        }
    }

    /** 列出所有 binder 服务里含 leap/log/motor 关键字的（辅助诊断） */
    public static String[] listRelatedServices() {
        java.util.List<String> out = new java.util.ArrayList<String>();
        String[] all = listServices();
        for (String s : all) {
            if (s == null) continue;
            String l = s.toLowerCase();
            if (l.contains("leap") || l.contains("log") || l.contains("motor")) {
                out.add(s);
            }
        }
        return out.toArray(new String[0]);
    }

    // ════════════════════════════════════════════════════════════════
    // [v0.6.0 P0-1] 通道支持方法
    // ════════════════════════════════════════════════════════════════

    /**
     * 服务是否存在（供 ExecChannel 判断通道可用性）。
     *
     * @param name 服务名
     * @return 存在返回 true
     */
    public static boolean serviceExists(String name) {
        try {
            IBinder b = getService(name);
            return b != null && b.isBinderAlive();
        } catch (Throwable t) {
            return false;
        }
    }

    /** EXEC 结果（BridgeServer 的返回结构） */
    public static final class BytesResult {
        public final int exit;
        public final String out;
        public final String err;
        public BytesResult(int exit, String out, String err) {
            this.exit = exit;
            this.out = out;
            this.err = err;
        }
    }

    /**
     * [v0.6.0 P0-1] 通过 BridgeServer 的 EXEC 事务执行命令（通道3）。
     *
     * <p>协议（见 docs/PROTOCOL.md 4.2）：</p>
     * <pre>
     *   transact(1, data, reply, 0)             // TX_EXEC
     *   data:  writeInterfaceToken + writeString(cmd)
     *   reply: readInt(exit) + readString(out) + readString(err)
     * </pre>
     *
     * <p>★ 前提：通道3 已打通（BACKLOG P0-3）。未打通时
     * {@link ExecChannels.BridgeChannel#available()} 会返回 false，不会走到这里。</p>
     */
    public static BytesResult callExec(String serviceName, String descriptor,
                                       int code, String cmd) {
        IBinder svc = getService(serviceName);
        if (svc == null) {
            return new BytesResult(-1, "", "服务不存在: " + serviceName);
        }

        android.os.Parcel data = android.os.Parcel.obtain();
        android.os.Parcel reply = android.os.Parcel.obtain();
        try {
            data.writeInterfaceToken(descriptor);
            data.writeString(cmd);
            boolean ok = svc.transact(code, data, reply, 0);
            if (!ok) {
                return new BytesResult(-1, "", "transact 返回 false");
            }
            reply.readException();
            int exit = reply.readInt();
            String out = reply.readString();
            String err = reply.readString();
            return new BytesResult(exit,
                    out == null ? "" : out,
                    err == null ? "" : err);
        } catch (Throwable t) {
            return new BytesResult(-1, "", "transact 异常: " + t);
        } finally {
            try { data.recycle(); } catch (Throwable ignored) { }
            try { reply.recycle(); } catch (Throwable ignored) { }
        }
    }
}
