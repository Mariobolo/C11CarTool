package com.c11.cartool;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.c11.base.BaseClient;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * [0.8.0-rc.27] 车辆状态（只读 Settings.Global）面板。
 *
 * <h2>只读边界</h2>
 * <ul>
 *   <li>只发 GET {@code /api/state?source=settings&what=<KEY>}；键名全部来自本类静态白名单
 *       {@link #KEYS}，不接受任何用户输入/外部参数拼接，不读取 VIN、位置、ICCID 等敏感键。</li>
 *   <li>不调用 /api/state?light=、/api/vehicle?set=、/api/car/control、/api/someip 等任何写/控入口；
 *       不写 Settings；面板只有「刷新（只读）」一个按钮。</li>
 *   <li>HTTP 走 {@link BaseClient#getApiResult(String, long)}：与 BaseClient.getApi 共用 token()/401 刷新重试/
 *       X-C11-Client，不新开未鉴权通道，也不打印/展示 token。</li>
 * </ul>
 *
 * <h2>数据口径（必须）</h2>
 * <p>这些 strCar* / C11* 多为 Kanzi / SystemUI <b>本地视图</b>，不是车端实时真值，可能滞后、被覆盖，
 * 或（strCarWifiStatus / strCarBluetoothStatus / strCarSentinelMode）在 SystemUI 启动时被写成 "0"。
 * 解码仅复述反编报告里 SystemUI 的读法（{@code docs/reference/reverse/REV_SYSTEMUI_REPORT.md} §3/§4.2/§5.4），
 * 未标定的键只原样显示原始值；未获取/解析失败显示 {@code --（未获取）}，绝不伪造。</p>
 *
 * <h2>线程模型</h2>
 * <p>网络读取在独立后台线程串行执行（每键 3s 超时；底座不可达 / 401 / 403 时立即中止剩余键），
 * 结果统一 post 回主线程 Handler；页面切走（View detach）或 Activity finishing 后丢弃过期回调。</p>
 */
public final class VehicleSettingsPanel {

    /** 面板口径声明（同时写入提示与 release note）。 */
    public static final String SOURCE_NOTE = "来源 Settings.Global / 本地视图，未车端实时验证";

    /** 单键读超时：localhost 正常为毫秒级；3s 足够覆盖底座卡顿又不会让离线时长时间转圈。 */
    private static final long READ_TIMEOUT_MS = 3000L;

    // 色调（与 UiKit 语义色一致；不做告警判定）
    private static final int TONE_OFF = 0, TONE_OK = 1, TONE_WARN = 2, TONE_INFO = 3, TONE_RAW = 4, TONE_ERR = 5;

    private static final int COL0 = 0, COL1 = 1;

    /** 分组：标题 + 列 + 组内键。列 0=车身/行驶，列 1=空调/连接。 */
    private static final String[][] GROUPS = {
            {"车身 · 门锁 · 充电", "0"},
            {"行驶 · 座舱模式", "0"},
            {"空调", "1"},
            {"连接 · 显示", "1"},
    };

    private static final String[][] KEYS = {
            // ── 列 0：车身 · 门锁 · 充电 ──────────────────────────────────────────────
            {"strCarVehicleLock",       "锁", "整车锁（图标态）",         "0", "0", "1=上锁图标 / 0=解锁图标；SystemUI 缺省回退锁定图标"},
            {"strCarChildLock",        "童", "儿童锁",                   "0", "0", "0=童锁打开 / 1=童锁锁定（ChildLockTypeEnum）"},
            {"strCarTrunkState",       "箱", "后备箱状态（原始）",       "0", "0", "语义未标定，仅原样显示原始值"},
            {"strCarWindowForbit",     "窗", "车窗禁控（图标态）",       "0", "0", "==1 显示车窗锁图标，其他隐藏"},
            {"strCarMirrorHeart",      "镜", "后视镜加热（图标态）",     "0", "0", "==1 显示加热图标；仅 hasMirrorheat 能力才订阅"},
            {"strCarWirelessCharge",   "无", "无线充电（图标档位）",     "0", "0", "-1 隐藏 / 1..4 图标档位（各档含义未标定）"},
            {"strCarCCConectSts",      "枪", "充电枪连接（图标态）",     "0", "0", "\"1\" 显示枪图标，其他隐藏"},
            {"strCarSlowChargeLockSts","慢", "慢充枪锁（图标态）",       "0", "0", "\"0\" 解锁图标 / \"1\" 锁定图标；点击门控仅 \"1\""},
            {"C11CarFault",            "障", "整车故障（图标态）",       "0", "0", "==1 显示故障图标；仅图标，不是告警/诊断结论"},
            {"strCarSentinelMode",     "哨", "哨兵模式（非实时）",       "0", "0", "非实时！\"1\" 仅令图标显示；SystemUI 启动可覆写 0"},
            // ── 列 0：行驶 · 座舱模式 ─────────────────────────────────────────────────
            {"gear_level",             "挡", "档位（gear_level）",       "1", "0", "0=P / 1=R / 2=N / 3=D（底座 SettingsVehicleSource.gearText）"},
            {"rest_mode",              "憩", "小憩模式（原始）",         "1", "0", "Kanzi 本地视图；值语义未标定，仅原样显示"},
            // ── 列 1：空调 ────────────────────────────────────────────────────────────
            {"strCarAirSwitch",        "空", "空调开关（图标选中态）",   "2", "1", "==1 视为选中/开态图标；动作编码与状态编码不同，勿混用"},
            {"strCarAirStatus",        "模", "空调状态（风量布局）",     "2", "1", "int：>=1 显示风量布局（AirMode），0 不显示"},
            {"strCarAirInner",         "环", "内外循环",                 "2", "1", "0=外循环 / 1=内循环 / 2=AUTO"},
            {"strCarAirWind",          "风", "风量（原始档位）",         "2", "1", "int 风量档位，仅原样显示档位值"},
            {"strCarFrontDefrost",     "霜", "前除霜",                   "2", "1", "0=CLOSE / 1=AUTO / 2=QUICK"},
            {"strCarRearDefrost",      "后", "后除霜（原始）",           "2", "1", "语义未标定，仅原样显示原始值"},
            {"strCarPm25",             "尘", "PM2.5（图标档位）",        "2", "1", "int 0..5 映射 6 档文案/颜色；越界 SystemUI 忽略"},
            // ── 列 1：连接 · 显示 ─────────────────────────────────────────────────────
            {"strCarFace",             "脸", "人脸识别结果（头像）",     "3", "1", "1..8 → 用户头像 1..8；其他 → 默认头像"},
            {"strCarBluetoothStatus",  "蓝", "蓝牙（图标态）",           "3", "1", "1=已连接 / 2=选中态 / 其他=关闭态；启动可能被写 0"},
            {"strCarWifiStatus",       "网", "WiFi（图标态）",           "3", "1", "1..4 连接格 / 5 关闭 / 6 故障 / 其他关闭；启动可能被写 0"},
            {"strCar4gLevel",          "4G", "4G 信号格（图标态）",      "3", "1", "0..5 信号格；其他越界"},
            {"gps_state",              "星", "GPS 图标态",               "3", "1", "1=gps1 / 2=gps2 / 其他=gps0 动画；仅图标，不是定位数据"},
            {"leap_screen_state",      "屏", "屏幕状态（原始）",         "3", "1", "语义未标定，仅原样显示原始值"},
    };

    private static final int KEY_COUNT = KEYS.length;

    private static final class KeyDef {
        final String key, icon, label, hint;
        final int group, col;
        KeyDef(String[] a) { key = a[0]; icon = a[1]; label = a[2]; group = Integer.parseInt(a[3]); col = Integer.parseInt(a[4]); hint = a[5]; }
    }

    private static final KeyDef[] ALL = new KeyDef[KEY_COUNT];
    static {
        for (int i = 0; i < KEY_COUNT; i++) ALL[i] = new KeyDef(KEYS[i]);
    }

    private static final class Row {
        final KeyDef def; final TextView value; final TextView icon;
        Row(KeyDef d, TextView v, TextView ic) { def = d; value = v; icon = ic; }
    }

    private static final class Display {
        final String text; final int tone;
        Display(String t, int tone) { text = t; this.tone = tone; }
    }

    private static final class Res {
        final String key, value, status;
        Res(String k, String v, String s) { key = k; value = v; status = s; }
    }

    private final Activity act;
    private final Handler ui;
    private final LinearLayout root;
    private final TextView meta, notice;
    private final Button refreshBtn;
    private final List<Row> rows = new ArrayList<Row>();
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private volatile boolean attached = false;
    private boolean autoStarted = false;
    private int generation = 0;

    public VehicleSettingsPanel(Activity act, Handler ui) {
        this.act = act;
        this.ui = ui;
        this.root = UiKit.card(act,
                "车辆状态（只读 Settings.Global）",
                "来源 Settings.Global / 本地视图，未车端实时验证 · 只读展示，不写 Settings、不发送任何车控",
                UiKit.GREEN);

        root.addView(UiKit.note(act,
                "● 口径：" + SOURCE_NOTE + "。这些 strCar*/C11* 多为 Kanzi / SystemUI 本地视图，可能滞后、被覆盖；"
                        + "strCarWifiStatus / strCarBluetoothStatus / strCarSentinelMode 在 SystemUI 启动时会被写成 \"0\"。"
                        + "解码只复述 SystemUI 反编读法，不代表实车状态；未标定项仅原样显示原始值。", UiKit.AMBER));
        root.addView(UiKit.note(act,
                "● 只读边界：仅 GET /api/state?source=settings&what=<KEY>（固定 25 键白名单，经 BaseClient 自动附带每日 token，401 刷新重试一次）；"
                        + "无任何写入/车控按钮；不读取 VIN、位置等敏感键。返回 success=false 或 value=null 的键显示 --（未获取），不伪造。", UiKit.MUTED));

        // 控制行：唯一按钮「刷新（只读）」+ 状态摘要
        LinearLayout ctl = new LinearLayout(act);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        ctl.setPadding(0, dp(6), 0, 0);
        refreshBtn = UiKit.btn(act, "刷新（只读）", UiKit.GREEN, new View.OnClickListener() {
            @Override public void onClick(View v) { refresh(); }
        });
        ctl.addView(refreshBtn);
        meta = UiKit.tv(act, "尚未读取 · 点「刷新（只读）」或进入本页自动读取", 11, UiKit.MUTED, false, false);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        ctl.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(ctl);

        notice = UiKit.tv(act, "", 11, UiKit.FG, false, true);
        notice.setPadding(dp(9), dp(6), dp(9), dp(6));
        notice.setVisibility(View.GONE);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(6);
        root.addView(notice, nlp);

        // 两列分组行
        LinearLayout cols = new LinearLayout(act);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout[] colBox = new LinearLayout[2];
        for (int c = 0; c < 2; c++) {
            colBox[c] = new LinearLayout(act);
            colBox[c].setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = dp(c == 0 ? 10 : 0);
            lp.leftMargin = dp(c == 0 ? 0 : 10);
            cols.addView(colBox[c], lp);
        }
        int[] lastGroup = {-1, -1};
        for (KeyDef d : ALL) {
            if (d.group != lastGroup[d.col]) {
                lastGroup[d.col] = d.group;
                TextView gh = UiKit.tv(act, GROUPS[d.group][0], 11, UiKit.BLUE, true, false);
                gh.setPadding(0, dp(d.col == 0 && lastGroup[0] == 0 ? 8 : 12), 0, dp(2));
                colBox[d.col].addView(gh);
            }
            colBox[d.col].addView(buildRow(d));
        }
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(6);
        root.addView(cols, clp);

        root.addView(UiKit.note(act,
                "图例：绿色=已解码的锁定/连接/激活图标态；琥珀=未锁/打开或故障图标亮（仅图标，不等于告警）；蓝色=已解码的图标档位/模式；"
                        + "灰色=未获取或非激活；白字=仅原样显示原始值（语义未标定）。全部为只读本地视图，未车端实时验证。", UiKit.MUTED));

        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                attached = true;
                if (!autoStarted) { autoStarted = true; refresh(); }
            }
            @Override public void onViewDetachedFromWindow(View v) { attached = false; }
        });
    }

    /** 返回可直接 addView 的卡片根视图。 */
    public View build() { return root; }

    private int dp(int v) { return UiKit.dp(act, v); }

    private LinearLayout buildRow(final KeyDef d) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));

        TextView icon = UiKit.tv(act, d.icon, 10.5f, UiKit.MUTED, true, false);
        icon.setGravity(Gravity.CENTER);
        icon.setIncludeFontPadding(false);
        icon.setSingleLine(true);
        icon.setMinWidth(dp(30));
        icon.setPadding(dp(6), dp(3), dp(6), dp(3));
        icon.setBackground(UiKit.pill(UiKit.MUTED));
        row.addView(icon, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout titles = new LinearLayout(act);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(8), 0, dp(6), 0);
        TextView label = UiKit.tv(act, d.label, 12, UiKit.FG, false, false);
        titles.addView(label);
        TextView sub = UiKit.tv(act, d.key + " · " + d.hint, 9.5f, UiKit.DIM, false, false);
        sub.setPadding(0, dp(1), 0, 0);
        titles.addView(sub);
        row.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView value = UiKit.tv(act, "--（待读取）", 12, UiKit.MUTED, true, false);
        value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        value.setPadding(dp(4), 0, 0, 0);
        row.addView(value, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rows.add(new Row(d, value, icon));
        return row;
    }

    private void onUi(final Runnable r) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (!attached) return;
                if (act.isFinishing()) return;
                if (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed()) return;
                r.run();
            }
        });
    }

    /** 只读刷新：同屏同时只允许一批在途；后台线程串行 GET，结果回主线程。 */
    public void refresh() {
        if (!attached) return;
        if (!inFlight.compareAndSet(false, true)) { meta.setText("读取中…（已有只读请求在途）"); meta.setTextColor(UiKit.MUTED); return; }
        final int gen = ++generation;
        meta.setText("读取中… 0/" + KEY_COUNT + "（只读 GET，每键超时 " + (READ_TIMEOUT_MS / 1000) + "s）");
        meta.setTextColor(UiKit.MUTED);
        refreshBtn.setEnabled(false);
        notice.setVisibility(View.GONE);
        Thread t = new Thread(new Runnable() {
            @Override public void run() { fetchAll(gen); }
        }, "cartool-settings-readonly");
        t.setDaemon(true);
        t.start();
    }

    private void fetchAll(int gen) {
        final List<Res> out = new ArrayList<Res>();
        int abortCode = 0;
        String abortMsg = null;
        final long t0 = System.currentTimeMillis();
        for (KeyDef d : ALL) {
            if (!attached || gen != generation) break;
            final String path = "/api/state?source=settings&what=" + Uri.encode(d.key, "UTF-8");
            BaseClient.ApiResult r;
            try {
                r = BaseClient.getApiResult(path, READ_TIMEOUT_MS);
            } catch (Throwable t) {
                // 理论上 getApiResult 已吞掉异常；兜底给出可见错误而不崩溃
                abortCode = -1;
                abortMsg = "读取异常：" + t.getClass().getSimpleName();
                break;
            }
            if (r == null) { abortCode = 0; abortMsg = "无返回结果"; break; }
            if (r.code == 0 || r.code == 401 || r.code == 403) {
                abortCode = r.code;
                abortMsg = r.error == null ? ("HTTP " + r.code) : r.error;
                break;
            }
            if (r.code != 200 || r.body == null) {
                out.add(new Res(d.key, null, "HTTP " + r.code));
                continue;
            }
            try {
                JSONObject o = new JSONObject(r.body);
                String v = extractValue(o, d.key);
                if (v != null) out.add(new Res(d.key, v, "OK"));
                else {
                    String er = o.optString("error", "");
                    out.add(new Res(d.key, null, er.isEmpty() ? "UNAVAILABLE" : "ERR"));
                }
            } catch (Throwable te) {
                out.add(new Res(d.key, null, "PARSE"));
            }
        }
        final long elapsed = System.currentTimeMillis() - t0;
        final long tEnd = System.currentTimeMillis();
        final int ac = abortCode;
        final String am = abortMsg;
        final boolean wasAttached = attached;
        if (!wasAttached) {
            // 后台任务结束时面板已 detach：仍在 UI 线程释放 inFlight，避免此后重新 attach 永远卡"读取中"
            ui.post(new Runnable() {
                @Override public void run() {
                    if (gen != generation) return;
                    inFlight.set(false);
                    refreshBtn.setEnabled(true);
                }
            });
            return;
        }
        onUi(new Runnable() {
            @Override public void run() {
                try { apply(gen, out, ac, am, elapsed, tEnd); }
                finally {
                    // [QA] 旧批次完成不得清掉重新 attach 后新批次的 inFlight/按钮状态
                    if (gen == generation) { inFlight.set(false); refreshBtn.setEnabled(true); }
                }
            }
        });
        // [QA] 若 post 与 UI 执行之间 detach/destroy，onUi 会早退；此处用 UI 线程兜底释放 inFlight。
        ui.post(new Runnable() {
            @Override public void run() {
                if (gen != generation) return;
                if (!attached || act.isFinishing()
                        || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
                    inFlight.set(false);
                    refreshBtn.setEnabled(true);
                }
            }
        });
    }

    /**
     * 兼容三种响应形态：
     * (a) 现行底座单键：{"success":true,"source":"settings","key":"K","value":"V"}；
     * (b) 整包：{"success":true,"source":"Settings.Global","count":n,"values":{"K":"V",...}}；
     * (c) 扁平：{"success":true,"K":"V"}。
     * value=null / 缺键 / success=false 均返回 null（由调用方显示 --（未获取）），绝不猜测。
     */
    static String extractValue(JSONObject o, String key) {
        if (o == null || key == null) return null;
        Object v = null;
        JSONObject vals = o.optJSONObject("values");
        if (vals != null && vals.has(key) && !vals.isNull(key)) v = vals.opt(key);
        if (v == null && key.equals(o.optString("key", null)) && o.has("value") && !o.isNull("value")) v = o.opt("value");
        if (v == null && o.has(key) && !o.isNull(key)) v = o.opt(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static int toneColor(int tone) {
        switch (tone) {
            case TONE_OK: return UiKit.GREEN;
            case TONE_WARN: return UiKit.AMBER;
            case TONE_INFO: return UiKit.BLUE;
            case TONE_RAW: return UiKit.FG;
            case TONE_ERR: return UiKit.RED;
            default: return UiKit.MUTED;
        }
    }

    private void apply(int gen, List<Res> out, int abortCode, String abortMsg, long elapsed, long tEnd) {
        if (gen != generation) return;
        java.util.Map<String, Res> byKey = new java.util.HashMap<String, Res>();
        for (Res r : out) byKey.put(r.key, r);
        int ok = 0, unavailable = 0, failed = 0;
        for (Row row : rows) {
            Res r = byKey.get(row.def.key);
            if (r == null) {
                setRow(row, "--（未获取）", TONE_OFF);
                unavailable++;
            } else if ("OK".equals(r.status)) {
                Display d = decode(row.def.key, r.value);
                setRow(row, d.text, d.tone);
                ok++;
            } else if ("UNAVAILABLE".equals(r.status) || "ERR".equals(r.status)) {
                setRow(row, "--（未获取）", TONE_OFF);
                unavailable++;
            } else if ("PARSE".equals(r.status)) {
                setRow(row, "--（解析失败）", TONE_ERR);
                failed++;
            } else {
                setRow(row, "--（" + r.status + "）", TONE_ERR);
                failed++;
            }
        }
        String time = clock.format(new Date(tEnd));
        if (abortCode != 0 || abortMsg != null) {
            refreshBtn.setEnabled(true);
            meta.setText("✕ 只读读取中断 · 成功 " + ok + " / 未获取 " + unavailable + " / 失败 " + failed + " · " + time + " · " + elapsed + "ms");
            meta.setTextColor(UiKit.RED);
            String why;
            if (abortCode == 0) why = "底座不可达（连接失败/超时）：" + abortMsg;
            else if (abortCode == 401 || abortCode == 403) why = "鉴权未通过：" + abortMsg;
            else why = abortMsg == null ? "读取异常" : abortMsg;
            showNotice("✕ " + why + "\n已按 BaseClient 现有 token 机制处理（未绕过鉴权）；后续键未继续请求，未获取项显示 --（未获取）。"
                    + "请确认 C11Privilege 底座在 127.0.0.1:8092 运行 / token 与 ACL 正常后点「刷新（只读）」。", UiKit.RED);
            return;
        }
        if (ok == 0) {
            meta.setText("⚠ 已获取 0/" + KEY_COUNT + " · 全部未获取 · 更新 " + time + " · " + elapsed + "ms");
            meta.setTextColor(UiKit.AMBER);
            showNotice("⚠ 底座有响应，但 " + KEY_COUNT + " 个键全部返回 success=false / value=null。"
                    + "通常表示当前底座 /api/state?source=settings&what=<KEY> 的只读键白名单未开放这些键，或 Settings.Global 中暂无值；"
                    + "不代表车辆没有该状态。未获取项显示 --（未获取），本面板不会伪造或猜测。", UiKit.AMBER);
            return;
        }
        if (unavailable > 0 || failed > 0) {
            meta.setText("● 已获取 " + ok + "/" + KEY_COUNT + " · 未获取 " + unavailable + (failed > 0 ? " · 失败 " + failed : "") + " · 更新 " + time + " · " + elapsed + "ms");
            meta.setTextColor(UiKit.AMBER);
            showNotice("⚠ 部分键未获取：底座返回 success=false / value=null" + (failed > 0 ? " 或解析/HTTP 失败" : "") + "。"
                    + "常见原因：当前底座对 /api/state?source=settings&what=<KEY> 仅开放其只读白名单内的键，或该键在 Settings.Global 中暂无值；"
                    + "未获取项显示 --（未获取），不代表车辆没有该状态。", UiKit.AMBER);
            return;
        }
        meta.setText("● 已获取 " + ok + "/" + KEY_COUNT + " · 更新 " + time + " · " + elapsed + "ms · 只读");
        meta.setTextColor(UiKit.GREEN);
        notice.setVisibility(View.GONE);
    }

    private void setRow(Row row, String text, int tone) {
        int c = toneColor(tone);
        row.value.setText(text);
        row.value.setTextColor(c);
        row.icon.setTextColor(c);
        row.icon.setBackground(UiKit.pill(tone == TONE_OFF ? UiKit.MUTED : c));
    }

    private void showNotice(String text, int color) {
        notice.setText(text);
        notice.setTextColor(color);
        int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
        notice.setBackground(UiKit.rounded(Color.argb(30, r, g, b), dp(8), Color.argb(90, r, g, b), 1));
        notice.setVisibility(View.VISIBLE);
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 解码：仅复述 SystemUI/Kanzi 读法（本地视图口径）；未标定只显示原始值
    // ══════════════════════════════════════════════════════════════════════════
    private static Integer asInt(String raw) {
        if (raw == null) return null;
        try { return Integer.valueOf(Integer.parseInt(raw.trim())); } catch (Throwable t) { return null; }
    }

    static Display decode(String key, String raw) {
        if (raw == null || raw.isEmpty()) return new Display("--（未获取）", TONE_OFF);
        String s = raw.trim();
        Integer n = asInt(s);
        if ("strCarVehicleLock".equals(key)) {
            if (n != null && n == 1) return new Display("上锁图标（1）", TONE_OK);
            if (n != null && n == 0) return new Display("解锁图标（0）", TONE_WARN);
            return new Display("其他值（" + s + "）", TONE_RAW);
        }
        if ("strCarChildLock".equals(key)) {
            if (n != null && n == 1) return new Display("童锁锁定（1）", TONE_OK);
            if (n != null && n == 0) return new Display("童锁打开（0）", TONE_INFO);
            return new Display("其他值（" + s + "）", TONE_RAW);
        }
        if ("strCarWindowForbit".equals(key)) {
            if (n != null && n == 1) return new Display("禁控图标亮（1）", TONE_INFO);
            return new Display("未显示图标（" + s + "）", TONE_OFF);
        }
        if ("strCarMirrorHeart".equals(key)) {
            if (n != null && n == 1) return new Display("加热图标亮（1）", TONE_OK);
            return new Display("未显示图标（" + s + "）", TONE_OFF);
        }
        if ("strCarWirelessCharge".equals(key)) {
            if (n != null && n == -1) return new Display("隐藏/未配置（-1）", TONE_OFF);
            if (n != null && n >= 1 && n <= 4) return new Display("图标档位 " + n + "（含义未标定）", TONE_INFO);
            return new Display("其他值（" + s + "，未标定）", TONE_RAW);
        }
        if ("strCarCCConectSts".equals(key)) {
            if ("1".equals(s)) return new Display("显示枪图标（1）", TONE_INFO);
            return new Display("未显示枪图标（" + s + "）", TONE_OFF);
        }
        if ("strCarSlowChargeLockSts".equals(key)) {
            if ("0".equals(s)) return new Display("解锁图标（0）", TONE_INFO);
            if ("1".equals(s)) return new Display("锁定图标（1）", TONE_INFO);
            return new Display("原始 " + s + "（按锁定图标显示）", TONE_RAW);
        }
        if ("C11CarFault".equals(key)) {
            if (n != null && n == 1) return new Display("故障图标亮（1）", TONE_WARN);
            if (n != null && n == 0) return new Display("无故障图标（0）", TONE_OFF);
            return new Display("其他值（" + s + "）", TONE_RAW);
        }
        if ("strCarSentinelMode".equals(key)) {
            if ("1".equals(s)) return new Display("图标显示（1）· 非实时", TONE_INFO);
            return new Display("图标隐藏（" + s + "）· 非实时", TONE_OFF);
        }
        if ("gear_level".equals(key)) {
            if (n != null && n >= 0 && n <= 3) return new Display(new String[]{"P", "R", "N", "D"}[n] + "（" + n + "）", TONE_INFO);
            return new Display("未知编码（" + s + "）", TONE_RAW);
        }
        if ("strCarAirSwitch".equals(key)) {
            if (n != null && n == 1) return new Display("选中/开态图标（1）", TONE_INFO);
            if (n != null && n == 0) return new Display("未选中/关态（0）", TONE_OFF);
            return new Display("其他值（" + s + "）", TONE_RAW);
        }
        if ("strCarAirStatus".equals(key)) {
            if (n != null && n >= 1) return new Display("布局模式 " + n + "（显示风量）", TONE_INFO);
            if (n != null && n == 0) return new Display("0（不显示风量）", TONE_OFF);
            return new Display("原始（" + s + "）", TONE_RAW);
        }
        if ("strCarAirInner".equals(key)) {
            if ("0".equals(s)) return new Display("外循环（0）", TONE_INFO);
            if ("1".equals(s)) return new Display("内循环（1）", TONE_INFO);
            if ("2".equals(s)) return new Display("AUTO（2）", TONE_INFO);
            return new Display("其他值（" + s + "）", TONE_RAW);
        }
        if ("strCarAirWind".equals(key)) {
            if (n != null) return new Display("档位 " + n + "（原始档位）", TONE_INFO);
            return new Display("原始（" + s + "）", TONE_RAW);
        }
        if ("strCarFrontDefrost".equals(key)) {
            if (n != null && n == 0) return new Display("关闭（0）", TONE_OFF);
            if (n != null && n == 1) return new Display("AUTO（1）", TONE_INFO);
            if (n != null && n == 2) return new Display("快速除霜（2）", TONE_INFO);
            return new Display("其他值（" + s + "）", TONE_RAW);
        }
        if ("strCarPm25".equals(key)) {
            if (n != null && n >= 0 && n <= 5) return new Display("档位 " + n + " / 5", TONE_INFO);
            if (n != null) return new Display("越界 " + n + "（SystemUI 忽略）", TONE_WARN);
            return new Display("原始（" + s + "）", TONE_RAW);
        }
        if ("strCarFace".equals(key)) {
            if (n != null && n >= 1 && n <= 8) return new Display("用户头像 " + n, TONE_INFO);
            return new Display("默认头像（" + s + "）", TONE_OFF);
        }
        if ("strCarBluetoothStatus".equals(key)) {
            if (n != null && n == 1) return new Display("已连接图标（1）", TONE_OK);
            if (n != null && n == 2) return new Display("选中态图标（2）", TONE_INFO);
            if (n != null && n == 0) return new Display("关闭态（0）", TONE_OFF);
            return new Display("其他值（" + s + "）", TONE_RAW);
        }
        if ("strCarWifiStatus".equals(key)) {
            if (n != null && n >= 1 && n <= 4) return new Display("WiFi " + n + " 格图标", TONE_INFO);
            if (n != null && n == 5) return new Display("WiFi 关闭图标（5）", TONE_OFF);
            if (n != null && n == 6) return new Display("WiFi 故障图标（6）", TONE_WARN);
            return new Display("关闭/其他态（" + s + "）", TONE_OFF);
        }
        if ("strCar4gLevel".equals(key)) {
            if (n != null && n >= 0 && n <= 5) return new Display("4G 信号 " + n + " 格", TONE_INFO);
            if (n != null) return new Display("越界（" + n + "）", TONE_RAW);
            return new Display("原始（" + s + "）", TONE_RAW);
        }
        if ("gps_state".equals(key)) {
            if (n != null && n == 1) return new Display("gps1 图标（1）", TONE_INFO);
            if (n != null && n == 2) return new Display("gps2 图标（2）", TONE_INFO);
            return new Display("gps0 动画态（" + s + "）", TONE_OFF);
        }
        // 未标定：strCarTrunkState / rest_mode / strCarRearDefrost / leap_screen_state
        return new Display("原始 " + s + "（未标定）", TONE_RAW);
    }
}
