package com.c11.cartool.dashboard;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 主题 ID/文件名安全策略（纯 Java，可离线 JVM 测试）。
 *
 * <p>主题文件只允许位于私有 themes 目录内、由严格 ID 派生文件名；内置/保留 ID 不可作为用户文件导入、
 * 查找或删除，杜绝 ../、路径分隔符与保留 ID 遮蔽。</p>
 */
public final class ThemeIdPolicy {
    public static final int MAX_ID_LENGTH = 64;
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0," + (MAX_ID_LENGTH - 1) + "}$");
    private static final Set<String> RESERVED = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "default", "minimal_clear", "full", "full_clear", "oem_lake",
            "builtin_style_1", "builtin_style_2", "builtin_style_3", "builtin_style_4")));
    public static final String SUFFIX = ".cpdash.json";

    private ThemeIdPolicy() { }

    public static boolean isValid(String id) {
        return id != null && ID.matcher(id).matches();
    }

    public static boolean isReserved(String id) {
        return id != null && RESERVED.contains(id);
    }

    /** 可作为私有目录中用户主题文件名的 ID：语法合法且非内置/保留。 */
    public static boolean isStoredId(String id) {
        return isValid(id) && !isReserved(id);
    }

    /** 仅允许非保留安全 ID 生成存储文件名；调用方仍必须把根目录固定为应用私有 themes 目录。 */
    public static String fileNameFor(String id) {
        if (!isStoredId(id)) throw new IllegalArgumentException("主题 id 不合法或为保留 id");
        return id + SUFFIX;
    }

    /** 从目录文件名还原安全存储 ID；不合法、保留 ID 或后缀不匹配返回 null。 */
    public static String idFromFileName(String fileName) {
        if (fileName == null || !fileName.endsWith(SUFFIX)) return null;
        String id = fileName.substring(0, fileName.length() - SUFFIX.length());
        return isStoredId(id) ? id : null;
    }
}
