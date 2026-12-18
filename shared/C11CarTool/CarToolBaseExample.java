package com.c11.examples.cartool;

import com.c11.base.BaseClient;

/**
 * C11CarTool 对接 C11Privilege 底座的最小示例（只读调用）。
 *
 * <p>编译时把 shared/C11Privilege/BaseClient.java 与本文件一起编译即可（纯 Java，无 Android 依赖）：</p>
 * <pre>
 *   javac -encoding UTF-8 -d out shared/C11Privilege/BaseClient.java shared/C11CarTool/CarToolBaseExample.java
 *   java -cp out com.c11.examples.cartool.CarToolBaseExample
 * </pre>
 *
 * <p>在车机上运行时应放到后台线程（HTTP 调用可能耗时；特别是 /api/exec 约 20s 以上）；
 * 这里用 main 演示。详细接口见 docs/C11Privilege.md 与 docs/reference/PROTOCOL.md。</p>
 */
public final class CarToolBaseExample {
    public static void main(String[] args) {
        // 1) 先探测底座是否可用；不可用就降级，不要假设底座一直在跑
        if (!BaseClient.available()) {
            System.out.println("C11Privilege 未运行（127.0.0.1:8092 无响应）");
            return;
        }

        // 2) 健康检查（注意：info() 里含当日 token，不要打进公开日志）
        String info = BaseClient.info();
        System.out.println("底座在线: " + (info != null && info.contains("\"success\":true")));

        // 3) 动态车辆状态：转向/车速/档位/方向盘/落锁（底层由 vsomeip 只读订阅提供）
        System.out.println("动态状态: " + BaseClient.state(null, false));

        // 4) 车辆静态信息（SystemSdkBridge；示例取 VIN）
        System.out.println("VIN 查询: " + BaseClient.vehicle("vin"));

        // 5) 方控状态查询（只读；设置模式/映射的示例见 shared/C11Media/MediaWheelExample.java）
        System.out.println("方控状态: " + BaseClient.wheel());

        // 6) 录像生命周期状态（Dvr 共用；只读示例见 shared/C11Dvr/DvrBaseExample.java）
        // System.out.println("录像状态: " + BaseClient.record());
    }
}
