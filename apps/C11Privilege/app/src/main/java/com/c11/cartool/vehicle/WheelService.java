package com.c11.cartool.vehicle;

import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * 方控接管服务（[v0.2.0]）—— 底座统一提供，应用只消费。
 *
 * <h2>核心设计：三种接管模式</h2>
 * <ol>
 *   <li><b>PASS（对接原车）</b>：只旁听，不干预原厂逻辑。
 *       适合"想知道按了什么"但不想改变行为的场景。</li>
 *   <li><b>FORWARD（拦截转发）</b>：按键转发给指定 App。
 *       原厂仍会响应，但我们额外做一层。</li>
 *   <li><b>CUSTOM（自定义动作）</b>：按键执行自定义操作
 *       （唤起 App / 车控 / 媒体控制），原厂响应被抑制。</li>
 * </ol>
 *
 * <h2>12 个方向盘按键（WHEEL 服务 4353/20737/18176）</h2>
 * <pre>
 *   4105 音量滚轮    4112 音乐键     4114 语音键
 *   4115 自定义      4116 自动泊车   4118 静音
 *   4119 低速提示    4120 车辆解锁   4128 后视镜
 *   4129 静音精简    4130 息屏       4131 360环视
 * </pre>
 *
 * <h2>为什么放底座</h2>
 * <p>方控接管需要订阅 SOME/IP，而订阅需要 root 环境。
 * 应用各自做会造成大量重复；放底座统一编排，
 * 应用只需要"注册一个映射规则"。</p>
 */
public final class WheelService {

    private static final String TAG = "WheelSvc";

    // ── 12 个按键事件 ──
    public static final int EVT_VOLUME_WHEEL   = 4105;
    public static final int EVT_MUSIC          = 4112;
    public static final int EVT_SPEECH         = 4114;
    public static final int EVT_CUSTOM_BUTTON  = 4115;
    public static final int EVT_AUTO_PARKING   = 4116;
    public static final int EVT_MUTE           = 4118;
    public static final int EVT_LOW_SPEED      = 4119;
    public static final int EVT_UNLOCK         = 4120;
    public static final int EVT_REAR_MIRROR    = 4128;
    public static final int EVT_MUTE_LITE      = 4129;
    public static final int EVT_SCREEN_OFF     = 4130;
    public static final int EVT_VIEW_360       = 4131;

    /** 全部按键 */
    public static final int[] ALL_KEYS = {
            EVT_VOLUME_WHEEL, EVT_MUSIC, EVT_SPEECH, EVT_CUSTOM_BUTTON,
            EVT_AUTO_PARKING, EVT_MUTE, EVT_LOW_SPEED, EVT_UNLOCK,
            EVT_REAR_MIRROR, EVT_MUTE_LITE, EVT_SCREEN_OFF, EVT_VIEW_360
    };

    /** 按键中文名（供应用显示） */
    public static String keyName(int evt) {
        switch (evt) {
            case EVT_VOLUME_WHEEL:  return "音量滚轮";
            case EVT_MUSIC:         return "音乐键";
            case EVT_SPEECH:        return "语音键";
            case EVT_CUSTOM_BUTTON: return "自定义键";
            case EVT_AUTO_PARKING:  return "自动泊车";
            case EVT_MUTE:          return "静音";
            case EVT_LOW_SPEED:     return "低速提示音";
            case EVT_UNLOCK:        return "车辆解锁";
            case EVT_REAR_MIRROR:   return "后视镜";
            case EVT_MUTE_LITE:     return "静音(精简)";
            case EVT_SCREEN_OFF:    return "息屏";
            case EVT_VIEW_360:      return "360环视";
            default:                return "未知(" + evt + ")";
        }
    }

    // ── 接管模式 ──
    public static final String MODE_PASS    = "pass";
    public static final String MODE_FORWARD = "forward";
    public static final String MODE_CUSTOM  = "custom";

    /** 当前模式 */
    private static volatile String mode = MODE_PASS;
    /** 转发目标包名（FORWARD 模式用） */
    private static volatile String forwardTarget = "";
    /** 按键 → 动作映射（CUSTOM 模式用）：eventId → 动作描述 */
    private static final java.util.Map<Integer, String> keyActions =
            new java.util.concurrent.ConcurrentHashMap<>();

    private WheelService() { }

    public static String mode() { return mode; }
    public static String forwardTarget() { return forwardTarget; }

    /** 设置接管模式。 */
    public static boolean setMode(String m) {
        if (!MODE_PASS.equals(m) && !MODE_FORWARD.equals(m) && !MODE_CUSTOM.equals(m)) {
            return false;
        }
        mode = m;
        Log.i(TAG, "接管模式 -> " + m);
        return true;
    }

    /** 设置转发目标（FORWARD 模式）。 */
    public static void setForwardTarget(String pkg) {
        forwardTarget = pkg == null ? "" : pkg;
        Log.i(TAG, "转发目标 -> " + forwardTarget);
    }

    /** 注册按键动作（CUSTOM 模式）：eventId → "action:参数"。 */
    public static boolean setKeyAction(int evt, String action) {
        if (action == null || action.isEmpty()) {
            keyActions.remove(evt);
            return true;
        }
        String a = action.trim();
        if (!isAllowedAction(a)) {
            Log.w(TAG, "拒绝按键动作（不在白名单）: " + a);
            return false;
        }
        keyActions.put(evt, a);
        Log.i(TAG, "按键 " + keyName(evt) + " -> " + a);
        return true;
    }

