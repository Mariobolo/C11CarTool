package com.c11.cartool.vehicle;

import android.os.IBinder;
import android.os.Parcel;

import com.c11.cartool.Logger;

/**
 * system_sdk_service 封装（[v0.3.41] B13）。
 *
 * <h3>这是什么</h3>
 * 车机上有一个厂商 binder 服务 {@code system_sdk_service}
 * （实现 {@code /vendor/bin/leap_systemsdk_service}，跑在 {@code u:r:leapmotor:s0} 域），
 * 暴露 17 个 transact 方法。它是我们目前<b>唯一的零漏洞权限放大器</b>：
 * 侧载 App（untrusted_app）也能调用它，而它在 leapmotor 域内能写系统属性、
 * 启停 uid 0 进程。
 *
 * <h3>SELinux 依据（已实证，见报告 173）</h3>
 * <pre>
 * plat_sepolicy.cil:10804  (allow untrusted_app leapmotor_service (service_manager (find)))
 * plat_sepolicy.cil:10805  (allow untrusted_app leapmotor (binder (call transfer)))
 * plat_sepolicy.cil:9041   (allow leapmotor exported_system_prop (property_service (set)))
 * </pre>
 * 三条同时成立 → 侧载 App 可 find + call + 由服务代写属性。
 * ⚠ shell 域【没有】find 权限，所以 {@code adb shell service call} 会失败，
 *   必须由 App 进程（untrusted_app）调用。
 *
 * <h3>transact code 表（符号级证据，见报告 173/177）</h3>
 * 注意：<b>code 序 ≠ AIDL 声明序</b>，必须以跳表 + vtable 为准。
 * <pre>
 *  1  getVinCode             String16  读 VIN
 *  2  openKtvPlay            bool   → property_set("persist.sys.vendor.leap_ktv","1")  启 uid0 leap_ktv
 *  3  closeKtvPlay           bool   → property_set(同, "0")
 *  4  isKtvPlaying           bool   → property_get 读回
 *  5  openLogServer          bool   → property_set("persist.sys.leap.logcat","1")    启 uid0 leap_logcat
 *  6  closeLogServer         bool   → property_set(同, "0")                          停 leap_logcat
 *  7  isLogEnable            bool   → property_get 读回
 *  8  regCarStatusCallback   strongBinder
 *  9  unRegCarStatusCallback strongBinder
 * 10  getAudioConfig         int
 * 11  getCarModel            int
 * 12  setLocation            String16
 * 13  getLocation            String16
 * 14  setAddress             String16
 * 15  getAddress             String16
 * 16  getHardwareAudioConfig int
 * 17  getVmosWhiteAppList    String16  读 /persist/leapmotor/whitelist.txt
 * </pre>
 *
 * <h3>⚠⚠ 两条铁律</h3>
 * <ol>
 *   <li><b>返回值不可信</b>：{@code openKtvPlay/closeKtvPlay/openLogServer/closeLogServer}
 *       内部丢弃 {@code property_set} 的返回值，{@code *out} 恒置 true、恒返回 ok。
 *       即使 SELinux 拒绝写入（avc denied），调用方仍收到 true。
 *       <b>必须以 {@code getprop} 或 {@code ps} 复核实际效果。</b></li>
 *   <li><b>Parcel 必须写 interface token</b>：内容为
 *       {@code com.leapmotor.systemsdk.ISystemSDK}，写错或不写 → 返回 DEAD_OBJECT。
 *       无参数方法（2/3/4/5/6/7/10/11/16）的 Parcel 固定 76 字节。</li>
 * </ol>
 *
 * <h3>用途（对 C11CarTool 的实际价值）</h3>
 * <ul>
 *   <li>code 5/6：<b>零漏洞启停 leap_logcat</b> → 配合 DF 页缓存注入做"重启即命中 trampoline"</li>
 *   <li>code 1：读 VIN（设备识别/报表）</li>
 *   <li>code 17：读 whitelist（了解车机允许哪些应用）</li>
 *   <li>code 10/11/16：读音频配置/车型（环境探测）</li>
 * </ul>
 */
public final class SystemSdkBridge {

    private static final String TAG = "SysSdk";

    /** 服务名（ServiceManager 注册名） */
    public static final String SERVICE = "system_sdk_service";
    /** AIDL 接口描述符（必须原样写进 Parcel，否则 DEAD_OBJECT） */
    public static final String DESCRIPTOR = "com.leapmotor.systemsdk.ISystemSDK";

    /** DEAD_OBJECT：token 错/服务不在时 reply.readException 会抛或返回该值 */
    public static final int DEAD_OBJECT = 0x80000001;

