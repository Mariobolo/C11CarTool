package com.c11.cartool;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

/**
 * C11Privilege 授权底座服务（[v0.1.0]）
 *
 * <h3>职责（按 C11Suite/README.md 规划）</h3>
 * <ol>
 *   <li><b>内部接口（全权限）</b>：供 C11CarTool / C11Dvr / C11Media 调用
 *       <ul>
 *         <li>{@code /api/logserver}  —— 启停 leap_logcat (uid0)</li>
 *         <li>{@code /api/leap-bridge} —— leapmotor 域 Binder 调用</li>
 *         <li>{@code /api/df-probe}    —— DF 页缓存写前提验证</li>
 *       </ul>
 *   </li>
 *   <li><b>★ 车友公开接口（只读）</b>：能力查询 / VIN / 只读信号
 *       —— 用调用方 UID 白名单区分（待实现）</li>
 * </ol>
 *
 * <h3>架构原则</h3>
 * <p>本应用是【权限底座】，独立于功能应用。功能应用（C11CarTool 等）
 * 不再内嵌权限代码，而是通过 HTTP 调用本底座端口 <b>8092</b>。</p>
 *
 * <h3>安全约束（用户红线）</h3>
 * <ul>
 *   <li>★ START_NOT_STICKY：被杀后不自启</li>
 *   <li>★ 不写 init.rc / 不装开机自启</li>
 *   <li>★ 不写系统分区</li>
 *   <li>★ SELinux 保持 Enforcing</li>
 * </ul>
 */
public final class PrivilegeService extends Service {

    private static final String TAG = "PrivilegeSvc";

    private PrivilegeWebServer web;

    @Override public void onCreate() {
        super.onCreate();
        Log.i(TAG, "C11Privilege 授权底座启动 (v0.1.0)");

        // 初始化基础设施（Sh 需要 appContext 做 ADB 密钥存储）
        try {
            Sh.setContext(getApplicationContext());
            Log.i(TAG, "Sh.setContext OK");
        } catch (Throwable t) {
            Log.w(TAG, "Sh.setContext 失败: " + t);
        }

        // ★ [v0.7.0 P2-1] 生成鉴权 token（每次启动随机，写入私有文件）
        try {
            String token = AuthToken.init(getApplicationContext());
            Log.i(TAG, "鉴权 token 已就绪 (" + token.substring(0, 8) + "...)");
        } catch (Throwable t) {
            Log.e(TAG, "AuthToken.init 失败: " + t);
        }

        // 启动权限底座 HTTP 服务（端口 8092）
        try {
            web = new PrivilegeWebServer(getApplicationContext());
            Log.i(TAG, "权限底座 HTTP 服务已就绪");
        } catch (Throwable t) {
            Log.e(TAG, "权限底座 HTTP 启动失败: " + t);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // ★ START_NOT_STICKY：不作开机自启，被杀不重启
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        // TODO: Binder 接口（规划中的"权限用 Binder"通道）
        return null;
    }

    @Override public void onDestroy() {
        if (web != null) {
            try { web.stop(); } catch (Throwable ignored) { }
        }
        Log.i(TAG, "C11Privilege 授权底座停止");
        super.onDestroy();
    }
}
