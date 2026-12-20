package com.c11.cartool;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * C11Privilege 授权底座 —— 入口 Activity + 使用说明（v0.5.0）
 *
 * <p>主页直接展示底座状态与完整 API 用法，供开发者/用户随时查阅。</p>
 *
 * <p>★ 按规划：本应用是独立权限底座（包里含 dfx/bridge.dex），
 * 不与 C11CarTool 混进程。</p>
 */
public final class MainActivity extends Activity {

    private static final int BG = Color.rgb(12, 18, 34);
    private static final int FG = Color.rgb(228, 228, 231);
    private static final int DIM = Color.rgb(139, 143, 163);
    private static final int FAINT = Color.rgb(90, 94, 110);
    private static final int BLUE = Color.rgb(59, 130, 246);
    private static final int GREEN = Color.rgb(34, 197, 94);
    private static final int AMBER = Color.rgb(234, 179, 8);

    private TextView statusView;
    private TextView tokenView;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 48, 40, 48);
        scroll.addView(root);

        // ── 标题 ──
        title(root, "C11 Privilege", 32, FG, true);
        sub(root, "权限底座 · v" + AppInfo.runtimeVersion(this) + "（实验版）· 端口 8092", 14, DIM);

        // ── 状态 ──
        statusView = new TextView(this);
        statusView.setTextSize(16);
        statusView.setTextColor(GREEN);
        statusView.setPadding(0, 24, 0, 8);
        statusView.setText("● 服务已启动中…");
        root.addView(statusView);

        // ── [2026-12-17] 更新中心入口：检查 GitHub / Gitee 上各模块最新 Release ──
        android.widget.Button updateBtn = new android.widget.Button(this);
        updateBtn.setText("更新中心 · 检查 GitHub / Gitee 发布");
        updateBtn.setAllCaps(false);
        updateBtn.setTextColor(BLUE);
        updateBtn.setTextSize(15);
        updateBtn.setPadding(0, 18, 0, 18);
        updateBtn.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) {
                try {
                    startActivity(new Intent(MainActivity.this, com.c11.cartool.update.UpdateActivity.class));
                } catch (Throwable t) {
                    android.widget.Toast.makeText(MainActivity.this, "无法打开更新中心: " + t,
                            android.widget.Toast.LENGTH_LONG).show();
                }
            }
        });
        root.addView(updateBtn);

        // ── ★ 鉴权 token ──
        section(root, "鉴权 token");
        note(root, "按日期派生（非随机）的每日 token，写入 App 私有目录。");
        note(root, "内部应用读 priv.token 或开放 /api/info 获取；仅接受当前每日 token（旧 c11debug 已不再接受）。token 仅供本机调用引导，不是强访问控制。");
        tokenView = new TextView(this);
        tokenView.setTextSize(13);
        tokenView.setTextColor(BLUE);
        tokenView.setTypeface(android.graphics.Typeface.MONOSPACE);
        tokenView.setPadding(0, 10, 0, 6);
        tokenView.setText("读取中…");
        root.addView(tokenView);

        // ══════════════ 分享版使用说明 ══════════════
        section(root, "① 快速开始（能力接入）");
        code(root, "底座地址: http://127.0.0.1:8092");
        code(root, "鉴权: 开放模式，token 可省略");
        note(root, "你的 App 通过本地 HTTP 调用能力，不需要自己搞权限、不需要 root。");

        section(root, "② 调用格式");
        code(root, "GET http://127.0.0.1:8092/api/<端点>?参数");
        note(root, "统一返回 JSON: success / exit / out / err / channel / durationMs");
        note(root, "channel 字段告诉你实际用了哪条通道，按它判断能力和速度。");

        section(root, "③ 能力清单（11 个端点）");
        api(root, "/api/info", "底座状态 + 通道列表 + 鉴权信息", GREEN);
        code(root, "curl 'http://127.0.0.1:8092/api/info'");
        api(root, "/api/exec", "★ 通用命令执行（核心）", GREEN);
        code(root, "curl '.../api/exec?cmd=id'");
        api(root, "/api/logserver", "启停 leap_logcat（uid=0 进程）", GREEN);
        code(root, "?op=open  启动    ?op=close  停止");
        api(root, "/api/leap-bridge", "跨域 Binder 调用", GREEN);
        code(root, "?sync=system_log_service   触发日志存盘");
        api(root, "/api/grant", "能力授权（给上层应用）", 0xFFFFC107);
        code(root, "?pkg=com.xxx&what=nl,overlay");
        api(root, "/api/vehicle", "车辆信息读写（15 方法）", GREEN);
        code(root, "?get=vin / model / location ...");

        section(root, "★★ SOME/IP 通用发布（发什么由你定）");
        api(root, "/api/someip?service=&event=", "通用 SOME/IP 发送", GREEN);
        note(root, "★ 不预设任何事件。发什么 service/event/value 全由你的程序决定。");
        code(root, "?service=36913&event=1005&value=1");
        code(root, "?service=X&event=Y&value=1&count=5");
        code(root, "?service=X&event=Y&value=hex:0A0B   二进制负载");
        note(root, "参数: service(必填) event(必填) value count targets");
        note(root, "count 1-50 重复次数；targets 自定义 ip:port 列表");
        note(root, "★ 不需 root，纯 UDP 发送，装好即可用");

        section(root, "SOME/IP 采样（读取 CAN 信号）");
        api(root, "/api/someip", "SOME/IP 能力总览（自描述）", GREEN);
        code(root, "?collect=8      采样 CAN 信号 8 秒");
        code(root, "?wheel=10       采样方向盘事件 10 秒");
        code(root, "?deploy=1       只部署资源");
        note(root, "CAN 服务: svc=36931 inst=36932 group=17424");
        note(root, "方向盘: svc=4353 inst=20737 group=18176");
        note(root, "★ 采样需先 /api/logserver?op=open 启动 root 环境");
        api(root, "/api/df-probe", "DF 前提探测（实验）", 0xFFFFC107);
        api(root, "/api/df-run", "页缓存写（实验）", 0xFFFFC107);
        api(root, "/api/fuse", "熔断保护状态", GREEN);
        api(root, "/api/adb-tn", "ADB 客户端（实验）", 0xFFFFC107);

        section(root, "④ 通道说明");
        table(root, "pump", "系统域 uid=0 · 任意 shell · 15-25秒/次（实验）");
        table(root, "bridge", "系统域 Binder · 待实现");
        table(root, "adb", "shell uid=2000 · 需授权");
        table(root, "local", "App 自身 · 毫秒级 · 能力弱");

        section(root, "⑤ 车辆信息 API（★ /api/vehicle）");
        api(root, "/api/vehicle", "车辆信息读写（已封装 15 方法）", GREEN);
        code(root, "?get=vin      读 VIN");
        code(root, "?get=model    读车型");
        code(root, "?get=location / address   读位置/地址");
        code(root, "?get=audio / hwaudio      音频配置");
        code(root, "?get=vmoslist             VMOS 白名单");
        code(root, "?set=location&value=xxx   写位置");
        code(root, "?op=logopen / logclose    日志服务");
        note(root, "不带参数调用 /api/vehicle 会列出所有可用方法（自描述）");

        section(root, "⑥ 上层应用如何申请能力");
        note(root, "1) 先调 /api/info 看哪些通道 available=true");
        note(root, "2) 调 /api/grant?pkg=你的包名&what=nl,overlay 申请授权");
        note(root, "3) 调 /api/exec 执行命令，返回 channel 字段看用的哪条通道");
        note(root, "⚠ exec 不要在 UI 线程调用（pump 通道可能 15-25 秒）");

        section(root, "⑦ 当前可用状态");
        stat(root, "本地 shell（local 通道）", true);
        stat(root, "车辆信息读取（system_sdk_service）", true);
        stat(root, "日志服务启停", true);
        stat(root, "能力查询 /api/info", true);
        stat(root, "命令泵系统域 uid=0", false);
        stat(root, "SOME/IP CAN 采样（实验）", false);

        section(root, "⑧ 实验性能力（谨慎）");
        note(root, "pump 通道 / df-run / df-probe 为实验性，可能超时或失败。");
        note(root, "SOME/IP 订阅尚未封装为公开 API（计划中）。");
        note(root, "系统级授权 pm grant/appops 受 SELinux 限制，不保证成功。");

        section(root, "⑨ 安全约束");
        note(root, "★ 前台服务常驻，切到导航也不会被杀");
        note(root, "★ 不写系统分区（页缓存易失，重启即恢复）");
        note(root, "★ SELinux 保持 Enforcing");
        note(root, "★ 请勿在行车过程中调试");

        section(root, "⑩ 故障排查");
        note(root, "无响应 → 检查 8092 端口和本服务是否在");
        note(root, "pump 失败 → 看导出日志与 /api/logserver 回读的 svc/verified；另一条 pump 在跑时会返回「pump: 忙」，稍后重试");
        note(root, "服务被杀 → 确认通知栏有「C11 权限底座」常驻通知");

        setContentView(scroll);

        // 启动服务
        try {
            startService(new Intent(this, PrivilegeService.class));
        } catch (Throwable t) {
            statusView.setTextColor(0xFFEF4444);
            statusView.setText("✗ 服务启动失败: " + t);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (statusView != null) {
            /*
             * ★★★ [v1.1.0 关键修复] 绝对不能用 Sh.run()！
             *
             * Sh.run() 走通道优先级（PumpChannel 最高），
             * 而 PumpChannel 一次执行要 20~30 秒（df-run + close/open + 触发）。
             * 结果：MainActivity.onCreate 阻塞 25 秒 →
             *       PrivilegeService 被判 ANR →
             *       底座进程被杀 → 8092 永远不可用。
             *
             * 这里只是查一个属性，用 runDirect（本地 shell，毫秒级）即可。
             * 而且放到后台线程，彻底不阻塞 UI。
             */
            Sh.setContext(getApplicationContext());
            final android.widget.TextView sv = statusView;
            new Thread(new Runnable() {
                @Override public void run() {
                    String s = "?";
                    try {
                        Sh.Result r = Sh.runDirect("getprop init.svc.leap_logcat", 3000);
                        if (r != null && r.out != null && !r.out.trim().isEmpty()) {
                            s = r.out.trim();
                        }
                    } catch (Throwable ignored) { }
                    final String svcStr = s;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            sv.setText("● 运行中  pid=" + android.os.Process.myPid()
                                    + "   端口=8092"
                                    + "   leap_logcat=" + svcStr);
                        }
                    });
                }
            }, "ui-status").start();
            statusView.setText("● 运行中  pid=" + android.os.Process.myPid()
                    + "   端口=8092");
        }
        // ★ 显示当前鉴权 token（供授权给上层应用用）
        if (tokenView != null) {
            try {
                String tk = AuthToken.current();
                if (tk == null) {
                    tokenView.setText("token 未生成（服务可能未启动）");
                } else {
                    tokenView.setText("t=" + tk);
                }
            } catch (Throwable t) {
                tokenView.setText("token 读取失败: " + t);
            }
        }
    }

    // ── UI 辅助 ──

    private void title(LinearLayout p, String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        p.addView(t);
    }

    private void sub(LinearLayout p, String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setPadding(0, 6, 0, 0);
        p.addView(t);
    }

    private void section(LinearLayout p, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(19);
        t.setTextColor(FG);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setPadding(0, 36, 0, 10);
        p.addView(t);
    }

    private void api(LinearLayout p, String name, String desc, int color) {
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextSize(16);
        t.setTextColor(color);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setPadding(0, 16, 0, 2);
        p.addView(t);
        TextView d = new TextView(this);
        d.setText("    " + desc);
        d.setTextSize(13);
        d.setTextColor(DIM);
        p.addView(d);
    }

    private void code(LinearLayout p, String s) {
        TextView t = new TextView(this);
        t.setText("    " + s);
        t.setTextSize(12);
        t.setTextColor(FAINT);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setPadding(0, 3, 0, 3);
        p.addView(t);
    }

    private void note(LinearLayout p, String s) {
        TextView t = new TextView(this);
        t.setText("· " + s);
        t.setTextSize(13);
        t.setTextColor(DIM);
        t.setPadding(0, 4, 0, 4);
        p.addView(t);
    }

    private void table(LinearLayout p, String k, String v) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 5, 0, 5);
        TextView kt = new TextView(this);
        kt.setText(k);
        kt.setTextSize(13);
        kt.setTextColor(BLUE);
        kt.setTypeface(android.graphics.Typeface.MONOSPACE);
        kt.setWidth(460);
        row.addView(kt);
        TextView vt = new TextView(this);
        vt.setText(v);
        vt.setTextSize(13);
        vt.setTextColor(DIM);
        row.addView(vt);
        p.addView(row);
    }

    private void stat(LinearLayout p, String name, boolean ok) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 4, 0, 4);
        TextView icon = new TextView(this);
        icon.setText(ok ? "✅ " : "⏳ ");
        icon.setTextSize(13);
        row.addView(icon);
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextSize(13);
        t.setTextColor(ok ? GREEN : AMBER);
        row.addView(t);
        p.addView(row);
    }
}
