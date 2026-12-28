package com.c11.cartool.adblib;

import android.util.Base64;

/**
 * AdbBase64 的 Android 实现（[v0.8.0]）
 *
 * <p>tananaev/adblib 把 Base64 抽象成接口，以便脱离 Android 环境使用。
 * 这里用 Android 的 {@link Base64} 实现。</p>
 */
public final class AndroidBase64 implements AdbBase64 {

    @Override public String encodeToString(byte[] data) {
        // ★ NO_WRAP：不添加换行（ADB 要求）
        return Base64.encodeToString(data, Base64.NO_WRAP);
    }
}
