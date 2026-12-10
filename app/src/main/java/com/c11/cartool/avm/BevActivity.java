package com.c11.cartool.avm;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.c11.cartool.rec.QCarCamJni;
import com.c11.cartool.rec.RecordConfig;

import java.io.File;

/**
 * BEV 鸟瞰图显示（[v0.3.47]）—— 把算法层 BevStitcher 的输出显示到屏幕。
 *
 * <h3>数据流</h3>
 * <pre>
 *   QCarCam 4 路帧(JNI 回调，native 线程)
 *     → Handler 切 UI 线程
 *     → BevStitcher.stitch(4路帧, out)
 *     → Bitmap → ImageView
 * </pre>
 *
 * <h3>注意</h3>
 * · 四路相机映射以实车为准（左=0/后=1/前=2/右=3，见 RecordConfig）
 * · 当前为演示级实现：帧到 BevStitcher 的 Cam 顺序映射用 RecordConfig 常量
 * · 标定参数（FisheyeModel/Homography）默认占位，需实车标定（B14）
 */
public final class BevActivity extends Activity
        implements QCarCamJni.FrameCallback, QCarCamJni.ErrorCallback {

    private BevStitcher stitcher;
    private ImageView bevView;
    private TextView infoView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private int[] out;
    private Bitmap bmp;
    private long lastFrameUiMs = 0;
    private int frameCount = 0;

    /** 帧缓存（每路一帧，UI 线程外写入需同步） */
    private final int[][] frames = new int[4][];

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        stitcher = new BevStitcher();
        out = new int[stitcher.bevW * stitcher.bevH];
        bmp = Bitmap.createBitmap(stitcher.bevW, stitcher.bevH, Bitmap.Config.ARGB_8888);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        bevView = new ImageView(this);
        bevView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        bevView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        infoView = new TextView(this);
        root.addView(bevView);
        root.addView(infoView);
        setContentView(root);

        infoView.setText("BEV 初始化…");
    }

    @Override protected void onResume() {
        super.onResume();
        QCarCamJni.setCallbacks(this, this);
        String libDir = new File(getFilesDir(), RecordConfig.LIB_SUBDIR).getAbsolutePath();
        // 打开左路（0）先验证；完整 4 路需 JNI 多路支持
        boolean ok = QCarCamJni.safeStart(libDir, RecordConfig.CAM_LEFT,
                RecordConfig.BUFFER_COUNT);
        infoView.setText(ok ? "BEV 取帧中（左路 0）…" : "QCarCam 启动失败");
    }

    @Override protected void onPause() {
        QCarCamJni.safeStop();
        super.onPause();
    }

    @Override public void onFrame(int inputId, byte[] data, int width, int height,
                                  int stride, long timestampNanos, long frameSeq) {
        // native 线程：把 UYVY 转成 stitch 需要的 int[]（简化：灰度采样）
        if (width <= 0 || height <= 0 || data == null) return;
        int[] gray = new int[width * height];
        for (int y = 0; y < height; y++) {
            int row = y * stride;
            for (int x = 0; x < width; x++) {
                // UYVY: 偶字节 U, 奇字节 Y(V 在 y*stride+x+2)
                int Y = data[row + x * 2 + 1] & 0xFF;
                gray[y * width + x] = 0xFF000000 | (Y << 16) | (Y << 8) | Y;
            }
        }
        frames[inputId % 4] = gray;

        // 限流 UI 更新（最多 10 FPS，避免卡顿）
        long now = System.currentTimeMillis();
        if (now - lastFrameUiMs < 100) return;
        lastFrameUiMs = now;
        ui.post(() -> renderFrame());
    }

    private void renderFrame() {
        // 映射到 BevStitcher 的 Cam 顺序（FRONT,REAR,LEFT,RIGHT）
        int[][] ordered = new int[4][];
        ordered[BevStitcher.Cam.FRONT.ordinal()] = frames[RecordConfig.CAM_FRONT];
        ordered[BevStitcher.Cam.REAR.ordinal()]  = frames[RecordConfig.CAM_REAR];
        ordered[BevStitcher.Cam.LEFT.ordinal()]  = frames[RecordConfig.CAM_LEFT];
        ordered[BevStitcher.Cam.RIGHT.ordinal()] = frames[RecordConfig.CAM_RIGHT];

        stitcher.stitch(ordered, out);
        bmp.setPixels(out, 0, stitcher.bevW, 0, 0, stitcher.bevW, stitcher.bevH);
        bevView.setImageBitmap(bmp);
        frameCount++;
        infoView.setText("BEV 帧 #" + frameCount
                + " · 四路相机映射 左0/后1/前2/右3 · 标定待实车确认");
    }

    @Override public void onError(int code, String message) {
        ui.post(() -> infoView.setText("QCarCam 错误 " + code + ": " + message));
    }
}
