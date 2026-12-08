package com.c11.cartool.avm;

/**
 * 3×3 单应矩阵（[v0.3.40]）。
 *
 * <p>用于把鱼眼图像经去畸变后，透视变换到地面平面（BEV）。
 * 纯 Java 实现，无 Android/OpenCV 依赖，可在 PC 端自测。</p>
 *
 * <h3>矩阵约定</h3>
 * <pre>
 *   | h0 h1 h2 |
 *   | h3 h4 h5 |
 *   | h6 h7 h8 |
 *
 *   点变换: [x', y', w'] = [u, v, 1] · H
 *           x = x'/w', y = y'/w'
 * </pre>
 */
public final class Homography {

    /** 9 个元素，行优先 */
    public final double[] h = new double[9];

    public Homography() {
        // 默认单位矩阵
        h[0] = 1; h[4] = 1; h[8] = 1;
    }

    /** 用 9 个元素构造 */
    public static Homography of(double h0, double h1, double h2,
                                double h3, double h4, double h5,
                                double h6, double h7, double h8) {
        Homography m = new Homography();
        m.h[0] = h0; m.h[1] = h1; m.h[2] = h2;
        m.h[3] = h3; m.h[4] = h4; m.h[5] = h5;
        m.h[6] = h6; m.h[7] = h7; m.h[8] = h8;
        return m;
    }

