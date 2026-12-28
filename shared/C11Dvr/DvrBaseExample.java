package com.c11.examples.dvr;

import com.c11.base.BaseClient;

/**
 * C11Dvr 与底座录像生命周期接口的最小示例（只读；不会删除/清理任何文件）。
 *
 * <p>编译（纯 Java）：</p>
 * <pre>
 *   javac -encoding UTF-8 -d out shared/C11Privilege/BaseClient.java shared/C11Dvr/DvrBaseExample.java
 *   java -cp out com.c11.examples.dvr.DvrBaseExample
 * </pre>
 *
 * <p>当前底座提供 {@code /api/record}：录像用量/片段列表、目录/水位设置、能否继续录、
 * 手动清理、标记重要、删除片段。DVR 负责录制内核（取帧/编码/落盘），存储决策=
 * 外置卷优先 + SAF（用户选择目录后查空间，过小警示；不自动降级写内部）。</p>
 */
public final class DvrBaseExample {
    public static void main(String[] args) {
        if (!BaseClient.available()) {
            System.out.println("C11Privilege 未运行（127.0.0.1:8092 无响应）");
            return;
        }

        // 1) 查询当前录像用量与片段列表（只读）
        System.out.println("录像状态: " + BaseClient.record());

        // 2) 查询现在是否还能继续录（会按水位尝试自动清理旧片段，谨慎在真机调用）
        // System.out.println("能否继续录: " + BaseClient.recordCanContinue());

        // 3) 标记重要片段（重要片段不会被自动清理；参数示例，取消注释前先确认真实片段名）
        // String clip = "2026-12-18_11-30-00_000.mp4";
        // System.out.println("标记重要: " + BaseClient.recordMark(clip, true));

        // 4) 修改水位（high/low 百分比）：属于配置写入，示例仅注释
        // System.out.println("设置水位: " + BaseClient.recordWater(85, 60));

        // 5) 手动清理/删除：有破坏性，示例不默认执行
        // System.out.println("清理: " + BaseClient.recordClean());
    }
}
