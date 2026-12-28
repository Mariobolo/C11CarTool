package com.c11.media;

import android.content.Context;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import com.leapmotor.systemsdk.ICarStatusCallback;
import com.leapmotor.systemsdk.ISystemSDK;

import java.lang.reflect.Method;

/**
 * [v1.2.0] ★ 方控绑定 —— 通过零跑 system_sdk_service 的官方回调接收方向盘按键。
 *
 * <h2>为什么走这条路（报告 309/310）</h2>
 * <p>用户指出的真实架构：</p>
 * <pre>
 *   方向盘 → CAN → 零跑 system_sdk_service
 *        → 回调 ICarStatusCallback.onWheelMusicCallback(direction)
 *        → 我们收到后，用系统媒体控制逻辑转发给当前播放器
 * </pre>
 *
 * <p>零跑官方 SDK 提供了这个接口
 * （com.leapmotor.systemsdk.LeapSystemSDK.regCarStatusCallback），
 * 三个使用它的 APK：导航应用、CarService、语音应用。</p>
 *
 * <h2>优势</h2>
 * <ul>
 *   <li>{@code system_sdk_service} 我们有权限访问（sepolicy 允许 untrusted_app）</li>
 *   <li>不需要 ADB、不需要 root、不需要 SYSTEM_ALERT_WINDOW</li>
 *   <li>这是「官方绑定」机制，比监听广播可靠</li>
 * </ul>
 */
public final class WheelBinding {

    private static final String TAG = "C11WHEEL";
    private static final String SERVICE_NAME = "system_sdk_service";

    /** 最近一次收到的原始 direction 值（供校准和 UI 显示） */
    public static volatile int lastDirection = Integer.MIN_VALUE;
    /** 累计收到的次数 */
    public static volatile int hitCount = 0;

    private static ICarStatusCallback callback;
    private static boolean bound = false;

    private WheelBinding() { }

    /**
     * 连接 system_sdk_service 并注册方控回调。
     *
     * @return true = 注册成功
     */
    public static synchronized boolean bind(final Context ctx) {
        if (bound && callback != null) {
            Log.i(TAG, "方控已绑定，跳过");
            return true;
        }
        try {
            // android.os.ServiceManager 是 @hide，用反射获取
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            Method getService = smClass.getMethod("getService", String.class);
            IBinder binder = (IBinder) getService.invoke(null, SERVICE_NAME);
            if (binder == null) {
                Log.w(TAG, "system_sdk_service 不存在");
                return false;
            }
            Log.i(TAG, "拿到 system_sdk_service: " + binder);

            ISystemSDK sdk = ISystemSDK.Stub.asInterface(binder);
            if (sdk == null) {
                Log.w(TAG, "asInterface 返回 null");
                return false;
            }

            if (callback == null) {
                callback = new ICarStatusCallback.Stub() {
                    @Override
                    public void onCarShiftCallback(int i) {
                        // 档位变化，暂不处理
                    }

                    @Override
                    public void onCarSpeedCallback(double d) {
                        // 车速变化，暂不处理
                    }

                    @Override
                    public void onWheelMusicCallback(int direction) {
                        /*
                         * ★★★ 方控按键到达！
                         *
                         * direction 是零跑定义的「方向/动作」值。
                         * 具体取值需要上机实测校准（下面 mapDirection 先按
                         * car.hmi.music.BROADCAST 的语义推测 1/2/3）。
                         */
                        lastDirection = direction;
                        hitCount++;
                        Log.i(TAG, "★★ 方控回调 direction=" + direction
                                + " (第 " + hitCount + " 次)");

                        int keyCode = mapDirection(direction);
                        if (keyCode == 0) {
                            Log.i(TAG, "direction=" + direction + " 未映射，忽略");
                            return;
                        }
                        // 复用 BridgeService 的下发逻辑（含防抖）
                        try {
                            BridgeService.perform(ctx, keyCode);
                        } catch (Throwable t) {
                            Log.w(TAG, "perform 失败: " + t);
                        }
                    }
                };
            }

            sdk.regCarStatusCallback(callback);
            bound = true;
            Log.i(TAG, "★★★★ 方控回调注册成功（绑定完成）");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "方控绑定失败: " + t);
            return false;
        }
    }

    /** 解绑。 */
    public static synchronized void unbind() {
        if (callback == null) return;
        try {
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            Method getService = smClass.getMethod("getService", String.class);
            IBinder binder = (IBinder) getService.invoke(null, SERVICE_NAME);
            if (binder != null) {
                ISystemSDK sdk = ISystemSDK.Stub.asInterface(binder);
                if (sdk != null) {
                    sdk.unRegCarStatusCallback(callback);
                    Log.i(TAG, "方控回调已注销");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "unbind 失败: " + t);
        }
        bound = false;
    }

    public static boolean isBound() {
        return bound;
    }

    /**
     * direction → KeyEvent 映射。
     *
     * <p>★ 初始推测（按 car.hmi.music.BROADCAST 的 action 语义）：
     * <pre>
     *   1 = 上一曲  → KEYCODE_MEDIA_PREVIOUS (88)
     *   2 = 下一曲  → KEYCODE_MEDIA_NEXT     (87)
     *   3 = 播放暂停 → KEYCODE_MEDIA_PLAY_PAUSE (85)
     * </pre>
     * 上机后用 {@link #lastDirection} 记录的真实值校准。</p>
     */
    private static int mapDirection(int direction) {
        switch (direction) {
            case 1:  return 88;   // 上一曲
            case 2:  return 87;   // 下一曲
            case 3:  return 85;   // 播放/暂停
            default: return 0;
        }
    }
}
