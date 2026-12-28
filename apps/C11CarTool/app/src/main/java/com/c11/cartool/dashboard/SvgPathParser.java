package com.c11.cartool.dashboard;

import android.graphics.Matrix;
import android.graphics.Path;
import android.graphics.RectF;

/**
 * 轻量 SVG path 解析器（无第三方依赖），把 d 字符串转换为 Android {@link Path}。
 *
 * <p>支持 M/m L/l H/h V/v C/c S/s Q/q T/t A/a Z/z，多子路径、隐式重复命令、
 * 科学计数法数字、紧凑写法的 arc 标志位。解析失败时安全停止并返回已解析部分，不抛异常。</p>
 */
final class SvgPathParser {
    private SvgPathParser() { }

    static Path parse(String d) {
        Path path = new Path();
        if (d == null) return path;
        int n = d.length();
        int i = 0;
        char cmd = 0;
        float cx = 0, cy = 0, sx = 0, sy = 0;
        float lastCtrlX = 0, lastCtrlY = 0;
        char lastCmd = 0;
        int[] pos = new int[1];
        int guard = 0;
        while (i < n && guard++ < 200000) {
            i = skipSep(d, i);
            if (i >= n) break;
            char ch = d.charAt(i);
            if (isCmd(ch)) {
                cmd = ch;
                i++;
                if (cmd == 'Z' || cmd == 'z') {
                    path.close();
                    cx = sx; cy = sy;
                    lastCmd = cmd;
                    continue;
                }
            } else if (cmd == 0) {
                i++;
                continue;
            } else if (cmd == 'M') {
                cmd = 'L';
            } else if (cmd == 'm') {
                cmd = 'l';
            }
            if (!hasNumber(d, i)) {
                // 非法/多余字符：跳过并等待下一个命令字母
                if (!isCmd(d.charAt(i))) i++;
                cmd = 0;
                continue;
            }
            switch (cmd) {
                case 'M': case 'm': {
                    boolean rel = (cmd == 'm');
                    boolean first = true;
                    while (true) {
                        i = skipSep(d, i);
                        if (!hasNumber(d, i)) break;
                        pos[0] = i;
                        float x = readNum(d, pos); i = pos[0];
                        float y = readNum(d, pos); i = pos[0];
                        if (Float.isNaN(x) || Float.isNaN(y)) break;
                        if (rel) { cx += x; cy += y; } else { cx = x; cy = y; }
                        if (first) { path.moveTo(cx, cy); sx = cx; sy = cy; first = false; }
                        else path.lineTo(cx, cy);
                        lastCmd = cmd;
                        lastCtrlX = cx; lastCtrlY = cy;
                    }
                    // 隐式后续坐标按 lineto 处理（与当前点相对/绝对保持一致）
                    cmd = rel ? 'l' : 'L';
                    break;
                }
                case 'L': case 'l': {
                    while (true) {
                        i = skipSep(d, i);
                        if (!hasNumber(d, i)) break;
                        pos[0] = i;
                        float x = readNum(d, pos); i = pos[0];
                        float y = readNum(d, pos); i = pos[0];
                        if (Float.isNaN(x) || Float.isNaN(y)) break;
                        if (cmd == 'l') { cx += x; cy += y; } else { cx = x; cy = y; }
                        path.lineTo(cx, cy);
                        lastCmd = cmd; lastCtrlX = cx; lastCtrlY = cy;
                    }
                    break;
                }
                case 'H': case 'h': {
                    while (true) {
                        i = skipSep(d, i);
                        if (!hasNumber(d, i)) break;
                        pos[0] = i;
                        float x = readNum(d, pos); i = pos[0];
                        if (Float.isNaN(x)) break;
                        if (cmd == 'h') cx += x; else cx = x;
                        path.lineTo(cx, cy);
                        lastCmd = cmd; lastCtrlX = cx; lastCtrlY = cy;
                    }
                    break;
                }
                case 'V': case 'v': {
                    while (true) {
                        i = skipSep(d, i);
                        if (!hasNumber(d, i)) break;
                        pos[0] = i;
                        float y = readNum(d, pos); i = pos[0];
                        if (Float.isNaN(y)) break;
                        if (cmd == 'v') cy += y; else cy = y;
                        path.lineTo(cx, cy);
                        lastCmd = cmd; lastCtrlX = cx; lastCtrlY = cy;
                    }
                    break;
                }
                case 'C': case 'c': {
                    while (true) {
                        i = skipSep(d, i);
                        if (!hasNumber(d, i)) break;
                        pos[0] = i;
                        float x1 = readNum(d, pos); i = pos[0];
                        float y1 = readNum(d, pos); i = pos[0];
                        float x2 = readNum(d, pos); i = pos[0];
                        float y2 = readNum(d, pos); i = pos[0];
                        float x = readNum(d, pos); i = pos[0];
                        float y = readNum(d, pos); i = pos[0];
                        if (Float.isNaN(x) || Float.isNaN(y) || Float.isNaN(x1) || Float.isNaN(y1) || Float.isNaN(x2) || Float.isNaN(y2)) break;
                        if (cmd == 'c') {
                            x1 += cx; y1 += cy; x2 += cx; y2 += cy; x += cx; y += cy;
                        }
                        path.cubicTo(x1, y1, x2, y2, x, y);
                        lastCtrlX = x2; lastCtrlY = y2;
                        cx = x; cy = y;
                        lastCmd = cmd;
                    }
                    break;
                }
                case 'S': case 's': {
                    while (true) {
                        i = skipSep(d, i);
                        if (!hasNumber(d, i)) break;
                        pos[0] = i;
                        float x2 = readNum(d, pos); i = pos[0];
                        float y2 = readNum(d, pos); i = pos[0];
                        float x = readNum(d, pos); i = pos[0];
                        float y = readNum(d, pos); i = pos[0];
                        if (Float.isNaN(x) || Float.isNaN(y) || Float.isNaN(x2) || Float.isNaN(y2)) break;
                        if (cmd == 's') { x2 += cx; y2 += cy; x += cx; y += cy; }
                        float x1, y1;
                        if (lastCmd == 'C' || lastCmd == 'c' || lastCmd == 'S' || lastCmd == 's') {
                            x1 = 2 * cx - lastCtrlX; y1 = 2 * cy - lastCtrlY;
                        } else {
                            x1 = cx; y1 = cy;
                        }
                        path.cubicTo(x1, y1, x2, y2, x, y);
                        lastCtrlX = x2; lastCtrlY = y2;
                        cx = x; cy = y;
                        lastCmd = cmd;
                    }
                    break;
                }
                case 'Q': case 'q': {
                    while (true) {
                        i = skipSep(d, i);
                        if (!hasNumber(d, i)) break;
                        pos[0] = i;
                        float x1 = readNum(d, pos); i = pos[0];
                        float y1 = readNum(d, pos); i = pos[0];
                        float x = readNum(d, pos); i = pos[0];
                        float y = readNum(d, pos); i = pos[0];
                        if (Float.isNaN(x) || Float.isNaN(y) || Float.isNaN(x1) || Float.isNaN(y1)) break;
                        if (cmd == 'q') { x1 += cx; y1 += cy; x += cx; y += cy; }
                        path.quadTo(x1, y1, x, y);
                        lastCtrlX = x1; lastCtrlY = y1;
                        cx = x; cy = y;
                        lastCmd = cmd;
                    }
                    break;
                }
                case 'T': case 't': {
                    while (true) {
                        i = skipSep(d, i);
                        if (!hasNumber(d, i)) break;
                        pos[0] = i;
                        float x = readNum(d, pos); i = pos[0];
                        float y = readNum(d, pos); i = pos[0];
                        if (Float.isNaN(x) || Float.isNaN(y)) break;
                        if (cmd == 't') { x += cx; y += cy; }
                        float x1, y1;
                        if (lastCmd == 'Q' || lastCmd == 'q' || lastCmd == 'T' || lastCmd == 't') {
                            x1 = 2 * cx - lastCtrlX; y1 = 2 * cy - lastCtrlY;
                        } else {
                            x1 = cx; y1 = cy;
                        }
                        path.quadTo(x1, y1, x, y);
                        lastCtrlX = x1; lastCtrlY = y1;
                        cx = x; cy = y;
                        lastCmd = cmd;
                    }
                    break;
                }
                case 'A': case 'a': {
                    while (true) {
                        i = skipSep(d, i);
                        if (!hasNumber(d, i)) break;
                        pos[0] = i;
                        float rx = readNum(d, pos); i = pos[0];
                        float ry = readNum(d, pos); i = pos[0];
                        float rot = readNum(d, pos); i = pos[0];
                        int largeArc = readFlag(d, pos); i = pos[0];
                        int sweep = readFlag(d, pos); i = pos[0];
                        float x = readNum(d, pos); i = pos[0];
                        float y = readNum(d, pos); i = pos[0];
                        if (Float.isNaN(x) || Float.isNaN(y) || Float.isNaN(rx) || Float.isNaN(ry) || Float.isNaN(rot)) break;
                        if (largeArc < 0 || sweep < 0) break;
                        if (cmd == 'a') { x += cx; y += cy; }
                        arcTo(path, cx, cy, rx, ry, rot, largeArc != 0, sweep != 0, x, y);
                        cx = x; cy = y;
                        lastCtrlX = cx; lastCtrlY = cy;
                        lastCmd = cmd;
                    }
                    break;
                }
                case 'Z': case 'z': {
                    path.close();
                    cx = sx; cy = sy;
                    lastCmd = cmd;
                    break;
                }
                default:
                    // 未知命令：跳过该字符
                    i++;
                    cmd = 0;
                    break;
            }
        }
        return path;
    }

