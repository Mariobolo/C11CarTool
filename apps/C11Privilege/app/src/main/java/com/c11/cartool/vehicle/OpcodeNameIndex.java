package com.c11.cartool.vehicle;

import android.content.Context;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 全车信号名字典（数据源：「C11 全车信号名清单 4398 个」）。
 *
 * <p>资源：assets/signals/opcode_names_4398.txt，每行格式 {@code OPCODE_<域>_<信号名>}，
 * 其中第一段固定为 OPCODE，第二段为域（ADAS / VCU / BCM / HVAC / BMS …），其余为信号名。
 *
 * <p><b>定位</b>：名字级静态字典，只做「域 / 信号名 / 完整 OPCODE」检索，供排查
 * 与标定时反查信号归属；<b>不含</b> eventId 数字、单位、bit 位，也不参与实时值解析，
 * 与 {@link LogcatVehicleSource#EVENTS}（实测 eventId → 中文名）严格分开，
 * eventId → 名字的映射仍需真机/signals.json 对照后逐条补进 EVENTS，此处不臆测。
 */
public final class OpcodeNameIndex {

    /** 字典一行：域、信号名、完整 OPCODE 名。 */
    public static final class Entry {
        public final String domain;
        public final String name;
        public final String code;

        Entry(String domain, String name, String code) {
            this.domain = domain;
            this.name = name;
            this.code = code;
        }
    }

    private static List<Entry> ALL;
    private static final Object LOCK = new Object();

    private OpcodeNameIndex() {}

    /** 全量字典（进程内只加载一次）。 */
    public static List<Entry> all(Context ctx) {
        synchronized (LOCK) {
            if (ALL == null) ALL = load(ctx);
            return ALL;
        }
    }

    /** 搜索：空 q 返回全量；非空时匹配 域 / 信号名 / 完整 OPCODE（忽略大小写）。 */
    public static List<Entry> search(Context ctx, String q) {
        List<Entry> all = all(ctx);
        if (q == null || q.trim().isEmpty()) return all;
        String key = q.trim().toLowerCase(Locale.US);
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : all) {
            if (e.domain.toLowerCase(Locale.US).contains(key)
                    || e.name.toLowerCase(Locale.US).contains(key)
                    || e.code.toLowerCase(Locale.US).contains(key)) {
                out.add(e);
            }
        }
        return out;
    }

    private static List<Entry> load(Context ctx) {
        List<Entry> out = new ArrayList<Entry>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(
                    ctx.getAssets().open("signals/opcode_names_4398.txt"), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                int i1 = line.indexOf('_');
                int i2 = i1 < 0 ? -1 : line.indexOf('_', i1 + 1);
                if (i2 < 0) continue; // 格式不符（无域分隔）时跳过，不臆测
                String domain = line.substring(i1 + 1, i2);
                String name = line.substring(i2 + 1);
                out.add(new Entry(domain, name, line));
            }
        } catch (IOException e) {
            // 资源缺失/损坏不崩溃：返回空表，页面显示"无匹配信号名"
        } finally {
            if (r != null) {
                try { r.close(); } catch (IOException ignored) {}
            }
        }
        return out;
    }
}
