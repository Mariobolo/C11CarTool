package com.c11.cartool.api;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 空调 ON 的风量决策策略（纯 Java）。底座 ac.power 只写电源开关，风量为0时不足以出风；
 * ac.fan 单独写1..7档且不自动开电源。因此 ON 先读取当前风量：>0 只开电源；=0 需在电源
 * 回读证实后补写一个非零档。优先上次成功记忆的非零档，首次保守默认1档。读取失败/越界时
 * fail-closed 不写。
 */
public final class AcPowerPolicy {
    public static final int DEFAULT_FAN = 1;
    public static final int MIN_FAN = 1;
    public static final int MAX_FAN = 7;
    private static final Pattern WIND = Pattern.compile("\"strCarAirWind\"\\s*:\\s*\"?(-?\\d+)");
    private static final Pattern FAN_PATH = Pattern.compile("[?&]cmd=ac\\.fan&speed=(\\d+)(?:&|$)");

    private AcPowerPolicy() { }

    public static boolean validFan(int fan) { return fan >= MIN_FAN && fan <= MAX_FAN; }

    /** 0/缺失/异常回退0；调用方用 targetFan(saved)。 */
    public static int storedFan(int raw) { return validFan(raw) ? raw : 0; }

    public static int targetFan(int saved) { return validFan(saved) ? saved : DEFAULT_FAN; }

    /** 当前风量为0才需要补写；1..7已有气流只需电源；其它值未知，不写。 */
    public static boolean needsFanWrite(int currentWind) { return currentWind == 0; }

    /** 仅当读取到合法0..7时返回true。 */
    public static boolean knownWind(int currentWind) { return currentWind >= 0 && currentWind <= MAX_FAN; }

    /** 从 /api/state?source=settings 的 JSON 中解析 strCarAirWind；缺失/非法返回-1。 */
    public static int parseWindFromSettingsJson(String body) {
        if (body == null) return -1;
        Matcher m = WIND.matcher(body);
        if (!m.find()) return -1;
        try {
            int v = Integer.parseInt(m.group(1));
            return knownWind(v) ? v : -1;
        } catch (Throwable t) { return -1; }
    }

    /** 从已确认成功的 ac.fan 请求路径解析档位；非该命令或越界返回-1。 */
    public static int fanSpeedFromControlPath(String path) {
        if (path == null) return -1;
        Matcher m = FAN_PATH.matcher(path);
        if (!m.find()) return -1;
        try {
            int v = Integer.parseInt(m.group(1));
            return validFan(v) ? v : -1;
        } catch (Throwable t) { return -1; }
    }
}
