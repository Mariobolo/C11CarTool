package com.c11.cartool.dashboard;

import com.c11.cartool.Logger;
import com.c11.cartool.Sh;
import com.c11.cartool.vehicle.LogcatVehicleSource;
import com.c11.cartool.vehicle.UdsClient;
import com.c11.cartool.vehicle.SignalMerger;
import com.c11.cartool.vehicle.SignalReading;

/**
 * 仪表盘数据采集器（单一后台线程，5s 一轮）。
 *
 * <p>每个周期执行两条 ADB 命令并解析，聚合为 {@link DashboardSnapshot} 回调主线程：
 * <ul>
 *   <li>{@code settings list global}：一次拿全部真机键，Java 端按白名单解析（不在 ADB 流上跑复杂管道）；</li>
 *   <li>{@code logcat -d -v brief -s <核心TAG>}：交给 {@link LogcatVehicleSource#parse} 解析高频实时信号。</li>
 * </ul>
 *
 * <p>ADB 未连接时不采集（快照标记未连接，UI 引导连接），避免无意义命令。
 */
public class DashboardRepository {

    public interface Callback {
        void onSnapshot(DashboardSnapshot snap);
    }

    private static final String TAG = "DashRepo";
    private static final long INTERVAL_MS = 5000;

    /** [v0.3.30] UDS 采集周期（毫秒）。UDS 整轮约 5~6 秒，不宜每轮都跑。 */
    private static final long UDS_INTERVAL_MS = 30000L;

    /** [v0.3.30] 上次成功 UDS 采集时间与结果缓存 */
    private volatile long lastUdsAt = 0L;
    private volatile com.c11.cartool.vehicle.UdsClient.Battery lastUds = null;

    /** [v0.3.34] 多源信号融合器：SOC/电压/电流走 UDS 优先 + 时效兜底 */
    private final SignalMerger merger = new SignalMerger();

    /** 仪表盘每轮抓取的 TAG（与一键全测核心集对齐，去掉无车辆数据的 Wallpaper）。 */
    private static final String[] LOG_TAGS = {
            "C11CarSomeIp", "C11CarXml", "C11AirConditioner", "zza",
            "EnergyDataBinder", "CarControl", "C11CarConf",
            "LocationDataC23Handler", "SomeipSub", "GearMonitorService",
            "UnifiedVehicleDataSvc", "C11SmartContrl"
    };

    private static final java.util.regex.Pattern TEMP_RE =
            java.util.regex.Pattern.compile("([\\d.]+)°C");

    private final Callback callback;
    private final android.os.Handler mainHandler;
    private Thread thread;
    private volatile boolean running = false;
    // [FIX-20260927] 刷新触发改标志位+wait/notify（替代 interrupt，避免打断进行中的 ADB 流）
    private final Object wakeLock = new Object();
    private volatile boolean refreshNow = false;

