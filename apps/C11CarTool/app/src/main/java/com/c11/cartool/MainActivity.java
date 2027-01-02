package com.c11.cartool;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.c11.base.BaseClient;
import com.c11.cartool.adas.AdsVisionClient;
import com.c11.cartool.adas.AdasDashboardMapper;
import com.c11.cartool.adas.AdasSignalPolicy;
import com.c11.cartool.adas.AdasUdpClient;
import com.c11.cartool.adas.AndroidAdsVisionClient;
import com.c11.cartool.api.AcPowerPolicy;
import com.c11.cartool.api.ApiWritePolicy;
import com.c11.cartool.dashboard.DashboardController;
import com.c11.cartool.dashboard.DashStartPolicy;
import com.c11.cartool.dashboard.DashboardBootPolicy;
import com.c11.cartool.dashboard.DashHandoff;
import com.c11.cartool.dashboard.DashboardOverlay;
import com.c11.cartool.dashboard.ThemeModel;
import com.c11.cartool.dashboard.ThemeStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * C11CarTool · 对接底座 C11Privilege 的示例/示范客户端。
 * 7 页：总览 / 车辆信息 / 能源·充电 / 车控 / 信号中心 / 实时事件 / 全屏仪表盘。
 * 只有数值、图像、按钮、下拉与 +/− 步进；无输入框；不承担录像/系统运维/更新安装。
 */
public final class MainActivity extends Activity {
    static final String EXTRA_OPEN_DASH = "com.c11.cartool.OPEN_DASHBOARD";
    static final String EXTRA_BOOT_START = "com.c11.cartool.BOOT_START";
    private View autoDashBox;
    private TextView autoDashStatus;
    private volatile boolean startRunAlive = true;
    private String startPhase = "idle";
    private long startTraceId;
    private long startAt;
    private String startMode = "none";
    private boolean autoAttempted;
    private int startStep;
    private boolean startMutated;
    /** 单一版本来源：由 Gradle versionName 生成，避免安装包元数据与界面/ActiveLink 注册版本再次漂移。 */
    public static final String VERSION = BuildConfig.VERSION_NAME;
    private static final int REQ_IMPORT_THEME = 4301;
    private static final String PREFS = "cartool_ui";
    static final String PREFS_DASH = "c11_cartool";
    /** 已向底座发送让位/清空且尚未确认恢复时持久化；进程被杀后下次启动可对账补偿。 */
    private static final String KEY_PENDING_HANDOFF = "pending_handoff_evt";
    private static final String[] PAGE_TITLES = {"总览", "车辆信息", "能源·充电", "车控", "信号中心", "实时事件", "全屏仪表盘"};
    private static final String[] PAGE_SUBS = {
            "示例接口：GET /api/info · /api/state?source=live · ActiveLink 语义/遥测/raw（右侧面板实时刷新）",
            "示例接口：GET /api/vehicle?get=… · 车辆状态（只读 Settings.Global，逐键 what=）· /api/state?source=settings · /api/car/catalog · /api/wheel（全部只读）",
            "示例：ActiveLink telemetry.vehicle 42 项遥测——电池 / 充电 / 电机 / 行驶识别 + TPMS 四轮位只读字段（Raw=原始值，未标定不猜）",
            "示例接口：/api/car/control · /api/state?light= · /api/vehicle?set/op= · /api/wheel（按钮/下拉/步进 + 确认）",
            "示例：ActiveLink signal.* + telemetry.vehicle + raw.someip.<evt>；全量 351 CAN + 12 WHEEL 供车友参考",
            "示例：ActiveLink SSE 全部被动帧 + 本程序操作结果（语义/遥测/raw/回调/系统/操作）",
            "示例：1004/1005 原生 SOME/IP + .cpdash.json 主题 + Android 原生副屏 display 2 投屏"
    };
    private static final String[] WHEEL_KEYS = {"4105 音量滚轮", "4112 上一首/下一首", "4114 语音键", "4115 自定义键", "4116 自动泊车键", "4118 滚轮按下", "4119 低速警示(低)", "4120 低速警示(高)", "4128 后视镜键", "4129 静音键", "4130 息屏键", "4131 360影像键"};
    private static final int[] WHEEL_EVTS = {4105, 4112, 4114, 4115, 4116, 4118, 4119, 4120, 4128, 4129, 4130, 4131};
    private static final String[] WHEEL_ACTIONS = {"上一首", "下一首", "打开 CarTool"};
    private static final String[] WHEEL_ACTION_VALUES = {"media:prev", "media:next", "launch:com.c11.cartool"};
    // 氛围灯演示色板：车友常见 16 色 / 24 色预设的 RGB 近似（厂商原生色名/顺序未从车机拉取，欢迎协助校准）
    private static final String[] LIGHT16_NAMES = {"16色·正红", "16色·橙", "16色·暖橙", "16色·琥珀", "16色·黄", "16色·黄绿", "16色·草绿", "16色·纯绿", "16色·青绿", "16色·青", "16色·天蓝", "16色·蓝", "16色·靛蓝", "16色·紫", "16色·品红", "16色·粉"};
    private static final int[][] LIGHT16_RGB = {{255,0,0},{255,80,0},{255,140,0},{255,190,0},{255,240,0},{170,255,0},{80,255,40},{0,255,80},{0,255,170},{0,230,255},{0,170,255},{0,80,255},{60,0,255},{150,0,255},{255,0,200},{255,80,150}};
    private static final String[] LIGHT24_NAMES = {"24色·正红", "24色·珊瑚红", "24色·橙", "24色·暖橙", "24色·琥珀", "24色·金黄", "24色·柠檬黄", "24色·黄绿", "24色·草绿", "24色·纯绿", "24色·青绿", "24色·青", "24色·天蓝", "24色·湖蓝", "24色·蓝", "24色·宝蓝", "24色·靛蓝", "24色·紫罗兰", "24色·紫", "24色·紫红", "24色·品红", "24色·玫瑰红", "24色·粉", "24色·白"};
    private static final int[][] LIGHT24_RGB = {{255,0,0},{255,70,70},{255,80,0},{255,140,0},{255,190,0},{255,210,60},{230,255,60},{170,255,0},{80,255,40},{0,255,80},{0,255,170},{0,230,255},{0,170,255},{0,200,230},{0,80,255},{30,60,255},{60,0,255},{120,60,255},{150,0,255},{200,0,255},{255,0,200},{255,0,120},{255,80,150},{255,255,255}};
    private static final int[] LIGHT_ALPHA_OPTIONS = {0, 64, 128, 192, 255};
    private static final String[] VEHICLE_METHODS = {"vin", "model", "location", "address", "audio", "hwaudio", "vmoslist", "logenable", "ktvplaying"};
    private static final String[][] ENERGY_FIELDS = {
            {"batteryVoltage", "电池电压", "V"}, {"batteryCurrent", "电池电流", "A"}, {"batteryPowerKw", "电池功率", "kW"},
            {"batterySoeRaw", "SoE 电量（原始）", ""}, {"remainingEnergyRaw", "剩余能量（原始）", ""}, {"remainingRangeRaw", "剩余续航（原始）", ""},
            {"chargerStatusRaw", "充电状态（原始）", ""}, {"chargerAcInputRaw", "充电机 AC 输入（原始）", ""}, {"chargerDcInputRaw", "充电机 DC 输入（原始）", ""},
            {"chargingGunLockRaw", "充电枪锁（原始）", ""}, {"remainChargeTimeRaw", "剩余充电时间（原始）", ""}, {"obcWorkStatusRaw", "OBC 工作状态（原始）", ""},
            {"obcCcConnectRaw", "OBC CC 连接（原始）", ""}, {"dcdcWorkStatusRaw", "DCDC 工作状态（原始）", ""}, {"batteryPreheatStateRaw", "电池预热状态（原始）", ""},
            {"motorCurrentURaw", "电机 U 相电流（原始）", ""}, {"motorCurrentWRaw", "电机 W 相电流（原始）", ""}, {"energyRecoveryMode", "能量回收模式（原始）", ""},
            {"speed", "车速", "km/h"}, {"cruiseSpeed", "巡航车速", "km/h"}, {"gear", "原始档位", ""},
            {"steeringAngle", "方向盘转角", "°"}, {"locked", "锁车状态", ""},
            // [rc.4 实车行驶识别 · 只读数据] 2026-12-23 行驶采集验证；Raw=保留原始量/未完全标定语义，不参与控制
            {"throttlePositionRaw", "油门踏板位置（原始）", ""}, {"odometerKm", "总里程", "km"},
            {"outsideTempC", "车外温度", "°C"}, {"insideTempC", "车内温度", "°C"},
            {"tirePositionRaw", "胎压轮位（轮播原始 0..3）", ""}, {"tirePressureKpaRaw", "单轮胎压（原始，量级kPa）", ""}, {"tireTempCRaw", "单轮胎温（原始，量级°C）", ""},
            {"ptcOutletTempRaw", "PTC 出口温度（原始）", ""},
            {"brakeLampCtrlRaw", "刹车灯控制（原始 0/1）", ""}, {"adasAebModeRaw", "AEB 模式（原始）", ""}, {"adasLkaModeRaw", "LKA 模式（原始）", ""},
            // [rc.6 实车 TPMS 轮位标定] 2026-12-24 手机读数核对：pos2=左后(214)、pos3=右后(225)；pos0/pos1=前轴(222)；前轴左右待单侧对照
            {"tirePressurePos0KpaRaw", "胎压·前轴轮位0（原始kPa）", ""}, {"tireTempPos0CRaw", "胎温·前轴轮位0（原始°C）", ""},
            {"tirePressurePos1KpaRaw", "胎压·前轴轮位1（原始kPa）", ""}, {"tireTempPos1CRaw", "胎温·前轴轮位1（原始°C）", ""},
            {"tirePressurePos2KpaRaw", "胎压·左后（轮位2，原始kPa）", ""}, {"tireTempPos2CRaw", "胎温·左后（轮位2，原始°C）", ""},
            {"tirePressurePos3KpaRaw", "胎压·右后（轮位3，原始kPa）", ""}, {"tireTempPos3CRaw", "胎温·右后（轮位3，原始°C）", ""}
    };

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean alive = true, resumed = false;
    private CarStateStore store;
    private ActiveLinkMonitor monitor;
    private SharedPreferences prefs;

    private LinearLayout pageBox;
    private ScrollView pageScroll;
    private LinearLayout rightHolder;
    private LinearLayout rightContent;
    private boolean panelExpanded = true;
    private final Map<String, TextView> liveViews = new HashMap<>();
    private TextView rightEventText, resultMeta, resultBody;
    private TextView topOnline, topPid, topToken;
    private Button[] navButtons;
    private int currentPage = -1;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private final SimpleDateFormat clockMs = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private String eventFilter = "全部";
    private volatile boolean eventsPaused = false;
    private long lastEventVersion = -1, lastRawVersion = -1, lastDataVersion = -1, lastRawRender = 0;