    /**
     * 从 4 组点对求解单应矩阵（DLT，直接线性变换）。
     *
     * @param src 源点 4 组 {x,y}，长度 8
     * @param dst 目标点 4 组 {x,y}，长度 8
     * @return 单应矩阵；无解返回 null
     */
    public static Homography from4Points(double[] src, double[] dst) {
        if (src == null || dst == null || src.length < 8 || dst.length < 8) return null;

        // 构造 8×9 方程组 A·h = 0，用高斯消元求解
        double[][] A = new double[8][9];
        for (int i = 0; i < 4; i++) {
            double x = src[i * 2], y = src[i * 2 + 1];
            double u = dst[i * 2], v = dst[i * 2 + 1];

            // 第一行: -x -y -1  0  0  0  u*x  u*y  u
            A[i * 2][0] = -x; A[i * 2][1] = -y; A[i * 2][2] = -1;
            A[i * 2][6] = u * x; A[i * 2][7] = u * y; A[i * 2][8] = u;

            // 第二行:  0  0  0 -x -y -1  v*x  v*y  v
            A[i * 2 + 1][3] = -x; A[i * 2 + 1][4] = -y; A[i * 2 + 1][5] = -1;
            A[i * 2 + 1][6] = v * x; A[i * 2 + 1][7] = v * y; A[i * 2 + 1][8] = v;
        }

        // 设 h8 = 1，解 8 元线性方程组
        double[][] M = new double[8][9];
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) M[i][j] = A[i][j];
            M[i][8] = -A[i][8];
        }

        double[] sol = solveLinear(M);
        if (sol == null) return null;

        Homography r = new Homography();
        for (int i = 0; i < 8; i++) r.h[i] = sol[i];
        r.h[8] = 1.0;
        return r;
    }

    /** 高斯消元解 n 元线性方程组（M 为 n×(n+1) 增广矩阵） */
    private static double[] solveLinear(double[][] M) {
        int n = M.length;
        double[][] a = new double[n][n + 1];
        for (int i = 0; i < n; i++) System.arraycopy(M[i], 0, a[i], 0, n + 1);

        for (int col = 0; col < n; col++) {
            // 选主元
            int pivot = col;
            double maxv = Math.abs(a[col][col]);
            for (int r = col + 1; r < n; r++) {
                if (Math.abs(a[r][col]) > maxv) {
                    maxv = Math.abs(a[r][col]);
                    pivot = r;
                }
            }
            if (maxv < 1e-12) return null;   // 奇异

            if (pivot != col) {
                double[] tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp;
            }

            // 归一化主元行
            double pv = a[col][col];
            for (int j = col; j <= n; j++) a[col][j] /= pv;

            // 消元
            for (int r = 0; r < n; r++) {
                if (r == col) continue;
                double f = a[r][col];
                if (Math.abs(f) < 1e-15) continue;
                for (int j = col; j <= n; j++) a[r][j] -= f * a[col][j];
            }
        }

        double[] x = new double[n];
        for (int i = 0; i < n; i++) x[i] = a[i][n];
        return x;
    }

    /** 变换单点 */
    public double[] map(double u, double v) {
        double w = h[6] * u + h[7] * v + h[8];
        if (Math.abs(w) < 1e-12) return null;
        double x = (h[0] * u + h[1] * v + h[2]) / w;
        double y = (h[3] * u + h[4] * v + h[5]) / w;
        return new double[]{x, y};
    }

    /** 求逆矩阵 */
    public Homography invert() {
        double a = h[0], b = h[1], c = h[2];
        double d = h[3], e = h[4], f = h[5];
        double g = h[6], i = h[7], j = h[8];

        double det = a * (e * j - f * i)
                   - b * (d * j - f * g)
                   + c * (d * i - e * g);
        if (Math.abs(det) < 1e-12) return null;
        double id = 1.0 / det;

        Homography r = new Homography();
        r.h[0] = (e * j - f * i) * id;
        r.h[1] = (c * i - b * j) * id;
        r.h[2] = (b * f - c * e) * id;
        r.h[3] = (f * g - d * j) * id;
        r.h[4] = (a * j - c * g) * id;
        r.h[5] = (c * d - a * f) * id;
        r.h[6] = (d * i - e * g) * id;
        r.h[7] = (b * g - a * i) * id;
        r.h[8] = (a * e - b * d) * id;
        return r;
    }

    @Override
    public String toString() {
        return String.format("[%.4f %.4f %.4f; %.4f %.4f %.4f; %.4f %.4f %.4f]",
                h[0], h[1], h[2], h[3], h[4], h[5], h[6], h[7], h[8]);
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        // 1) 单位矩阵
        Homography I = new Homography();
        double[] p = I.map(100, 200);
        check("单位矩阵", near(p[0], 100) && near(p[1], 200));

        // 2) 平移矩阵
        Homography T = of(1, 0, 50, 0, 1, 30, 0, 0, 1);
        double[] p2 = T.map(100, 100);
        check("平移", near(p2[0], 150) && near(p2[1], 130));

        // 3) 缩放
        Homography S = of(2, 0, 0, 0, 2, 0, 0, 0, 1);
        double[] p3 = S.map(10, 20);
        check("缩放", near(p3[0], 20) && near(p3[1], 40));

        // 4) 逆矩阵
        Homography Tinv = T.invert();
        double[] p4 = Tinv.map(150, 130);
        check("逆变换还原", near(p4[0], 100) && near(p4[1], 100));

        // 5) 从 4 点求解（正方形 → 正方形，应得单位阵近似）
        double[] src = {0, 0, 100, 0, 100, 100, 0, 100};
        double[] dst = {0, 0, 100, 0, 100, 100, 0, 100};
        Homography H = from4Points(src, dst);
        check("4点求解非null", H != null);
        if (H != null) {
            double[] q = H.map(50, 50);
            check("4点求解中心", near(q[0], 50, 0.5) && near(q[1], 50, 0.5));
        }

        // 6) 4 点求解：正方形 → 平移
        double[] dst2 = {10, 20, 110, 20, 110, 120, 10, 120};
        Homography H2 = from4Points(src, dst2);
        check("4点平移求解", H2 != null);
        if (H2 != null) {
            double[] q2 = H2.map(0, 0);
            check("4点平移结果", near(q2[0], 10, 0.5) && near(q2[1], 20, 0.5));
        }

        // 7) 透视变换（梯形）
        double[] dst3 = {0, 0, 100, 0, 80, 100, 20, 100};
        Homography H3 = from4Points(src, dst3);
        check("透视求解非null", H3 != null);
        if (H3 != null) {
            double[] c = H3.map(50, 50);
            check("透视中心合理", c[0] > 40 && c[0] < 60);
        }

        // 8) 奇异矩阵返回 null
        double[] bad = {0, 0, 0, 0, 0, 0, 0, 0};
        check("奇异矩阵null", from4Points(bad, dst) == null);

        System.out.println("★ Homography 逻辑自测全部通过（11 项）");
    }

    private static boolean near(double a, double b) { return near(a, b, 1e-6); }
    private static boolean near(double a, double b, double eps) { return Math.abs(a - b) < eps; }
    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }
}