    public DashboardRepository(android.os.Handler main, Callback cb) {
        this.mainHandler = main;
        this.callback = cb;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "dashboard-refresh");
        thread.setDaemon(true);
        thread.start();
        Logger.info(TAG, "仪表盘数据采集启动（5s/轮）");
    }

    public synchronized boolean isRunning() { return running; }

    public synchronized void stop() {
        running = false;
        if (thread != null) { thread.interrupt(); thread = null; }
        synchronized (wakeLock) { wakeLock.notifyAll(); }
    }

    // [FIX-20260927] 原实现用 thread.interrupt() 触发立即采集，但中断会打断进行中的
    // Sh.run/AdbClient 命令流（内部也有 sleep），造成输出错位/被吞，数据"时好时坏"；
    // 且外层 catch 会再补一轮采集形成双跑。改为标志位唤醒，不再中断采集线程。
    public void requestRefresh() {
        synchronized (wakeLock) {
            refreshNow = true;
            wakeLock.notifyAll();
        }
    }

    private void loop() {
        while (running) {
            try {
                long t0 = System.currentTimeMillis();
                collectOnce();
                long cost = System.currentTimeMillis() - t0;
                long sleep = INTERVAL_MS - cost;
                synchronized (wakeLock) {
                    if (refreshNow) { refreshNow = false; continue; }  // 车控后立即补采一轮
                    if (sleep > 0 && running) wakeLock.wait(sleep);
                }
            } catch (InterruptedException e) {
                // 仅 stop() 会中断；直接退出，不再借中断触发采集
                break;
            } catch (Exception e) {
                Logger.warn(TAG, "采集异常: " + e.getMessage());
                try { Thread.sleep(INTERVAL_MS); } catch (InterruptedException ignored) { break; }
            }
        }
        Logger.info(TAG, "仪表盘数据采集线程退出");
    }

    private void collectOnce() {
        DashboardSnapshot snap = new DashboardSnapshot();
        snap.ts = System.currentTimeMillis();
        // [v0.3.34] 每轮开始新融合周期（清空本轮读数，保留上次缓存）
        merger.newRound();

        if (!Sh.isAdbConnected()) {
            snap.adbConnected = false;
            snap.adbUid = Sh.getAdbUid();
            // [v0.3.30] UDS 通道独立于 ADB：ADB 断开时仍采集电池参数
            collectUds(snap);
            // [v0.3.34] 无 logcat 时也应用融合（此时只有 UDS 或缓存）
            applyMerged(snap);
            deliver(snap);
            return;
        }
        snap.adbConnected = true;
        snap.adbUid = Sh.getAdbUid();

        // ── settings list global：一次命令，Java 端解析 �─
        java.util.ArrayList<SignalRow> settingsRows = new java.util.ArrayList<SignalRow>();
        Sh.Result s = Sh.run("settings list global", 10000);
        // [FIX-20260927] 瞬时失败（ADB 抖动/超时）隔 500ms 补读一次，减少整轮空数据
        if (!(s.ok() && s.out != null)) {
            try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            s = Sh.run("settings list global", 10000);
        }
        if (s.ok() && s.out != null) {
            parseSettings(s.out, snap, settingsRows);
            snap.settingsOk = true;
        } else {
            Logger.warn(TAG, "settings list global 失败: " + (s.err == null ? "" : s.err));
            snap.settingsOk = false;
        }

        // ── logcat：核心 TAG 一次性拉取解析 ──
        // [v0.3.11] -b all：从 main/system/events 全部缓冲区历史补读，车辆启动的一次性初始化信号
        // （车门/电量等，常落在 system buffer）即使 App 启动更晚也能取回，不再长期为空（功能7）。
        String tags = join(" ", LOG_TAGS);
        Sh.Result l = Sh.run("logcat -b all -d -v brief -s " + tags, 15000);
        LogcatVehicleSource.Result pr = null;
        if (l.ok() && l.out != null && !l.out.trim().isEmpty()) {
            pr = LogcatVehicleSource.parse(l.out);
            parseLogcat(pr, snap);
            snap.logcatOk = true;
        } else {
            Logger.debug(TAG, "logcat 无输出或失败（缓冲可能已刷掉）");
            snap.logcatOk = false;
        }

        // ── 组装全车信号清单（settings / event / node / TPMS / GPS / 行程，多渠道并列）──
        buildRows(snap, settingsRows, pr);

        // ── UDS 诊断通道：电池深度参数（[v0.3.30]）──
        // 与 ADB 完全独立：即使 ADB 断开，本段仍可采集。
        collectUds(snap);

        // ── [v0.3.34] 多源融合：SOC/电压/电流取最优来源 ──
        applyMerged(snap);

        deliver(snap);
    }

    /**
     * UDS 采集（[v0.3.30] 新增）。
     * <p>纯 TCP 只读通道，不依赖 ADB/root。速率限制 500ms/请求，整轮约 5~6 秒，
     * 因此仅在距上次成功采集超过 {@link #UDS_INTERVAL_MS} 时执行，避免拖慢主循环。</p>
     */
    private void collectUds(DashboardSnapshot snap) {
        long now = System.currentTimeMillis();
        if (now - lastUdsAt < UDS_INTERVAL_MS) {
            // 未到采集周期：沿用上次结果（字段已在 snap 中重置为 -1，这里补齐缓存）
            applyUdsCache(snap);
            return;
        }
        try {
            UdsClient.Battery b = UdsClient.readBattery();
            if (b != null && b.hasAny()) {
                lastUds = b;
                lastUdsAt = now;
                snap.udsOk = true;
                snap.udsTs = now;
            } else {
                snap.udsOk = false;
            }
        } catch (Throwable t) {
            Logger.warn(TAG, "UDS 采集异常: " + t);
            snap.udsOk = false;
        }
        applyUdsCache(snap);
    }

    /** 把缓存的上次 UDS 结果写入快照（保证 UI 不闪回 --） */
    private void applyUdsCache(DashboardSnapshot snap) {
        UdsClient.Battery b = lastUds;
        if (b == null) return;
        // [v0.3.34] UDS 侧 SOC/电压/电流提交给融合器（优先级 30，时间戳=采集时刻）
        // 时间戳用 lastUdsAt 而非当前时间，保证 30s 采集周期内的时效判断正确
        if (b.soc >= 0) {
            merger.submit(new SignalReading("soc", b.soc, "UDS",
                    SignalMerger.PRIO_UDS, lastUdsAt));
        }
        if (b.packVoltage >= 0) {
            merger.submit(new SignalReading("voltage", b.packVoltage, "UDS",
                    SignalMerger.PRIO_UDS, lastUdsAt));
        }
        if (b.current >= 0) {
            merger.submit(new SignalReading("current", b.current, "UDS",
                    SignalMerger.PRIO_UDS, lastUdsAt));
        }

        // SOH 仅 UDS 独有，直接写；深度参数直接写
        snap.soh       = b.soh;
        snap.cellMinV  = b.cellMinV;
        snap.cellMaxV  = b.cellMaxV;
        snap.cellAvgV  = b.cellAvgV;
        snap.cellDeltaV = b.getCellDeltaV();
        snap.cellMinT  = b.cellMinT;
        snap.cellMaxT  = b.cellMaxT;
        snap.cellAvgT  = b.cellAvgT;
        snap.cellDeltaT = b.getCellDeltaT();
        snap.ac12v     = b.ac12v;
        snap.dc12v     = b.dc12v;
    }

    /**
     * [v0.3.34] 应用融合结果到快照：SOC/电压/电流取「UDS 优先 + 时效兜底」。
     * 在每个 deliver 前调用，并写入来源标注供 UI 显示。
     */
    private void applyMerged(DashboardSnapshot snap) {
        long now = System.currentTimeMillis();
        SignalMerger.Merged soc = merger.get("soc", now);
        if (soc != null) {
            snap.batterySoc = Math.round(soc.value);
            snap.socSource = soc.channelLabel();
        }
        SignalMerger.Merged volt = merger.get("voltage", now);
        if (volt != null) {
            snap.voltage = volt.value;
            snap.voltageSource = volt.channelLabel();
        }
        SignalMerger.Merged cur = merger.get("current", now);
        if (cur != null) {
            snap.current = cur.value;
            snap.currentSource = cur.channelLabel();
        }
    }

    /** settings list global 输出 "key=value" 逐行解析（白名单），同时收集 settings 渠道信号行。 */
    private void parseSettings(String text, DashboardSnapshot snap,
                               java.util.ArrayList<SignalRow> settingsRows) {
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || !t.contains("=")) continue;
            int i = t.indexOf('=');
            String key = t.substring(0, i).trim();
            String val = t.substring(i + 1).trim();
            if (val.isEmpty()) continue;

            // 额外关注键：原样留存（不臆测类型），供主界面全量模块展示
            if (EXTRA_KEYS.contains(key)) snap.extra.put(key, val);

            // 数字值才驱动卡片；非数字值（字符串状态）不丢弃，仍在信号清单原样展示
            int iv = Integer.MIN_VALUE;
            try { iv = (int) Math.floor(Double.parseDouble(val)); }
            catch (Exception ignored) { }

            if (iv != Integer.MIN_VALUE) {
                switch (key) {
                    case "strCarAirSwitch":     snap.acSwitch = iv; break;
                    case "strCarAirWind":       snap.fanSpeed = iv; break;
                    case "strCarAirInner":      snap.innerCycle = iv; break;
                    case "strCarFrontDefrost":  snap.frontDefrost = iv; break;
                    case "strCarRearDefrost":   snap.rearDefrost = iv; break;
                    case "strCar1409":          snap.driverTempHalf = iv; break;
                    case "strCar1410":          snap.passengerTempHalf = iv; break;
                    case "strCarVehicleLock":   snap.vehicleLock = iv; break;
                    case "strCarChildLock":     snap.childLock = iv; break;
                    case "strCarWindowForbit":  snap.windowForbit = iv; break;
                    case "strCarMirrorHeart":   snap.mirrorHeat = iv; break;
                    case "strCarPm25":          snap.pm25 = iv; break;
                    // [v0.3.27] 档位兜底：Kanzi 未订阅车身域（event 1110/xml gear 常缺），
                    // settings 现成键 gear_level 可直接读（当前实车=2，P/R/N/D 映射待标定，先 raw 展示）
                    case "gear_level":
                        if (snap.gear == null || snap.gear.isEmpty()) {
                            snap.gear = "raw " + iv + "（待标定）";
                        }
                        break;
                    case "C11_MUSIC":           snap.musicVol = iv; break;
                    case "C11_NAVI":            snap.naviVol = iv; break;
                    case "C11_SPEECH":          snap.speechVol = iv; break;
                    case "C11_CALL":            snap.callVol = iv; break;
                    default: break;
                }
            }

            String[] meta = SETTINGS_META.get(key);
            if (meta != null) {
                String shown = iv != Integer.MIN_VALUE
                        ? formatSettings(meta[2], key, iv) : val;
                settingsRows.add(new SignalRow(
                        meta[0], meta[1], shown, "settings/" + key));
            }
        }
    }

    // ─────────────── 信号清单组装（多渠道并列 + 分组排序）───────────────

    /** 主界面专门展示的额外键：settings dump 中存在，原样收集到 {@link DashboardSnapshot#extra}。 */
    private static final java.util.Set<String> EXTRA_KEYS =
            new java.util.HashSet<String>(java.util.Arrays.asList(
                    "strCarAirStatus", "strCarAntiColdWindMode", "strCarPTCOutTemp",
                    "strCarTrunkState", "strCar1800",
                    "strCarBluetoothStatus", "strCarWifiStatus", "strCarBleState",
                    "strCarSentinelMode", "SPEECH_SPEAK"));

    /** settings 键元数据：{分组, 中文名, 类型(switch/temp/fan/vol/pm)}。 */
    private static final java.util.LinkedHashMap<String, String[]> SETTINGS_META =
            new java.util.LinkedHashMap<String, String[]>();
    static {
        Object[][] m = {
            {"strCarAirSwitch",     "空调", "空调开关", "switch"},
            {"strCarAirWind",       "空调", "空调风量", "fan"},
            {"strCarAirInner",      "空调", "空调循环", "switch"},
            {"strCarFrontDefrost",  "空调", "前除霜",   "switch"},
            {"strCarRearDefrost",   "空调", "后除霜",   "switch"},
            {"strCar1409",          "空调", "左区温度", "temp"},
            {"strCar1410",          "空调", "右区温度", "temp"},
            {"strCarVehicleLock",   "车门/车锁/车窗", "整车锁", "switch"},
            {"strCarChildLock",     "车门/车锁/车窗", "儿童锁", "switch"},
            {"strCarWindowForbit",  "车门/车锁/车窗", "车窗锁", "switch"},
            {"strCarMirrorHeart",   "车门/车锁/车窗", "后视镜加热", "switch"},
            {"strCarPm25",          "系统/能耗", "车内PM2.5", "pm"},
            {"C11_MUSIC",           "系统/能耗", "媒体音量", "vol"},
            {"C11_NAVI",            "系统/能耗", "导航音量", "vol"},
            {"C11_SPEECH",          "系统/能耗", "语音音量", "vol"},
            {"C11_CALL",            "系统/能耗", "通话音量", "vol"},
            // ── v0.3.7 从 Rightware vdex 共享区补全的真机键（含义未标定者用 raw 原样展示，不臆测）──
            {"strCar100006",            "空调", "空调界面", "switch"},
            {"strCarAirStatus",         "空调", "空调状态", "raw"},
            {"strCarAntiColdWindMode",  "空调", "防冷风模式", "switch"},
            {"strCarPTCOutTemp",        "空调", "PTC输出温度", "raw"},
            {"strCarTrunkState",        "车门/车锁/车窗", "后备箱状态", "raw"},
            {"strCarSentinelMode",      "车门/车锁/车窗", "哨兵模式", "switch"},
            {"str_unLock",              "车门/车锁/车窗", "解锁指令", "raw"},
            {"str_unLocked",            "车门/车锁/车窗", "已解锁", "raw"},
            {"strCarSlowChargeLockSts", "充电", "慢充锁状态", "switch"},
            {"str_slowChargeUnLock",    "充电", "慢充解锁", "raw"},
            {"strCarWirelessCharge",    "系统/能耗", "无线充电", "switch"},
            {"strCarSeat",              "系统/能耗", "座椅状态", "raw"},
            {"strCarSeat1216",          "系统/能耗", "座椅状态1216", "raw"},
            {"strCarSeat1520",          "系统/能耗", "座椅状态1520", "raw"},
            {"strCarSeat1521",          "系统/能耗", "座椅状态1521", "raw"},
            {"strCarPageStatus",        "系统/能耗", "页面状态", "raw"},
            {"strCarFace",              "系统/能耗", "Face状态", "raw"},
            {"strCarCalibration",       "系统/能耗", "校准状态", "raw"},
            {"strCar1217",              "系统/能耗", "状态1217", "raw"},
            {"strCar1506",              "系统/能耗", "状态1506", "raw"},
            {"strCar1518",              "系统/能耗", "状态1518", "raw"},
            {"strCar9027",              "系统/能耗", "状态9027", "raw"},
            {"strCarBleState",          "系统/能耗", "蓝牙状态", "raw"},
            {"strCarBluetoothStatus",   "系统/能耗", "蓝牙连接", "raw"},
            {"strCarCCConectSts",       "系统/能耗", "CarPlay连接", "raw"},
            {"strCarWifiStatus",        "系统/能耗", "WiFi状态", "raw"},
            {"strCar4gLevel",           "系统/能耗", "4G等级", "raw"},
            {"strCarEntertainmentDisplay", "系统/能耗", "娱乐屏状态", "raw"},
            {"strShowCarMode",          "系统/能耗", "显示模式", "raw"},
            {"strCarVoiceCustom",       "系统/能耗", "语音自定义", "raw"},
            {"strCarVoiceCustom2115",   "系统/能耗", "语音自定义2115", "raw"},
            {"strCarBackMute",          "系统/能耗", "后排静音", "switch"},
            // ── v0.3.41 离场前只读抓取补全的 settings 键（2026-12-09 上机实测，
            //    语义全部未标定，raw 原样展示，待后续遮镜头/挂挡标定后修正）──
            {"strCar1001",              "系统/能耗", "状态1001", "raw"},
            {"strCar100105",            "系统/能耗", "状态100105", "raw"},
            {"strCar1005",              "系统/能耗", "状态1005", "raw"},
            {"strCar1009",              "系统/能耗", "状态1009", "raw"},
            {"strCar1010",              "系统/能耗", "状态1010", "raw"},
            {"strCar1011",              "系统/能耗", "状态1011", "raw"},
            {"strCar1012",              "系统/能耗", "状态1012", "raw"},
            {"strCar1206",              "系统/能耗", "状态1206", "raw"},
            {"strCar1223",              "系统/能耗", "状态1223", "raw"},
            {"strCar1402",              "系统/能耗", "状态1402", "raw"},
            {"strCar1406",              "系统/能耗", "状态1406", "raw"},
            {"strCar1517",              "系统/能耗", "状态1517", "raw"},
            {"strCar1618",              "系统/能耗", "状态1618", "raw"},
            {"strCar1619",              "系统/能耗", "状态1619", "raw"},
            {"strCar1707",              "系统/能耗", "状态1707", "raw"},
            {"strCar1708",              "系统/能耗", "状态1708", "raw"},
            {"strCar1716",              "系统/能耗", "状态1716", "raw"},
            {"strCar1800",              "系统/能耗", "状态1800", "raw"},
            {"strCar1905",              "系统/能耗", "状态1905", "raw"},
            {"strCar2012",              "系统/能耗", "状态2012", "raw"},
            {"strCar2013",              "系统/能耗", "状态2013", "raw"},
            {"strCar2015",              "系统/能耗", "状态2015", "raw"},
            {"strCar2017",              "系统/能耗", "状态2017", "raw"},
            {"strCar2018",              "系统/能耗", "状态2018", "raw"},
            {"strCar2214",              "系统/能耗", "状态2214", "raw"},
            {"strCar8867",              "系统/能耗", "状态8867", "raw"},
            {"strCar9020",              "系统/能耗", "状态9020", "raw"},
            {"strCar9042",              "系统/能耗", "状态9042", "raw"},
            {"strCarBackMute100104",    "系统/能耗", "后排静音100104", "raw"},
            {"strCarFirst9031",         "系统/能耗", "首次9031", "raw"},
            {"strCarSeat1217",          "系统/能耗", "座椅状态1217", "raw"},
            {"strCarSeat1505",          "系统/能耗", "座椅状态1505", "raw"},
            {"strCarSeat1517",          "系统/能耗", "座椅状态1517", "raw"},
            // [v0.3.27] 档位兜底通道（Kanzi 未订阅时唯一可读来源；值域待实车标定）
            {"gear_level",              "动力/底盘", "档位(settings)", "raw"},
        };
        for (Object[] row : m)
            SETTINGS_META.put((String) row[0],
                    new String[]{(String) row[1], (String) row[2], (String) row[3]});
    }

    /** XML/节点字段 → 分组（未列出的默认归系统/能耗）。 */
    private static String nodeGroup(String field) {
        switch (field) {
            case "speed": case "gear":
                return "动力/底盘";
            case "AirValue": case "AirState": case "Bottom_AC": case "SyncButton":
            case "LeftTempValue": case "RightTempValue":
            case "LeftSeatVentilation": case "RightSeatVentilation":
            case "seatVentAuto": case "optionSeatVentilation": case "optionSeatVentilation02":
                return "空调";
            case "SunRoofProgress": case "carLock": case "carLock_double":
            case "CMSlfDoor": case "CMSrfDoor":
                return "车门/车锁/车窗";
            case "CMSstopLight": case "CMSlTurnLight": case "CMSrTurnLight": case "Close":
                return "灯光";
            default:
                return "系统/能耗";
        }
    }

    /** 清单分组展示顺序（未识别固定在最后）。 */
    private static final String[] GROUP_ORDER = {
        "动力/底盘", "空调", "车门/车锁/车窗", "灯光",
        "系统/能耗", "充电", "胎压", "行程", "定位", "未识别"
    };

    private static int groupIndex(String group) {
        for (int i = 0; i < GROUP_ORDER.length; i++)
            if (GROUP_ORDER[i].equals(group)) return i;
        return GROUP_ORDER.length;
    }

    private static String formatSettings(String kind, String key, int iv) {
        if ("temp".equals(kind))
            return String.format(java.util.Locale.US, "%.1f°C", iv / 2.0);
        if ("fan".equals(kind))  return iv + " 级";
        if ("pm".equals(kind))   return iv + " µg/m³";
        if ("vol".equals(kind) || "raw".equals(kind))  return String.valueOf(iv);
        return iv == 1 ? "开" : "关"; // switch
    }

    /**
     * 把本轮全部渠道的信号汇总为清单行，按 {@link #GROUP_ORDER} 稳定排序。
     * 同组内 settings → event → node → TPMS/GPS/行程，多渠道同名数据全部保留。
     */
    private void buildRows(DashboardSnapshot snap,
                           java.util.ArrayList<SignalRow> settingsRows,
                           LogcatVehicleSource.Result pr) {
        java.util.ArrayList<SignalRow> all = new java.util.ArrayList<SignalRow>();
        all.addAll(settingsRows);

        if (pr != null) {
            for (java.util.Map.Entry<Integer, LogcatVehicleSource.State> e
                    : pr.eventStates.entrySet()) {
                int id = e.getKey();
                String g = LogcatVehicleSource.groupOfEvent(id);
                if (g.isEmpty()) g = "未识别";
                LogcatVehicleSource.State st = e.getValue();
                String v = st.raw;
                String unit = LogcatVehicleSource.unitOfEvent(id);
                if (!unit.isEmpty()) v += " " + unit;
                if (st.meaning != null) v += " (" + st.meaning + ")";
                all.add(new SignalRow(g, st.name, v, "event/" + id));
            }
            for (java.util.Map.Entry<String, LogcatVehicleSource.State> e
                    : pr.xmlStates.entrySet()) {
                String field = e.getKey();
                all.add(new SignalRow(nodeGroup(field), e.getValue().name,
                        e.getValue().raw, "node/" + field));
            }
            for (java.util.Map.Entry<Integer, LogcatVehicleSource.State> e
                    : pr.tireStates.entrySet()) {
                all.add(new SignalRow("胎压", e.getValue().name,
                        e.getValue().meaning, "TPMS/" + e.getKey()));
            }
            if (pr.gps.count > 0)
                all.add(new SignalRow("定位", "GPS", pr.gps.meaning, "LocationDataC23"));
            if (pr.gearByMonitor.count > 0)
                all.add(new SignalRow("动力/底盘", "档位(GearMonitor)",
                        pr.gearByMonitor.raw, "GearMonitorService/AIDL"));
            if (!pr.tripMile.isEmpty()) {
                all.add(new SignalRow("行程", "自启动里程", pr.tripMile + " km",
                        "EnergyDataBinder/EV_MILE"));
                all.add(new SignalRow("行程", "自启动时间", pr.tripTime + " min",
                        "EnergyDataBinder/EV_TIME"));
                all.add(new SignalRow("行程", "平均能耗", pr.tripConsume + " kWh/100km",
                        "EnergyDataBinder/CONSUME"));
            }
        }

        java.util.Collections.sort(all, new java.util.Comparator<SignalRow>() {
            @Override public int compare(SignalRow a, SignalRow b) {
                int ga = groupIndex(a.group), gb = groupIndex(b.group);
                return ga < gb ? -1 : (ga > gb ? 1 : 0);
            }
        });
        snap.rows.addAll(all);
        Logger.info(TAG, "信号清单组装 " + all.size() + " 行");
    }

    /** 把 LogcatVehicleSource 解析结果映射进快照 */
    private void parseLogcat(LogcatVehicleSource.Result r, DashboardSnapshot snap) {
        snap.batterySoc = intOf(xml(r, "figure"), intOf(event(r, 3162), -1), -1);
        snap.voltage = floatOf(event(r, 3130), -1);
        snap.current = floatOf(event(r, 3131), -1);
        // [v0.3.34] 提交 logcat 通道读数（优先级 20）
        long now = System.currentTimeMillis();
        if (snap.batterySoc >= 0) {
            merger.submit(new SignalReading("soc", snap.batterySoc, "logcat",
                    SignalMerger.PRIO_LOGCAT, now));
        }
        if (snap.voltage >= 0) {
            merger.submit(new SignalReading("voltage", snap.voltage, "logcat",
                    SignalMerger.PRIO_LOGCAT, now));
        }
        if (snap.current >= 0) {
            merger.submit(new SignalReading("current", snap.current, "logcat",
                    SignalMerger.PRIO_LOGCAT, now));
        }
        // [v0.3.17] 车速取权威 ESCI_VEHICLESPEED(11166)，XML speed 兜底；
        // 1108 实为油门踏板位置（实车日志实测），不再兜底车速
        snap.speedKmh = intOf(event(r, 11166), intOf(xml(r, "speed"), -1), -1);
        snap.outsideTemp = intOf(event(r, 33110), -1);

        String g = xml(r, "gear");
        if (g.isEmpty()) g = meaningOf(r, 1110);
        if (g.isEmpty() && r.gearByMonitor.count > 0) g = r.gearByMonitor.raw;
        if (!g.isEmpty()) snap.gear = g;

        snap.rangeStd = intOf(xml(r, "rangeStandard"), -1);
        snap.rangeDyn = intOf(xml(r, "rangeDynamic"), -1);

        if (!r.tireStates.isEmpty()) {
            for (int pos = 0; pos < 4; pos++) {
                LogcatVehicleSource.State st = r.tireStates.get(pos);
                if (st == null) continue;
                try {
                    snap.tirePressKpa[pos] = (float) Math.floor(Double.parseDouble(st.raw));
                } catch (Exception ignored) {}
                // meaning 形如 "2.31bar 24°C"，提取温度
                if (st.meaning != null) {
                    java.util.regex.Matcher mm = TEMP_RE.matcher(st.meaning);
                    if (mm.find()) {
                        try { snap.tireTempC[pos] = (float) Math.floor(Double.parseDouble(mm.group(1))); }
                        catch (Exception ignored) {}
                    }
                }
            }
        }

        snap.doorStates[0] = intOf(event(r, 9123), -1); // 左前
        snap.doorStates[1] = intOf(event(r, 9124), -1); // 右前
        snap.doorStates[2] = intOf(event(r, 9125), -1); // 左后
        snap.doorStates[3] = intOf(event(r, 9126), -1); // 右后
        snap.doorStates[4] = intOf(event(r, 9127), -1); // 后备箱
        snap.doorStates[5] = intOf(event(r, 9128), -1); // 前机盖

        // 四车窗开度%（顺序 左前 右前 左后 右后）
        // [FIX-20261019] 按实测修正映射：21180=左前(主驾)、21181=右前(副驾)
        // （下发「副驾车窗 30%」车机回报 21181=30，用户确认右前车窗动作）。
        snap.windowPct[0] = intOf(event(r, 21180), -1);
        snap.windowPct[1] = intOf(event(r, 21181), -1);
        snap.windowPct[2] = intOf(event(r, 21183), -1);
        snap.windowPct[3] = intOf(event(r, 21182), -1);
    }

    private static String xml(LogcatVehicleSource.Result r, String field) {
        LogcatVehicleSource.State s = r.xmlStates.get(field);
        return s == null || s.raw == null ? "" : s.raw;
    }
    private static String event(LogcatVehicleSource.Result r, int id) {
        LogcatVehicleSource.State s = r.eventStates.get(id);
        return s == null || s.raw == null ? "" : s.raw;
    }
    private static String meaningOf(LogcatVehicleSource.Result r, int id) {
        LogcatVehicleSource.State s = r.eventStates.get(id);
        return s == null || s.meaning == null ? "" : s.meaning;
    }
    private static int intOf(String raw, int dft) {
        if (raw == null || raw.isEmpty()) return dft;
        try { return (int) Math.floor(Double.parseDouble(raw.trim())); } catch (Exception e) { return dft; }
    }
    private static int intOf(String raw, int secondary, int dft) {
        int a = intOf(raw, dft);
        if (a != dft) return a;
        return secondary;
    }
    private static float floatOf(String raw, float dft) {
        if (raw == null || raw.isEmpty()) return dft;
        try { return (float) Double.parseDouble(raw.trim()); } catch (Exception e) { return dft; }
    }

    private static String join(String sep, String[] arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(sep);
            sb.append(arr[i]);
        }
        return sb.toString();
    }

    private void deliver(final DashboardSnapshot snap) {
        if (mainHandler != null && callback != null) {
            mainHandler.post(() -> callback.onSnapshot(snap));
        }
    }
}