    // ── transact code（符号级证据，勿按 AIDL 顺序猜）──
    public static final int TX_GET_VINCODE          = 1;
    public static final int TX_OPEN_KTV_PLAY        = 2;
    public static final int TX_CLOSE_KTV_PLAY       = 3;
    public static final int TX_IS_KTV_PLAYING       = 4;
    public static final int TX_OPEN_LOG_SERVER      = 5;
    public static final int TX_CLOSE_LOG_SERVER     = 6;
    public static final int TX_IS_LOG_ENABLE        = 7;
    public static final int TX_REG_CARSTATUS_CB     = 8;
    public static final int TX_UNREG_CARSTATUS_CB   = 9;
    public static final int TX_GET_AUDIO_CONFIG     = 10;
    public static final int TX_GET_CAR_MODEL        = 11;
    public static final int TX_SET_LOCATION         = 12;
    public static final int TX_GET_LOCATION         = 13;
    public static final int TX_SET_ADDRESS          = 14;
    public static final int TX_GET_ADDRESS          = 15;
    public static final int TX_GET_HW_AUDIO_CONFIG  = 16;
    public static final int TX_GET_VMOS_WHITELIST   = 17;

    /** 结果封装：调用是否成功 + 返回内容 */
    public static final class Result {
        public final boolean ok;      // transact 是否被接受（不代表属性写成功！）
        public final boolean boolVal; // bool 方法返回值
        public final int intVal;      // int 方法返回值
        public final String strVal;   // String 方法返回值
        public final String error;    // 失败原因

        Result(boolean ok, boolean boolVal, int intVal, String strVal, String error) {
            this.ok = ok; this.boolVal = boolVal; this.intVal = intVal;
            this.strVal = strVal; this.error = error;
        }
        static Result fail(String err) { return new Result(false, false, -1, "", err); }
        public boolean hasStr() { return ok && strVal != null && !strVal.isEmpty(); }
    }

    /** 拿 binder（反射 ServiceManager，避免 @hide 编译期依赖） */
    private static IBinder binder() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object o = sm.getMethod("getService", String.class).invoke(null, SERVICE);
            return (IBinder) o;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 服务是否可用（不抛异常） */
    public static boolean isAvailable() {
        return binder() != null;
    }

    /**
     * 统一事务入口。
     *
     * @param code   transact code（用 TX_* 常量）
     * @param strArg String16 参数（setLocation/setAddress 用），null 表示无
     * @param binderArg strongBinder 参数（reg/unreg callback 用），null 表示无
     * @return 原始 Parcel（已 reset 到位置 0）；失败返回 null
     */
    private static Parcel tx(int code, String strArg, IBinder binderArg) {
        IBinder b = binder();
        if (b == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (strArg != null) data.writeString(strArg);
            if (binderArg != null) data.writeStrongBinder(binderArg);

            if (!b.transact(code, data, reply, 0)) return null;

            reply.setDataPosition(0);
            // 复制一份，避免 recycle 后失效
            Parcel copy = Parcel.obtain();
            copy.appendFrom(reply, 0, reply.dataSize());
            copy.setDataPosition(0);
            return copy;
        } catch (Throwable t) {
            return null;
        } finally {
            try { data.recycle(); } catch (Throwable ignored) { }
            try { reply.recycle(); } catch (Throwable ignored) { }
        }
    }

    // ══════════════════════════════════════════════════════════
    // 属性写入类（⚠ 返回值不可信，必须外部复核）
    // ══════════════════════════════════════════════════════════

    /**
     * code 5：写 persist.sys.leap.logcat=1 → init 启动 uid0 leap_logcat。
     *
     * <p>⚠ 返回 true 不代表属性写成功（服务丢弃 property_set 返回值）。
     * 必须用 {@code getprop persist.sys.leap.logcat} 复核。</p>
     */
    public static Result openLogServer() { return txBool(TX_OPEN_LOG_SERVER); }

    /**
     * code 6：写 persist.sys.leap.logcat=0 → init 停止 leap_logcat。
     *
     * <p><b>DF 触发关键</b>：stop 后再 openLogServer，新进程会重新 mmap
     * 被改过的页缓存，在初始化阶段就命中 trampoline，无需等日志流量。</p>
     */
    public static Result closeLogServer() { return txBool(TX_CLOSE_LOG_SERVER); }

    /** code 7：读 persist.sys.leap.logcat 是否 == 1 */
    public static Result isLogEnable() { return txBool(TX_IS_LOG_ENABLE); }

    /** code 2：写 persist.sys.vendor.leap_ktv=1 → init 启动 uid0 leap_ktv（⚠ 返回值不可信） */
    public static Result openKtvPlay() { return txBool(TX_OPEN_KTV_PLAY); }