    /**
     * [2026-12-20 A-07] 方控自定义动作白名单：
     * launch:仅包名；media:仅标准媒体键名；
     * exec:仅允许 input keyevent 3/4/223/224（桌面/返回/息屏/亮屏，Media 预设）；
     * publish（SOME/IP 任意发布）已随 /api/someip 下线，拒绝。
     */
    public static boolean isAllowedAction(String action) {
        if (action == null || action.trim().isEmpty()) return true;
        String a = action.trim();
        int c = a.indexOf(':');
        String cmd = c > 0 ? a.substring(0, c) : a;
        String arg = c > 0 ? a.substring(c + 1).trim() : "";
        switch (cmd) {
            case "launch": return arg.matches("[A-Za-z0-9_.]+");
            case "media": return arg.matches("play|pause|playpause|next|prev|stop");
            case "exec": return arg.matches("input keyevent (3|4|223|224)");
            default: return false;
        }
    }

    /** 清除所有映射。 */
    public static void clearActions() {
        keyActions.clear();
    }

    /** 当前映射表（供查询）。 */
    public static java.util.Map<Integer, String> actions() {
        return new java.util.LinkedHashMap<>(keyActions);
    }

    /**
     * 处理一次按键事件（由订阅回调调用或应用上报）。
     *
     * @param evt 按键 eventId
     * @return 处理结果描述
     */
    public static String handle(int evt) {
        String name = keyName(evt);
        if (MODE_PASS.equals(mode)) {
            return "PASS:" + name + "（不干预原厂）";
        }
        if (MODE_FORWARD.equals(mode)) {
            if (forwardTarget.isEmpty()) {
                return "FORWARD:未设置目标包名";
            }
            boolean ok = launchApp(forwardTarget);
            return "FORWARD:" + name + " -> " + forwardTarget + (ok ? " ✅" : " ❌");
        }
        // CUSTOM
        String action = keyActions.get(evt);
        if (action == null || action.isEmpty()) {
            return "CUSTOM:" + name + "（未映射动作）";
        }
        return "CUSTOM:" + name + " -> " + executeAction(action);
    }

    /** 执行动作字符串。 */
    private static String executeAction(String action) {
        try {
            if (!isAllowedAction(action)) return "动作被策略拒绝（2026-12-20 白名单）";
            int c = action.indexOf(':');
            String cmd = c > 0 ? action.substring(0, c) : action;
            String arg = c > 0 ? action.substring(c + 1) : "";

            switch (cmd) {
                case "launch":
                    return launchApp(arg) ? "唤起 " + arg : "唤起失败 " + arg;
                case "media":
                    return mediaKey(arg);
                case "publish":
                    return "publish 动作已随 /api/someip 下线";
                case "exec":
                    return com.c11.cartool.Sh.run(arg, 20000).out;
                default:
                    return "未知动作 " + cmd;
            }
        } catch (Throwable t) {
            return "动作异常: " + t;
        }
    }

    /** 唤起 App（用底座命令泵，不需要应用自己权限）。 */
    private static boolean launchApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (!pkg.matches("[A-Za-z0-9_.]+")) {
            Log.w(TAG, "拒绝非法转发目标包名");
            return false;
        }
        try {
            com.c11.cartool.Sh.Result r = com.c11.cartool.Sh.run(
                    "monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1", 15000);
            return r.exit == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 发送标准媒体键（走安卓系统媒体控制）。 */
    private static String mediaKey(String which) {
        int code;
        switch (which) {
            case "play":     code = 126; break;
            case "pause":    code = 127; break;
            case "playpause":code = 85;  break;
            case "next":     code = 87;  break;
            case "prev":     code = 88;  break;
            case "stop":     code = 86;  break;
            default:         code = 85;  break;
        }
        try {
            com.c11.cartool.Sh.Result r = com.c11.cartool.Sh.run(
                    "input keyevent " + code, 8000);
            return "媒体键 " + code + " exit=" + r.exit;
        } catch (Throwable t) {
            return "媒体键失败: " + t;
        }
    }

    /** 状态 JSON。 */
    public static String toJson() {
        StringBuilder sb = new StringBuilder("{\"success\":true");
        sb.append(",\"mode\":\"").append(mode).append("\"");
        sb.append(",\"forwardTarget\":\"").append(esc(forwardTarget)).append("\"");

        sb.append(",\"keys\":[");
        for (int i = 0; i < ALL_KEYS.length; i++) {
            if (i > 0) sb.append(",");
            int k = ALL_KEYS[i];
            sb.append("{\"evt\":").append(k)
              .append(",\"name\":\"").append(keyName(k)).append("\"");
            String a = keyActions.get(k);
            if (a != null) sb.append(",\"action\":\"").append(esc(a)).append("\"");
            sb.append("}");
        }
        sb.append("]");
        sb.append(",\"modes\":[\"pass\",\"forward\",\"custom\"]");
        sb.append("}");
        return sb.toString();
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\"", "\\\"");
    }
}
