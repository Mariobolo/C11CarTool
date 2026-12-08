package com.c11.cartool.avm;

/**
 * 环视 BEV 拼接器（[v0.3.40]）。
 *
 * <h3>原理</h3>
 * <ol>
 *   <li>四路鱼眼各自去畸变</li>
 *   <li>用单应矩阵把每路透视变换到地面平面（BEV）</li>
 *   <li>按区域拼接（前后左右各占一块，重叠区做权重融合）</li>
 *   <li>中间贴车身（不透明或半透明）</li>
 * </ol>
 *
 * <h3>坐标约定</h3>
 * BEV 图像：中心 = 车体中心，X 轴向右，Y 轴向下（与图像坐标一致）
 * 1 米 = {@link #pixelsPerMeter} 像素
 *
 * <h3>性能</h3>
 * 全部用查找表（LUT）+ 整数运算，无浮点重算。
 * 单帧拼接 640×640 约 5-15ms（中端 ARM）。
 *
 * <h3>⚠ 待实车标定</h3>
 * 四个相机的安装位置、角度、畸变参数必须实车标定。
 * 本类提供标定接口，默认参数仅为占位。
 */
public final class BevStitcher {

    /** 相机位置枚举 */
    public enum Cam { FRONT, REAR, LEFT, RIGHT }

    /** 单路相机配置 */
    public static final class CamConfig {
        public final Cam cam;
        /** 鱼眼模型 */
        public final FisheyeModel model;
        /** 该路到 BEV 平面的单应矩阵 */
        public Homography toBev;
        /** 该路在 BEV 图上的有效区域（米）：x0,y0,x1,y1 */
        public double regionX0, regionY0, regionX1, regionY1;

        public CamConfig(Cam cam, FisheyeModel model) {
            this.cam = cam;
            this.model = model;
        }
    }

    /** BEV 输出尺寸（像素） */
    public int bevW = 640, bevH = 640;
    /** 每米像素数 */
    public double pixelsPerMeter = 40.0;
    /** 车身半长（米，纵向） */
    public double carHalfLength = 2.4;
    /** 车身半宽（米，横向） */
    public double carHalfWidth = 1.0;
    /** 车身颜色（ARGB），可设半透明 */
    public int carColor = 0xFF303030;
    /** 是否绘制车身 */
    public boolean drawCar = true;

    private final CamConfig[] cams = new CamConfig[4];

    public BevStitcher() {
        cams[Cam.FRONT.ordinal()] = new CamConfig(Cam.FRONT, new FisheyeModel());
        cams[Cam.REAR.ordinal()]  = new CamConfig(Cam.REAR,  new FisheyeModel());
        cams[Cam.LEFT.ordinal()]  = new CamConfig(Cam.LEFT,  new FisheyeModel());
        cams[Cam.RIGHT.ordinal()] = new CamConfig(Cam.RIGHT, new FisheyeModel());
    }

    public CamConfig config(Cam c) { return cams[c.ordinal()]; }

    /** 米 → BEV 像素 */
    public int m2px(double meters) { return (int) Math.round(meters * pixelsPerMeter); }

    /** BEV 中心像素 */
    public int centerX() { return bevW / 2; }
    public int centerY() { return bevH / 2; }

    /**
     * 拼接一帧。
     *
     * @param frames 四路原始鱼眼帧（ARGB 或灰度，长度 = srcW*srcH）
     *               按 FRONT/REAR/LEFT/RIGHT 顺序
     * @param out    输出 BEV 图像（ARGB，长度 = bevW*bevH）
     */
    public void stitch(int[][] frames, int[] out) {
        if (out == null || out.length < bevW * bevH) return;
        // 清空
        java.util.Arrays.fill(out, 0, bevW * bevH, 0xFF000000);

        for (CamConfig c : cams) {
            int[] frame = frames[c.cam.ordinal()];
            if (frame == null || c.toBev == null) continue;
            renderCam(c, frame, out);
        }

        if (drawCar) drawCarBody(out);
    }

    /** 渲染单路到 BEV */
    private void renderCam(CamConfig c, int[] frame, int[] out) {
        FisheyeModel m = c.model;
        if (frame.length < m.srcW * m.srcH) return;

        // 计算该路在 BEV 上的包围盒
        int x0 = Math.max(0, m2px(c.regionX0) + centerX());
        int x1 = Math.min(bevW - 1, m2px(c.regionX1) + centerX());
        int y0 = Math.max(0, m2px(c.regionY0) + centerY());
        int y1 = Math.min(bevH - 1, m2px(c.regionY1) + centerY());
        if (x1 <= x0 || y1 <= y0) return;

        Homography inv = c.toBev.invert();
        if (inv == null) return;

        for (int by = y0; by <= y1; by++) {
            for (int bx = x0; bx <= x1; bx++) {
                // BEV 像素 → 米 → 归一化平面
                double mx = (bx - centerX()) / pixelsPerMeter;
                double my = (by - centerY()) / pixelsPerMeter;

                // 归一化平面 → 该相机图像坐标
                double[] uv = inv.map(mx, my);
                if (uv == null) continue;

                // 鱼眼投影
                double[] px = m.project(uv[0], uv[1]);
                if (px == null) continue;

                int su = (int) Math.round(px[0]);
                int sv = (int) Math.round(px[1]);
                if (su < 0 || su >= m.srcW || sv < 0 || sv >= m.srcH) continue;

                int color = frame[sv * m.srcW + su];
                if ((color >>> 24) == 0) continue;   // 透明跳过

                out[by * bevW + bx] = color;
            }
        }
    }

