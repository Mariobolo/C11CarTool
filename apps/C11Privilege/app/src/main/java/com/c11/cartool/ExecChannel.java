package com.c11.cartool;

/**
 * 命令执行通道抽象（[v0.6.0] P0-1）
 *
 * <h2>★ 为什么需要这个抽象</h2>
 * <p>历史问题：{@code Sh.run()} 默认走 ADB shell，形成循环依赖：</p>
 * <pre>
 *   底座要权限 → 要 ADB → 要用户点授权 → 用户嫌烦
 * </pre>
 * <p>这违反了 {@code docs/ARCHITECTURE.md} 原则 4「能力自足」：
 * <b>权限底座必须自己就是权限来源，不能依赖被授权方。</b></p>
 *
 * <h2>通道优先级（规范定义，见 docs/SPEC-PRIVILEGE.md）</h2>
 * <table>
 *   <tr><th>优先级</th><th>通道</th><th>身份</th><th>能力</th></tr>
 *   <tr><td>1</td><td>BRIDGE（通道3）</td><td>leapmotor 域 uid=0</td><td>任意命令</td></tr>
 *   <tr><td>2</td><td>LEAP_BINDER（通道1/2）</td><td>uid=0 进程代劳</td><td>特定接口</td></tr>
 *   <tr><td>3</td><td>ADB（通道4）</td><td>uid=2000</td><td>shell 命令</td></tr>
 *   <tr><td>4</td><td>LOCAL（兜底）</td><td>u0_aXXX</td><td>极少</td></tr>
 * </table>
 *
 * <p><b>★★ 关键</b>：ADB 是通道4，<b>不是主力</b>。通道3打通后，底座完全不依赖 ADB。</p>
 */
public interface ExecChannel {

    /** 通道标识（返回值 channel 字段用） */
    String name();

    /** 通道是否当前可用 */
    boolean available();

    /**
     * 执行命令。
     *
     * @param cmd     命令行
     * @param timeout 超时（毫秒）
     * @return 执行结果（含 channel 标识）
     */
    Sh.Result exec(String cmd, long timeout);

    /**
     * 通道能力描述（供 /api/info 展示）
     */
    String describe();
}
