package com.c11.cartool.update;

/**
 * [2026-12-17 更新中心 v1] 已发布模块登记表。
 *
 * <p>每个模块在同一个 GitHub/Gitee 仓库下用独立 tag 前缀与资产前缀发布 release：
 * tag 形如 {@code c11privilege-v0.1.0-exp.1}，资产形如 {@code C11Privilege-v0.1.0-exp.1.apk}。
 * 更新中心按前缀识别模块，比较 APK 的 versionCode（优先）与版本名。</p>
 *
 * <p>签名证书固定为当前实验构建使用的 Android Debug 证书 SHA-256；
 * 已安装模块还会与设备上实际证书比对。后续换正式签名时同步更新此表。</p>
 */
public final class UpdateRegistry {

    /** 当前实验版 APK 的签名证书 SHA-256（CN=Android Debug） */
    public static final String DEBUG_CERT_SHA256 =
            "967db0db697dbe130e99fe29c01e5592b4f60a4efc712db716bd0927a9d3ca8b";

    /** GitHub 仓库（注意用户名大小写） */
    public static final String GITHUB_OWNER = "Mariobolo";
    public static final String GITHUB_REPO = "C11CarTool";
    /** Gitee 镜像仓库（注意用户名大小写） */
    public static final String GITEE_OWNER = "MarioBolo";
    public static final String GITEE_REPO = "C11CarTool";

    public static final String PLATFORM_GITHUB = "github";
    public static final String PLATFORM_GITEE = "gitee";

    public static final class Module {
        public final String id;
        public final String name;
        public final String pkg;
        public final String tagPrefix;
        public final String assetPrefix;
        public final String expectedCertSha256;

        Module(String id, String name, String pkg, String tagPrefix, String assetPrefix, String cert) {
            this.id = id;
            this.name = name;
            this.pkg = pkg;
            this.tagPrefix = tagPrefix;
            this.assetPrefix = assetPrefix;
            this.expectedCertSha256 = cert;
        }
    }

    public static final Module[] MODULES = new Module[] {
            new Module("privilege", "C11Privilege 底座", "com.c11.privilege",
                    "c11privilege-v", "C11Privilege-", DEBUG_CERT_SHA256),
            new Module("dvr", "C11Dvr 行车记录", "com.c11.dvr",
                    "c11dvr-v", "C11Dvr-", DEBUG_CERT_SHA256),
            new Module("cartool", "C11CarTool 车控", "com.c11.cartool",
                    "c11cartool-v", "C11CarTool-", DEBUG_CERT_SHA256),
            new Module("media", "C11Media 媒体", "com.c11.media",
                    "c11media-v", "C11Media-", DEBUG_CERT_SHA256)
    };

    public static Module byId(String id) {
        if (id == null) return null;
        for (Module m : MODULES) if (m.id.equals(id)) return m;
        return null;
    }

    private UpdateRegistry() { }
}
