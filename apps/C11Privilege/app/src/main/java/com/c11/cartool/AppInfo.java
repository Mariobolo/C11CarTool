package com.c11.cartool;

import android.content.Context;
import android.content.pm.PackageInfo;

/**
 * 应用版本与功能清单。
 *
 * <p>版本常量只是构建期基线与兜底；主界面、日志、崩溃头一律通过
 * {@link #runtimeVersion(Context)} / {@link #runtimeVersionCode(Context)}
 * 读取系统已安装 APK 的真实版本，不再手写版本号。</p>
 *
 * 命名规范：0.x，测试阶段使用。
 */
public final class AppInfo {

    private AppInfo() {}

    /** 构建期版本基线（仅在读取已安装包失败时兜底） */
    public static final String VERSION = "0.1.6";

    /** 内部版本号构建期基线（兜底） */
    public static final int VERSION_CODE = 7;

    /** 运行时版本名（PackageManager 实测值；读取失败/为空回退 {@link #VERSION}）。 */
    public static String runtimeVersion(Context ctx) {
        try {
            if (ctx != null) {
                PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                return pickVersion(pi == null ? null : pi.versionName, VERSION);
            }
        } catch (Throwable ignored) { }
        return VERSION;
    }

    /** 运行时 versionCode（PackageManager 实测值；读取失败回退 {@link #VERSION_CODE}）。 */
    public static int runtimeVersionCode(Context ctx) {
        try {
            if (ctx != null) {
                PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                return pickVersionCode(pi == null ? 0L : pi.getLongVersionCode(), VERSION_CODE);
            }
        } catch (Throwable ignored) { }
        return VERSION_CODE;
    }

    /** 纯函数：版本名优先取已安装包的值，缺失/空白时回退。 */
    static String pickVersion(String installed, String fallback) {
        if (installed == null) return fallback;
        String v = installed.trim();
        return v.isEmpty() ? fallback : v;
    }

    /** 纯函数：versionCode 为正数才采用，否则回退。 */
    static int pickVersionCode(long installed, int fallback) {
        return installed > 0L ? (int) installed : fallback;
    }

    /** 应用显示名 */
    public static final String APP_NAME = "C11 车控";

    /** 标题栏完整标识 */
    public static final String TITLE = "🚗 " + APP_NAME + " v" + VERSION;

    /**
     * 当前版本功能清单（首页 / 说明展示）。每行一条。
     */
    public static final String FEATURE_LIST =
            "- 毛玻璃主题：彩色光晕壁纸 + 半透明玻璃块（高光 + 描边 + 圆角）\n"
            + "- 网格化桌面：主页上下纵向滚动，小模块拼接、宽度自适应、自动换行\n"
            + "- 统一小模块：数值 / 步进 / 开关 / 动作四类，1×1、2×1 小格，约 65 个模块\n"
            + "- 自适应宽度：全屏 12 列、1/2 宽 6 列、1/3 宽 4 列，字号 / 触摸对齐车机设计指南\n"
            + "- 另有 📊 全车信号清单 / 🎛 全部车控两页，状态条点击切换\n"
            + "- 取消工程模式：一键诊断、日志导出、手机扫码测控全部前端直达\n"
            + "- 全部车控页：车控命令全量平铺、分组展示；同一功能多通道并列标注，上机分别试即可标定\n"
            + "- 信号清单：支持按名称 / 渠道 / 分组搜索，分组可折叠；多渠道同名各占一行\n"
            + "- 开关成对：灯光 / 童锁 / 后视镜加热 / 车窗锁等给出明确「开 / 关」按钮，避免只能开不能关\n"
            + "- 车窗：每窗 全关 / 微开 / 半开 / 全开 四档，弹窗滑杆可自定义开度，真实开度回写\n"
            + "- 空调座舱：主副驾温度 / 风量步进 + AC / 最大制冷 / 内外循环 / 前后除霜 / 运行模式\n"
            + "- 数据方块：电量 / 续航 / 电压 / 电流 / 功率 / 车外温度 / 胎压胎温 / 车门 / PM2.5 / 四路音量，5s 自动刷新\n"
            + "- 三态显示：加载中 / 已获取 / 获取失败，读不到明确标注，不放假数据\n"
            + "- 手机扫码测控：Web 服务随 App 自启，同 WiFi 网段手机扫码即可遥控与看日志\n"
            + "- ADB：打开即自动连接（127.0.0.1 + wlan0 多地址候选，最多 6 次），保活重连";
}
