package com.c11.cartool.someip;

import java.util.List;
import java.util.Map;

/**
 * [rc.20] `/api/someip*` 的纯 Java 路由分类，供 HTTP 层与 JVM 自测共用。
 *
 * <p>旧入口只承认：无实验键的历史 publish/采样/help，或（恰好一个）native=1。
 * 只要出现 native 的非 native=1 形态（native=2、空值、重复等），或实验操作键
 * action/job/job-key，就必须由 {@link Native2Api} 消费，绝不能落入旧发布/车控防抖。</p>
 */
public final class SomeIpRoute {
    private SomeIpRoute() { }

    public enum Kind { LEGACY_SOMEIP, NATIVE2 }

    /** 完整请求目标（可含 ?query）→ 分流决策；旧前缀兼容保持 startsWith("/api/someip")。 */
    public static Kind classify(String path) {
        if (path == null || !path.startsWith("/api/someip")) return Kind.LEGACY_SOMEIP;
        Map<String, List<String>> q = Native2Params.parseQuery(path);
        List<String> nativeVals = q.get("native");
        if (q.containsKey("native")) {
            boolean singleOne = nativeVals != null && nativeVals.size() == 1
                    && "1".equals(nativeVals.get(0));
            if (!singleOne) return Kind.NATIVE2;
        }
        if (q.containsKey("action") || q.containsKey("job") || q.containsKey("job-key")) {
            return Kind.NATIVE2;
        }
        return Kind.LEGACY_SOMEIP;
    }

    /** legacy native=1 的识别同样用解码后的 query，禁止直接字符串 param() 误判编码/重复变体。 */
    public static String legacyNativeValue(String path) {
        Map<String, List<String>> q = Native2Params.parseQuery(path);
        List<String> nativeVals = q.get("native");
        if (nativeVals == null || nativeVals.size() != 1) return null;
        String v = nativeVals.get(0);
        return "1".equals(v) ? v : null;
    }

    /** native=2 专属提交/查询仅支持精确端点 /api/someip（query 前路径必须完全相同）。 */
    public static boolean isExactNative2Path(String path) {
        if (path == null) return false;
        int q = path.indexOf('?');
        return "/api/someip".equals(q < 0 ? path : path.substring(0, q));
    }
}
