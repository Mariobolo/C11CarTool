package com.c11.cartool.nativepublish.jobs;

import java.security.SecureRandom;
import java.util.Base64;

/** 生产作业身份生成：16 字节 jobId / 32 字节 jobKey，Base64URL 无填充，不可预测。 */
public final class SecureJobIdentityGenerator implements JobIdentityGenerator {
    private static final int JOB_ID_BYTES = 16;
    private static final int JOB_KEY_BYTES = 32;
    private final SecureRandom random = new SecureRandom();

    @Override public JobIdentity next() {
        byte[] id = new byte[JOB_ID_BYTES];
        byte[] key = new byte[JOB_KEY_BYTES];
        random.nextBytes(id);
        random.nextBytes(key);
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        return new JobIdentity(enc.encodeToString(id), enc.encodeToString(key));
    }
}
