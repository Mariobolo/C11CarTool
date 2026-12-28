/**
 * 纯 Java 作业引擎（ADR-006）：单活动槽位、有界存储/TTL、取消/关闭与终态收尾。
 * 不依赖 Android/HTTP/c11d/旧 Guard；后端、执行器、时钟、身份生成都通过构造注入。
 */
package com.c11.cartool.nativepublish.jobs;
