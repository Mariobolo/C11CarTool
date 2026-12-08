package com.c11.cartool.avm;

/**
 * 鱼眼相机模型与去畸变（[v0.3.40]）。
 *
 * <h3>模型选择</h3>
 * 车载鱼眼通常用 <b>Kannala-Brandt 等距模型</b>（也称 OpenCV fisheye 模型）：
 * <pre>
 *   θ = atan(r)           // 入射角
 *   θd = θ(1 + k1θ² + k2θ⁴ + k3θ⁶ + k4θ⁸)   // 畸变后角度
 *   u = fx·θd·cos(φ) + cx
 *   v = fy·θd·sin(φ) + cy
 * </pre>
 * 其中 r = sqrt(x² + y²)（归一化平面），φ = atan2(y, x)。
 *
 * <h3>去畸变方式</h3>
 * 采用<b>反向映射</b>：遍历目标（去畸变后）图像每个像素，
 * 用正向模型算出它在原始鱼眼图中的位置，再双线性采样。
 * 这样不会产生空洞。
 *
 * <h3>标定参数</h3>
 * 所有参数需实车标定。默认值仅为占位，标记 {@code ⚠}。
 * 纯 Java，无 Android 依赖，可 PC 自测。
 */
public final class FisheyeModel {

    /** 焦距 fx（像素） ⚠ 待标定 */
    public double fx = 300.0;
    /** 焦距 fy（像素） ⚠ 待标定 */
    public double fy = 300.0;
    /** 主点 cx ⚠ 待标定 */
    public double cx = 640.0;
    /** 主点 cy ⚠ 待标定 */
    public double cy = 360.0;
    /** 畸变系数 k1..k4 ⚠ 待标定 */
    public double k1 = 0.0, k2 = 0.0, k3 = 0.0, k4 = 0.0;

    /** 原始图像尺寸 */
    public int srcW = 1280, srcH = 720;

    public FisheyeModel() { }

    public FisheyeModel(double fx, double fy, double cx, double cy,
                        double k1, double k2, double k3, double k4,
                        int srcW, int srcH) {
        this.fx = fx; this.fy = fy; this.cx = cx; this.cy = cy;
        this.k1 = k1; this.k2 = k2; this.k3 = k3; this.k4 = k4;
        this.srcW = srcW; this.srcH = srcH;
    }

    /**
     * 正向模型：3D 点（归一化平面 x,y）→ 鱼眼图像像素坐标。
     *
     * @param x 归一化 x（X/Z）
     * @param y 归一化 y（Y/Z）
     * @return {u, v} 像素坐标；点不可见返回 null
     */
    public double[] project(double x, double y) {
        double r = Math.sqrt(x * x + y * y);
        if (r < 1e-12) return new double[]{cx, cy};

        double theta = Math.atan(r);
        double t2 = theta * theta;
        double thetaD = theta * (1 + k1 * t2 + k2 * t2 * t2
                + k3 * t2 * t2 * t2 + k4 * t2 * t2 * t2 * t2);

        // 方向单位向量
        double cosPhi = x / r;
        double sinPhi = y / r;

        double u = fx * thetaD * cosPhi + cx;
        double v = fy * thetaD * sinPhi + cy;
        return new double[]{u, v};
    }

    /**
     * 反向模型：鱼眼图像像素 → 归一化平面坐标（用于去畸变）。
     *
     * <p>用牛顿迭代求解 θ，再转回 r。</p>
     */
    public double[] unproject(double u, double v) {
        double mx = (u - cx) / fx;
        double my = (v - cy) / fy;
        double thetaD = Math.sqrt(mx * mx + my * my);

        // 牛顿迭代解 thetaD = theta*(1 + k1θ²+...)
        double theta = thetaD;   // 初值
        for (int i = 0; i < 10; i++) {
            double t2 = theta * theta;
            double f = theta * (1 + k1 * t2 + k2 * t2 * t2
                    + k3 * t2 * t2 * t2 + k4 * t2 * t2 * t2 * t2) - thetaD;
            double df = 1 + 3 * k1 * t2 + 5 * k2 * t2 * t2
                    + 7 * k3 * t2 * t2 * t2 + 9 * k4 * t2 * t2 * t2 * t2;
            if (Math.abs(df) < 1e-12) break;
            double step = f / df;
            theta -= step;
            if (Math.abs(step) < 1e-9) break;
        }

        double r = Math.tan(theta);
        if (thetaD < 1e-12) return new double[]{0, 0};

        double cosPhi = mx / thetaD;
        double sinPhi = my / thetaD;
        return new double[]{r * cosPhi, r * sinPhi};
    }