    // ------------------------------------------------------------------ arc conversion (SVG F.6.5)

    private static void arcTo(Path path, double x1, double y1, double rx, double ry, double xAxisRotationDeg,
                              boolean largeArc, boolean sweep, double x2, double y2) {
        rx = Math.abs(rx);
        ry = Math.abs(ry);
        if (rx < 1e-6 || ry < 1e-6 || (Math.abs(x1 - x2) < 1e-9 && Math.abs(y1 - y2) < 1e-9)) {
            path.lineTo((float) x2, (float) y2);
            return;
        }
        double phi = Math.toRadians(xAxisRotationDeg % 360.0);
        double cosPhi = Math.cos(phi), sinPhi = Math.sin(phi);
        double dx2 = (x1 - x2) / 2.0, dy2 = (y1 - y2) / 2.0;
        double x1p = cosPhi * dx2 + sinPhi * dy2;
        double y1p = -sinPhi * dx2 + cosPhi * dy2;
        double rx2 = rx * rx, ry2 = ry * ry;
        double x1p2 = x1p * x1p, y1p2 = y1p * y1p;
        double lambda = x1p2 / rx2 + y1p2 / ry2;
        if (lambda > 1.0) {
            double s = Math.sqrt(lambda);
            rx *= s; ry *= s;
            rx2 = rx * rx; ry2 = ry * ry;
        }
        double num = rx2 * ry2 - rx2 * y1p2 - ry2 * x1p2;
        double den = rx2 * y1p2 + ry2 * x1p2;
        double coef = (den <= 0) ? 0 : Math.sqrt(Math.max(0.0, num / den));
        if (largeArc == sweep) coef = -coef;
        double cxp = coef * (rx * y1p / ry);
        double cyp = coef * (-ry * x1p / rx);
        double cxArc = cosPhi * cxp - sinPhi * cyp + (x1 + x2) / 2.0;
        double cyArc = sinPhi * cxp + cosPhi * cyp + (y1 + y2) / 2.0;
        double ux = (x1p - cxp) / rx, uy = (y1p - cyp) / ry;
        double vx = (-x1p - cxp) / rx, vy = (-y1p - cyp) / ry;
        double theta1 = Math.atan2(uy, ux);
        double dTheta = Math.atan2(ux * vy - uy * vx, ux * vx + uy * vy);
        if (!sweep && dTheta > 0) dTheta -= Math.PI * 2.0;
        else if (sweep && dTheta < 0) dTheta += Math.PI * 2.0;

        RectF oval = new RectF((float) (cxArc - rx), (float) (cyArc - ry), (float) (cxArc + rx), (float) (cyArc + ry));
        float startDeg = (float) Math.toDegrees(theta1);
        float sweepDeg = (float) Math.toDegrees(dTheta);
        if (Math.abs(phi) < 1e-6) {
            path.arcTo(oval, startDeg, sweepDeg, false);
        } else {
            Path tmp = new Path();
            tmp.arcTo(oval, startDeg, sweepDeg, true);
            Matrix mx = new Matrix();
            mx.setRotate((float) xAxisRotationDeg, (float) cxArc, (float) cyArc);
            tmp.transform(mx);
            path.addPath(tmp);
        }
    }

