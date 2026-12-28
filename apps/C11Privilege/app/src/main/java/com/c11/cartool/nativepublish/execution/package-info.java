/**
 * helper 进程执行端口（ADR-005）：定义由受信任规划/守卫边界产出的不可变执行计划与后端契约。
 * 本包不依赖 Android/HTTP/JobManager 或具体通道；具体 c11d 等实现位于 {@code .c11d} 适配器子包。
 */
package com.c11.cartool.nativepublish.execution;