    // 总览
    private DriveView dashView;
    private TextView dashInfo;
    // 车辆信息
    private final TextView[] vehicleVals = new TextView[VEHICLE_METHODS.length];
    private TextView settingsVal, catalogVal, wheelVal;
    private String[] vehicleCache = new String[VEHICLE_METHODS.length];
    // 能源
    private final Map<String, TextView> energyViews = new LinkedHashMap<>();
    // 车控
    private int[] rgb = {60, 170, 255};
    private TextView[] rgbViews = new TextView[3];
    private final String[] rgbPresetNames = {"暖白", "冰蓝", "极光紫", "关闭", "自定义"};
    private final int[][] rgbPresets = {{255, 190, 90}, {60, 170, 255}, {150, 80, 255}, {0, 0, 0}, null};
    private int rgbPresetIdx = 1;
    // 信号中心
    private TextView semBox, telBox, rawBox, rawCountView;
    private AdasUdpClient adasUdp;
    private TextView adasUdpStatus, adasUdpBox;
    private AdsVisionClient adsVision;
    private TextView adsVisionStatus, adsVisionBox;
    private String rawFilter = "全部";
    private long lastSignalRender = 0;
    // 实时事件页
    private TextView liveStatus, liveEventText;
    // 全屏仪表盘
    private TextView handoffStatus, dashStatus, themeSelectedInfo;
    private LinearLayout themeBox;
    private String selectedThemeId = ThemeStore.BUILTIN_ID;
    private boolean handoffDone = false;
    private String handoffMethod = "";
    // [0.8.0-rc.21] 让位模式：1004=carpark 同款 native 1004=1/0 路线（实验）；1005=已验证 fallback
    private String dashMode = DashboardBootPolicy.DEFAULT_MODE;
    private TextView handoffModeStatus;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // 使用共享 BaseClient 的权威实现；ACL 观察仍以本应用包名标识调用方。
        BaseClient.setClientId("com.c11.cartool");
        store = CarStateStore.get(this);
        monitor = ActiveLinkMonitor.get();
        adasUdp = AdasUdpClient.shared();
        adsVision = new AndroidAdsVisionClient();
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        panelExpanded = prefs.getBoolean("panel_expanded", true);
        selectedThemeId = ThemeStore.lastSelected(this);
        navButtons = new Button[PAGE_TITLES.length];
        store.addEvent("系统", "CarTool " + VERSION + " 示例程序启动");
        setContentView(buildShell());
        startMainView = getWindow().getDecorView();
        selectPage(0);
        refreshSnapshot(false);
        ui.postDelayed(new Runnable() { @Override public void run() {
            if (alive && !monitor.isRunning() && !monitor.isStarting()) monitor.start(MainActivity.this, ActiveLinkMonitor.MODE_BOTH);
        }}, 350L);
        ui.postDelayed(new Runnable() { @Override public void run() {
            if (alive) reconcilePendingHandoff();
        }}, 700L);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        ui.removeCallbacks(tick);
        ui.post(tick);
        refreshDashboardStatus();
        if (currentPage == 6) refreshThemeList();
        boolean flag = getIntent() != null && getIntent().getBooleanExtra(EXTRA_OPEN_DASH, false);
        boolean bootLaunch = getIntent() != null && getIntent().getBooleanExtra(EXTRA_BOOT_START, false);
        if (getIntent() != null) {
            getIntent().removeExtra(EXTRA_OPEN_DASH);
            getIntent().removeExtra(EXTRA_BOOT_START); // 仅首次请求，不外传权限；普通恢复不会自动重复写。
        }
        if (startMainView != null && "failed".equals(startPhase) && isDashboardAuto()) refreshAutoStatus();
        if ((isDashboardAuto() || bootLaunch) && startMainView != null && !autoAttempted) {
            autoAttempted = true;
            if (DashboardBootPolicy.wantsAuto(isDashboardAuto() || bootLaunch, !getDashPreference().contains(DashboardBootPolicy.AUTO_KEY))) {
                autoBeginStart(bootLaunch ? "boot:auto" : "activity:open", false, flag);
            }
        }
    }
    private View startMainView;
    @Override protected void onDestroy() {
        alive = false;
        startRunAlive = false;
        ui.removeCallbacks(tick);
        try { if (monitor != null) monitor.stop(); } catch (Throwable ignored) { }
        try { if (adasUdp != null) adasUdp.stop(); } catch (Throwable ignored) { }
        try { if (adsVision != null) adsVision.stop(); } catch (Throwable ignored) { }
        // 正常返回/结束时若仍有未确认恢复的仪表让位，主动停 overlay 并请求归零；异常强杀则由下次启动对账。
        if (isFinishing() && handoffWasApplied()) {
            try {
                DashboardController.suppressAutoRestore = true;
                DashboardController.stop();
            } catch (Throwable ignored) { }
            try {
                DashHandoff.restoreOnceAsync(getApplicationContext(), new DashHandoff.Callback() {
                    @Override public void done(boolean ok, String detail) {
                        if (ok) clearPendingHandoff();
                    }
                });
            } catch (Throwable ignored) { }
            handoffDone = false;
            handoffMethod = "";
        }
        bg.shutdownNow();
        super.onDestroy();
    }

    // ══════════════════════════════════════════════════════════════
    // 外壳：顶栏 + 7 页导航 + 内容 + 右侧可折叠实时信息
    // ══════════════════════════════════════════════════════════════
    private int dp(int v) { return UiKit.dp(this, v); }

    private View buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);
        root.addView(buildTopBar(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(buildRail(), new LinearLayout.LayoutParams(dp(176), ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        pageScroll = new ScrollView(this);
        pageScroll.setFillViewport(true);
        pageBox = new LinearLayout(this);
        pageBox.setOrientation(LinearLayout.VERTICAL);
        pageBox.setPadding(dp(18), dp(14), dp(18), dp(14));
        pageScroll.addView(pageBox);
        center.addView(pageScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        center.addView(buildResultPanel(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(118)));
        body.addView(center, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        rightHolder = new LinearLayout(this);
        rightHolder.setOrientation(LinearLayout.VERTICAL);
        rightHolder.setBackgroundColor(0xFF0A1020);
        rightHolder.setPadding(dp(10), dp(8), dp(10), dp(8));
        body.addView(rightHolder);
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        rebuildRightPanel();
        return root;
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(UiKit.BG2);
        bar.setPadding(dp(12), 0, dp(10), 0);
        bar.addView(UiKit.tv(this, "C11 CarTool", 19, UiKit.FG, true, false));
        TextView ver = UiKit.badge(this, "v" + VERSION + " · 底座示例程序", UiKit.BLUE);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = dp(10); vlp.rightMargin = dp(10);
        bar.addView(ver, vlp);
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        topOnline = UiKit.badge(this, "● 检测中…", UiKit.AMBER);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.rightMargin = dp(8); bar.addView(topOnline, olp);
        topPid = UiKit.tv(this, "pid —", 11, UiKit.MUTED, false, true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.rightMargin = dp(8); bar.addView(topPid, plp);
        topToken = UiKit.tv(this, "token —", 11, UiKit.MUTED, false, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.rightMargin = dp(6); bar.addView(topToken, tlp);
        Button copyTok = compact(UiKit.ghostBtn(this, "复制 token", UiKit.MUTED, new View.OnClickListener() {
            @Override public void onClick(View v) { copyText(BaseClient.currentToken(), "token 已复制"); }
        }));
        Button refresh = compact(UiKit.btn(this, "刷新", UiKit.BLUE, new View.OnClickListener() {
            @Override public void onClick(View v) { refreshSnapshot(true); }
        }));
        bar.addView(copyTok); bar.addView(refresh);
        return bar;
    }
    private Button compact(Button b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        lp.rightMargin = dp(6); lp.topMargin = 0; lp.bottomMargin = 0;
        b.setLayoutParams(lp); b.setTextSize(13); b.setPadding(dp(12), 0, dp(12), 0);
        return b;
    }

    private View buildRail() {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setBackgroundColor(UiKit.BG2);
        rail.setPadding(dp(8), dp(10), dp(8), dp(8));
        TextView h = UiKit.tv(this, "示例导航", 10, UiKit.DIM, true, false);
        h.setPadding(dp(6), 0, 0, dp(6)); rail.addView(h);
        for (int i = 0; i < PAGE_TITLES.length; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(PAGE_TITLES[i]); b.setTextSize(15); b.setAllCaps(false);
            b.setGravity(Gravity.CENTER_VERTICAL); b.setPadding(dp(10), 0, dp(6), 0);
            b.setTextColor(UiKit.MUTED); b.setBackground(UiKit.rounded(Color.TRANSPARENT, dp(8), 0, 0));
            b.setStateListAnimator(null); b.setMinHeight(0); b.setMinimumHeight(0);
            b.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { selectPage(idx); } });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
            lp.bottomMargin = dp(3); rail.addView(b, lp); navButtons[i] = b;
        }
        rail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));
        TextView foot = UiKit.tv(this, "示范程序\n仅调用底座\nHTTP + ActiveLink\n\n数值 · 图像 · 按钮\n按钮 / 下拉 / 加减", 10, UiKit.DIM, false, false);
        foot.setLineSpacing(0f, 1.15f); foot.setPadding(dp(5), dp(6), dp(2), dp(4)); rail.addView(foot);
        return rail;
    }

    private View buildResultPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xFF0A1020);
        panel.setPadding(dp(12), dp(4), dp(12), dp(6));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.tv(this, "最近操作结果", 11, UiKit.FG, true, false));
        resultMeta = UiKit.tv(this, "等待操作…", 10, UiKit.DIM, false, true);
        resultMeta.setSingleLine(true); resultMeta.setPadding(dp(8), 0, dp(6), 0);
        head.addView(resultMeta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button cp = compact(UiKit.ghostBtn(this, "复制", UiKit.MUTED, new View.OnClickListener() {
            @Override public void onClick(View v) { copyText(resultBody.getText().toString(), "结果已复制"); }
        }));
        head.addView(cp);
        panel.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32)));
        ScrollView cs = new ScrollView(this);
        resultBody = UiKit.tv(this, "点击任意按钮，这里显示该接口的返回数值；完整调用结果/被动帧同时进入右侧实时面板。", 10, UiKit.FG, false, true);
        resultBody.setPadding(dp(7), dp(4), dp(7), dp(4));
        resultBody.setBackground(UiKit.rounded(0xFF0D1526, dp(6), UiKit.BORDER, 1));
        cs.addView(resultBody);
        LinearLayout.LayoutParams cslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        cslp.topMargin = dp(3); panel.addView(cs, cslp);
        return panel;
    }

    private void rebuildRightPanel() {
        if (rightHolder == null) return;
        rightHolder.removeAllViews();
        liveViews.clear();
        rightHolder.setLayoutParams(new LinearLayout.LayoutParams(dp(panelExpanded ? 398 : 48), ViewGroup.LayoutParams.MATCH_PARENT));
        if (!panelExpanded) {
            Button ex = new Button(this);
            ex.setText("◂\n实\n时\n信\n息"); ex.setTextSize(12); ex.setAllCaps(false); ex.setTextColor(UiKit.BLUE);
            ex.setBackground(UiKit.rounded(0xFF141F33, dp(8), UiKit.BORDER, 1)); ex.setPadding(0, dp(8), 0, dp(8));
            ex.setLineSpacing(1f, 1.05f);
            ex.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { setPanelExpanded(true); } });
            rightHolder.addView(ex, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(160)));
            TextView c = UiKit.tv(this, "被动流\n已折叠", 9, UiKit.DIM, false, false);
            c.setPadding(0, dp(8), 0, 0); rightHolder.addView(c);
            return;
        }
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.tv(this, "实时信息", 13, UiKit.FG, true, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button fold = compact(UiKit.ghostBtn(this, "收起 ▸", UiKit.MUTED, new View.OnClickListener() {
            @Override public void onClick(View v) { setPanelExpanded(false); }
        }));
        head.addView(fold);
        rightHolder.addView(head);

        TextView sh1 = UiKit.tv(this, "实时数值", 10, UiKit.BLUE, true, false);
        sh1.setPadding(0, dp(4), 0, dp(1)); rightHolder.addView(sh1);
        LinearLayout vals = new LinearLayout(this);
        vals.setOrientation(LinearLayout.VERTICAL);
        String[][] items = {{"speed", "车速"}, {"gear", "原始档位"}, {"turn", "转向灯"}, {"lights", "双闪/故障灯"}, {"locked", "锁车"}, {"steering", "方向盘"}, {"voltage", "电池电压"}, {"current", "电池电流"}, {"power", "电池功率"}, {"soc", "SoE / 续航"}, {"charge", "充电原始"}, {"channel", "底座通道"}, {"link", "ActiveLink"}};
        for (final String[] it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            TextView k = UiKit.tv(this, it[1], 10, UiKit.MUTED, false, false);
            k.setLayoutParams(new LinearLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView v = UiKit.tv(this, "—", 10, UiKit.FG, true, true);
            v.setSingleLine(true); v.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(k); row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            vals.addView(row); liveViews.put(it[0], v);
        }
        rightHolder.addView(vals);

        TextView sh2 = UiKit.tv(this, "实时事件流（被动推送 + 操作结果）", 10, UiKit.BLUE, true, false);
        sh2.setPadding(0, dp(4), 0, dp(2)); rightHolder.addView(sh2);
        rightHolder.addView(buildEventFilterBar(true));
        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        Button pause = compact(UiKit.ghostBtn(this, eventsPaused ? "继续滚动" : "暂停滚动", UiKit.AMBER, new View.OnClickListener() {
            @Override public void onClick(View v) { eventsPaused = !eventsPaused; rebuildRightPanel(); }
        }));
        Button clear = compact(UiKit.ghostBtn(this, "清空", UiKit.RED, new View.OnClickListener() {
            @Override public void onClick(View v) { store.resetCounters(); lastEventVersion = -1; updateEventViews(); }
        }));
        ctl.addView(pause); ctl.addView(clear);
        rightHolder.addView(ctl);
        ScrollView es = new ScrollView(this);
        rightEventText = UiKit.tv(this, "等待被动事件…", 9, UiKit.FG, false, true);
        rightEventText.setPadding(dp(7), dp(5), dp(7), dp(5));
        rightEventText.setBackground(UiKit.rounded(0xFF0D1526, dp(7), UiKit.BORDER, 1));
        es.addView(rightEventText);
        rightHolder.addView(es, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private View buildEventFilterBar(final boolean compactBar) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        String[] cats = {"全部", "语义", "遥测", "raw", "回调", "操作", "系统"};
        for (final String c : cats) {
            Button b = UiKit.ghostBtn(this, c, c.equals(eventFilter) ? UiKit.BLUE : UiKit.MUTED, new View.OnClickListener() {
                @Override public void onClick(View v) { eventFilter = c; rebuildRightPanel(); if (currentPage == 5) refreshLivePage(); }
            });
            b.setTextSize(12); b.setPadding(dp(9), 0, dp(9), 0);
            b.setMinHeight(0); b.setMinimumHeight(0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
            lp.rightMargin = dp(3); if (!compactBar) lp.bottomMargin = dp(3);
            wrap.addView(b, lp);
        }
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false); hs.addView(wrap);
        return hs;
    }

    private void setPanelExpanded(boolean b) {
        panelExpanded = b;
        prefs.edit().putBoolean("panel_expanded", b).apply();
        rebuildRightPanel();
        updateRightLive();
        updateEventViews();
    }

    private void selectPage(int idx) {
        if (idx < 0 || idx >= PAGE_TITLES.length) return;
        currentPage = idx;
        for (int i = 0; i < navButtons.length; i++) {
            boolean on = i == idx;
            navButtons[i].setBackground(UiKit.rounded(on ? 0xFF1D3A5C : Color.TRANSPARENT, dp(8), on ? 0xFF2F6FA8 : 0, on ? 1 : 0));
            navButtons[i].setTextColor(on ? Color.WHITE : UiKit.MUTED);
            navButtons[i].setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        dashView = null; dashInfo = null; settingsVal = null; catalogVal = null; wheelVal = null;
        for (int i = 0; i < vehicleVals.length; i++) vehicleVals[i] = null;
        energyViews.clear(); semBox = null; telBox = null; rawBox = null; rawCountView = null;
        adasUdpStatus = null; adasUdpBox = null;
        adsVisionStatus = null; adsVisionBox = null;
        liveStatus = null; liveEventText = null; themeBox = null; handoffStatus = null; dashStatus = null; themeSelectedInfo = null;
        pageBox.removeAllViews();
        pageBox.addView(UiKit.tv(this, PAGE_TITLES[idx], 22, UiKit.FG, true, false));
        TextView sub = UiKit.tv(this, PAGE_SUBS[idx], 11, UiKit.MUTED, false, false);
        sub.setPadding(0, dp(2), 0, dp(8)); pageBox.addView(sub);
        switch (idx) {
            case 1: pageBox.addView(buildVehiclePage()); break;
            case 2: pageBox.addView(buildEnergyPage()); break;
            case 3: pageBox.addView(buildControlPage()); break;
            case 4: pageBox.addView(buildSignalCenterPage()); break;
            case 5: pageBox.addView(buildLiveEventsPage()); break;
            case 6: pageBox.addView(buildDashboardPage()); break;
            default: pageBox.addView(buildOverview()); break;
        }
        pageScroll.scrollTo(0, 0);
        lastDataVersion = -1; lastRawVersion = -1; lastEventVersion = -1;
        if (idx == 0) refreshOverviewFromStore();
        if (idx == 4) { renderSignals(true); updateAdasCard(); updateAdsVisionCard(); }
        if (idx == 5) refreshLivePage();
        if (idx == 6) { refreshThemeList(); refreshDashboardStatus(); }
    }

    // ══════════════════════════════════════════════════════════════
    // 公共：API / 确认 / 结果 / ticker
    // ══════════════════════════════════════════════════════════════
    private void callApi(final String label, final String path, final long timeoutMs) {
        if (!alive) return;
        resultMeta.setText(label + " · 读取中…"); resultMeta.setTextColor(UiKit.MUTED); resultBody.setText("…");
        bg.execute(new Runnable() { @Override public void run() {
            final long t0 = System.currentTimeMillis();
            String body = null; String err = null;
            try { body = BaseClient.getApi(path, timeoutMs); } catch (Throwable t) { err = String.valueOf(t); }
            final long el = System.currentTimeMillis() - t0;
            final String b = body, e = err;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                if (e != null) { setResult(label, "异常: " + e, el, false); store.addEvent("操作", label + " ✕ " + el + "ms " + e); return; }
                if (b == null) { setResult(label, "无响应（底座未运行 / 超时 / token 失败）", el, false); store.addEvent("操作", label + " ✕ " + el + "ms 无响应"); return; }
                boolean ok = !b.contains("\"success\":false");
                String shown = pretty(b);
                if (path != null && path.contains("light=")) {
                    shown += "\n\n[氛围灯诊断] Binder 接受≠肉眼已生效。若灯未变化：请记录上方 status/ok/accepted/effectConfirmed，并检查车型是否有氛围灯硬件、车机氛围灯开关/亮度/主题模式、是否白天/行车；把此返回 JSON 反馈给开发者继续定位。";
                }
                setResult(label, shown, el, ok);
                store.addEvent("操作", label + (ok ? " ✓ " : " ✕ ") + el + "ms " + (ok ? "" : CarStateStore.compact(b, 160)));
                try {
                    if ("/api/info".equals(path)) store.setInfo(b);
                    else if (path.startsWith("/api/state?source=live")) store.applyLive(b);
                    else if (path.startsWith("/api/state?source=raw")) store.applyRawSnapshot(b);
                } catch (Throwable ignored) { }
            }});
        }});
    }

    private void setResult(String label, String body, long elapsed, boolean ok) {
        resultMeta.setText((ok ? "● " : "✕ ") + label + " · " + elapsed + "ms");
        resultMeta.setTextColor(ok ? UiKit.GREEN : UiKit.RED);
        resultBody.setText(body);
    }

    /**
     * 演示写请求统一走结构化回执：HTTP 状态码 + success/code/verified/readback 分级。
     * 保留完全体车控/交互功能，但只有底座明确回读证实才显示绿色成功；受理未证实/结果未知
     * 用琥珀色并提示不要盲目重发，明确拒绝用红色。读接口仍走 callApi，不改变数据展示路径。
     */
    private void callWriteApi(final String label, final String path, final long timeoutMs) {
        if (!alive) return;
        resultMeta.setText(label + " · 写入中…"); resultMeta.setTextColor(UiKit.AMBER); resultBody.setText("…");
        bg.execute(new Runnable() { @Override public void run() {
            final long t0 = System.currentTimeMillis();
            BaseClient.ApiResult ar = null;
            Throwable thrown = null;
            try { ar = BaseClient.getApiResult(path, timeoutMs); } catch (Throwable t) { thrown = t; }
            final long el = ar != null ? ar.elapsedMs : (System.currentTimeMillis() - t0);
            final int httpCode = ar != null ? ar.code : 0;
            final String body = ar != null ? ar.body : null;
            final String transportError = ar != null ? ar.error : (thrown == null ? "" : String.valueOf(thrown));
            final ApiWritePolicy.Outcome outcome = ApiWritePolicy.evaluate(httpCode, body);
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                StringBuilder shown = new StringBuilder(outcome.summary());
                if (transportError != null && !transportError.isEmpty()) {
                    shown.append("\n传输/错误：").append(transportError);
                }
                if (body != null && !body.isEmpty()) {
                    shown.append("\n\n底座响应：\n").append(pretty(body));
                }
                if (path != null && path.contains("light=")) {
                    shown.append("\n\n[氛围灯诊断] Binder 接受≠肉眼已生效。请核对上方 status/ok/accepted/effectConfirmed、车型硬件、车机氛围灯开关/亮度/主题模式与昼夜/行车状态；未证实不要连续重复写。");
                }
                int color = outcome.status == ApiWritePolicy.Status.CONFIRMED ? UiKit.GREEN
                        : (outcome.status == ApiWritePolicy.Status.REJECTED ? UiKit.RED : UiKit.AMBER);
                String icon = outcome.status == ApiWritePolicy.Status.CONFIRMED ? "● "
                        : (outcome.status == ApiWritePolicy.Status.REJECTED ? "✕ " : "◐ ");
                resultMeta.setText(icon + label + " · " + outcome.shortLabel() + " · " + el + "ms");
                resultMeta.setTextColor(color);
                resultBody.setText(shown.toString());
                String ev = label + " · " + outcome.shortLabel() + " " + el + "ms";
                if (outcome.status == ApiWritePolicy.Status.REJECTED || outcome.status == ApiWritePolicy.Status.UNKNOWN) {
                    ev += " " + CarStateStore.compact(body != null ? body : String.valueOf(transportError), 160);
                }
                store.addEvent("操作", ev);
                if (outcome.status == ApiWritePolicy.Status.CONFIRMED) {
                    int fs = AcPowerPolicy.fanSpeedFromControlPath(path);
                    if (fs > 0) prefs.edit().putInt("ac_last_fan", fs).apply();
                }
            }});
        }});
    }

    private void confirmApi(final String title, final String msg, final String path, final long timeoutMs) {
        new AlertDialog.Builder(this).setTitle(title)
                .setMessage(msg + "\n\n请确认车辆处于驻车/授权研究状态。\n仅发送一次；绿色=底座回读证实，琥珀=已受理未证实/结果未知，红色=拒绝。未证实或未知时不要连续重复写，先检查车辆实际状态。")
                .setPositiveButton("确认执行", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { callWriteApi(title, path, timeoutMs); }
                }).setNegativeButton("取消", null).show();
    }
    /** 空调 ON 不再只写电源：风量0时先确认并确保补写一个非零档，两步均有明确回读才显示绿色。 */
    private void confirmAcOn() {
        final int saved = AcPowerPolicy.storedFan(prefs.getInt("ac_last_fan", 0));
        final int target = AcPowerPolicy.targetFan(saved);
        String mem = saved > 0 ? ("使用上次成功记住的非零风量 " + saved + " 档") : ("尚无记住的非零档，首次保守默认 " + target + " 档");
        new AlertDialog.Builder(this).setTitle("空调 ON（确保有效风量）")
                .setMessage("先只读当前风量：\n"
                        + "• 已是 1–7 档：只发送 ac.power state=on，不覆盖现有风量。\n"
                        + "• 风量为 0：先发送 ac.power state=on；仅当电源回读证实，再发送 ac.fan speed=" + target + "（" + mem + "）。\n"
                        + "• 风量读取失败或值越界：不写入，提示先检查状态。\n\n"
                        + "只有两步都回读证实才显示绿色生效；任一步拒绝/未证实/未知立即停止，不盲目重复写。\n"
                        + "OFF 只关闭电源；非零风量档位可能保留在车机并记忆供下次 ON 使用。\n\n"
                        + "请确认车辆处于驻车/授权研究状态。")
                .setPositiveButton("确认执行", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { executeAcOn(target); }
                }).setNegativeButton("取消", null).show();
    }

    private static final class WriteStep {
        final ApiWritePolicy.Outcome outcome;
        final long elapsedMs;
        WriteStep(ApiWritePolicy.Outcome outcome, long elapsedMs) { this.outcome = outcome; this.elapsedMs = elapsedMs; }
    }

    private WriteStep performAcWrite(String path, long timeoutMs) {
        final long t0 = System.currentTimeMillis();
        BaseClient.ApiResult ar = null;
        Throwable thrown = null;
        try { ar = BaseClient.getApiResult(path, timeoutMs); } catch (Throwable t) { thrown = t; }
        final long el = ar != null ? ar.elapsedMs : (System.currentTimeMillis() - t0);
        final int code = ar != null ? ar.code : 0;
        final String body = ar != null ? ar.body : null;
        return new WriteStep(ApiWritePolicy.evaluate(code, body), el);
    }

    private void executeAcOn(final int targetForZeroWind) {
        resultMeta.setText("空调 ON · 读取当前风量…"); resultMeta.setTextColor(UiKit.AMBER); resultBody.setText("…");
        final long t0 = System.currentTimeMillis();
        bg.execute(new Runnable() { @Override public void run() {
            BaseClient.ApiResult sr = null;
            Throwable se = null;
            try { sr = BaseClient.getApiResult("/api/state?source=settings", 8000); } catch (Throwable t) { se = t; }
            final int wind = (sr != null && sr.code == 200) ? AcPowerPolicy.parseWindFromSettingsJson(sr.body) : -1;
            if (sr == null || sr.code != 200 || !AcPowerPolicy.knownWind(wind)) {
                final String why = sr == null ? String.valueOf(se) : ("HTTP " + sr.code + (sr.error == null ? "" : " " + sr.error));
                final long el = System.currentTimeMillis() - t0;
                ui.post(new Runnable() { @Override public void run() {
                    if (!alive) return;
                    resultMeta.setText("◐ 空调 ON · 风量读取失败，未写入 · " + el + "ms");
                    resultMeta.setTextColor(UiKit.AMBER);
                    resultBody.setText("无法可靠读取当前风量，按保守策略没有发送 ac.power 或 ac.fan。\n" + why);
                    store.addEvent("操作", "空调 ON 风量读取失败，未写入 " + el + "ms");
                }});
                return;
            }
            final WriteStep pw = performAcWrite("/api/car/control?cmd=ac.power&state=on", 30000);
            if (pw.outcome.status != ApiWritePolicy.Status.CONFIRMED) {
                final long el = System.currentTimeMillis() - t0;
                final String detail = "当前风量=" + wind + "；电源 ON：" + pw.outcome.summary() + "（" + pw.elapsedMs + "ms）\n"
                        + "电源未回读证实，未发送风量写入，不显示生效。";
                final int color = pw.outcome.status == ApiWritePolicy.Status.REJECTED ? UiKit.RED : UiKit.AMBER;
                ui.post(new Runnable() { @Override public void run() {
                    if (!alive) return;
                    resultMeta.setText((color == UiKit.RED ? "✕ " : "◐ ") + "空调 ON · 电源未证实，未写风量 · " + el + "ms");
                    resultMeta.setTextColor(color); resultBody.setText(detail);
                    store.addEvent("操作", "空调 ON 电源未证实，未写风量 " + pw.outcome.shortLabel() + " " + el + "ms");
                }});
                return;
            }
            if (!AcPowerPolicy.needsFanWrite(wind)) {
                prefs.edit().putInt("ac_last_fan", wind).apply();
                final long el = System.currentTimeMillis() - t0;
                final String detail = "当前风量已是 " + wind + " 档，只写电源；步骤①电源 ON：" + pw.outcome.summary() + "（" + pw.elapsedMs + "ms）\n未覆盖现有风量。";
                ui.post(new Runnable() { @Override public void run() {
                    if (!alive) return;
                    resultMeta.setText("● 空调 ON（已有风量 " + wind + " 档）· 已回读证实 · " + el + "ms");
                    resultMeta.setTextColor(UiKit.GREEN); resultBody.setText(detail);
                    store.addEvent("操作", "空调 ON（已有风量 " + wind + " 档）· 已回读证实 " + el + "ms");
                }});
                return;
            }
            final int target = AcPowerPolicy.targetFan(targetForZeroWind);
            final WriteStep fw = performAcWrite("/api/car/control?cmd=ac.fan&speed=" + target, 30000);
            final long el = System.currentTimeMillis() - t0;
            if (fw.outcome.status == ApiWritePolicy.Status.CONFIRMED) {
                prefs.edit().putInt("ac_last_fan", target).apply();
                final String detail = "当前风量=0 → 步骤①电源 ON：" + pw.outcome.summary() + "（" + pw.elapsedMs + "ms）\n"
                        + "步骤②风量 " + target + " 档：" + fw.outcome.summary() + "（" + fw.elapsedMs + "ms）\n"
                        + "两步均已回读证实，已记住非零风量 " + target + " 档供下次使用。实际出风/制冷体感仍需车内确认。";
                ui.post(new Runnable() { @Override public void run() {
                    if (!alive) return;
                    resultMeta.setText("● 空调 ON + 风量 " + target + " 档 · 已回读证实 · " + el + "ms");
                    resultMeta.setTextColor(UiKit.GREEN); resultBody.setText(detail);
                    store.addEvent("操作", "空调 ON + 风量 " + target + " 档 · 两步已回读证实 " + el + "ms");
                }});
            } else {
                final int color = fw.outcome.status == ApiWritePolicy.Status.REJECTED ? UiKit.RED : UiKit.AMBER;
                final String detail = "当前风量=0 → 步骤①电源 ON：" + pw.outcome.summary() + "（" + pw.elapsedMs + "ms，已回读证实）\n"
                        + "步骤②风量 " + target + " 档：" + fw.outcome.summary() + "（" + fw.elapsedMs + "ms）\n"
                        + "风量未回读证实：电源虽开但可能仍无气流，不显示绿色生效；不要盲目重复写，先检查车辆实际状态与风量。";
                ui.post(new Runnable() { @Override public void run() {
                    if (!alive) return;
                    resultMeta.setText((color == UiKit.RED ? "✕ " : "◐ ") + "空调 ON · 电源已证实，风量未证实 · " + el + "ms");
                    resultMeta.setTextColor(color); resultBody.setText(detail);
                    store.addEvent("操作", "空调 ON 电源已证实但风量未证实 " + fw.outcome.shortLabel() + " " + el + "ms");
                }});
            }
        }});
    }

    private Button b(String text, int color, final String path, final long timeout) {
        return UiKit.btn(this, text, color, new View.OnClickListener() { @Override public void onClick(View v) { callApi(text, path, timeout); } });
    }
    private Button g(String text, int color, final String path, final long timeout) {
        return UiKit.ghostBtn(this, text, color, new View.OnClickListener() { @Override public void onClick(View v) { callApi(text, path, timeout); } });
    }
    private Button c(String text, int color, final String title, final String msg, final String path, final long timeout) {
        return UiKit.btn(this, text, color, new View.OnClickListener() { @Override public void onClick(View v) { confirmApi(title, msg, path, timeout); } });
    }
    private Button jump(String text, int color, final int page) {
        return UiKit.ghostBtn(this, text, color, new View.OnClickListener() { @Override public void onClick(View v) { selectPage(page); } });
    }
    private LinearLayout card(String title, String sub, int accent) { return UiKit.card(this, title, sub, accent); }
    private void addFlow(LinearLayout card, View... views) { card.addView(UiKit.flow(this, views)); }
    private void note(LinearLayout card, String text) { card.addView(UiKit.note(this, text == null ? "" : text, UiKit.MUTED)); }
    private void add(LinearLayout parent, View v) { UiKit.add(this, parent, v); }

    private Spinner spin(String[] labels, int selected) {
        Spinner s = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(ad);
        if (selected >= 0 && selected < labels.length) s.setSelection(selected);
        s.setBackground(UiKit.rounded(0xFF0D1526, dp(7), UiKit.BORDER, 1));
        s.setPadding(dp(6), dp(2), dp(6), dp(2));
        s.setMinimumHeight(dp(36));
        return s;
    }

    private static String[] seq(int from, int to, String suffix) {
        String[] r = new String[to - from + 1];
        for (int i = from; i <= to; i++) r[i - from] = i + suffix;
        return r;
    }

    private void refreshSnapshot(final boolean manual) {
        resultMeta.setText("读取底座快照…"); resultMeta.setTextColor(UiKit.MUTED);
        bg.execute(new Runnable() { @Override public void run() {
            String err = null;
            try {
                String info = BaseClient.info();
                store.setInfo(info);
                String live = BaseClient.getApi("/api/state?source=live", 10000);
                store.applyLive(live);
                String raw = BaseClient.getApi("/api/state?source=raw", 10000);
                store.applyRawSnapshot(raw);
            } catch (Throwable t) { err = String.valueOf(t); }
            final String e = err;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                if (manual) {
                    if (e != null) setResult("刷新", "异常: " + e, 0, false);
                    else { resultMeta.setText("● 快照已刷新 · " + clock.format(new Date())); resultMeta.setTextColor(UiKit.GREEN); resultBody.setText("已更新 /api/info、/api/state?source=live、/api/state?source=raw；右侧实时面板保持 ActiveLink 被动流。"); }
                }
                updateTop();
                updateRightLive(); updateEventViews();
            }});
        }});
    }

    private void refreshOverviewFromStore() {
        updateTop(); updateDrive(); updateRightLive(); updateEventViews();
    }

    private void updateTop() {
        if (topOnline == null) return;
        if (store.online && store.info != null) {
            topOnline.setText("● 底座在线"); topOnline.setBackground(UiKit.pill(UiKit.GREEN)); topOnline.setTextColor(UiKit.GREEN);
            topPid.setText("pid " + store.info.optInt("pid", -1) + " · :" + store.info.optInt("port", 8092));
            JSONObject auth = store.info.optJSONObject("auth");
            String token = auth != null ? auth.optString("token", "") : "";
            topToken.setText(token.isEmpty() ? "token —" : "token …" + token.substring(Math.max(0, token.length() - 4)));
        } else {
            topOnline.setText("● 底座离线"); topOnline.setBackground(UiKit.pill(UiKit.RED)); topOnline.setTextColor(UiKit.RED);
            topPid.setText("pid —"); topToken.setText("token —");
        }
    }

    private boolean channelAvailable(String name) {
        try {
            JSONObject info = store.info;
            if (info == null) return false;
            JSONArray arr = info.optJSONArray("channels");
            if (arr == null) return false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject ch = arr.optJSONObject(i);
                if (ch != null && name.equals(ch.optString("name"))) return ch.optBoolean("available", false);
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static String telText(Object v, String unit) {
        if (v == null) return "—";
        String s;
        if (v instanceof Boolean) s = ((Boolean) v) ? "on" : "off";
        else if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            s = (Math.abs(d - Math.rint(d)) < 1e-9) ? String.valueOf((long) d) : String.format(Locale.US, "%.2f", d);
        } else s = String.valueOf(v);
        return s + (unit == null || unit.isEmpty() ? "" : " " + unit);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed || !alive) return;
            try {
                updateTop();
                updateRightLive();
                updateEventViews();
                if (currentPage == 0) updateDrive();
                if (currentPage == 2) updateEnergy();
                if (currentPage == 4) { renderSignals(false); updateAdasCard(); updateAdsVisionCard(); }
                if (currentPage == 5) refreshLivePage();
                if (currentPage == 6) { updateHandoffAndDashStatus(); }
                if ("failed".equals(startPhase)) refreshAutoStatus();
            } catch (Throwable ignored) { }
            ui.postDelayed(this, 500L);
        }
    };

    // ══════════════════════════════════════════════════════════════
    // 右侧实时面板
    // ══════════════════════════════════════════════════════════════
    private void updateRightLive() {
        if (!panelExpanded || liveViews.isEmpty()) return;
        Map<String, Object> tel = store.snapshotTelemetry();
        Map<String, Object> sig = store.snapshotSignals();
        Object speed = tel.get("speed");
        setLive("speed", speed == null ? "—" : String.format(Locale.US, "%.1f km/h", numOf(speed, 0)));
        setLive("gear", tel.containsKey("gear") ? ("原始 " + tel.get("gear")) : "—");
        String turn = String.valueOf(sig.get("signal.turn") == null ? (sig.get("signal.hazard") != null ? "hazard" : "—") : sig.get("signal.turn"));
        setLive("turn", turn);
        int faults = 0;
        for (Map.Entry<String, Object> e : sig.entrySet()) if (e.getKey().startsWith("signal.fault.") && "on".equals(String.valueOf(e.getValue()))) faults++;
        setLive("lights", "双闪 " + ("hazard".equals(turn) || "on".equals(String.valueOf(sig.get("signal.hazard"))) ? "ON" : "关") + " · 故障 " + faults);
        Object lk = tel.get("locked");
        setLive("locked", lk == null ? "—" : (Boolean.TRUE.equals(lk) || "true".equals(String.valueOf(lk)) ? "已锁" : "未锁"));
        Object st = tel.get("steeringAngle");
        setLive("steering", st == null ? "—" : String.format(Locale.US, "%.1f°", numOf(st, 0)));
        setLive("voltage", tel.get("batteryVoltage") == null ? "—" : String.format(Locale.US, "%.1f V", numOf(tel.get("batteryVoltage"), 0)));
        setLive("current", tel.get("batteryCurrent") == null ? "—" : String.format(Locale.US, "%.1f A", numOf(tel.get("batteryCurrent"), 0)));
        setLive("power", tel.get("batteryPowerKw") == null ? "—" : String.format(Locale.US, "%.1f kW", numOf(tel.get("batteryPowerKw"), 0)));
        Object soe = tel.get("batterySoeRaw"), rr = tel.get("remainingRangeRaw");
        setLive("soc", (soe == null ? "SoE —" : "SoE " + soe) + " · " + (rr == null ? "续航 —" : "续航 " + rr));
        Object cs = tel.get("chargerStatusRaw"), ct = tel.get("remainChargeTimeRaw");
        setLive("charge", (cs == null ? "状态 —" : "状态 " + cs) + " · " + (ct == null ? "时间 —" : "时间 " + ct));
        setLive("channel", "c11d " + (channelAvailable("c11d") ? "✓" : "✕") + " · pump " + (channelAvailable("pump") ? "✓" : "✕"));
        setLive("link", store.monitorState + (store.monitorMode.isEmpty() ? "" : " · " + store.monitorMode));
    }
    private void setLive(String k, String v) { TextView t = liveViews.get(k); if (t != null) t.setText(v == null ? "—" : v); }
    private static double numOf(Object o, double def) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); } catch (Throwable t) { return def; }
    }

    private void updateEventViews() {
        if (eventsPaused && lastEventVersion == store.eventVersion) return;
        if (eventsPaused) { /* 暂停时保持已显示文本，除非刚清空/筛选项变化由调用方处理 */ }
        if (lastEventVersion == store.eventVersion && !eventsPaused) return;
        lastEventVersion = store.eventVersion;
        if (eventsPaused && store.eventVersion != 0 && rightEventText != null && rightEventText.length() > 20) return;
        List<CarStateStore.Ev> evs = store.snapshotEvents();
        if (rightEventText != null) {
            StringBuilder sb = new StringBuilder();
            int start = Math.max(0, evs.size() - 140);
            for (int i = start; i < evs.size(); i++) {
                CarStateStore.Ev e = evs.get(i);
                if (!"全部".equals(eventFilter) && !eventFilter.equals(e.cat)) continue;
                sb.append(clockMs.format(new Date(e.ts))).append(" [").append(e.cat).append("] ").append(e.text).append('\n');
            }
            rightEventText.setText(sb.length() == 0 ? "暂无事件（等待被动推送 / 操作）" : sb.toString());
            if (!eventsPaused) {
                ScrollView sv = (ScrollView) rightEventText.getParent();
                if (sv != null) sv.post(new Runnable() { @Override public void run() {
                    ScrollView p = (ScrollView) rightEventText.getParent(); if (p != null) p.fullScroll(View.FOCUS_DOWN);
                }});
            }
        }
        if (currentPage == 5) refreshLivePage();
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 0：总览
    // ══════════════════════════════════════════════════════════════
    private View buildOverview() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout hero = card("实时车辆仪表", "DriveView 由 /api/info + /api/state?source=live + ActiveLink 遥测驱动；被动流看右侧", UiKit.BLUE);
        dashView = new DriveView(this);
        hero.addView(dashView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300))); // [0.8.0-rc.16] 原 252dp 小于 DriveView 内容(状态 chip 到 266dp)，会被裁切/与摘要重叠
        dashInfo = UiKit.tv(this, "读取中…", 12, UiKit.FG, false, true);
        dashInfo.setPadding(dp(8), dp(5), dp(8), dp(5));
        dashInfo.setBackground(UiKit.rounded(0xFF0D1526, dp(8), UiKit.BORDER, 1));
        hero.addView(dashInfo);
        addFlow(hero,
                UiKit.btn(this, "刷新仪表", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) { refreshSnapshot(true); } }),
                b("完整状态", UiKit.BLUE, "/api/state?refresh=1", 20000),
                b("Settings 22 项", UiKit.BLUE, "/api/state?source=settings", 10000));
        page.addView(hero);

        LinearLayout nav = card("示范导航", "每一页演示一组底座能力；所有交互为按钮/下拉/加减，无输入框", UiKit.VIOLET);
        addFlow(nav, jump("车辆信息", UiKit.BLUE, 1), jump("车辆状态（只读）", UiKit.GREEN, 1), jump("能源·充电", UiKit.GREEN, 2), jump("车控", UiKit.AMBER, 3),
                jump("信号中心（全量）", UiKit.VIOLET, 4), jump("实时事件", UiKit.PINK, 5), jump("全屏仪表盘", UiKit.BLUE, 6));
        page.addView(nav);

        LinearLayout map = card("本程序演示什么", "对接 C11Privilege 的参考示例（不是系统运维/录像/更新工具）", UiKit.GREEN);
        note(map,
                "● 被动实时：ActiveLink 单一 SSE 连接订阅 signal.*、telemetry.vehicle、raw.*（全部 351 CAN + 12 WHEEL）与 onTurn 回调；\n" +
                "  右侧实时面板展示实时数值 + 事件流，可折叠、筛选、暂停滚动、清空。\n" +
                "● 主动读数：/api/info、/api/state（live/refresh/settings）、/api/vehicle（9 个 get）、/api/car/catalog、/api/wheel。\n" +
                "● 车控示例：/api/car/control（固定原语）、/api/state?light=（氛围灯）、/api/vehicle?set/op=（SDK）、/api/wheel（方控）。\n" +
                "● 信号参考：语义信号 + 23 遥测 + 363 条 raw 字典表（事件号/中文名/hex/u32/i32/double/更新时间/计数）。\n" +
                "● 全屏仪表盘：第一步 1004/1005 原生 SOME/IP 让位/清空；第二步选 .cpdash.json 主题，Android 原生 display 2 投屏。\n" +
                "● 不包含：录像（专门套件）、ACL/BootAdb/ADB-TN/DF/Fuse/grant 运维、更新/安装、手机助手、任意 exec/调试表单。");
        page.addView(map);

        LinearLayout safety = card("示例约定", "只调用底座 HTTP 127.0.0.1:8092 / ActiveLink；仅 INTERNET + ACCESS_NETWORK_STATE", UiKit.AMBER);
        note(safety, "车控/灯光/方控/主题投屏均为示范按钮并带确认；请仅在本人授权车辆、驻车研究时使用。未标定字段（Raw/原始）只显示底座真实原始值，不猜测业务含义。");
        page.addView(safety);
        return page;
    }

    private void updateDrive() {
        if (dashView == null) return;
        Map<String, Object> tel = store.snapshotTelemetry();
        Map<String, Object> sig = store.snapshotSignals();
        float speed = (float) numOf(tel.get("speed"), 0);
        int gear = -1;
        if (tel.get("gear") != null) { try { gear = (int) Double.parseDouble(String.valueOf(tel.get("gear"))); } catch (Throwable ignored) { } }
        String turn = sig.get("signal.turn") == null ? "off" : String.valueOf(sig.get("signal.turn"));
        double volt = numOf(tel.get("batteryVoltage"), 0);
        double steering = numOf(tel.get("steeringAngle"), 0);
        boolean lockedKnown = tel.get("locked") != null;
        boolean locked = lockedKnown && (Boolean.TRUE.equals(tel.get("locked")) || "true".equals(String.valueOf(tel.get("locked"))));
        dashView.update(store.online, channelAvailable("c11d"), channelAvailable("pump"), speed, gear, turn, volt, steering, lockedKnown, locked);
        StringBuilder s = new StringBuilder();
        s.append("车速 ").append(speed <= 0 ? "0" : String.format(Locale.US, "%.1f", speed)).append(" km/h");
        s.append("  ｜  原始档位 ").append(gear < 0 ? "—" : String.valueOf(gear));
        s.append("  ｜  转向 ").append(turn);
        s.append("  ｜  锁 ").append(!lockedKnown ? "未知" : (locked ? "已锁" : "未锁"));
        if (volt > 0) s.append("  ｜  电池 ").append(String.format(Locale.US, "%.1f V", volt));
        if (tel.get("batteryCurrent") != null) s.append("  ｜  电流 ").append(String.format(Locale.US, "%.1f A", numOf(tel.get("batteryCurrent"), 0)));
        if (tel.get("batteryPowerKw") != null) s.append("  ｜  功率 ").append(String.format(Locale.US, "%.1f kW", numOf(tel.get("batteryPowerKw"), 0)));
        if (tel.get("remainingRangeRaw") != null) s.append("  ｜  续航原始 ").append(tel.get("remainingRangeRaw"));
        if (dashInfo != null) dashInfo.setText(s.toString());
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 1：车辆信息（只读按钮 + 数值回填）
    // ══════════════════════════════════════════════════════════════
    private View buildVehiclePage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout v = card("车辆信息 /api/vehicle（只读）", "演示 /api/vehicle?get=<method>；一键刷新全部后各数值直接回填", UiKit.GREEN);
        Button refreshAll = UiKit.btn(this, "一键刷新全部只读信息", UiKit.GREEN, new View.OnClickListener() { @Override public void onClick(View v) { refreshVehicleAll(); } });
        v.addView(UiKit.flow(this, refreshAll));
        for (int i = 0; i < VEHICLE_METHODS.length; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(2), 0, dp(2));
            TextView k = UiKit.tv(this, VEHICLE_METHODS[i], 11, UiKit.BLUE, true, true);
            k.setLayoutParams(new LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView val = UiKit.tv(this, "—（点读取）", 12, UiKit.FG, false, false);
            val.setSingleLine(true); val.setEllipsize(android.text.TextUtils.TruncateAt.END);
            vehicleVals[i] = val;
            Button one = compact(UiKit.ghostBtn(this, "读取", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View x) { readVehicleGet(idx); } }));
            row.addView(k); row.addView(val, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)); row.addView(one);
            v.addView(row);
        }
        page.addView(v);

        // [0.8.0-rc.27] 车辆状态（只读 Settings.Global）面板：只 GET /api/state?source=settings&what=<KEY>，不写 Settings、不发车控。
        // 面板自动在 attach 时读取一次；切页后旧面板 detach，过期回调被丢弃。
        VehicleSettingsPanel settingsPanel = new VehicleSettingsPanel(this, ui);
        page.addView(settingsPanel.build());

        LinearLayout s = card("Settings 22 项 /api/state?source=settings", "数值原样展示；不解释/不写入", UiKit.BLUE);
        addFlow(s, b("读取 Settings", UiKit.BLUE, "/api/state?source=settings", 10000));
        settingsVal = valueBox("—");
        s.addView(settingsVal); page.addView(s);

        LinearLayout cat = card("固定车控目录 /api/car/catalog", "6 条固定原语定义（含受限项与编码）", UiKit.AMBER);
        addFlow(cat, UiKit.btn(this, "读取目录", UiKit.AMBER, new View.OnClickListener() { @Override public void onClick(View v) { readCatalog(); } }));
        catalogVal = valueBox("—"); cat.addView(catalogVal); page.addView(cat);

        LinearLayout wh = card("方向盘状态 /api/wheel", "当前接管模式/按键映射/状态", UiKit.VIOLET);
        addFlow(wh, UiKit.btn(this, "读取方向盘状态", UiKit.VIOLET, new View.OnClickListener() { @Override public void onClick(View v) { readWheelStatus(); } }));
        wheelVal = valueBox("—"); wh.addView(wheelVal); page.addView(wh);
        return page;
    }

    private TextView valueBox(String text) {
        TextView t = UiKit.tv(this, text, 11, UiKit.FG, false, true);
        t.setPadding(dp(8), dp(5), dp(8), dp(5));
        t.setBackground(UiKit.rounded(0xFF0D1526, dp(7), UiKit.BORDER, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4); lp.bottomMargin = dp(2); t.setLayoutParams(lp);
        return t;
    }

    private void readVehicleGet(final int idx) {
        final String method = VEHICLE_METHODS[idx];
        resultMeta.setText("读取 vehicle." + method + "…"); resultMeta.setTextColor(UiKit.MUTED);
        bg.execute(new Runnable() { @Override public void run() {
            final long t0 = System.currentTimeMillis();
            String body = null, err = null;
            try { body = BaseClient.getApi("/api/vehicle?get=" + method, 8000); } catch (Throwable t) { err = String.valueOf(t); }
            final long el = System.currentTimeMillis() - t0; final String b = body, e = err;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                String val; boolean ok = false;
                if (e != null) val = "异常: " + e;
                else if (b == null) val = "无响应";
                else {
                    try {
                        JSONObject o = new JSONObject(b);
                        ok = o.optBoolean("success", false) && o.optBoolean("ok", true);
                        if (o.optBoolean("success", false) && o.has("value")) val = String.valueOf(o.opt("value"));
                        else val = "失败：" + o.optString("error", "无 value");
                    } catch (Throwable t) { val = CarStateStore.compact(b, 120); }
                }
                vehicleCache[idx] = val;
                if (currentPage == 1 && vehicleVals[idx] != null) vehicleVals[idx].setText(val);
                setResult("vehicle?get=" + method, pretty(b == null ? val : b), el, ok);
                store.addEvent("操作", "GET /api/vehicle?get=" + method + (ok ? " ✓ " : " ✕ ") + " " + el + "ms");
            }});
        }});
    }

    private void refreshVehicleAll() {
        resultMeta.setText("批量读取车辆信息…"); resultMeta.setTextColor(UiKit.MUTED);
        bg.execute(new Runnable() { @Override public void run() {
            final long t0 = System.currentTimeMillis();
            final String[] cache = new String[VEHICLE_METHODS.length];
            String liveBody = null;
            for (int i = 0; i < VEHICLE_METHODS.length; i++) {
                try {
                    String b = BaseClient.getApi("/api/vehicle?get=" + VEHICLE_METHODS[i], 8000);
                    JSONObject o = new JSONObject(b);
                    if (o.optBoolean("success", false) && o.has("value")) cache[i] = String.valueOf(o.opt("value"));
                    else cache[i] = "失败：" + o.optString("error", "无 value");
                } catch (Throwable t) { cache[i] = "异常：" + t; }
            }
            String settings = null, catalog = null, wheel = null;
            try { settings = BaseClient.getApi("/api/state?source=settings", 10000); } catch (Throwable ignored) { }
            try { catalog = BaseClient.getApi("/api/car/catalog", 8000); } catch (Throwable ignored) { }
            try { wheel = BaseClient.getApi("/api/wheel", 8000); } catch (Throwable ignored) { }
            final long el = System.currentTimeMillis() - t0;
            final String fs = settings, fc = catalog, fw = wheel;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                for (int i = 0; i < cache.length; i++) { vehicleCache[i] = cache[i]; if (currentPage == 1 && vehicleVals[i] != null) vehicleVals[i].setText(cache[i]); }
                if (currentPage == 1) {
                    if (settingsVal != null) settingsVal.setText(fs == null ? "无响应" : pretty(fs));
                    if (catalogVal != null) catalogVal.setText(fc == null ? "无响应" : pretty(fc));
                    if (wheelVal != null) wheelVal.setText(fw == null ? "无响应" : pretty(fw));
                }
                resultMeta.setText("● 车辆信息已刷新 · " + el + "ms"); resultMeta.setTextColor(UiKit.GREEN);
                resultBody.setText("已读取 /api/vehicle 自描述+9 gets、/api/state?source=settings、/api/car/catalog、/api/wheel。");
                store.addEvent("操作", "批量读取车辆信息 ✓ " + el + "ms");
            }});
        }});
    }
    private void readCatalog() {
        bg.execute(new Runnable() { @Override public void run() {
            String b = null; try { b = BaseClient.getApi("/api/car/catalog", 8000); } catch (Throwable ignored) { }
            final String fb = b;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                if (currentPage == 1 && catalogVal != null) catalogVal.setText(fb == null ? "无响应" : pretty(fb));
                setResult("读取车控目录", fb == null ? "无响应" : pretty(fb), 0, fb != null); store.addEvent("操作", "GET /api/car/catalog " + (fb != null ? "✓" : "✕"));
            }});
        }});
    }
    private void readWheelStatus() {
        bg.execute(new Runnable() { @Override public void run() {
            String b = null; try { b = BaseClient.getApi("/api/wheel", 8000); } catch (Throwable ignored) { }
            final String fb = b;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                if (currentPage == 1 && wheelVal != null) wheelVal.setText(fb == null ? "无响应" : pretty(fb));
                setResult("读取方向盘状态", fb == null ? "无响应" : pretty(fb), 0, fb != null); store.addEvent("操作", "GET /api/wheel " + (fb != null ? "✓" : "✕"));
            }});
        }});
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 2：能源·充电（42 遥测全量，随 store 实时更新）
    // ══════════════════════════════════════════════════════════════
    private View buildEnergyPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = card("能源 · 充电 遥测（ActiveLink telemetry.vehicle）", "数值随被动遥测刷新；Raw 字段 = 原始枚举/数值，不标定不猜测", UiKit.GREEN);
        addFlow(top, UiKit.btn(this, "刷新快照", UiKit.GREEN, new View.OnClickListener() { @Override public void onClick(View v) { refreshSnapshot(true); } }),
                b("读取 live", UiKit.GREEN, "/api/state?source=live", 10000));
        note(top, "字段来自 VehicleSignalNormalizer（底座实际提供 42 项）。确认单位：V/A/kW/km/h/°C/km；带 Raw 后缀为实车行驶识别的原始量/未完全标定语义，只读、不参与任何控制。");
        page.addView(top);

        LinearLayout grid = card("遥测数值表", "42 项全部展示；未收到显示“—”，随调用/被动推送填充", UiKit.BLUE);
        for (String[] f : ENERGY_FIELDS) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(3), 0, dp(3));
            TextView k = UiKit.tv(this, f[1] + "  [" + f[0] + "]", 11, UiKit.MUTED, false, true);
            k.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView v = UiKit.tv(this, "—", 16, UiKit.FG, true, true);
            v.setGravity(Gravity.END);
            v.setLayoutParams(new LinearLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.WRAP_CONTENT));
            energyViews.put(f[0], v);
            row.addView(k); row.addView(v); grid.addView(row);
        }
        page.addView(grid);
        updateEnergy();
        return page;
    }

    private void updateEnergy() {
        if (energyViews.isEmpty()) return;
        Map<String, Object> tel = store.snapshotTelemetry();
        for (String[] f : ENERGY_FIELDS) {
            TextView v = energyViews.get(f[0]);
            if (v != null) v.setText(telText(tel.get(f[0]), f[2]));
        }
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 3：车控（按钮 / Spinner / +− 步进，全部显式枚举）
    // ══════════════════════════════════════════════════════════════
    private View buildControlPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout warn = card("⚠ 车控示范（真实写入）", "以下按钮/下拉/加减会写入 Setting/灯光/SDK/方控映射；每次执行前弹确认；仅驻车/授权车辆研究。", UiKit.AMBER);
        page.addView(warn);

        LinearLayout ac = card("空调（固定车控 /api/car/control）", "风量 1–7、主副驾温度 16–32℃ 全范围下拉；无自由输入", UiKit.AMBER);
        final Spinner fanSpin = spin(seq(1, 7, " 档"), 2);
        addFlow(ac,
                UiKit.btn(this, "空调 ON", UiKit.AMBER, new View.OnClickListener() { @Override public void onClick(View v) { confirmAcOn(); } }),
                c("空调 OFF", UiKit.AMBER, "空调 OFF", "cmd=ac.power&state=off", "/api/car/control?cmd=ac.power&state=off", 30000),
                c("外循环 out", UiKit.BLUE, "外循环", "cmd=ac.circulation&mode=out", "/api/car/control?cmd=ac.circulation&mode=out", 30000),
                c("内循环 in", UiKit.BLUE, "内循环", "cmd=ac.circulation&mode=in", "/api/car/control?cmd=ac.circulation&mode=in", 30000));
        addFlow(ac, labeled("风量", fanSpin), UiKit.btn(this, "应用风量", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) {
            int val = fanSpin.getSelectedItemPosition() + 1;
            confirmApi("风量 " + val + " 档", "cmd=ac.fan&speed=" + val, "/api/car/control?cmd=ac.fan&speed=" + val, 30000);
        }}));
        final Spinner drvSpin = spin(seq(16, 32, "℃"), 8); // default 24
        final Spinner pasSpin = spin(seq(16, 32, "℃"), 8);
        addFlow(ac, labeled("主驾目标温度", drvSpin), UiKit.btn(this, "应用主驾温度", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) {
            int val = 16 + drvSpin.getSelectedItemPosition();
            confirmApi("主驾 " + val + "℃", "cmd=ac.temperature&zone=driver&celsius=" + val, "/api/car/control?cmd=ac.temperature&zone=driver&celsius=" + val, 30000);
        }}));
        addFlow(ac, labeled("副驾目标温度", pasSpin), UiKit.btn(this, "应用副驾温度", UiKit.VIOLET, new View.OnClickListener() { @Override public void onClick(View v) {
            int val = 16 + pasSpin.getSelectedItemPosition();
            confirmApi("副驾 " + val + "℃", "cmd=ac.temperature&zone=passenger&celsius=" + val, "/api/car/control?cmd=ac.temperature&zone=passenger&celsius=" + val, 30000);
        }}));
        addFlow(ac,
                c("前除霜（受限）", UiKit.RED, "前除霜（受限）", "预期 code=1203", "/api/car/control?cmd=ac.defrost&position=front&state=on", 30000),
                c("后除霜（受限）", UiKit.RED, "后除霜（受限）", "预期 code=1203", "/api/car/control?cmd=ac.defrost&position=rear&state=on", 30000),
                c("后视镜加热（受限）", UiKit.RED, "后视镜加热（受限）", "预期 code=1203", "/api/car/control?cmd=mirror.heat&state=on", 30000));
        note(ac, "空调 ON 生效策略：先只读当前风量；已有1–7档则只写电源，风量为0则电源回读证实后再写一个非零档（优先上次成功记忆档，首次默认1档）。两步都明确回读证实才显示绿色；任一步未证实/拒绝/未知会停止后续并提示。OFF只关闭电源，风量档位保留在车机并记忆供下次使用；是否实际出风/制冷仍需以车内体感与仪表为准，不能用开关字段代替。");
        note(ac, "受限 3 项 = 前除霜、后除霜、后视镜加热。原因：底座 CarCommands 将涉及视野/行车安全/热管理的动作标为 restricted（enabled=false）：仅登记参数、不写入任何 Setting；调用返回 code=1203 且不改状态，待实车评审后再单独放开。按钮保留用于演示保护逻辑，不是当前可用车控。");
        page.addView(ac);

        LinearLayout light = card("氛围灯（/api/state?light=r,g,b,a）", "16色 / 24色色板下拉 + 常用预设 + R/G/B 加减 + 亮度a；色板为常用色 RGB 近似，厂商原生色名/顺序待实车校准", UiKit.PINK);
        final Spinner colorSpin = spin(rgbPresetNames, rgbPresetIdx);
        rgb = rgbPresets[rgbPresetIdx].clone();
        String[] n16 = new String[LIGHT16_NAMES.length + 1]; n16[0] = "16色色板（选择一种）"; System.arraycopy(LIGHT16_NAMES, 0, n16, 1, LIGHT16_NAMES.length);
        String[] n24 = new String[LIGHT24_NAMES.length + 1]; n24[0] = "24色色板（选择一种）"; System.arraycopy(LIGHT24_NAMES, 0, n24, 1, LIGHT24_NAMES.length);
        final Spinner spin16 = spin(n16, 0);
        final Spinner spin24 = spin(n24, 0);
        final Spinner brightSpin = spin(new String[]{"亮度a=0（默认）", "亮度a=64", "亮度a=128", "亮度a=192", "亮度a=255"}, 0);
        addFlow(light, labeled("常用预设", colorSpin));
        addFlow(light, labeled("16色色板", spin16), labeled("24色色板", spin24));
        addFlow(light, labeled("亮度a", brightSpin));
        LinearLayout rgbRow = new LinearLayout(this); rgbRow.setOrientation(LinearLayout.HORIZONTAL); rgbRow.setGravity(Gravity.CENTER_VERTICAL);
        rgbViews = new TextView[3];
        String[] cn = {"R", "G", "B"};
        for (int i = 0; i < 3; i++) {
            final int ch = i;
            rgbViews[i] = UiKit.tv(this, String.format(Locale.US, "%s %3d", cn[i], rgb[i]), 12, UiKit.FG, true, true);
            rgbViews[i].setPadding(dp(8), 0, dp(8), 0);
            rgbRow.addView(rgbViews[i]);
            rgbRow.addView(compact(UiKit.ghostBtn(this, "−", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) { adjustRgb(ch, -5); colorSpin.setSelection(4); rgbPresetIdx = 4; } })));
            rgbRow.addView(compact(UiKit.ghostBtn(this, "+", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) { adjustRgb(ch, 5); colorSpin.setSelection(4); rgbPresetIdx = 4; } })));
        }
        light.addView(rgbRow);
        colorSpin.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                rgbPresetIdx = pos;
                if (rgbPresets[pos] != null) { rgb = rgbPresets[pos].clone(); updateRgbViews(); }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        spin16.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                if (pos > 0) { rgb = LIGHT16_RGB[pos - 1].clone(); rgbPresetIdx = 4; updateRgbViews(); }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        spin24.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                if (pos > 0) { rgb = LIGHT24_RGB[pos - 1].clone(); rgbPresetIdx = 4; updateRgbViews(); }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        addFlow(light, UiKit.btn(this, "应用氛围灯", UiKit.PINK, new View.OnClickListener() { @Override public void onClick(View v) {
            int a = LIGHT_ALPHA_OPTIONS[brightSpin.getSelectedItemPosition()];
            final String path = "/api/state?light=" + rgb[0] + "," + rgb[1] + "," + rgb[2] + "," + a;
            confirmApi("氛围灯 " + rgb[0] + "," + rgb[1] + "," + rgb[2] + " a=" + a, "写入 /api/state?light=r,g,b,a；Binder 接受不等于肉眼生效：请确认驻车、氛围灯硬件/车机开关/亮度模式；以返回 JSON status 为准参考", path, 30000);
        }}), c("关闭氛围灯", UiKit.RED, "关闭氛围灯", "light=0,0,0,0；若灯未灭/未变化，请把返回 JSON 的 status/note 反馈；可能与车机氛围灯开关/主题模式/车型硬件有关（低配无硬件；16/24色高配可能由原厂应用独占管理）", "/api/state?light=0,0,0,0", 30000));
        note(light, "车友反馈有 16 色与 24 色两种氛围灯；这里显示两套常用色板（RGB 近似，不是从车机原厂主题表读取），用于车友协助验证哪些 RGB 实际生效。\n底座仅调用 leap_light_service.ILeapLight.updateRgbs(16 ints=4灯区RGBA)——只此一个事务码；原厂 16/24 色模式切换是否走其它 Binder/SOME/IP/设置项目前未确认。\n若指令返回 success 但灯不变：记录 status（112/115/118 等）、车型配置、车机氛围灯开关/亮度/主题模式、是否白天/行车，反馈给开发者继续定位；底座不再把“transact 成功”当作“已生效”。");

        LinearLayout sdk = card("车辆 SDK（/api/vehicle?op= / set=）", "4 个开关按钮 + 位置/地址仅演示固定值（任意文本不在主界面提供）", UiKit.GREEN);
        addFlow(sdk,
                c("logopen", UiKit.BLUE, "vehicle · logopen", "op=logopen", "/api/vehicle?op=logopen", 30000),
                c("logclose", UiKit.BLUE, "vehicle · logclose", "op=logclose", "/api/vehicle?op=logclose", 30000),
                c("ktvopen", UiKit.VIOLET, "vehicle · ktvopen", "op=ktvopen", "/api/vehicle?op=ktvopen", 30000),
                c("ktvclose", UiKit.VIOLET, "vehicle · ktvclose", "op=ktvclose", "/api/vehicle?op=ktvclose", 30000),
                c("写演示位置", UiKit.GREEN, "vehicle · 写位置", "set=location value=C11演示位置", "/api/vehicle?set=location&value=" + enc("C11演示位置"), 30000),
                c("写演示地址", UiKit.GREEN, "vehicle · 写地址", "set=address value=C11演示地址", "/api/vehicle?set=address&value=" + enc("C11演示地址"), 30000));
        page.addView(sdk);

        LinearLayout wheel = card("方向盘接管（/api/wheel）", "12 键 + 3 个预设动作下拉；绑定/模拟/清除/读取全部按钮，无自由 action 输入", UiKit.VIOLET);
        addFlow(wheel,
                c("接管 pass", UiKit.MUTED, "方向盘 · pass", "mode=pass", "/api/wheel?mode=pass", 30000),
                c("自定义 custom", UiKit.VIOLET, "方向盘 · custom", "mode=custom", "/api/wheel?mode=custom", 30000),
                c("转发 CarTool", UiKit.BLUE, "方向盘 · forward", "mode=forward target=com.c11.cartool", "/api/wheel?mode=forward&target=com.c11.cartool", 30000),
                b("读取状态", UiKit.CARD_HI, "/api/wheel", 8000));
        final Spinner keySpin = spin(WHEEL_KEYS, 3);
        final Spinner actSpin = spin(WHEEL_ACTIONS, 0);
        addFlow(wheel, labeled("按键", keySpin), labeled("预设动作", actSpin));
        addFlow(wheel,
                UiKit.btn(this, "绑定所选按键→动作", UiKit.AMBER, new View.OnClickListener() { @Override public void onClick(View v) {
                    int key = WHEEL_EVTS[keySpin.getSelectedItemPosition()];
                    String act = WHEEL_ACTION_VALUES[actSpin.getSelectedItemPosition()];
                    confirmApi("方控绑定 " + key, "key=" + key + " action=" + act, "/api/wheel?key=" + key + "&action=" + enc(act), 30000);
                }}),
                UiKit.btn(this, "模拟按下所选按键", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) {
                    int key = WHEEL_EVTS[keySpin.getSelectedItemPosition()];
                    confirmApi("模拟方控按键 " + key, "test=" + key + "（按当前映射触发）", "/api/wheel?test=" + key, 30000);
                }}),
                c("清除全部映射", UiKit.RED, "方控 · 清除映射", "clear=1 清除全部按键映射", "/api/wheel?clear=1", 30000));
        page.addView(wheel);
        return page;
    }

    private LinearLayout labeled(String label, View control) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(2), 0, dp(2));
        TextView t = UiKit.tv(this, label, 11, UiKit.MUTED, false, false);
        t.setPadding(dp(4), 0, dp(8), 0);
        row.addView(t);
        row.addView(control, new LinearLayout.LayoutParams(dp(160), dp(38)));
        return row;
    }
    private void adjustRgb(int ch, int delta) {
        int v = rgb[ch] + delta;
        if (v < 0) v = 0; if (v > 255) v = 255;
        rgb[ch] = v; updateRgbViews();
    }
    private void updateRgbViews() {
        String[] cn = {"R", "G", "B"};
        if (rgbViews == null) return;
        for (int i = 0; i < 3; i++) if (rgbViews[i] != null) rgbViews[i].setText(String.format(Locale.US, "%s %3d", cn[i], rgb[i]));
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 4：信号中心（语义 + 遥测 + 全量 raw 363 行）
    // ══════════════════════════════════════════════════════════════
    private View buildSignalCenterPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = card("全量信号参考（方便车友对照）", "语义 signal.*（ActiveLink event） + telemetry.vehicle（42 项） + raw.someip.<evt>（351 CAN + 12 WHEEL 全量）", UiKit.VIOLET);
        addFlow(top, UiKit.btn(this, "刷新快照", UiKit.VIOLET, new View.OnClickListener() { @Override public void onClick(View v) { refreshSnapshot(true); } }),
                g("读取 live 语义/遥测", UiKit.VIOLET, "/api/state?source=live", 10000),
                g("读取 raw 快照", UiKit.VIOLET, "/api/state?source=raw", 10000));
        rawCountView = UiKit.tv(this, "raw 已收到 0 / 363 · 等待被动事件", 11, UiKit.FG, false, true);
        rawCountView.setPadding(dp(4), dp(4), 0, 0); top.addView(rawCountView);
        addFlow(top, UiKit.ghostBtn(this, "开始监视（语义+raw）", UiKit.GREEN, new View.OnClickListener() { @Override public void onClick(View v) { monitor.start(MainActivity.this, ActiveLinkMonitor.MODE_BOTH); } }),
                UiKit.ghostBtn(this, "停止监视", UiKit.RED, new View.OnClickListener() { @Override public void onClick(View v) { monitor.stop(); } }));
        note(top, "校准说明：全部 351 CAN + 12 WHEEL 原始事件均以只读数据展示（不发送、不写入、无风险），车友可对照实车状态协助标定；任何有风险的写入动作不在车友端开放。当前只有已确认动作做成按钮（车控/SDK/方控/1004/1005）。");
        page.addView(top);

        // [A16 2027-01-02] ADAS UDP 直订：解析/数据/使用全部在 Cart，底座不新增专用接口。
        LinearLayout udp = card("ADAS UDP 直订（只读）", "Cart 内置 UDP socket 订阅 CAN 36931/36932/事件组 17424；只列白名单状态，不发车控报文", UiKit.BLUE);
        adasUdpStatus = UiKit.tv(this, "ADAS UDP：未启动", 11, UiKit.FG, false, true);
        adasUdpStatus.setPadding(dp(4), dp(4), dp(4), dp(4));
        udp.addView(adasUdpStatus);
        addFlow(udp,
                UiKit.ghostBtn(this, "开始 ADAS UDP 订阅", UiKit.GREEN, new View.OnClickListener() {
                    @Override public void onClick(View v) { startAdasUdp(); }
                }),
                UiKit.ghostBtn(this, "停止", UiKit.RED, new View.OnClickListener() {
                    @Override public void onClick(View v) { stopAdasUdp(); }
                }));
        adasUdpBox = UiKit.tv(this, "等待开始…", 10, UiKit.FG, false, true);
        adasUdpBox.setPadding(dp(6), dp(5), dp(6), dp(5));
        adasUdpBox.setBackground(UiKit.rounded(0xFF0D1526, dp(6), UiKit.BORDER, 1));
        adasUdpBox.setTextIsSelectable(true);
        udp.addView(adasUdpBox);
        note(udp, "只读订阅：发出的唯一报文是 SOME/IP-SD FindService/SubscribeEventgroup；白名单仅 ACC/LKA/ALC/AEB/LCC/360 标定等状态事件，不含控制请求。车友实测普通 App 的 SD 订阅可能无应答；无数据时显示 —，不代表车辆故障。");
        page.addView(udp);

        // [P0 AdsVision 2027-01-02] ADS621 A200 只读视觉订阅：源端口 30490/A200/数据 31000，目标/车道 JSON；默认关闭。
        LinearLayout vision = card("ADS 视觉只读（目标/车道）", "ADS621 A200 只读订阅：SD 源端口 30490 → 192.168.1.25:30490；数据 192.168.1.25:30509 → 本机 31000；只读 JSON，不发车控/控制请求", UiKit.GREEN);
        adsVisionStatus = UiKit.tv(this, "ADS 视觉：未启动", 11, UiKit.FG, false, true);
        adsVisionStatus.setPadding(dp(4), dp(4), dp(4), dp(4));
        vision.addView(adsVisionStatus);
        addFlow(vision,
                UiKit.ghostBtn(this, "开始 ADS 视觉订阅", UiKit.GREEN, new View.OnClickListener() {
                    @Override public void onClick(View v) { startAdsVision(); }
                }),
                UiKit.ghostBtn(this, "停止", UiKit.RED, new View.OnClickListener() {
                    @Override public void onClick(View v) { stopAdsVision(); }
                }));
        adsVisionBox = UiKit.tv(this, "等待开始（默认关闭，不主动联网）…", 10, UiKit.FG, false, true);
        adsVisionBox.setPadding(dp(6), dp(5), dp(6), dp(5));
        adsVisionBox.setBackground(UiKit.rounded(0xFF0D1526, dp(6), UiKit.BORDER, 1));
        adsVisionBox.setTextIsSelectable(true);
        vision.addView(adsVisionBox);
        note(vision, "只读：唯一出站为 SOME/IP-SD SubscribeEventgroup(TTL3s/1.5s续订)/退订 TTL0，service A000/instance A100/eventgroup A200；只收 192.168.1.25:30509 的 NOTIFICATION 并重组 SOME/IP-TP。仅目标/车道可视化数据，不替代现有 ADAS 状态值，不触碰车控/控制请求；默认不启动。若车机或车友 Demo 占用 31000 端口可能启动失败，须先确认；本版未实车验证。");
        page.addView(vision);

        LinearLayout sem = card("语义信号（ActiveLink event，非 raw）", "turn/hazard/gear/locked/fault.*/wheel.key/media.key 等；随事件更新", UiKit.BLUE);
        semBox = valueBox("暂无（等待 ActiveLink 事件；点上方开始监视或读取 live 快照）");
        sem.addView(semBox); page.addView(sem);

        LinearLayout tel = card("遥测 telemetry.vehicle", "42 字段全部数值；未收到 = —", UiKit.GREEN);
        telBox = valueBox("暂无（等待遥测；点开始监视或读取 live 快照）");
        tel.addView(telBox); page.addView(tel);

        LinearLayout raw = card("raw 全量参考表（raw.someip.<evt>）", "351 CAN + 12 WHEEL；value=payload hex，extra=u32/i32/double；未收到显示等待上报；筛选按钮", UiKit.AMBER);
        String[] filters = {"全部", "CAN", "WHEEL", "已收到"};
        Button[] fb = new Button[filters.length];
        for (int i = 0; i < filters.length; i++) {
            final String f = filters[i];
            fb[i] = UiKit.ghostBtn(this, "raw:" + f, f.equals(rawFilter) ? UiKit.AMBER : UiKit.MUTED, new View.OnClickListener() {
                @Override public void onClick(View v) { rawFilter = f; renderSignals(true); selectPage(4); }
            });
        }
        addFlow(raw, fb);
        rawBox = UiKit.tv(this, "加载信号字典…", 9, UiKit.FG, false, true);
        rawBox.setPadding(dp(6), dp(5), dp(6), dp(5));
        rawBox.setBackground(UiKit.rounded(0xFF0D1526, dp(6), UiKit.BORDER, 1));
        rawBox.setTextIsSelectable(true);
        raw.addView(rawBox); page.addView(raw);
        return page;
    }

    // [A16 2027-01-02] ADAS UDP 直订：开始/停止与只读快照刷新（全部在 Cart 内）。
    private void startAdasUdp() {
        if (adasUdp == null) adasUdp = new AdasUdpClient();
        try { adasUdp.start(); } catch (Throwable ignored) { }
        updateAdasCard();
    }

    private void stopAdasUdp() {
        try { if (adasUdp != null) adasUdp.stop(); } catch (Throwable ignored) { }
        updateAdasCard();
    }

    private void updateAdasCard() {
        if (adasUdpStatus == null && adasUdpBox == null) return;
        AdasUdpClient c = adasUdp;
        if (c == null) {
            if (adasUdpStatus != null) adasUdpStatus.setText("ADAS UDP：未初始化");
            return;
        }
        long now = System.currentTimeMillis();
        String last = c.lastEventAtMs() > 0 ? clock.format(new Date(c.lastEventAtMs())) : "—";
        // [B3 实车后] 卡片显示有效 ADAS 值：UDP（运行且有值）优先，否则底座 native raw.someip 回退。
        Map<String, Object> rawMap = store != null ? store.snapshotRawValues() : Collections.emptyMap();
        Map<Integer, String> udpVals = new LinkedHashMap<>();
        if (c.isRunning()) {
            for (Map.Entry<Integer, AdasUdpClient.Entry> en : c.snapshot().entrySet()) {
                if (en.getValue() != null && en.getValue().value != null && !en.getValue().value.isEmpty()) {
                    udpVals.put(en.getKey(), en.getValue().value);
                }
            }
        }
        Map<Integer, String> rawVals = AdasDashboardMapper.collectValues(false, null, rawMap);
        Map<Integer, String> effective = AdasDashboardMapper.collectValues(c.isRunning(), udpVals, rawMap);
        if (adasUdpStatus != null) {
            adasUdpStatus.setText("ADAS UDP：" + (c.isRunning() ? "运行中" : "未运行")
                    + " · " + c.lastStatus()
                    + "\n事件累计 " + c.eventCount()
                    + " · 收包 " + c.packetCount() + "（SD " + c.sdCount()
                    + " / 通知 " + c.notificationCount() + " / 其他 " + c.otherPacketCount() + "）"
                    + " · 有效 ADAS " + effective.size() + " 项（raw " + rawVals.size()
                    + (c.isRunning() ? " / UDP " + udpVals.size() : "") + "）"
                    + " · 最近事件 " + last
                    + " · 组播 " + AdasUdpClient.SD_MCAST + ":" + AdasUdpClient.SD_PORT
                    + " · 订阅 36931/36932/17424 · 本地 " + c.localIp() + ":" + AdasUdpClient.LISTEN_PORT);
        }
        if (adasUdpBox == null) return;
        StringBuilder sb = new StringBuilder();
        for (AdasSignalPolicy.Signal s : AdasSignalPolicy.signals()) {
            AdasUdpClient.Entry e = c.entry(s.eventId);
            String v = effective.get(s.eventId);
            String src = "";
            if (c.isRunning() && udpVals.containsKey(s.eventId)) src = "  [UDP]";
            else if (rawVals.containsKey(s.eventId)) src = "  [raw]";
            sb.append(String.format(Locale.US, "%-5d %-24s = %s", s.eventId, s.name,
                    v == null ? "—" : v)).append(src);
            if (e != null) {
                sb.append("   ×").append(e.count).append(" · ").append(clock.format(new Date(e.tsMs)));
            }
            sb.append('\n');
        }
        adasUdpBox.setText(sb.toString());
    }

    // [P0 AdsVision 2027-01-02] ADS621 A200 只读视觉订阅：默认关闭，由用户显式开始；只显示诊断与目标/车道摘要。
    private void startAdsVision() {
        if (adsVision == null) adsVision = new AndroidAdsVisionClient();
        try { adsVision.start(); } catch (Throwable ignored) { }
        updateAdsVisionCard();
    }

    private void stopAdsVision() {
        try { if (adsVision != null) adsVision.stop(); } catch (Throwable ignored) { }
        updateAdsVisionCard();
    }

    private void updateAdsVisionCard() {
        if (adsVisionStatus == null && adsVisionBox == null) return;
        AdsVisionClient c = adsVision;
        if (c == null) {
            if (adsVisionStatus != null) adsVisionStatus.setText("ADS 视觉：未初始化");
            return;
        }
        AdsVisionClient.Snapshot s = c.snapshot();
        boolean running = c.isRunning();
        String last = s.lastRxAtMs > 0 ? clock.format(new Date(s.lastRxAtMs)) : "—";
        if (adsVisionStatus != null) {
            StringBuilder st = new StringBuilder();
            st.append("ADS 视觉：").append(running ? "运行中" : "未运行");
            String err = c.lastError();
            if (err != null && !err.isEmpty()) st.append(" · ").append(err);
            st.append("\nSD 订阅 ").append(s.txSubscriptions)
                    .append(" · 收包 ").append(s.datagrams).append("（外来 ").append(s.foreignDatagrams).append("）")
                    .append(" · SOME/IP 帧 ").append(s.someIpFrames)
                    .append(" · 通知 ").append(s.notifications)
                    .append("\nTP 完成 ").append(s.tpCompleted).append(" / 丢弃 ").append(s.tpDropped)
                    .append(" · 解析错误 ").append(s.parseErrors)
                    .append(" · 目标 ").append(s.obstacleCount()).append(" · 车道 ").append(s.laneCount())
                    .append("（基础 ").append(s.basicLanes.size()).append(" / 扩展 ").append(s.extLanes.size()).append("）")
                    .append(" · 最近数据 ").append(last)
                    .append("\n本地 ").append(c.localIp()).append(":").append(c.localSdPort()).append("/").append(c.localDataPort())
                    .append(" → ADS ").append(AdsVisionClient.DEFAULT_ADS_IP).append(":").append(c.adsSdPort())
                    .append(" · service A000 / instance A100 / eventgroup A200 · 源端口 30490");
            adsVisionStatus.setText(st.toString());
        }
        if (adsVisionBox == null) return;
        StringBuilder sb = new StringBuilder();
        if (!running && s.txSubscriptions == 0) {
            sb.append("等待开始（默认关闭，不主动联网）…\n");
        } else if (s.datagrams == 0) {
            sb.append("已发送订阅，等待 ADS 192.168.1.25:30509 的通知…\n");
        }
        if (s.obstacles.isEmpty()) {
            sb.append("目标：暂无\n");
        } else {
            sb.append("融合目标 ").append(s.obstacles.size()).append(" 个（最多显示前 10）：\n");
            for (AdsVisionClient.Obstacle o : s.obstacles) {
                sb.append(String.format(Locale.US, "  #%d x=%.2f z=%.2f type=%d→%d 着色=%d 方向=%d°\n",
                        o.id, o.x, o.z, o.sourceType, o.carType, o.color, o.direction));
            }
        }
        List<AdsVisionClient.Lane> lanes = !s.extLanes.isEmpty() ? s.extLanes : s.basicLanes;
        if (lanes.isEmpty()) {
            sb.append("车道：暂无");
        } else {
            sb.append("车道 ").append(lanes.size()).append(" 条（").append(!s.extLanes.isEmpty() ? "扩展" : "基础").append("）：\n");
            int shown = 0;
            for (AdsVisionClient.Lane l : lanes) {
                if (shown++ >= 6) { sb.append("  …\n"); break; }
                sb.append(String.format(Locale.US, "  id=%d type=%d line=%d near=%.1f far=%.1f c0=%.4f c1=%.5f c2=%.6f\n",
                        l.laneId, l.laneType, l.lineType, l.nearZ, l.farZ, l.c0, l.c1, l.c2));
            }
        }
        adsVisionBox.setText(sb.toString());
    }

    private void renderSignals(boolean force) {
        if (rawBox == null) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastSignalRender < 800 && lastRawVersion == store.rawVersion && lastDataVersion == store.dataVersion) return;
        lastSignalRender = now; lastRawVersion = store.rawVersion; lastDataVersion = store.dataVersion;
        Map<String, Object> sig = store.snapshotSignals();
        StringBuilder sb = new StringBuilder();
        if (sig.isEmpty()) sb.append("暂无（等待 ActiveLink 语义事件 / live 快照）");
        else { List<String> keys = new ArrayList<>(sig.keySet()); Collections.sort(keys); for (String k : keys) sb.append(k).append(" = ").append(sig.get(k)).append('\n'); }
        if (semBox != null) semBox.setText(sb.toString());
        Map<String, Object> tel = store.snapshotTelemetry();
        StringBuilder tb = new StringBuilder();
        if (tel.isEmpty()) tb.append("暂无（等待 telemetry.vehicle / live 快照）");
        else { List<String> keys = new ArrayList<>(tel.keySet()); Collections.sort(keys); for (String k : keys) tb.append(String.format("%-24s = %s\n", k, telText(tel.get(k), ""))); }
        if (telBox != null) telBox.setText(tb.toString());
        int received = store.rawReceivedCount();
        if (rawCountView != null) rawCountView.setText("raw 已收到 " + received + " / " + store.rawItems().size() + " · raw 事件累计 " + store.rawEvents + " · 监视：" + store.monitorState);
        StringBuilder rb = new StringBuilder();
        rb.append("EVT    BUS   中文名 / 信号名 / 原始值 / 解码提示 / 更新时间 / 计数\n");
        rb.append("──────────────────────────────────────────────────────────────\n");
        int shown = 0;
        for (CarStateStore.RawItem r : store.rawItems()) {
            if ("CAN".equals(rawFilter) && !"CAN".equals(r.bus)) continue;
            if ("WHEEL".equals(rawFilter) && !"WHEEL".equals(r.bus)) continue;
            if ("已收到".equals(rawFilter) && r.count == 0) continue;
            String cn = r.cn == null ? "" : r.cn; if (cn.length() > 22) cn = cn.substring(0, 21) + "…";
            rb.append(String.format(Locale.US, "%-5d %-5s %s\n", r.id, r.bus, cn));
            if (r.count == 0) rb.append("      ").append(CarStateStore.compact(r.name, 36)).append(" · — 等待上报\n");
            else {
                rb.append("      ").append(CarStateStore.compact(r.name, 36)).append(" · hex=").append(r.hex);
                if (r.decoded != null) rb.append(" · 解码=").append(r.decoded);
                rb.append(" · ").append(clock.format(new Date(r.updatedAt))).append(" ×").append(r.count).append('\n');
            }
            shown++;
        }
        if (shown == 0) rb.append("\n（当前筛选无条目；raw 被动事件到达后自动填充）");
        if (rawBox != null) rawBox.setText(rb.toString());
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 5：实时事件（完整被动流）
    // ══════════════════════════════════════════════════════════════
    private View buildLiveEventsPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = card("ActiveLink 监视控制", "示例：同一 SSE 连接按需订阅语义/遥测/raw；切换前先停止", UiKit.PINK);
        addFlow(top,
                UiKit.btn(this, "开始：语义 + raw", UiKit.GREEN, new View.OnClickListener() { @Override public void onClick(View v) { monitor.start(MainActivity.this, ActiveLinkMonitor.MODE_BOTH); } }),
                UiKit.btn(this, "仅语义/遥测", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) { monitor.start(MainActivity.this, ActiveLinkMonitor.MODE_SEMANTIC); } }),
                UiKit.btn(this, "仅 raw 原始透传", UiKit.AMBER, new View.OnClickListener() { @Override public void onClick(View v) { monitor.start(MainActivity.this, ActiveLinkMonitor.MODE_RAW); } }),
                UiKit.btn(this, "停止监视", UiKit.RED, new View.OnClickListener() { @Override public void onClick(View v) { monitor.stop(); } }));
        liveStatus = UiKit.tv(this, "监视：未启动", 12, UiKit.FG, true, true);
        liveStatus.setPadding(dp(4), dp(4), 0, dp(2)); top.addView(liveStatus);
        addFlow(top, b("link/status", UiKit.PINK, "/api/link/status", 8000), b("feed status", UiKit.PINK, "/api/link/feed?op=status", 8000));
        note(top, "被动帧全部进本页与右侧面板：telemetry.vehicle / signal.*（语义）/ raw.someip.<evt>（351 CAN + 12 WHEEL）/ invoke 回调 / lease/overflow/hello / 本程序操作结果。raw 高频，UI 合并刷新、事件环形缓冲最多 420 条；慢客户端只丢自己旧消息。");
        page.addView(top);

        LinearLayout ev = card("事件流", "筛选 / 暂停滚动 / 清空 在右侧实时面板或下方筛选按钮", UiKit.BLUE);
        ev.addView(buildEventFilterBar(false));
        liveEventText = UiKit.tv(this, "等待事件…", 10, UiKit.FG, false, true);
        liveEventText.setPadding(dp(8), dp(6), dp(8), dp(6));
        liveEventText.setBackground(UiKit.rounded(0xFF0D1526, dp(8), UiKit.BORDER, 1));
        liveEventText.setTextIsSelectable(true);
        ev.addView(liveEventText, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)));
        page.addView(ev);
        return page;
    }

    private void refreshLivePage() {
        if (liveStatus == null) return;
        liveStatus.setText("监视：" + (store.monitorMode.isEmpty() ? monitor.activeMode() : store.monitorMode) + " · " + store.monitorState
                + (store.monitorError.isEmpty() ? "" : "（" + CarStateStore.compact(store.monitorError, 70) + "）")
                + "  ｜ 语义 " + store.semanticEvents + " · 遥测 " + store.telemetryEvents + " · raw " + store.rawEvents
                + " · 回调/系统/操作 " + store.otherEvents + " · raw 已收到 " + store.rawReceivedCount() + "/" + store.rawItems().size());
        if (liveEventText == null) return;
        List<CarStateStore.Ev> evs = store.snapshotEvents();
        StringBuilder sb = new StringBuilder();
        for (CarStateStore.Ev e : evs) {
            if (!"全部".equals(eventFilter) && !eventFilter.equals(e.cat)) continue;
            sb.append(clockMs.format(new Date(e.ts))).append(" [").append(e.cat).append("] ").append(e.text).append('\n');
        }
        liveEventText.setText(sb.length() == 0 ? "暂无事件（等待被动推送 / 操作）" : sb.toString());
    }

    // ══════════════════════════════════════════════════════════════
    // 页面 6：全屏仪表盘（1004/1005 → 主题选择 → 原生 display 2 投屏）
    // ══════════════════════════════════════════════════════════════
    private View buildDashboardPage() {
        dashMode = getSharedPreferences("c11_cartool", MODE_PRIVATE).getString("dash_mode", DashboardBootPolicy.DEFAULT_MODE);
        if (!"1004".equals(dashMode) && !"none".equals(dashMode)) dashMode = DashboardBootPolicy.DEFAULT_MODE;
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout intro = card("全屏仪表盘（示例）", "使用底座原生 SOME/IP 让出空间 + Android 原生副屏管理（display 2）+ .cpdash.json 主题；不依赖 ADB", UiKit.BLUE);
        note(intro, "让位支持两种模式（可在下方切换）：1004 实验模式改用原装爱奇艺身份 iqiyi_pub（service=36913, instance=36914, group=36897, event=1004）；原装走 addPubUdp(reliability=1)，当前 native=1 helper 固定 TCP/RELIABLE，不能等价复现 UDP 路线，结果仅作实验。1005 模式为已验证 fallback（meditation_pub 36935/36936/37168；先 1004=0，再 1005=1 清空）。点“投屏仪表盘”会按当前模式自动执行，无需手动点第一步。主题格式兼容车友自定义仪表创作套件 1.16（.cpdash.json，≤3MB）。");
        page.addView(intro);

        LinearLayout s1 = card("第一步 · 仪表盘让位/清空（1004 实验 / 1005 稳定）", "点“投屏仪表盘”会自动执行；也可手动点一次；需 c11d/pump 就绪", UiKit.AMBER);
        final Button modeBtn = UiKit.ghostBtn(this, dashModeLabel(), UiKit.VIOLET, new View.OnClickListener() { @Override public void onClick(View v) { toggleDashMode((Button) v); } });
        addFlow(s1, modeBtn,
                UiKit.btn(this, "仪表盘清空1005", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) { confirmHandoff("1005"); } }),
                UiKit.ghostBtn(this, "仪表盘让位1004（实验）", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) { confirmHandoff("1004"); } }),
                UiKit.ghostBtn(this, "恢复原仪表（1004=0 / 1005=0）", UiKit.RED, new View.OnClickListener() { @Override public void onClick(View v) { confirmRestoreHandoff(); } }));
        handoffModeStatus = UiKit.tv(this, "当前让位模式：" + dashModeDesc(), 12, UiKit.FG, true, true);
        handoffModeStatus.setPadding(dp(4), dp(6), 0, dp(0)); s1.addView(handoffModeStatus);
        handoffStatus = UiKit.tv(this, "当前方式：未选择", 12, UiKit.FG, false, true);
        handoffStatus.setPadding(dp(4), dp(2), 0, dp(2)); s1.addView(handoffStatus);
        note(s1, "1004 模式（实验）：投屏只发 1004=1，停止发 1004=0；使用 iqiyi_pub（36913/36914/36897）并 prestop com.leapmotor.iqiyi。注意：原装爱奇艺是 addPubUdp(reliability=1)，native=1 helper 固定 TCP/RELIABLE，不能等价复现 UDP 路线；static tuple 已对齐，但实车视觉可能无效，仅调试。\n1005 模式（稳定 fallback）：meditation_pub（36935/36936/37168）；投屏先 1004=0（iqiyi 身份）再 1005=1，停止时全部归零。\n纯仪表模式：不发 1004/1005，仅投 overlay（用于两侧开窗/无让位测试）。\n建议先在驻车时选 1004 模式点“投屏仪表盘”验证是否可见；如不可见切回 1005。原生 SOME/IP 由底座执行：c11d 就绪毫秒级，否则回退 pump。请驻车/授权车辆研究。");
        page.addView(s1);
        View autoView = getLayoutInflater().inflate(R.layout.cartool_dashboard_auto, null, false);
        android.widget.CheckBox autoToggle = autoView.findViewById(R.id.dashboard_auto_enabled);
        autoToggle.setChecked(isDashboardAuto());
        autoToggle.setContentDescription("打开应用时自动进入仪表盘");
        autoDashBox = autoView;
        autoDashStatus = new TextView(this);
        autoDashStatus.setTextSize(11);
        autoDashStatus.setTextColor(UiKit.DIM);
        autoDashStatus.setText("自动进入为可选项；1004 失败停在本页并保留恢复入口。");
        ((LinearLayout) autoView).addView(autoDashStatus);
        autoToggle.setOnCheckedChangeListener((button, checked) -> {
            boolean busy = "starting".equals(startPhase);
            if (busy && checked && !isDashboardAuto()) { button.setChecked(false); return; }
            dashPrefs().edit().putBoolean(DashboardBootPolicy.AUTO_KEY, checked).commit();
            refreshAutoStatus();
        });
        page.addView(autoView);
        android.widget.CheckBox bootToggle = new android.widget.CheckBox(this);
        bootToggle.setText("车机开机后自动启动仪表盘（系统自启，默认关）");
        bootToggle.setContentDescription("车机开机后自动启动仪表盘");
        bootToggle.setChecked(dashPrefs().getBoolean(DashboardBootPolicy.BOOT_AUTO_KEY, false));
        bootToggle.setOnCheckedChangeListener((button, checked) ->
                dashPrefs().edit().putBoolean(DashboardBootPolicy.BOOT_AUTO_KEY, checked).commit());
        page.addView(bootToggle);
        TextView bootHint = new TextView(this);
        bootHint.setText("独立于上面的“打开应用时自动进入”：开启后，车机 BOOT_COMPLETED 会拉起本应用并按当前选定的让位模式进入仪表盘。需要已允许悬浮窗权限和已知可用的仪表副屏；若系统阻止后台自启、权限未授予或流程失败，不自动重试。");
        bootHint.setTextSize(11);
        bootHint.setTextColor(UiKit.DIM);
        page.addView(bootHint);

        LinearLayout s2 = card("第二步 · 选择主题并投屏", "投屏按钮下方为已保存主题；默认选中上次使用的主题，无记录则内置“默认主题”", UiKit.GREEN);
        Button cast = UiKit.btn(this, "投屏仪表盘", UiKit.GREEN, new View.OnClickListener() { @Override public void onClick(View v) { confirmCastDashboard(); } });
        Button preview = UiKit.ghostBtn(this, "先在主屏预览选中主题", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) { launchDashboard(true); } });
        addFlow(s2, cast, preview);
        TextView listHint = UiKit.tv(this, "已保存主题（点击选择；投屏中点击即实时切换）", 11, UiKit.MUTED, true, false);
        listHint.setPadding(0, dp(4), 0, dp(2)); s2.addView(listHint);
        themeBox = new LinearLayout(this);
        themeBox.setOrientation(LinearLayout.VERTICAL);
        s2.addView(themeBox);
        Button imp = UiKit.ghostBtn(this, "导入主题（.cpdash.json）", UiKit.VIOLET, new View.OnClickListener() { @Override public void onClick(View v) { importTheme(); } });
        Button refreshList = UiKit.ghostBtn(this, "刷新列表", UiKit.BLUE, new View.OnClickListener() { @Override public void onClick(View v) { refreshThemeList(); } });
        Button remove = UiKit.ghostBtn(this, "移除选中主题", UiKit.RED, new View.OnClickListener() { @Override public void onClick(View v) { removeSelectedTheme(); } });
        addFlow(s2, imp, refreshList, remove);
        themeSelectedInfo = UiKit.tv(this, "当前选择：默认主题", 11, UiKit.DIM, false, true);
        themeSelectedInfo.setPadding(dp(4), dp(4), 0, dp(2)); s2.addView(themeSelectedInfo);
        dashStatus = UiKit.tv(this, "未投屏", 12, UiKit.FG, true, true);
        dashStatus.setPadding(dp(4), dp(4), 0, dp(2)); s2.addView(dashStatus);
          addFlow(s2, UiKit.btn(this, "停止投屏并恢复原仪表", UiKit.RED, new View.OnClickListener() { @Override public void onClick(View v) { confirmStopDashboard(); } }));
        note(s2, "投屏实现：display 2 顶层悬浮窗 overlay（TYPE_APPLICATION_OVERLAY，需允许“显示在其他应用上层”）；留空主题用 TRANSLUCENT 透明窗口 + 透明清屏 + NOT_TOUCHABLE，可透视下方内容。运行中点击主题列表会实时重建 overlay 切换（无需再点投屏）；停止请点本页按钮；所选主题自动记忆。");
        page.addView(s2);
        return page;
    }

    private SharedPreferences dashPrefs() { return getSharedPreferences(PREFS_DASH, MODE_PRIVATE); }
    private SharedPreferences getDashPreference() { return dashPrefs(); }
    private boolean isDashboardAuto() { return DashStartPolicy.autoOn(dashPrefs().getBoolean(DashboardBootPolicy.AUTO_KEY, false)); }
    private boolean failsafeShown(String phase) { return "failsafe".equals(phase) && isDashboardAuto(); }
    private void refreshAutoStatus() {
        if (autoDashStatus == null) return;
        String s;
        if ("starting".equals(startPhase)) s = "自动进入中：等待回执，本页暂时隐藏；未另起线程重试。";
        else if ("handoff_complete".equals(startPhase)) s = "本次投屏回执成功并已显示；回执不代表车机实拍验收，退出前可点停止并恢复。";
        else if ("failed".equals(startPhase)) s = "自动启动已停止；请在驻车检查通道、回执与原仪表，未自动重试。";
        else if (!isDashboardAuto()) s = "自动进入默认关。手动“投屏仪表盘”仍可逐项确认使用。";
        else if (!DashStartPolicy.hasOverlayAuthority(this)) s = "尚未授予悬浮窗权限：自动进入会停止，不会重复发送让位。可先手动核验或授权后重开本应用。";
        else if (DashboardController.instrumentDisplay(this) == null) s = "尚未发现 display 2：自动进入暂缓，可先手动核验副屏。";
        else s = "将在本应用打开时使用当前选定的让位模式进入仪表盘；不自动改变模式。车机冷启动自启由下方独立开关控制。";
        autoDashStatus.setText(s);
        if (autoDashBox != null) autoDashBox.setContentDescription(s);
    }
    private void autoBeginStart(String source, boolean explicit, boolean flag) {
        if (!alive || !resumed || !(isDashboardAuto() || "boot:auto".equals(source)) || !DashStartPolicy.allowed(source, explicit, flag)) return;
        if ("starting".equals(startPhase) || DashboardController.current != null && !DashboardController.current.isFinishing()) return;
        final SharedPreferences p = dashPrefs();
        final String mode = DashboardBootPolicy.mode(p.getString("dash_mode", DashboardBootPolicy.DEFAULT_MODE));
        if (DashboardBootPolicy.detectBlocked(p.getString(KEY_PENDING_HANDOFF, ""), startPhase, DashboardOverlay.isShowing(), false)) { refreshAutoStatus(); return; }
        if (!DashStartPolicy.hasOverlayAuthority(this) || !DashStartPolicy.hasInstrument(DashboardController.instrumentDisplay(this))) { refreshAutoStatus(); return; }
        ThemeStore.ThemeInfo ti = ThemeStore.find(this, selectedThemeId);
        if (ti == null || !ti.valid) { startPhase = "failed"; refreshAutoStatus(); return; }
        startTraceId = System.nanoTime(); startAt = System.currentTimeMillis();
        startMode = mode; startStep = 0; startMutated = false;
        startRunAlive = true; handoffDone = false; handoffMethod = "";
        startPhase = "starting";
        store.addEvent("操作", "自动投屏开始 " + mode + " · 1004 不发 1005=0；1005 顺序发送 1004=0、1005=1；以实际回执判断");
        android.util.Log.i("C11CarTool", "dashboardStart event=start mode=" + mode + " source=" + source);
        startMainView.setVisibility(View.GONE);
        refreshAutoStatus();
        if ("none".equals(mode)) startSend("none", null, 0, startTraceId);
        else if ("1004".equals(mode)) startSend("1004_on", "1004", 1, startTraceId);
        else startSend("1005_pre", "1004", 0, startTraceId);
    }
    private void startSend(final String step, final String evt, final int value, final long trace) {
        if (!startRunAlive || !"starting".equals(startPhase) || startTraceId != trace) return;
        startStep++;
        if (evt != null) startMutated = true;
        if ("1004_on".equals(step)) {
            new AlertDialog.Builder(this)
                    .setTitle("自动进入仪表盘：实车试测 1004")
                    .setMessage("确认打开应用时自动发送 1004=1，再由 display 2 显示已选主题。\n只测试选定的 1004，不回退到 1005。回执和实际画面分别记录；失败先停止，不反复重开。\n不修改车锁、自动刹车或空调风量。若取消，本次不发送。")
                    .setPositiveButton("确认本次自动投屏", (d, w) -> startAuthorized(step, evt, value, trace))
                    .setNegativeButton("取消", (d, w) -> startFail(trace, "已取消，未发送 1004=1"))
                    .setOnCancelListener(d -> startFail(trace, "已取消，未发送 1004=1"))
                    .show();
            return;
        }
        startAuthorized(step, evt, value, trace);
    }
    private void startAuthorized(String step, String evt, int value, long trace) {
        if (!startRunAlive || !"starting".equals(startPhase) || startTraceId != trace) return;
        android.util.Log.i("C11CarTool", "dashboardStart step=" + step + " event=" + evt + " value=" + value);
        if (evt == null) { startReply(step, evt, value, true, "", trace); return; }
        DashHandoff.resetRestoreGate();
        DashHandoff.sendAsync(getApplicationContext(), evt, String.valueOf(value), new DashHandoff.Callback() {
            @Override public void done(final boolean ok, final String detail) {
                ui.post(() -> startReply(step, evt, value, ok, detail, trace));
            }
        });
        final int attempt = startStep;
        ui.postDelayed(new Runnable() { @Override public void run() {
            if (startTraceId == trace && startStep == attempt && "starting".equals(startPhase)) startFail(trace, "80 秒内未确认 " + evt + "=" + value + "；请在驻车检查原仪表与通道");
        }}, 80000L);
    }
    private void startReply(String step, String evt, int value, boolean ok, String detail, long trace) {
        if (startTraceId != trace || !"starting".equals(startPhase) || !startRunAlive) return;
        if (!ok) { startFail(trace, evt + "=" + value + " 回执未证明成功：" + detail); return; }
        if ("1005_pre".equals(step)) { startSend("1005_set", "1005", 1, trace); return; }
        if ("1004_on".equals(step)) { startPersist("1004"); startFinish(trace, "auto-start-1004"); return; }
        if ("1005_set".equals(step)) { startPersist("1005"); startFinish(trace, "auto-start-1005"); return; }
        if ("none".equals(step)) { startFinish(trace, "auto-start-none"); }
    }
    private void startPersist(String evt) { markHandoffPending(evt); handoffDone = true; handoffMethod = evt; }
    private void startFinish(long trace, String theme) {
        if (!startRunAlive || !"starting".equals(startPhase) || startTraceId != trace) return;
        try {
            ThemeStore.ThemeInfo ti = ThemeStore.find(this, selectedThemeId);
            if (ti == null || !ti.valid || !DashStartPolicy.hasOverlayAuthority(this) || !DashStartPolicy.hasInstrument(DashboardController.instrumentDisplay(this))) throw new Exception("主题、悬浮窗或副屏当前不可用");
            DashboardOverlay.show(this, selectedThemeId);
            if (!DashboardOverlay.isShowing()) throw new Exception("显示未出现");
            getWindow().getDecorView().setKeepScreenOn(false);
            startPhase = "handoff_complete"; startRunAlive = false;
            startMainView.setVisibility(View.VISIBLE);
            store.addEvent("操作", "自动进入仪表盘已显示 · " + startMode + " · " + (System.currentTimeMillis() - startAt) + "ms · 回执仅表示调用成功");
            android.util.Log.i("C11CarTool", "dashboardStart event=overlay mode=" + startMode + " elapsedMs=" + (System.currentTimeMillis() - startAt));
            refreshAutoStatus();
        } catch (Throwable t) {
            startFail(trace, "显示失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
        }
    }
    private void startFail(long trace, final String why) {
        if (startTraceId != trace || !"starting".equals(startPhase) || !startRunAlive) return;
        final boolean mayHaveWritten = startMutated;
        startRunAlive = false; startPhase = "failed";
        getWindow().getDecorView().setKeepScreenOn(false);
        if (startMainView != null) startMainView.setVisibility(View.VISIBLE);
        if (handoffStatus != null) { handoffStatus.setTextColor(UiKit.RED); handoffStatus.setText("自动启动中止：" + why + "。未自动重试；若回执未知请先手动恢复原仪表。"); }
        store.addEvent("操作", "自动启动中止：" + why + " · 是否已发送=" + mayHaveWritten);
        android.util.Log.i("C11CarTool", "dashboardStart event=failed");
        refreshAutoStatus();
    }

    /** 同步落盘，确保写入让位/清空后即使进程很快被杀，下次启动仍能知道需要恢复。 */
    private void markHandoffPending(String evt) {
        if ("1004".equals(evt) || "1005".equals(evt)) {
            dashPrefs().edit().putString(KEY_PENDING_HANDOFF, evt).commit();
        }
    }

    private void clearPendingHandoff() {
        dashPrefs().edit().remove(KEY_PENDING_HANDOFF).commit();
    }

    private boolean handoffWasApplied() {
        String p = dashPrefs().getString(KEY_PENDING_HANDOFF, "");
        return "1004".equals(p) || "1005".equals(p);
    }

    /**
     * 启动对账：上次进程可能被强杀/崩溃而未执行恢复；若存在持久化的未恢复标记，
     * 自动请求 1004=0/1005=0。只有两项均明确 success=true 才清除标记，失败保留以便再次对账。
     */
    private void reconcilePendingHandoff() {
        final String pending = dashPrefs().getString(KEY_PENDING_HANDOFF, "");
        if (!"1004".equals(pending) && !"1005".equals(pending)) return;
        store.addEvent("操作", "检测到上次仪表让位/清空未确认恢复（" + pending + "），自动请求 1004=0/1005=0");
        if (handoffStatus != null) {
            handoffStatus.setTextColor(UiKit.AMBER);
            handoffStatus.setText("检测到上次仪表未确认恢复（" + pending + "），正在自动请求 1004=0 / 1005=0 …");
        }
        final Context appCtx = getApplicationContext();
        DashHandoff.restoreOnceAsync(appCtx, new DashHandoff.Callback() {
            @Override public void done(final boolean ok, final String detail) {
                if (ok) clearPendingHandoff();
                if (appCtx != null) {
                    try {
                        CarStateStore.get(appCtx).addEvent("操作", "启动恢复对账 " + (ok ? "✓" : "✕") + " " + CarStateStore.compact(detail, 150));
                    } catch (Throwable ignored) { }
                }
                ui.post(new Runnable() { @Override public void run() {
                    if (!alive) return;
                    if (handoffStatus != null) {
                        handoffStatus.setTextColor(ok ? UiKit.GREEN : UiKit.RED);
                        handoffStatus.setText(ok ? ("已恢复上次未确认的仪表状态（1004=0 / 1005=0）") :
                                ("上次仪表状态恢复未确认，请检查原仪表并点【恢复原仪表】重试：" + detail));
                    }
                    if (!ok) Toast.makeText(MainActivity.this, "上次仪表状态恢复未确认，请检查原仪表", Toast.LENGTH_LONG).show();
                }});
            }
        });
    }

    /** 投屏是真实写入/让位入口：无论哪种模式先明确确认；纯仪表模式不写 1004/1005。 */
    private void confirmCastDashboard() {
        final String mode = dashMode;
        String action;
        if ("none".equals(mode)) {
            action = "纯仪表模式：只启动 display 2 的 overlay，不发送 1004/1005，不改变原仪表配置。";
        } else if ("1004".equals(mode)) {
            action = "1004 实验模式：向底座发送 native SOME/IP event=1004 value=1（app=iqiyi_pub, service=36913, instance=36914, group=36897；prestop com.leapmotor.iqiyi）。原装爱奇艺走 UDP(reliability=1)，native=1 helper 固定 TCP/RELIABLE，不能等价复现；实车视觉可能无效，仅调试。停止/退出时发送恢复归零。";
        } else {
            action = "1005 模式：先发送 1004=0，再发送 native SOME/IP event=1005 value=1 清空/让位原仪表显示，然后启动 overlay。";
        }
        new AlertDialog.Builder(this)
                .setTitle("确认投屏仪表盘（" + ("1005".equals(mode) ? "1005 清空/让位" : ("1004".equals(mode) ? "1004 实验" : "纯 overlay")) + "）")
                .setMessage(action + "\n\n将实际影响副屏仪表显示/叠加；仅驻车、授权车辆研究使用。\n成功受理后会记录待恢复标记；退出、停止或下次启动会请求 1004=0/1005=0，但进程被强杀仍可能留下已清空状态，请确认能恢复原仪表。")
                .setPositiveButton("确认投屏", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { castDashboard(); }
                }).setNegativeButton("取消", null).show();
    }

    private void confirmStopDashboard() {
        new AlertDialog.Builder(this)
                .setTitle("确认停止投屏并恢复原仪表")
                .setMessage("将停止全屏仪表 overlay，并向底座发送 native SOME/IP event=1004 value=0、event=1005 value=0，请求恢复原仪表显示。\n\n请确认驻车/授权研究；若恢复返回部分失败，状态会保持红色，请勿当作已恢复。")
                .setPositiveButton("确认停止并恢复", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { performStopDashboard(); }
                }).setNegativeButton("取消", null).show();
    }

    private void performStopDashboard() {
        DashboardController.suppressAutoRestore = true;
        DashboardController.stop();
        handoffDone = false; handoffMethod = "";
        refreshDashboardStatus();
        handoffStatus.setTextColor(UiKit.AMBER);
        handoffStatus.setText("已停止投屏；正在恢复原仪表（1004=0 / 1005=0）…");
        store.addEvent("操作", "停止投屏 / 退出全屏仪表盘，准备恢复 1004=0 / 1005=0");
        ui.postDelayed(new Runnable() { @Override public void run() { restoreHandoff("停止投屏并恢复原仪表"); } }, 900L);
    }

    private void confirmHandoff(final String evt) {
        final String label = "1004".equals(evt) ? "仪表盘让位1004" : "仪表盘清空1005";
        final String meaning = "1004".equals(evt) ? "仪表盘渲染内容避让" : "仪表盘内容腾出位置";
        new AlertDialog.Builder(this)
                .setTitle("确认启动：" + label)
                .setMessage(meaning + "：将向底座发送原生 SOME/IP event=" + evt + " value=1（" + ("1004".equals(evt) ? "app=iqiyi_pub, service=36913, instance=36914, group=36897, prestop=com.leapmotor.iqiyi" : "app=meditation_pub, service=36935, instance=36936, group=37168, prestop=com.leapmotor.meditation") + "）。" + ("1004".equals(evt) ? "\n注意：原装爱奇艺走 addPubUdp(reliability=1)；当前 native=1 helper 固定 TCP/RELIABLE，不是等价 UDP 路线，结果仅作实验参考。" : "") + "\n\n对应配置=1 启动；之后用【恢复原仪表】或【停止投屏】设置 1004=0、1005=0 恢复。\n原生发布需要 c11d/pump 就绪，首次可能 15–25s；仅驻车/授权研究使用。")
                .setPositiveButton("确认发送", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { sendHandoff(evt, label, false); }
                }).setNegativeButton("取消", null).show();
    }

    private void confirmRestoreHandoff() {
        new AlertDialog.Builder(this)
                .setTitle("确认恢复原仪表")
                .setMessage("将向底座发送原生 SOME/IP event=1004 value=0（iqiyi_pub: 36913/36914/36897）与 event=1005 value=0（meditation_pub: 36935/36936/37168），把对应配置归零并恢复原仪表显示。\n\n如果当前正在投屏，建议使用第二步的【停止投屏并恢复原仪表】。")
                .setPositiveButton("确认恢复", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        DashboardController.suppressAutoRestore = true;
                        DashboardController.stop();
                        handoffDone = false; handoffMethod = "";
                        refreshDashboardStatus();
                        restoreHandoff("恢复原仪表");
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void sendHandoff(final String evt, final String label, final boolean oldRestored) {
        // 切换方式：若之前已成功启动另一种方式，先把它归零，再启动新方式
        if (!oldRestored && handoffDone && !evt.equals(handoffMethod) && !handoffMethod.isEmpty()) {
            final String old = handoffMethod;
            handoffDone = false; handoffMethod = "";
            handoffStatus.setTextColor(UiKit.AMBER);
            handoffStatus.setText("切换方式：先把 " + old + "=0 恢复…");
            store.addEvent("操作", "切换方式：恢复 " + old + "=0 → 再启动 " + evt + "=1");
            DashHandoff.sendAsync(this, old, "0", new DashHandoff.Callback() { @Override public void done(final boolean ok, final String detail) {
                ui.post(new Runnable() { @Override public void run() {
                    if (!alive) return;
                    if (ok) sendHandoff(evt, label, true);
                    else {
                        handoffStatus.setTextColor(UiKit.RED);
                        handoffStatus.setText("切换前恢复 " + old + "=0 未成功：" + detail + "；未启动新方式，请先点【恢复原仪表】");
                        store.addEvent("操作", "切换前恢复 " + old + "=0 失败：" + CarStateStore.compact(detail, 150));
                    }
                }});
            }});
            return;
        }
        DashHandoff.resetRestoreGate();
        handoffStatus.setTextColor(UiKit.AMBER);
        handoffStatus.setText("执行中：" + label + " · event=" + evt + " value=1 启动 · 等待底座原生发布…（首次 pump 可能 15–25s，请稍候）");
        handoffDone = false;
        resultMeta.setText(label + " · 执行中…"); resultMeta.setTextColor(UiKit.MUTED); resultBody.setText("…");
        final long t0 = System.currentTimeMillis();
        DashHandoff.sendAsync(this, evt, "1", new DashHandoff.Callback() { @Override public void done(final boolean ok, final String detail) {
            final long el = System.currentTimeMillis() - t0;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                handoffDone = ok;
                if (ok) {
                    handoffMethod = evt; handoffStatus.setTextColor(UiKit.GREEN);
                    markHandoffPending(evt);
                    handoffStatus.setText("已选择 " + evt + " · value=1 已启动 · " + el + "ms · " + detail);
                } else {
                    handoffStatus.setTextColor(UiKit.RED);
                    handoffStatus.setText("已选择 " + evt + " · value=1 未成功 · " + el + "ms · " + detail + "（可稍后重试；恢复请点 1004=0/1005=0）");
                }
                setResult(label, detail, el, ok);
                store.addEvent("操作", label + (ok ? " ✓ " : " ✕ ") + " " + el + "ms " + CarStateStore.compact(detail, 160));
            }});
        }});
    }

    /** 恢复原仪表：原生 SOME/IP 1004=0 与 1005=0（一次）。 */
    private void restoreHandoff(final String label) {
        handoffDone = false; handoffMethod = "";
        handoffStatus.setTextColor(UiKit.AMBER);
        handoffStatus.setText("恢复原仪表：正在发送 1004=0 / 1005=0 …");
        final long t0 = System.currentTimeMillis();
        DashHandoff.restoreOnceAsync(this, new DashHandoff.Callback() { @Override public void done(final boolean ok, final String detail) {
            final long el = System.currentTimeMillis() - t0;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                handoffDone = false; handoffMethod = "";
                if (ok) clearPendingHandoff();
                handoffStatus.setTextColor(ok ? UiKit.GREEN : UiKit.RED);
                handoffStatus.setText("当前方式：已恢复原仪表（" + label + "）· 1004=0 / 1005=0 " + (ok ? "成功" : "部分失败") + " · " + el + "ms · " + detail);
                resultMeta.setText((ok ? "● " : "✕ ") + "恢复原仪表 · " + el + "ms");
                resultMeta.setTextColor(ok ? UiKit.GREEN : UiKit.RED);
                resultBody.setText("1004=0 / 1005=0 恢复结果：\n" + detail);
                store.addEvent("操作", "恢复原仪表（1004=0 / 1005=0）" + (ok ? " ✓ " : " ✕ ") + " " + el + "ms " + CarStateStore.compact(detail, 160));
            }});
        }});
    }

    private void refreshThemeList() {
        if (themeBox == null) return;
        List<ThemeStore.ThemeInfo> list = ThemeStore.list(this);
        boolean found = false;
        for (ThemeStore.ThemeInfo ti : list) if (ti.id.equals(selectedThemeId)) { found = true; break; }
        if (!found) selectedThemeId = ThemeStore.BUILTIN_ID;
        themeBox.removeAllViews();
        int validCount = 0;
        for (final ThemeStore.ThemeInfo ti : list) {
            if (ti.valid) validCount++;
            final boolean sel = ti.id.equals(selectedThemeId);
            Button row = new Button(this);
            row.setAllCaps(false);
            row.setText((sel ? "◉ " : "○ ") + ti.displayName() + "\n    " + ti.summary());
            row.setTextSize(13.5f); row.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            row.setPadding(dp(14), dp(8), dp(14), dp(8)); row.setIncludeFontPadding(false);
            row.setTextColor(!ti.valid ? UiKit.RED : (sel ? Color.WHITE : UiKit.MUTED));
            row.setBackground(UiKit.rounded(sel ? 0xFF1D3A5C : 0xFF0D1526, dp(8), sel ? 0xFF38BDF8 : UiKit.BORDER, sel ? 1.5f : 1));
            row.setLineSpacing(0f, 1.15f);
            row.setEnabled(ti.valid);
            row.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { selectTheme(ti.id); } });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(4); themeBox.addView(row, lp);
        }
        if (themeSelectedInfo != null) {
            ThemeStore.ThemeInfo st = ThemeStore.find(this, selectedThemeId);
            String sname = st == null ? "默认主题" : st.displayName();
            themeSelectedInfo.setText("当前选择：" + sname + " · 已保存 " + list.size() + " 个主题（可用 " + validCount + " 个）· 上次使用：" + ThemeStore.lastSelected(this));
        }
    }

    private void selectTheme(String id) {
        selectedThemeId = id;
        ThemeStore.setLastSelected(this, id);
        refreshThemeList();
        ThemeStore.ThemeInfo ti = ThemeStore.find(this, id);
        if (ti != null) store.addEvent("操作", "选择主题：" + ti.displayName());
        // [0.8.0-rc.9] 运行中点击主题列表 → 立即重建 overlay 并切换（含留空/普通格式切换）
        if (DashboardOverlay.isShowing()) {
            try {
                DashboardOverlay.show(this, id);
                refreshDashboardStatus();
                store.addEvent("操作", "运行中实时切换主题 → " + (ti == null ? id : ti.displayName()));
                ui.postDelayed(new Runnable() { @Override public void run() { refreshDashboardStatus(); } }, 400L);
            } catch (Throwable t) {
                String msg = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
                Toast.makeText(this, "实时切换失败：" + msg, Toast.LENGTH_LONG).show();
                store.addEvent("操作", "实时切换主题失败：" + msg);
            }
        }
    }

    private String dashModeLabel() { return "1004".equals(dashMode) ? "当前：1004 模式（实验，点击切纯仪表）" : ("none".equals(dashMode) ? "当前：纯仪表模式（不发1004/1005，点击切1005）" : "当前：1005 模式（稳定，点击切 1004）"); }
    private String dashModeDesc() { return "1004".equals(dashMode) ? "1004 让位（实验；iqiyi_pub 36913/36914/36897；native=1 非原装 UDP，仅调试）" : ("none".equals(dashMode) ? "纯仪表（不发送 1004/1005，仅投 overlay；用于两侧开窗/无让位测试）" : "1005 清空（稳定 fallback；meditation_pub 36935/36936/37168）"); }
    private void toggleDashMode(Button btn) {
        if (DashboardController.isShowing()) { Toast.makeText(this, "请先停止投屏再切换让位模式", Toast.LENGTH_LONG).show(); return; }
        dashMode = "1005".equals(dashMode) ? "1004" : ("1004".equals(dashMode) ? "none" : "1005");
        getSharedPreferences("c11_cartool", MODE_PRIVATE).edit().putString("dash_mode", dashMode).apply();
        handoffDone = false; handoffMethod = "";
        if (btn != null) btn.setText(dashModeLabel());
        if (handoffModeStatus != null) handoffModeStatus.setText("当前让位模式：" + dashModeDesc());
        if (handoffStatus != null) { handoffStatus.setTextColor(UiKit.FG); handoffStatus.setText("当前方式：未选择（已切换模式，请点“投屏仪表盘”）"); }
        store.addEvent("操作", "切换仪表盘让位模式 → " + dashModeDesc());
    }

    /**
     * [0.8.0-rc.21] carpark 同款路线：native publisher 发 1004=1 让位；停止/退出 1004=0。
     * carpark 助手日志 carparksub.log 证实 pub1004 registered+notify → 1004=1、notify 0 → 1004=0。
     */
    private void castDashboard1004() {
        handoffDone = false; handoffMethod = "";
        handoffStatus.setTextColor(UiKit.AMBER);
        handoffStatus.setText("正在自动准备（1004 模式）：发送 1004=1 让位（carpark 同款 native publisher）…");
        final long t0 = System.currentTimeMillis();
        store.addEvent("操作", "自动准备仪表盘（1004 模式）：1004=1 → 投屏");
        DashHandoff.sendAsync(this, "1004", "1", new DashHandoff.Callback() { @Override public void done(final boolean ok, final String detail) {
            final long el = System.currentTimeMillis() - t0;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                if (ok) {
                    handoffDone = true; handoffMethod = "1004";
                    markHandoffPending("1004");
                    handoffStatus.setTextColor(UiKit.GREEN);
                    handoffStatus.setText("已自动让位 1004=1（carpark 同款路线）· " + el + "ms · " + detail);
                    setResult("仪表盘让位1004", detail, el, true);
                    store.addEvent("操作", "自动让位 1004 ✓ " + el + "ms " + CarStateStore.compact(detail, 140));
                    launchDashboard(false);
                } else {
                    handoffStatus.setTextColor(UiKit.RED);
                    handoffStatus.setText("自动让位失败（1004=1）：" + detail + "；可切回 1005 模式重试");
                    store.addEvent("操作", "自动让位 1004 ✕：" + CarStateStore.compact(detail, 150));
                }
            }});
        }});
    }

    /**
     * [0.8.0-rc.9/rc.21] 稳定 fallback：先确保 1004=0，再发送 1005=1 清空，成功后立即启动 overlay。
     */
    private void castDashboard1005() {
        handoffDone = false; handoffMethod = "";
        handoffStatus.setTextColor(UiKit.AMBER);
        handoffStatus.setText("正在自动准备（1005 模式）：1004=0 → 1005=1 清空仪表盘…");
        final long t0 = System.currentTimeMillis();
        store.addEvent("操作", "自动准备仪表盘（1005 模式）：1004=0 → 1005=1 → 投屏");
        DashHandoff.sendAsync(this, "1004", "0", new DashHandoff.Callback() { @Override public void done(final boolean ok, final String detail) {
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                if (!ok) {
                    handoffStatus.setTextColor(UiKit.RED);
                    handoffStatus.setText("自动准备失败（1004=0）：" + detail);
                    store.addEvent("操作", "自动准备失败 1004=0：" + CarStateStore.compact(detail, 150));
                    return;
                }
                handoffStatus.setText("已确保 1004=0；正在发送 1005=1 清空仪表盘…");
                DashHandoff.sendAsync(MainActivity.this, "1005", "1", new DashHandoff.Callback() { @Override public void done(final boolean ok2, final String d2) {
                    final long el = System.currentTimeMillis() - t0;
                    ui.post(new Runnable() { @Override public void run() {
                        if (!alive) return;
                        if (ok2) {
                            handoffDone = true; handoffMethod = "1005";
                            markHandoffPending("1005");
                            handoffStatus.setTextColor(UiKit.GREEN);
                            handoffStatus.setText("已自动清空仪表盘 1005（并确保 1004=0）· " + el + "ms · " + d2);
                            setResult("仪表盘清空1005", d2, el, true);
                            store.addEvent("操作", "自动清空仪表盘 1005 ✓ " + el + "ms " + CarStateStore.compact(d2, 140));
                            launchDashboard(false);
                        } else {
                            handoffStatus.setTextColor(UiKit.RED);
                            handoffStatus.setText("自动清空失败 1005：" + d2);
                            store.addEvent("操作", "自动清空 1005 ✕：" + CarStateStore.compact(d2, 150));
                        }
                    }});
                }});
            }});
        }});
    }

    /** 投屏一键准备：按当前 dashMode 走 1004（carpark 路线）或 1005（稳定 fallback）。 */
    private void castDashboard() {
        final ThemeStore.ThemeInfo ti = ThemeStore.find(this, selectedThemeId);
        if (ti == null || !ti.valid) {
            Toast.makeText(this, "所选主题不可用：" + (ti == null ? "不存在" : ti.error), Toast.LENGTH_LONG).show();
            return;
        }
        if (handoffDone && dashMode.equals(handoffMethod)) { launchDashboard(false); return; }
        if ("none".equals(dashMode)) {
            handoffDone = true; handoffMethod = "none";
            handoffStatus.setTextColor(UiKit.GREEN);
            handoffStatus.setText("纯仪表模式：不发送 1004/1005，直接启动 overlay（用于两侧开窗/无让位测试）");
            store.addEvent("操作", "纯仪表模式投屏（不发 1004/1005）");
            launchDashboard(false);
        } else if ("1004".equals(dashMode)) castDashboard1004(); else castDashboard1005();
    }

    private void castDashboardLegacyUnused() {
        final ThemeStore.ThemeInfo ti = ThemeStore.find(this, selectedThemeId);
        if (ti == null || !ti.valid) {
            Toast.makeText(this, "所选主题不可用：" + (ti == null ? "不存在" : ti.error), Toast.LENGTH_LONG).show();
            return;
        }
        if (handoffDone && "1005".equals(handoffMethod)) { launchDashboard(false); return; }
        handoffDone = false; handoffMethod = "";
        handoffStatus.setTextColor(UiKit.AMBER);
        handoffStatus.setText("正在自动准备：1004=0 → 1005=1 清空仪表盘…");
        final long t0 = System.currentTimeMillis();
        store.addEvent("操作", "自动准备仪表盘：1004=0 → 1005=1 → 投屏");
        DashHandoff.sendAsync(this, "1004", "0", new DashHandoff.Callback() { @Override public void done(final boolean ok, final String detail) {
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                if (!ok) {
                    handoffStatus.setTextColor(UiKit.RED);
                    handoffStatus.setText("自动准备失败（1004=0）：" + detail);
                    store.addEvent("操作", "自动准备失败 1004=0：" + CarStateStore.compact(detail, 150));
                    return;
                }
                handoffStatus.setText("已确保 1004=0；正在发送 1005=1 清空仪表盘…");
                DashHandoff.sendAsync(MainActivity.this, "1005", "1", new DashHandoff.Callback() { @Override public void done(final boolean ok2, final String d2) {
                    final long el = System.currentTimeMillis() - t0;
                    ui.post(new Runnable() { @Override public void run() {
                        if (!alive) return;
                        if (ok2) {
                            handoffDone = true; handoffMethod = "1005";
                            handoffStatus.setTextColor(UiKit.GREEN);
                            handoffStatus.setText("已自动清空仪表盘 1005（并确保 1004=0）· " + el + "ms · " + d2);
                            setResult("仪表盘清空1005", d2, el, true);
                            store.addEvent("操作", "自动清空仪表盘 1005 ✓ " + el + "ms " + CarStateStore.compact(d2, 140));
                            launchDashboard(false);
                        } else {
                            handoffStatus.setTextColor(UiKit.RED);
                            handoffStatus.setText("自动清空失败 1005：" + d2);
                            store.addEvent("操作", "自动清空 1005 ✕：" + CarStateStore.compact(d2, 150));
                        }
                    }});
                }});
            }});
        }});
    }

    private void launchDashboard(boolean preview) {
        final ThemeStore.ThemeInfo ti = ThemeStore.find(this, selectedThemeId);
        if (ti == null || !ti.valid) {
            Toast.makeText(this, "所选主题不可用：" + (ti == null ? "不存在" : ti.error), Toast.LENGTH_LONG).show();
            return;
        }
        try {
            ThemeModel model = ThemeStore.load(this, selectedThemeId);
            if (preview) {
                DashboardController.previewOnMain(this, selectedThemeId);
                store.addEvent("操作", "主屏预览主题：" + ti.displayName());
                return;
            }
            if (!handoffDone) {
                Toast.makeText(this, "请先点击“投屏仪表盘”自动让位，或手动点 1004/1005 并等待成功后再投屏", Toast.LENGTH_LONG).show();
                handoffStatus.setTextColor(UiKit.AMBER);
                handoffStatus.setText("尚未成功让位/清空仪表盘 —— 请先点上方 1004 或 1005 并等待成功");
                return;
            }
            DashboardController.launchOnInstrument(this, selectedThemeId);
            store.addEvent("操作", "投屏仪表盘 → display 2：" + ti.displayName() + "（方式 " + handoffMethod + "）");
            ui.postDelayed(new Runnable() { @Override public void run() { refreshDashboardStatus(); } }, 500L);
        } catch (Throwable t) {
            String msg = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage());
            Toast.makeText(this, "投屏失败：" + msg, Toast.LENGTH_LONG).show();
            dashStatus.setText("投屏失败：" + msg); dashStatus.setTextColor(UiKit.RED);
            store.addEvent("操作", "投屏失败：" + msg);
        }
    }

    private void refreshDashboardStatus() {
        if (dashStatus == null) return;
        android.view.Display d = DashboardController.instrumentDisplay(this);
        String disp = d != null ? ("display 2 可用") : "未发现 display 2";
        if (DashboardController.isShowing()) {
            String name = DashboardController.currentThemeName(this);
            dashStatus.setText("● 投屏中：" + name + " · display 2 · " + disp);
            dashStatus.setTextColor(UiKit.GREEN);
        } else {
            dashStatus.setText("未投屏 · " + disp + " · 原生副屏管理（无 ADB）");
            dashStatus.setTextColor(UiKit.MUTED);
        }
    }
    private void updateHandoffAndDashStatus() {
        // 仅在“未投屏且未执行中”时修正文案，避免覆盖进行中的进度
        if (handoffStatus != null && handoffStatus.getText().toString().startsWith("当前方式：未选择")) {
            // keep
        }
    }

    private void importTheme() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain", "application/octet-stream"});
            startActivityForResult(i, REQ_IMPORT_THEME);
        } catch (Throwable t) { Toast.makeText(this, "无法打开文件选择器：" + t, Toast.LENGTH_LONG).show(); }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_IMPORT_THEME) return;
        if (res != RESULT_OK || data == null || data.getData() == null) { Toast.makeText(this, "已取消导入", Toast.LENGTH_SHORT).show(); return; }
        importThemeFromUri(data.getData(), false);
    }

    /** 导入主题：同名默认不覆盖；校验完成后弹确认框，只有“确认覆盖”才以 overwrite=true 重新保存。 */
    private void importThemeFromUri(final Uri uri, final boolean overwrite) {
        Toast.makeText(this, "正在校验并导入主题…", Toast.LENGTH_SHORT).show();
        bg.execute(new Runnable() { @Override public void run() {
            ThemeStore.ThemeInfo ti = null; String err = null; ThemeStore.OverwriteRequiredException conflict = null;
            try { ti = ThemeStore.importUri(MainActivity.this, uri, overwrite); }
            catch (ThemeStore.OverwriteRequiredException e) { conflict = e; }
            catch (Throwable t) { err = String.valueOf(t.getMessage() == null ? t.toString() : t.getMessage()); }
            final ThemeStore.ThemeInfo ft = ti; final String fe = err; final ThemeStore.OverwriteRequiredException fc = conflict;
            ui.post(new Runnable() { @Override public void run() {
                if (!alive) return;
                if (fc != null) {
                    store.addEvent("操作", "导入主题等待确认：已存在同名主题 " + fc.id);
                    String existingName = fc.existingName == null ? fc.id : fc.existingName;
                    existingName = existingName.replaceAll("[\\p{Cntrl}]", " ");
                    if (existingName.length() > 80) existingName = existingName.substring(0, 80) + "…";
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("主题已存在，是否覆盖？")
                            .setMessage("本机已保存同名主题：\n\n名称：" + existingName + "\n标识：" + fc.id
                                    + "\n\n覆盖会替换本机已保存的这份主题文件；车友原始文件不会被修改。只有点击“确认覆盖”才会写入。")
                            .setPositiveButton("确认覆盖", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) {
                                importThemeFromUri(uri, true);
                            }})
                            .setNegativeButton("取消", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) {
                                store.addEvent("操作", "已取消覆盖同名主题 " + fc.id);
                                Toast.makeText(MainActivity.this, "已取消，未修改已保存主题", Toast.LENGTH_SHORT).show();
                            }}).show();
                    return;
                }
                if (ft != null) {
                    selectedThemeId = ft.id; ThemeStore.setLastSelected(MainActivity.this, ft.id);
                    Toast.makeText(MainActivity.this, "主题已导入并选中：" + ft.displayName(), Toast.LENGTH_LONG).show();
                    store.addEvent("操作", "导入主题成功：" + ft.displayName());
                    refreshThemeList();
                } else {
                    Toast.makeText(MainActivity.this, "主题导入失败：" + fe, Toast.LENGTH_LONG).show();
                    store.addEvent("操作", "导入主题失败：" + fe);
                    resultMeta.setText("✕ 主题导入失败"); resultMeta.setTextColor(UiKit.RED); resultBody.setText(fe == null ? "未知错误" : fe);
                }
            }});
        }});
    }

    private void removeSelectedTheme() {
        if (ThemeStore.BUILTIN_ID.equals(selectedThemeId)) { Toast.makeText(this, "内置“默认主题”不可移除", Toast.LENGTH_SHORT).show(); return; }
        new AlertDialog.Builder(this).setTitle("移除主题")
                .setMessage("从本机已保存主题中移除：" + selectedThemeId + "？车友原文件不受影响。")
                .setPositiveButton("移除", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) {
                    boolean ok = ThemeStore.delete(MainActivity.this, selectedThemeId);
                    selectedThemeId = ThemeStore.lastSelected(MainActivity.this);
                    Toast.makeText(MainActivity.this, ok ? "已移除" : "移除失败", Toast.LENGTH_SHORT).show();
                    refreshThemeList();
                }}).setNegativeButton("取消", null).show();
    }

    // ══════════════════════════════════════════════════════════════
    // 工具
    // ══════════════════════════════════════════════════════════════
    private void copyText(String text, String toastMsg) {
        if (text == null) return;
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("C11CarTool", text));
            Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) { Toast.makeText(this, "复制失败: " + t, Toast.LENGTH_SHORT).show(); }
    }
    private static String enc(String s) {
        try { return Uri.encode(s == null ? "" : s, "UTF-8"); } catch (Throwable t) { return s == null ? "" : s; }
    }
    private static String pretty(String raw) {
        if (raw == null || raw.isEmpty()) return "(empty)";
        try {
            String t = raw.trim();
            if (t.startsWith("[")) return new JSONArray(t).toString(2);
            if (t.startsWith("{")) return new JSONObject(t).toString(2);
        } catch (Throwable ignored) { }
        return raw;
    }
}
