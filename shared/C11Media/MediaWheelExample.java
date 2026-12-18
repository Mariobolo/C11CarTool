package com.c11.examples.media;

import com.c11.base.BaseClient;

/**
 * C11Media 使用底座方控接口的最小示例。
 *
 * <p>默认只读查询；配置方控模式/按键映射的调用放在注释里，按需取消注释。
 * 编译（纯 Java）：</p>
 * <pre>
 *   javac -encoding UTF-8 -d out shared/C11Privilege/BaseClient.java shared/C11Media/MediaWheelExample.java
 *   java -cp out com.c11.examples.media.MediaWheelExample
 * </pre>
 *
 * <p>当前 /api/wheel 支持 12 键映射与 ?test= 调试；真实 WHEEL 4353/20737/18176 事件源与
 * CAN 媒体键 45102/45103/45108 的统一去重由底座事件总线/ActiveLink 后续接入（见 docs/C11Media.md）。</p>
 */
public final class MediaWheelExample {
    public static void main(String[] args) {
        if (!BaseClient.available()) {
            System.out.println("C11Privilege 未运行（127.0.0.1:8092 无响应）");
            return;
        }

        // 1) 查看当前方控状态：模式(pass/forward/custom)、12 键列表、映射表
        System.out.println("方控状态: " + BaseClient.wheel());

        // 2) 只读查看动态状态（车速/档位等；方控联动可能用到）
        System.out.println("动态状态: " + BaseClient.state(null, false));

        // 3) 配置类调用示例（会改变底座方控行为，按需取消注释）：
        // pass = 全部放行原厂处理；forward = 转发给原厂并执行映射；custom = 完全接管
        // System.out.println("切换 forward: " + BaseClient.wheelMode("forward", "com.leapmotor.radio"));
        // 12 个事件键：4105 音量滚轮、4112 音乐、4114 语音、4115 自定义、4116 自动泊车、
        // 4118 静音、4119 低速提示音、4120 解锁、4128 后视镜、4129 静音精简、4130 息屏、4131 360 环视
        // 动作语法：launch:<pkg> / media:play|pause|playpause|next|prev|stop / publish:<svc>,<evt>,<value>
        // System.out.println("绑定音乐键: " + BaseClient.wheelKey(4112, "media:playpause"));

        // 4) 调试：模拟触发按键（不需要真实按键事件源；会执行对应动作）
        // System.out.println("模拟触发 4112: " + BaseClient.wheelTest(4112));
    }
}
