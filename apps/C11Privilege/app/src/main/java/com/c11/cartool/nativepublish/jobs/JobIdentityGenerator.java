package com.c11.cartool.nativepublish.jobs;

/** 作业身份生成端口；生产用 SecureRandom，测试用确定性序列。 */
public interface JobIdentityGenerator {
    JobIdentity next();
}
