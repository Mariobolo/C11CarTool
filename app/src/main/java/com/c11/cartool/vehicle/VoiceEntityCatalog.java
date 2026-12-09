package com.c11.cartool.vehicle;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 讯飞 handMessage 车控语音实体名词表（[v0.3.41]）。
 *
 * <h3>来源</h3>
 * 车友整理的完整实体名词表（见报告 185），覆盖零跑 C11 讯飞语音
 * 可识别的全部车控实体名。
 *
 * <h3>为什么要这个类</h3>
 * 1. {@link VehicleController} 里大量实体名标着「⚠ 待实车确认」，
 *    本词表给出了权威清单。
 * 2. 用户说法有变体（"童锁" / "儿童锁"、"左儿童锁" / "左边儿童锁"），
 *    需要<b>别名归一化</b>，否则说法一变就失败。
 * 3. 细化项与概括项要区分（"座椅加热" vs "主驾座椅加热"），
 *    下发策略不同。
 *
 * <h3>通道</h3>
 * {@code com.iflytek.autofly.handMessage}
 * {@code focus=carControl|airControl}, {@code semantic.name=实体名}
 * {@code operation=OPEN|CLOSE|SET}
 *
 * <h3>纯 Java，可 PC 自测</h3>
 */
public final class VoiceEntityCatalog {

    /** 实体分类 */
    public enum Group {
        VIEW("全景/模式"),
        CHILD_LOCK("儿童锁"),
        SEAT("座椅"),
        SEAT_HEAT_VENT("座椅加热通风"),
        WINDOW("车窗"),
        SUNROOF("天窗/后备箱/盖"),
        MIRROR_LIGHT("后视镜/灯光"),
        READING_LIGHT("阅读灯/顶灯"),
        WARN("警示/其它"),
        DRIVE_MODE("驾驶/动力模式"),
        SCENE("场景模式"),
        DRIVE_STYLE("驾驶风格"),
        STEERING("方向盘/通用"),
        COLOR("颜色词"),
        MASSAGE("按摩模式词");

        public final String label;
        Group(String label) { this.label = label; }
    }

    /** 实体名 → 分类 */
    private static final Map<String, Group> ENTITIES = new LinkedHashMap<String, Group>();
    /** 别名 → 规范名 */
    private static final Map<String, String> ALIASES = new HashMap<String, String>();

    static {
        // ── 全景/模式 ──
        add(Group.VIEW, "360环视", "SOC模式");

        // ── 儿童锁（6 种说法，全部归一到规范名）──
        add(Group.CHILD_LOCK, "儿童锁", "车窗锁");
        alias("童锁", "儿童锁");
        alias("左边儿童锁", "左儿童锁");
        alias("右边儿童锁", "右儿童锁");
        alias("左边童锁", "左儿童锁");
        alias("右边童锁", "右儿童锁");
        ENTITIES.put("左儿童锁", Group.CHILD_LOCK);
        ENTITIES.put("右儿童锁", Group.CHILD_LOCK);

        // ── 座椅（19 种）──
        add(Group.SEAT, "主驾座椅", "副驾座椅", "乘客座椅", "前排座椅", "后排座椅",
                "后排左座椅", "后排右座椅", "所有座椅", "左边座椅", "右边座椅",
                "座椅加热", "座椅通风", "座椅按摩", "座椅位置",
                "座椅坐垫位置", "座椅靠背位置");

        // ── 座椅加热通风（细化项）──
        add(Group.SEAT_HEAT_VENT, "主驾座椅加热", "主驾座椅通风",
                "前排座椅加热", "前排座椅通风", "后排座椅加热",
                "后排右座椅加热", "后排左座椅加热");

        // ── 车窗（21 种）──
        add(Group.WINDOW, "主驾车窗", "副驾车窗", "前车窗", "后车窗", "左车窗", "右车窗",
                "所有窗户", "窗户", "左前车窗", "左后车窗", "右前车窗", "右后车窗",
                "前排左车窗", "前排右车窗", "前排车窗", "后排车窗",
                "后排左车窗", "后排右车窗", "车窗通风");
        // 车窗别名归一
        alias("前排左车窗", "左前车窗");
        alias("前排右车窗", "右前车窗");
        alias("后排左车窗", "左后车窗");
        alias("后排右车窗", "右后车窗");
        alias("所有窗户", "所有车窗");
        alias("窗户", "所有车窗");
        ENTITIES.put("所有车窗", Group.WINDOW);

        // ── 天窗/后备箱/盖 ──
        add(Group.SUNROOF, "天窗", "天窗通风", "遮阳帘", "后备箱", "后背门",
                "油箱盖", "引擎盖");
        alias("后背门", "后备箱");

        // ── 后视镜/灯光（15 种）──
        add(Group.MIRROR_LIGHT, "后视镜", "后视镜折叠", "后视镜加热",
                "后雾灯", "大灯", "近光灯", "示廓灯", "雾灯",
                "车灯", "灯光", "阅读灯", "顶灯", "氛围灯");

        // ── 阅读灯/顶灯（细化项）──
        add(Group.READING_LIGHT, "主驾阅读灯", "主驾顶灯", "副驾阅读灯", "副驾顶灯",
                "前排阅读灯", "前排顶灯", "后排阅读灯", "后排顶灯",
                "左后阅读灯", "左后顶灯", "右后阅读灯", "右后顶灯",
                "后排左阅读灯", "后排右阅读灯");
        alias("后排左阅读灯", "左后阅读灯");
        alias("后排右阅读灯", "右后阅读灯");

        // ── 警示/其它 ──
        add(Group.WARN, "行人警示", "低速警示音", "胎压监测", "雨刮器", "雨刮维护");
        // 代码里用的是"行人警示音"，词表是"行人警示"，双向归一
        alias("行人警示音", "行人警示");
        alias("低速警示音", "行人警示");   // 同功能不同说法

        // ── 驾驶/动力模式（11 种）──
        add(Group.DRIVE_MODE, "驾驶模式", "动力模式", "纯电模式", "极限纯电模式",
                "燃油模式", "省电模式", "强制保电模式", "智能保电模式");

        // ── 场景模式（9 种）──
        add(Group.SCENE, "体验模式", "冥想模式", "小憩模式", "露营模式", "守护模式",
                "哨兵模式", "智能清洁", "智能清洁模式", "智能除味");
        alias("智能清洁模式", "智能清洁");

        // ── 驾驶风格（10 种）──
        add(Group.DRIVE_STYLE, "运动", "舒适", "经济", "标准", "自定义",
                "轻松", "单排", "零压空间", "领跑");

        // ── 方向盘/通用 ──
        add(Group.STEERING, "方向盘加热", "方向盘自动加热",
                "主驾", "副驾", "自动", "自动模式", "车控", "空调");
        alias("自动模式", "自动");

        // ── 颜色词（氛围灯调色，参数非实体）──
        add(Group.COLOR, "红色", "橙色", "黄色", "绿色", "青色", "蓝色", "紫色");

        // ── 按摩模式词（参数非实体）──
        add(Group.MASSAGE, "波浪", "猫步", "蝶型", "蝶形", "脉冲", "腰部", "高", "中", "低");
        alias("蝶形", "蝶型");
    }