    // ------------------------------------------------------------------ lexical helpers

    private static boolean isCmd(char c) {
        switch (c) {
            case 'M': case 'm': case 'L': case 'l': case 'H': case 'h': case 'V': case 'v':
            case 'C': case 'c': case 'S': case 's': case 'Q': case 'q': case 'T': case 't':
            case 'A': case 'a': case 'Z': case 'z':
                return true;
            default:
                return false;
        }
    }

    private static boolean isSep(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == ',' || c == '\u000B';
    }

    private static int skipSep(String d, int i) {
        int n = d.length();
        while (i < n && isSep(d.charAt(i))) i++;
        return i;
    }

    private static boolean hasNumber(String d, int i) {
        if (i >= d.length()) return false;
        char c = d.charAt(i);
        if ((c >= '0' && c <= '9') || c == '.') return true;
        if (c == '+' || c == '-') {
            if (i + 1 < d.length()) {
                char c2 = d.charAt(i + 1);
                return (c2 >= '0' && c2 <= '9') || c2 == '.';
            }
        }
        return false;
    }

    /** 读取一个数字；失败返回 NaN 且不移动 pos。 */
    private static float readNum(String d, int[] pos) {
        int n = d.length();
        int i = skipSep(d, pos[0]);
        int start = i;
        if (i < n && (d.charAt(i) == '+' || d.charAt(i) == '-')) i++;
        boolean digits = false;
        while (i < n) {
            char c = d.charAt(i);
            if (c >= '0' && c <= '9') { i++; digits = true; } else break;
        }
        if (i < n && d.charAt(i) == '.') {
            i++;
            while (i < n) {
                char c = d.charAt(i);
                if (c >= '0' && c <= '9') { i++; digits = true; } else break;
            }
        }
        if (!digits) { pos[0] = start; return Float.NaN; }
        if (i < n && (d.charAt(i) == 'e' || d.charAt(i) == 'E')) {
            int save = i;
            i++;
            if (i < n && (d.charAt(i) == '+' || d.charAt(i) == '-')) i++;
            int ds = i;
            while (i < n && d.charAt(i) >= '0' && d.charAt(i) <= '9') i++;
            if (i == ds) i = save;
        }
        pos[0] = i;
        try {
            return Float.parseFloat(d.substring(start, i));
        } catch (NumberFormatException e) {
            return Float.NaN;
        }
    }

    /** 读取 arc 标志位（单个 '0'/'1'，允许与外层数字紧凑写法）。失败返回 -1。 */
    private static int readFlag(String d, int[] pos) {
        int n = d.length();
        int i = skipSep(d, pos[0]);
        if (i < n) {
            char c = d.charAt(i);
            if (c == '0' || c == '1') {
                pos[0] = i + 1;
                return c - '0';
            }
        }
        pos[0] = i;
        return -1;
    }
}
