package com.c11.cartool.nativepublish.composition;

import com.c11.cartool.nativepublish.profile.ProfileSchemaException;
import com.c11.cartool.nativepublish.profile.ReadOnlyJsonProfileRepository;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 组合根 Profile 资源加载适配器（ADR-010）：从 classpath 读取严格 JSON 并交给只读仓库校验。
 * 资源缺失/JSON 或 schema 非法时抛出异常，由调用方 fail-closed；不回退硬编码名单、不读设备/网络。
 */
public final class ProfileResourceLoader {
    private ProfileResourceLoader() { }

    public static ReadOnlyJsonProfileRepository loadRepository(String resourcePath)
            throws IOException, ProfileSchemaException {
        if (resourcePath == null || resourcePath.isEmpty()) {
            throw new IllegalArgumentException("resourcePath 不能为空");
        }
        if (!resourcePath.startsWith("/")) {
            throw new IllegalArgumentException("resourcePath 必须为 classpath 绝对路径（以 / 开头）");
        }
        InputStream in = ProfileResourceLoader.class.getResourceAsStream(resourcePath);
        if (in == null) throw new IOException("profile 资源不存在: " + resourcePath);
        final String text;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            text = new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
        return ReadOnlyJsonProfileRepository.fromJson(text);
    }
}
