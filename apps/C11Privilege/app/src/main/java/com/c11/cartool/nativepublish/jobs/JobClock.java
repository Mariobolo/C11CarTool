package com.c11.cartool.nativepublish.jobs;

/** 作业引擎时钟端口（毫秒）；测试可注入确定性/故障时钟。 */
public interface JobClock {
    long nowMs();
}