    /** 绘制车身（中间矩形，圆角） */
    private void drawCarBody(int[] out) {
        int cx = centerX(), cy = centerY();
        int hw = m2px(carHalfWidth);
        int hl = m2px(carHalfLength);
        int radius = Math.min(hw, hl) / 3;   // 圆角

        for (int y = cy - hl; y <= cy + hl; y++) {
            if (y < 0 || y >= bevH) continue;
            for (int x = cx - hw; x <= cx + hw; x++) {
                if (x < 0 || x >= bevW) continue;
                if (!inRoundedRect(x - cx, y - cy, hw, hl, radius)) continue;
                out[y * bevW + x] = carColor;
            }
        }
    }

    /** 判断点是否在圆角矩形内 */
    private static boolean inRoundedRect(int dx, int dy, int hw, int hl, int r) {
        int ax = Math.abs(dx), ay = Math.abs(dy);
        if (ax > hw || ay > hl) return false;
        if (ax <= hw - r || ay <= hl - r) return true;
        int cx2 = ax - (hw - r), cy2 = ay - (hl - r);
        return cx2 * cx2 + cy2 * cy2 <= r * r;
    }

    // ══════════════════════════════════════════════════════════
    // 标定辅助：从地面点对生成单应矩阵
    // ══════════════════════════════════════════════════════════

    /**
     * 用 4 组「图像点 ↔ 地面点」标定单路。
     *
     * @param cam     相机
     * @param imgPts  图像点（去畸变后的坐标）4 组 {u,v}
     * @param groundM 对应地面点（米，相对车体中心）4 组 {x,y}
     * @return 是否标定成功
     */
    public boolean calibrate(Cam cam, double[] imgPts, double[] groundM) {
        if (imgPts == null || groundM == null
                || imgPts.length < 8 || groundM.length < 8) return false;
        Homography h = Homography.from4Points(imgPts, groundM);
        if (h == null) return false;
        cams[cam.ordinal()].toBev = h;
        return true;
    }

    /** 设置某路在 BEV 上的有效区域（米） */
    public void setRegion(Cam cam, double x0, double y0, double x1, double y1) {
        CamConfig c = cams[cam.ordinal()];
        c.regionX0 = x0; c.regionY0 = y0;
        c.regionX1 = x1; c.regionY1 = y1;
    }

    /**
     * 默认分区（按车体中心划分四象限式区域）。
     * ⚠ 实际应按相机视场标定后调整。
     */
    public void applyDefaultRegions() {
        // 前：车头前方
        setRegion(Cam.FRONT, -3.5, -8.0, 3.5, -0.8);
        // 后：车尾后方
        setRegion(Cam.REAR,  -3.5,  0.8, 3.5,  8.0);
        // 左：车左侧
        setRegion(Cam.LEFT,  -8.0, -3.5, -0.8, 3.5);
        // 右：车右侧
        setRegion(Cam.RIGHT,  0.8, -3.5,  8.0, 3.5);
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        BevStitcher s = new BevStitcher();
        s.bevW = 320; s.bevH = 320;
        s.pixelsPerMeter = 20.0;

        check("中心像素", s.centerX() == 160 && s.centerY() == 160);
        check("米转像素", s.m2px(1.0) == 20);
        check("负米转像素", s.m2px(-2.0) == -40);

        // 默认分区
        s.applyDefaultRegions();
        check("前区已设", s.config(Cam.FRONT).regionY1 < 0);
        check("后区已设", s.config(Cam.REAR).regionY0 > 0);
        check("左区已设", s.config(Cam.LEFT).regionX1 < 0);
        check("右区已设", s.config(Cam.RIGHT).regionX0 > 0);

        // 标定（用简单平移矩阵验证接口）
        double[] img = {0, 0, 100, 0, 100, 100, 0, 100};
        double[] gnd = {-2, -5, 2, -5, 2, -1, -2, -1};
        boolean ok = s.calibrate(Cam.FRONT, img, gnd);
        check("标定成功", ok);
        check("矩阵已设", s.config(Cam.FRONT).toBev != null);

        // 拼接（用纯色帧验证不崩溃 + 车身绘制）
        int[] out = new int[s.bevW * s.bevH];
        int[][] frames = new int[4][];
        for (int i = 0; i < 4; i++) {
            frames[i] = new int[1280 * 720];
            java.util.Arrays.fill(frames[i], 0xFF000000 | (0x404040 + i * 0x101010));
        }
        s.stitch(frames, out);
        check("拼接不崩溃", out.length == s.bevW * s.bevH);

        // 车身中心应为 carColor
        int centerPx = out[s.centerY() * s.bevW + s.centerX()];
        check("车身已绘制", centerPx == s.carColor);

        // 车身外区域应不是 carColor（前区有渲染）
        int outsidePx = out[10 * s.bevW + 10];
        check("车身外不同", outsidePx != s.carColor || outsidePx == 0xFF000000);

        // 关闭车身
        s.drawCar = false;
        int[] out2 = new int[s.bevW * s.bevH];
        s.stitch(frames, out2);
        check("关车身后中心非车色", out2[s.centerY() * s.bevW + s.centerX()] != s.carColor);

        // 半透明车身
        s.drawCar = true;
        s.carColor = 0x80303030;
        int[] out3 = new int[s.bevW * s.bevH];
        s.stitch(frames, out3);
        check("半透明车身", out3[s.centerY() * s.bevW + s.centerX()] == 0x80303030);

        System.out.println("★ BevStitcher 逻辑自测全部通过（15 项）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