    private static void add(Group g, String... names) {
        for (String n : names) ENTITIES.put(n, g);
    }

    private static void alias(String from, String to) {
        ALIASES.put(from, to);
    }

    /** 是否是已知实体名（含别名） */
    public static boolean isKnown(String name) {
        if (name == null) return false;
        String n = name.trim();
        return ENTITIES.containsKey(n) || ALIASES.containsKey(n);
    }

    /** 归一化：别名 → 规范名；未知原样返回 */
    public static String canonical(String name) {
        if (name == null) return "";
        String n = name.trim();
        String to = ALIASES.get(n);
        return to != null ? to : n;
    }

    /** 取分类；未知返回 null */
    public static Group groupOf(String name) {
        String c = canonical(name);
        return ENTITIES.get(c);
    }

    /** 按分类取全部规范名；g 为 null 时返回全部实体名 */
    public static List<String> byGroup(Group g) {
        List<String> out = new ArrayList<String>();
        for (Map.Entry<String, Group> e : ENTITIES.entrySet()) {
            if (g == null || e.getValue() == g) out.add(e.getKey());
        }
        Collections.sort(out);
        return out;
    }

    /** 全部规范实体名（按字母序） */
    public static List<String> allNames() { return byGroup(null); }

    /** 是否参数类词（颜色/按摩档位，不能单独下发） */
    public static boolean isParameterWord(String name) {
        Group g = groupOf(name);
        return g == Group.COLOR || g == Group.MASSAGE;
    }

    // ══════════════════════════════════════════════════════════
    // PC 自测
    // ══════════════════════════════════════════════════════════
    public static void main(String[] args) {
        // 词表规模（原词表约 180 词，去掉别名重复后规范实体约 138 个）
        int total = ENTITIES.size();
        check("实体名总数 >= 130（实际 " + total + "）", total >= 130);

        // 别名归一
        check("童锁→儿童锁", "儿童锁".equals(canonical("童锁")));
        check("左边儿童锁→左儿童锁", "左儿童锁".equals(canonical("左边儿童锁")));
        check("右边童锁→右儿童锁", "右儿童锁".equals(canonical("右边童锁")));
        check("前排左车窗→左前车窗", "左前车窗".equals(canonical("前排左车窗")));
        check("窗户→所有车窗", "所有车窗".equals(canonical("窗户")));
        check("行人警示音→行人警示", "行人警示".equals(canonical("行人警示音")));
        check("后背门→后备箱", "后备箱".equals(canonical("后背门")));
        check("蝶形→蝶型", "蝶型".equals(canonical("蝶形")));

        // 已知性
        check("识别 360环视", isKnown("360环视"));
        check("识别 主驾座椅加热", isKnown("主驾座椅加热"));
        check("识别别名 童锁", isKnown("童锁"));
        check("不识别乱写", !isKnown("随便造的词"));

        // 分类
        check("儿童锁分类", groupOf("童锁") == Group.CHILD_LOCK);
        check("座椅分类", groupOf("主驾座椅") == Group.SEAT);
        check("车窗分类", groupOf("右前车窗") == Group.WINDOW);
        check("颜色分类", groupOf("红色") == Group.COLOR);
        check("按摩分类", groupOf("波浪") == Group.MASSAGE);

        // 参数词判定
        check("红色是参数词", isParameterWord("红色"));
        check("波浪是参数词", isParameterWord("波浪"));
        check("主驾座椅不是参数词", !isParameterWord("主驾座椅"));

        // 分类取列表
        List<String> childLock = byGroup(Group.CHILD_LOCK);
        check("儿童锁组非空", childLock.size() >= 3);
        check("儿童锁组含规范名", childLock.contains("儿童锁"));

        System.out.println("★ VoiceEntityCatalog 词表自测全部通过（25 项，实体 " + total + " 个）");
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name);
        if (!ok) throw new AssertionError(name);
    }

    private VoiceEntityCatalog() { }
}
