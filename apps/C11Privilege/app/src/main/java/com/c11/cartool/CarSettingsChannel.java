package com.c11.cartool;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

import com.c11.cartool.car.CarControlManager;
import com.c11.cartool.link.MiniJson;

import java.util.Map;

/**
 * 固定车控的 Android 适配：只把 {@code com.c11.cartool.car} 的纯 Java 契约接到
 * {@link android.provider.Settings.Global}，不放宽任何白名单/参数校验。
 *
 * <p>本适配不调用 sh/ADB/原始广播/SOME-IP，也不做本地 shell 回退：
 * 读取用 {@code Settings.Global.getString}，写入用 {@code Settings.Global.putString}（仅一次）。
 * 写入是否成功只以 {@link CarControlManager} 的严格回读为准。</p>
 *
 * <p>Manifest 声明 {@code WRITE_SECURE_SETTINGS} 不等于已授予；{@link #canWrite()}
 * 运行时校验自身权限，未授予时核心在写入前即返回 1204。</p>
 */
public final class CarSettingsChannel implements CarControlManager.SettingsGate {

    private final Context appCtx;

    public CarSettingsChannel(Context appCtx) {
        this.appCtx = appCtx;
    }

    @Override
    public boolean canWrite() {
        try {
            return appCtx != null
                    && appCtx.checkCallingOrSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public String read(String key) throws Exception {
        return Settings.Global.getString(appCtx.getContentResolver(), key);
    }

    @Override
    public boolean write(String key, String value) throws Exception {
        return Settings.Global.putString(appCtx.getContentResolver(), key, value);
    }

    /** 服务端审计落盘：每次 /api/car/* 调用一条结构化 JSON；事件不含 token。 */
    public static CarControlManager.AuditSink auditSink() {
        return new CarControlManager.AuditSink() {
            @Override
            public void record(Map<String, Object> event) {
                Logger.info("Audit", MiniJson.stringify(event));
            }
        };
    }
}
