package com.c11.cartool.dashboard;

/**
 * 双屏地图协作模式的可挖洞几何与双条件门控（纯 Java，2027-01-02 A15）。
 *
 * <p>安全原则：只有同时满足“1004/1005 让位已确认”与“原厂高德双屏直达经 dumpsys 验证”
 * 才允许 overlay 在右侧地图矩形挖洞透明；任何一项未确认都保持不透明并给出失败原因，
 * 避免“地图没上屏却透明露出黑洞/原车仪表”。本类不执行 am start、不发 SOME/IP。</p>
 */
final class MapCutoutPolicy {
    static final int MODE_NONE = 0;
    /** 原厂高德第二屏正常 720×720 右侧地图方块（1920×720 仪表屏 → [1200,0][1920,720]）。 */
    static final int MODE_RIGHT_720 = 1;
    /** platform35 参考几何 560×480，贴右上（1920×720 → [1360,0][1920,480]）。 */
    static final int MODE_RIGHT_560x480 = 2;
    static final int MIN_SIDE = 64;

    private MapCutoutPolicy() { }

    /**
     * 计算右侧地图矩形 [left,top,right,bottom]（物理像素）；非法/不支持模式返回空数组。
     */
    static int[] cutoutFor(int mode, int screenW, int screenH) {
        if (screenW < MIN_SIDE || screenH < MIN_SIDE) return new int[0];
        int w, h;
        if (mode == MODE_RIGHT_720) {
            w = 720; h = 720;
        } else if (mode == MODE_RIGHT_560x480) {
            w = 560; h = 480;
        } else {
            return new int[0];
        }
        if (w > screenW || h > screenH) return new int[0];
        int left = screenW - w; // TOP_END：贴右上，与 GlobalData.Screen3.windowX/Y + gravity 一致
        return new int[]{left, 0, left + w, h};
    }

    /** 校验矩形：非空、left/top/right/bottom 合法、宽高≥64 且不超屏。非法返回 false。 */
    static boolean isValidRect(int[] r, int screenW, int screenH) {
        if (r == null || r.length != 4) return false;
        int l = r[0], t = r[1], rr = r[2], b = r[3];
        if (l < 0 || t < 0 || rr > screenW || b > screenH || rr <= l || b <= t) return false;
        return (rr - l) >= MIN_SIDE && (b - t) >= MIN_SIDE;
    }

    /** 窄转宽：浮层是否允许在 cutout 处透明。必须让位确认 + 地图直达验证，两者缺一不可。 */
    static boolean canReveal(boolean yieldConfirmed, boolean directVerified, int[] cutout, int screenW, int screenH) {
        return yieldConfirmed && directVerified && isValidRect(cutout, screenW, screenH);
    }

    /** 失败原因（用于状态/日志，不泄露内部细节）。 */
    static String fallbackReason(boolean yieldConfirmed, boolean directVerified, int[] cutout, int screenW, int screenH) {
        if (!yieldConfirmed) return "YIELD_NOT_CONFIRMED";
        if (!directVerified) return "MAP_NOT_VERIFIED";
        if (!isValidRect(cutout, screenW, screenH)) return "NO_CUTOUT";
        return "OK";
    }

}
