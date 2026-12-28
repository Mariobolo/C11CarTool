/**
 * 受管原生发布领域基础（纯 Java，不依赖 Android/进程/通道/文件/网络）。
 *
 * <p>ADR-001/002/003：本包是 native2 长期路线的领域与端口归属；适配器
 * （c11d、直接进程、未来的 OEM/服务后端）放在外围并通过 Provider 合同接入。
 * P1 阶段先落可测的值对象/不变量，再逐步接入现有路径；不得在此包内调用
 * {@code Sh}/{@code C11dChannel}/{@code ProcessBuilder}/{@code getprop} 或 Android API。</p>
 */
package com.c11.cartool.nativepublish;