    /**
     * 生成去畸变查找表（LUT）。
     *
     * <p>对目标图像每个像素，预计算它在源图中的采样位置。
     * 运行时查表 + 双线性采样，避免每帧重算。</p>
     *
     * @param dstW 目标宽
     * @param dstH 目标高
     * @param scale 目标相对源的比例（1.0=同尺寸）
     * @return 长度 dstW*dstH*2 的 float 数组（u,v 交错）
     */
    public float[] buildUndistortLut(int dstW, int dstH, double scale) {
        float[] lut = new float[dstW * dstH * 2];
        for (int y = 0; y < dstH; y++) {
            for (int x = 0; x < dstW; x++) {
                // 目标像素 → 归一化 → 反向投影到源图
                double nu = (x - dstW / 2.0) / (fx * scale);
                double nv = (y - dstH / 2.0) / (fy * scale);
                double[] p = project(nu, nv);
                int idx = (y * dstW + x) * 2;
                if (p == null) {
                    lut[idx] = -1;
                    lut[idx + 1] = -1;
                } else {
                    lut[idx] = (float) p[0];
                    lut[idx + 1] = (float) p[1];
                }
            }
        }
        return lut;
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        // 1) 无畸变时，正反变换应互逆
        FisheyeModel m = new FisheyeModel(300, 300, 640, 360, 0, 0, 0, 0, 1280, 720);

        double[] p = m.project(0, 0);
        check("中心点投影", near(p[0], 640) && near(p[1], 360));

        double[] back = m.unproject(640, 360);
        check("中心点反投影", near(back[0], 0, 1e-6) && near(back[1], 0, 1e-6));

        // 2) 正反变换往返（无畸变）
        double[][] pts = {{0.5, 0.3}, {-0.4, 0.6}, {0.8, -0.5}};
        for (double[] pt : pts) {
            double[] proj = m.project(pt[0], pt[1]);
            double[] unproj = m.unproject(proj[0], proj[1]);
            check(String.format("往返 %.1f,%.1f", pt[0], pt[1]),
                    near(unproj[0], pt[0], 1e-4) && near(unproj[1], pt[1], 1e-4));
        }

        // 3) 有畸变时往返也应近似（牛顿迭代有效）
        FisheyeModel md = new FisheyeModel(300, 300, 640, 360,
                -0.1, 0.02, -0.005, 0.001, 1280, 720);
        for (double[] pt : pts) {
            double[] proj = md.project(pt[0], pt[1]);
            double[] unproj = md.unproject(proj[0], proj[1]);
            check(String.format("畸变往返 %.1f,%.1f", pt[0], pt[1]),
                    near(unproj[0], pt[0], 1e-3) && near(unproj[1], pt[1], 1e-3));
        }

        // 4) 畸变使点向中心收缩（k1<0 时桶形畸变）
        double[] noDist = m.project(0.8, 0);
        double[] withDist = md.project(0.8, 0);
        check("畸变收缩", Math.abs(withDist[0] - 640) < Math.abs(noDist[0] - 640));

        // 5) LUT 生成
        float[] lut = m.buildUndistortLut(320, 180, 0.25);
        check("LUT长度", lut.length == 320 * 180 * 2);
        check("LUT中心有效", lut[(90 * 320 + 160) * 2] > 0);

        // 6) 大角度点仍可投影（鱼眼优势）
        double[] wide = m.project(3.0, 0);   // ~72°
        check("大角度可投影", wide[0] > 640);

        System.out.println("★ FisheyeModel 逻辑自测全部通过（12 项）");
    }

    private static boolean near(double a, double b) { return near(a, b, 1e-6); }
    private static boolean near(double a, double b, double eps) { return Math.abs(a - b) < eps; }
    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