    /** code 3：写 persist.sys.vendor.leap_ktv=0 → init 停止 leap_ktv */
    public static Result closeKtvPlay() { return txBool(TX_CLOSE_KTV_PLAY); }

    /** code 4：读 persist.sys.vendor.leap_ktv 是否 == 1 */
    public static Result isKtvPlaying() { return txBool(TX_IS_KTV_PLAYING); }

    // ══════════════════════════════════════════════════════════
    // 只读类（安全，无副作用）
    // ══════════════════════════════════════════════════════════

    /** code 1：读 VIN */
    public static Result getVinCode() { return txString(TX_GET_VINCODE); }

    /** code 17：读 /persist/leapmotor/whitelist.txt 内容 */
    public static Result getVmosWhiteAppList() { return txString(TX_GET_VMOS_WHITELIST); }

    /** code 10：读音频配置 */
    public static Result getAudioConfig() { return txInt(TX_GET_AUDIO_CONFIG); }

    /** code 16：读硬件音频配置 */
    public static Result getHardwareAudioConfig() { return txInt(TX_GET_HW_AUDIO_CONFIG); }

    /** code 11：读车型编号 */
    public static Result getCarModel() { return txInt(TX_GET_CAR_MODEL); }

    /** code 13：读定位字符串 */
    public static Result getLocation() { return txString(TX_GET_LOCATION); }

    /** code 15：读地址字符串 */
    public static Result getAddress() { return txString(TX_GET_ADDRESS); }

    /** code 12：写定位字符串（进程内状态，不落盘） */
    public static Result setLocation(String loc) {
        return txVoid(TX_SET_LOCATION, loc, null);
    }

    /** code 14：写地址字符串（进程内状态，不落盘） */
    public static Result setAddress(String addr) {
        return txVoid(TX_SET_ADDRESS, addr, null);
    }

    // ══════════════════════════════════════════════════════════
    // 内部：按返回类型解析
    // ══════════════════════════════════════════════════════════

    /**
     * [v0.3.43 修复] 读取并跳过 AIDL Status 头。
     *
     * <p>标准 AIDL reply 布局是 {@code [Status: int32][返回数据]}。
     * 之前直接 readInt/readString 读到的是 Status（恒 0），所以所有返回值都是
     * 空/0——服务端日志明明显示 getCarModel 算出 C11、getAudioConfig 返回 5，
     * 客户端却读到 0。必须先跳过这 4 字节。</p>
     *
     * @return Status 值（0=NO_ERROR）；异常返回 -1
     */
    private static int skipStatus(Parcel p) {
        try {
            int status = p.readInt();
            if (status != 0) {
                Logger.warn(TAG, "AIDL Status 非 0: " + status);
            }
            return status;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static Result txBool(int code) {
        Parcel p = tx(code, null, null);
        if (p == null) return Result.fail("transact 被拒/服务不可用");
        try {
            skipStatus(p);   // ★ 跳过 AIDL Status
            int v = p.readInt();
            return new Result(true, v != 0, v, "", null);
        } catch (Throwable t) {
            return Result.fail("解析失败: " + t);
        } finally {
            try { p.recycle(); } catch (Throwable ignored) { }
        }
    }

    private static Result txInt(int code) {
        Parcel p = tx(code, null, null);
        if (p == null) return Result.fail("transact 被拒/服务不可用");
        try {
            skipStatus(p);   // ★ 跳过 AIDL Status
            int v = p.readInt();
            return new Result(true, v != 0, v, "", null);
        } catch (Throwable t) {
            return Result.fail("解析失败: " + t);
        } finally {
            try { p.recycle(); } catch (Throwable ignored) { }
        }
    }

    private static Result txString(int code) {
        Parcel p = tx(code, null, null);
        if (p == null) return Result.fail("transact 被拒/服务不可用");
        try {
            skipStatus(p);   // ★ 跳过 AIDL Status
            String s = p.readString();
            return new Result(true, false, -1, s == null ? "" : s, null);
        } catch (Throwable t) {
            return Result.fail("解析失败: " + t);
        } finally {
            try { p.recycle(); } catch (Throwable ignored) { }
        }
    }

    private static Result txVoid(int code, String strArg, IBinder binderArg) {
        Parcel p = tx(code, strArg, binderArg);
        if (p == null) return Result.fail("transact 被拒/服务不可用");
        try {
            return new Result(true, false, -1, "", null);
        } finally {
            try { p.recycle(); } catch (Throwable ignored) { }
        }
    }

    private SystemSdkBridge() { }
}
