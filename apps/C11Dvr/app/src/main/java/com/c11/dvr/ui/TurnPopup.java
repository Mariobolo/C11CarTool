package com.c11.dvr.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.c11.dvr.base.DvrBase;

/**
 * 转向弹窗（[v0.4.0]）—— 打转向灯时弹出对应侧摄像头画面。
 *
 * <h2>设计要点</h2>
 * <ul>
 *   <li><b>状态来源是底座</b>：{@link DvrBase#turn()}，不自己订阅 SOME/IP</li>
 *   <li><b>轮询而非推送</b>：底座目前是采样模式，应用侧 700ms 轮询一次</li>
 *   <li><b>预留副屏接口</b>：{@link #setTargetDisplay(int)} 未来可指定输出到仪表盘</li>
 * </ul>
 *
 * <h2>为什么轮询</h2>
 * <p>底座 v0.2.0 的 /api/state 是采样 + 2 秒缓存。
 * 应用侧 700ms 查一次，实际底座最多每 2 秒重采一次，
 * 不会给系统造成压力。</p>
 *
 * <h2>未来：仪表盘显示</h2>
 * <p>{@code setTargetDisplay(DISPLAY_ID)} 预留。上机确认仪表盘是哪个
 * Display 后，用 {@code createDisplayContext()} 即可把画面输出到仪表盘。</p>
 */
public final class TurnPopup {

    private static final String TAG = "TurnPopup";

    /** 当前显示哪一侧 */
    public static final int SIDE_NONE  = 0;
    public static final int SIDE_LEFT  = 1;
    public static final int SIDE_RIGHT = 2;

    /** 轮询间隔（毫秒） */
    private static final long POLL_MS = 700;
    /** 转向消失后多久关闭（避免抖动） */
    private static final long HIDE_DELAY_MS = 1200;

    /** 目标 Display（-1 = 主屏，未来可设仪表盘）*/
    private static int targetDisplay = -1;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private View popupView;
    private TextView labelView;

    private volatile boolean running = false;
    private int currentSide = SIDE_NONE;
    private long lastActiveAt = 0;
    private Thread pollThread;

    /** 状态回调（供上层知道当前弹了哪一侧） */
    public interface Listener {
        void onShow(int side);
        void onHide();
    }
    private volatile Listener listener;

    public TurnPopup(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    public void setListener(Listener l) { this.listener = l; }

    /**
     * 设置目标 Display（未来输出到仪表盘）。
     * @param displayId -1 = 主屏；其他值需上机确认仪表盘 ID
     */
    public static void setTargetDisplay(int displayId) {
        targetDisplay = displayId;
        Log.i(TAG, "目标 Display -> " + displayId);
    }

    /** 开始监听转向。 */
    public void start() {
        if (running) return;
        running = true;
        pollThread = new Thread(this::pollLoop, "turn-poll");
        pollThread.setDaemon(true);
        pollThread.start();
        Log.i(TAG, "转向弹窗监听已启动");
    }

    /** 停止。 */
    public void stop() {
        running = false;
        if (pollThread != null) {
            pollThread.interrupt();
            pollThread = null;
        }
        main.post(this::hidePopupNow);
    }

    // ── 轮询 ──

    private void pollLoop() {
        while (running) {
            try {
                String turn = DvrBase.turn();
                int side = SIDE_NONE;
                if ("left".equals(turn)) side = SIDE_LEFT;
                else if ("right".equals(turn)) side = SIDE_RIGHT;

                long now = System.currentTimeMillis();
                if (side != SIDE_NONE) {
                    lastActiveAt = now;
                    if (side != currentSide) {
                        final int s = side;
                        main.post(() -> showPopup(s));
                    }
                } else {
                    // 转向消失，延时关闭（避免抖动）
                    if (currentSide != SIDE_NONE
                            && (now - lastActiveAt) > HIDE_DELAY_MS) {
                        main.post(this::hidePopupNow);
                    }
                }
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable t) {
                Log.w(TAG, "轮询异常: " + t);
                try { Thread.sleep(2000); } catch (InterruptedException ignored) { break; }
            }
        }
    }

    // ── 显示/隐藏 ──

    private void showPopup(int side) {
        if (!running) return;
        currentSide = side;

        if (popupView == null) {
            popupView = buildPopupView();
        }
        if (labelView != null) {
            labelView.setText(side == SIDE_LEFT ? "◀ 左视" : "右视 ▶");
            labelView.setBackgroundColor(side == SIDE_LEFT
                    ? 0xE6207AC0 : 0xE2C07020);
        }

        if (wm == null) {
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        }
        if (getViewParent() == null) {
            try {
                wm.addView(popupView, buildLp());
                Log.i(TAG, "弹窗已显示 side=" + side);
                if (listener != null) listener.onShow(side);
            } catch (Throwable t) {
                Log.w(TAG, "addView 失败: " + t);
            }
        } else {
            // 已显示，只改内容
            updatePosition();
        }
    }

    private void hidePopupNow() {
        if (currentSide == SIDE_NONE) return;
        currentSide = SIDE_NONE;
        try {
            if (popupView != null && getViewParent() != null && wm != null) {
                wm.removeView(popupView);
                Log.i(TAG, "弹窗已隐藏");
                if (listener != null) listener.onHide();
            }
        } catch (Throwable t) {
            Log.w(TAG, "removeView 失败: " + t);
        }
    }

    private android.view.ViewParent getViewParent() {
        return popupView == null ? null : popupView.getParent();
    }

    private WindowManager.LayoutParams buildLp() {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
        lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                 | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        lp.gravity = Gravity.CENTER;
        // 占位尺寸（真实画面填满后由摄像模块接管）
        lp.width  = dp(360);
        lp.height = dp(240);
        lp.x = 0;
        lp.y = 0;
        return lp;
    }

    private void updatePosition() {
        try {
            if (wm != null && popupView != null && getViewParent() != null) {
                wm.updateViewLayout(popupView, buildLp());
            }
        } catch (Throwable ignored) { }
    }

    private View buildPopupView() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(0xCC000000);
        box.setPadding(dp(12), dp(12), dp(12), dp(12));

        labelView = new TextView(ctx);
        labelView.setTextColor(Color.WHITE);
        labelView.setTextSize(16);
        labelView.setGravity(Gravity.CENTER);
        labelView.setPadding(dp(8), dp(8), dp(8), dp(8));
        box.addView(labelView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));

        TextView hint = new TextView(ctx);
        hint.setText("摄像头画面（待接入）");
        hint.setTextColor(0xFFAAAAAA);
        hint.setTextSize(12);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(20), 0, 0);
        box.addView(hint, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        return box;
    }

    private int dp(int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 当前状态（调试/显示用）。 */
    public String status() {
        return "side=" + currentSide + " running=" + running
                + " display=" + targetDisplay;
    }
}
