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
        sub(root, "权限底座 · v0.5.0 · 端口 8092", 14, DIM);

        // ── 状态 ──
        statusView = new TextView(this);
        statusView.setTextSize(16);
        statusView.setTextColor(GREEN);
        statusView.setPadding(0, 24, 0, 8);
        statusView.setText("● 服务已启动中…");
        root.addView(statusView);

        // ── ★ 鉴权 token ──
        section(root, "鉴权 token");
        note(root, "每次启动随机生成，写入 App 私有目录。");
        note(root, "内部应用读 priv.token 获取；debug 版也接受 c11debug。");
        tokenView = new TextView(this);
        tokenView.setTextSize(13);
        tokenView.setTextColor(BLUE);
        tokenView.setTypeface(android.graphics.Typeface.MONOSPACE);
        tokenView.setPadding(0, 10, 0, 6);
        tokenView.setText("读取中…");
        root.addView(tokenView);

        // ── 快速开始 ──
        section(root, "快速开始");
        code(root, "所有接口需带 token:  ?t=<token>");
        code(root, "curl \"http://127.0.0.1:8092/api/info?t=c11debug\"");

        // ── 四个接口 ──
        section(root, "四个接口");

        api(root, "/api/info", "状态查询", GREEN);
        code(root, "curl \".../api/info?t=c11debug\"");

        api(root, "/api/logserver", "启停 leap_logcat（uid=0 root 进程）", GREEN);
        code(root, "?op=open    启动 (code 5)");
        code(root, "?op=close   停止 (code 6)");
        code(root, "?op=cycle   循环重启（DF 用）");

        api(root, "/api/leap-bridge", "跨域 Binder 调用", GREEN);
        code(root, "?sync=system_log_service      触发 syncLog");
        code(root, "?svc=X&desc=Y&code=N&args=1,2  通用调用");

        api(root, "/api/df-run", "DF 页缓存写（建 IpSec + 打 hook）", GREEN);
        code(root, "?dry=1      只建环境不执行");

        // ── 已知服务 ──
        section(root, "已知 leapmotor 域服务");
        table(root, "system_log_service", "syncLog = code 3（无参）");
        table(root, "leap_carinfo_service", "code 1/2 静态数据");
        table(root, "leap_light_service", "code 1 = setRgb(16,int[16])");

        // ── 能力状态 ──
        section(root, "能力状态");
        stat(root, "跨域 Binder 调用", true);
        stat(root, "启动 uid=0 leapmotor 进程", true);
        stat(root, "IpSec SPI/Socket/Transform", true);
        stat(root, "页缓存写 + hook armed", true);
        stat(root, "shellcode 注册服务", false);

        // ── 最后一步 ──
        section(root, "⏳ 最后一步（重启后执行）");
        note(root, "shellcode 的互斥锁 /dev/c11binder 和 /dev/c11lk 已存在"
                + "（之前测试残留）。/dev 是 tmpfs，重启即清空。");
        code(root, "1. curl \".../api/logserver?op=open\"");
        code(root, "2. curl \".../api/df-run\"");
        code(root, "3. curl \".../api/leap-bridge&sync=system_log_service\"");
        code(root, "4. adb shell \"service list | grep leapmotor_service\"");

        // ── 安全 ──
        section(root, "安全约束");
        note(root, "★ 不自启（START_NOT_STICKY）");
        note(root, "★ 不写系统分区（页缓存写，重启即恢复）");
        note(root, "★ 不改 SELinux（全程 Enforcing）");

        // ── 故障排查 ──
        section(root, "故障排查");
        note(root, "无响应 → 检查 8092 端口和进程是否在");
        note(root, "401 → URL 缺 ?t=c11debug");
        note(root, "服务不存在 → 先 /api/logserver?op=open");
        note(root, "exit=139 → assets/dfx 不是原版（应 2,238,896 字节）");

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
        // ★ 显示当前鉴权 token（供授权给车友用）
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
