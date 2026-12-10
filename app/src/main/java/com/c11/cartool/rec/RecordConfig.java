package com.c11.cartool.rec;

/**
 * 独立录像程序配置（[v0.3.47]）—— 照搬 OverDrive 同源方案的 C11 实车参数。
 *
 * <h3>摄像头映射（车友 2026-10-30 实车确认）</h3>
 * <pre>
 *   input_id = 0 → 左（LEFT）
 *   input_id = 1 → 后（REAR）
 *   input_id = 2 → 前（FRONT）
 *   input_id = 3 → 右（RIGHT）
 * </pre>
 *
 * <h3>帧参数（xp_capture 二进制逆向 + 上机实测）</h3>
 * <pre>
 *   分辨率   : 1920 × 1300（UYVY）
 *   帧字节   : 1920*1300*2 = 4,992,000  ★上机实测铁证
 *              （实测文件 334,464,000 B ÷ 67 帧 = 4,992,000/帧）
 *              ⚠ 车友给的 4,988,672 与 1920×1300×2 对不上（除不尽），
 *                以实测为准。
 *   帧率     : 15/20/25/30，默认 25
 *   命令行参考: --cam {0|3} --time 0 --fps {15/20/25/30} --record &lt;fifo&gt;
 * </pre>
 *
 * <h3>为什么不依赖 xp_capture</h3>
 * xp_capture 是车友的黑盒二进制（退出时 segfault），我们用自己的 JNI +
 * MediaCodecFrameSink + SafeMp4Writer 实现同样能力，全程可控。
 */
public final class RecordConfig {

    /** C11 实车摄像头 ID */
    public static final int CAM_LEFT  = 0;
    public static final int CAM_REAR  = 1;
    public static final int CAM_FRONT = 2;
    public static final int CAM_RIGHT = 3;

    /** 默认全部 4 路 */
    public static final int[] ALL_CAMERAS = { CAM_LEFT, CAM_REAR, CAM_FRONT, CAM_RIGHT };

    /** 帧尺寸（UYVY） */
    public static final int FRAME_WIDTH  = 1920;
    public static final int FRAME_HEIGHT = 1300;
    /** ★上机实测：1920×1300×2 = 4,992,000（车友给的 4,988,672 与分辨率对不上） */
    public static final int FRAME_BYTES  = FRAME_WIDTH * FRAME_HEIGHT * 2; // 4,992,000

    /** 帧率档位 */
    public static final int FPS_15 = 15;
    public static final int FPS_20 = 20;
    public static final int FPS_25 = 25;
    public static final int FPS_30 = 30;
    public static final int FPS_DEFAULT = FPS_25;

    /** 相机库加载：JNI 已改为裸库名（jniLibs），libDir 仅作兼容参数 */
    public static final String LIB_SUBDIR = "qccam/lib";

    /** 每路 buffer 数（xp_capture 零拷贝队列参考） */
    public static final int BUFFER_COUNT = 4;

    /** 电源轮询间隔（毫秒）：ACC OFF 需尽快收尾 */
    public static final long POWER_POLL_MS = 1000;

    /** 摄像头语义名（供日志/UI） */
    public static String camName(int id) {
        switch (id) {
            case CAM_LEFT:  return "LEFT";
            case CAM_REAR:  return "REAR";
            case CAM_FRONT: return "FRONT";
            case CAM_RIGHT: return "RIGHT";
            default:        return "UNKNOWN(" + id + ")";
        }
    }

    /** 帧字节数校验（自测用） */
    public static long expectedBytes(int frames, int fps) {
        return (long) FRAME_BYTES * frames;
    }

    /** 合法帧率校验 */
    public static boolean validFps(int fps) {
        return fps == FPS_15 || fps == FPS_20 || fps == FPS_25 || fps == FPS_30;
    }

    /** 自测（纯 Java，无 Android 依赖） */
    public static void main(String[] args) {
        int pass = 0, fail = 0;
        if (FRAME_BYTES == 4_992_000) pass++; else fail++;
        if (FRAME_WIDTH == 1920 && FRAME_HEIGHT == 1300) pass++; else fail++;
        if ("LEFT".equals(camName(CAM_LEFT))) pass++; else fail++;
        if ("REAR".equals(camName(CAM_REAR))) pass++; else fail++;
        if ("FRONT".equals(camName(CAM_FRONT))) pass++; else fail++;
        if ("RIGHT".equals(camName(CAM_RIGHT))) pass++; else fail++;
        if (validFps(FPS_25) && !validFps(24)) pass++; else fail++;
        // 上机实测：67 帧文件 = 334,464,000 B
        if (expectedBytes(67, 25) == 334_464_000L) pass++; else fail++;
        if (ALL_CAMERAS.length == 4) pass++; else fail++;
        System.out.println("RecordConfig selftest: pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
