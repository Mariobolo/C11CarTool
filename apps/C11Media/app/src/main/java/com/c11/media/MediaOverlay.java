package com.c11.media;

import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.AnimationDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
/* loaded from: C:\Users\Mario\AppData\Local\Temp\jadx-1359269748651475135.dex */
public final class MediaOverlay {
    private static final int BOX_H = 80;
    private static final int BOX_W = 296;
    private static final int BOX_X = 812;
    private static final int GAP_PX = 15;
    private static final String TAG = "C11WHEEL";
    private static final int TEXT_COLOR = -1;
    private static final int TEXT_MAX_W = 220;
    private static final int TEXT_PX = 28;
    private static boolean added;
    private static AnimationDrawable anim;
    private static ImageView bars;
    private static String currentPkg;
    private static LinearLayout root;
    private static TextView title;
    private static WindowManager wm;
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static String lastText = "";

    private MediaOverlay() {
    }

    public static synchronized void update(final Context context, final String str, final String str2, final boolean z, final boolean z2) {
        synchronized (MediaOverlay.class) {
            H.post(new Runnable() { // from class: com.c11.media.MediaOverlay.1
                @Override // java.lang.Runnable
                public void run() {
                    if (!z2 || TextUtils.isEmpty(str2) || !Prefs.overlayOn(context)) {
                        MediaOverlay.hideNow();
                        return;
                    }
                    MediaOverlay.ensure(context);
                    if (MediaOverlay.root == null) {
                        return;
                    }
                    String unused = MediaOverlay.currentPkg = str;
                    if (!(MediaOverlay.added && MediaOverlay.root.getVisibility() == 0 && TextUtils.equals(str2, MediaOverlay.lastText))) {
                        MediaOverlay.title.setText(str2);
                        String unused2 = MediaOverlay.lastText = str2;
                    }
                    if (MediaOverlay.anim != null) {
                        if (z) {
                            if (!MediaOverlay.anim.isRunning()) {
                                MediaOverlay.anim.start();
                            }
                        } else {
                            MediaOverlay.anim.stop();
                        }
                    }
                    if (!MediaOverlay.added) {
                        // [v0.2.0 修复] added 标志可能与真实状态不一致（进程重启/异常后）
                        // addView 前先检查 root 是否已有父视图
                        try {
                            if (MediaOverlay.root.getParent() != null) {
                                // 已附着：先移除再重加，或直接认领
                                try {
                                    MediaOverlay.wm.removeView(MediaOverlay.root);
                                } catch (Throwable ignored) { }
                            }
                            MediaOverlay.wm.addView(MediaOverlay.root, MediaOverlay.params(context));
                            boolean unused3 = MediaOverlay.added = true;
                            return;
                        } catch (Throwable th) {
                            // 若仍失败（已被附着），认为已添加，避免刷屏
                            if (String.valueOf(th).contains("already been added")) {
                                boolean unused4 = MediaOverlay.added = true;
                                MediaOverlay.root.setVisibility(0);
                                return;
                            }
                            Log.w(MediaOverlay.TAG, "overlay add fail: " + th);
                            return;
                        }
                    }
                    MediaOverlay.root.setVisibility(0);
                }
            });
        }
    }

    public static synchronized void hide() {
        synchronized (MediaOverlay.class) {
            H.post(new Runnable() { // from class: com.c11.media.MediaOverlay.2
                @Override // java.lang.Runnable
                public void run() {
                    MediaOverlay.hideNow();
                }
            });
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void hideNow() {
        AnimationDrawable animationDrawable = anim;
        if (animationDrawable != null) {
            animationDrawable.stop();
        }
        LinearLayout linearLayout = root;
        if (linearLayout == null || !added) {
            return;
        }
        linearLayout.setVisibility(8);
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void ensure(Context context) {
        if (root != null) {
            return;
        }
        try {
            wm = (WindowManager) context.getSystemService("window");
            LinearLayout linearLayout = new LinearLayout(context);
            linearLayout.setOrientation(0);
            linearLayout.setGravity(17);
            linearLayout.setBackgroundColor(0);
            ImageView imageView = new ImageView(context);
            bars = imageView;
            imageView.setImageResource(R.drawable.anim_nowplaying);
            linearLayout.addView(bars, new LinearLayout.LayoutParams(-2, -2));
            if (bars.getDrawable() instanceof AnimationDrawable) {
                anim = (AnimationDrawable) bars.getDrawable();
            }
            TextView textView = new TextView(context);
            title = textView;
            textView.setTextColor(TEXT_COLOR);
            title.setTextSize(0, 28.0f);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setMaxWidth(TEXT_MAX_W);
            LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-2, -2);
            layoutParams.setMarginStart(GAP_PX);
            linearLayout.addView(title, layoutParams);
            linearLayout.setOnClickListener(new View.OnClickListener() { // from class: com.c11.media.MediaOverlay.3
                @Override // android.view.View.OnClickListener
                public void onClick(View view) {
                    if (MediaOverlay.currentPkg == null) {
                        return;
                    }
                    try {
                        Intent launchIntentForPackage = view.getContext().getPackageManager().getLaunchIntentForPackage(MediaOverlay.currentPkg);
                        if (launchIntentForPackage != null) {
                            launchIntentForPackage.addFlags(268435456);
                            view.getContext().startActivity(launchIntentForPackage);
                        }
                    } catch (Throwable unused) {
                    }
                }
            });
            root = linearLayout;
        } catch (Throwable unused) {
            root = null;
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static WindowManager.LayoutParams params(Context context) {
        WindowManager.LayoutParams layoutParams = new WindowManager.LayoutParams(BOX_W, BOX_H, 2038, 776, -3);
        layoutParams.gravity = 8388659;
        layoutParams.x = BOX_X;
        layoutParams.y = 0;
        return layoutParams;
    }
}
