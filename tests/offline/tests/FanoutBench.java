import com.c11.cartool.link.*;
import java.util.*;

/**
 * 2026-12-19 多应用分发微基准：同一份测试源码分别编译运行于 exp.7 基线（git HEAD）与工作树增强版。
 * 纯 JVM 相对对照，不代表车机绝对性能。参数：clients rounds
 */
public class FanoutBench {
    static final String[] FIELD_SETS = {
            "[\"speed\",\"gear\",\"batteryVoltage\",\"batteryCurrent\",\"steeringAngle\"]",
            "[\"speed\",\"gear\"]",
            "[\"batteryVoltage\",\"batteryCurrent\",\"steeringAngle\"]",
            "[\"speed\",\"steeringAngle\",\"motorCurrentURaw\"]"
    };

    public static void main(String[] args) throws Exception {
        int n = args.length > 0 ? Integer.parseInt(args[0]) : 64;
        int rounds = args.length > 1 ? Integer.parseInt(args[1]) : 5;
        // JVM 预热（不计入结果）
        runEvents(n, 400);
        runTelemetry(n, 30, true);
        runTelemetry(n, 30, false);
        for (int r = 1; r <= rounds; r++) {
            long ev = runEvents(n, 2000);
            long[] telH = runTelemetry(n, 120, true);
            long[] telM = runTelemetry(n, 120, false);
            System.out.println("ROUND " + r + " clients=" + n
                    + " events2000_ms=" + ms(ev)
                    + " telHomogeneous_ms=" + ms(telH[0]) + " telHomogeneous_frames=" + telH[1]
                    + " telMixed_ms=" + ms(telM[0]) + " telMixed_frames=" + telM[1]);
        }
    }

    static double ms(long ns) { return Math.round(ns / 10000.0) / 100.0; }

    static ActiveLinkManager newManager(int n) {
        return new ActiveLinkManager(600000, 10000, 15000, 5000, n + 4, 1000);
    }

    static ActiveLinkManager.StreamHandle attach(ActiveLinkManager m, String appId, String subscriptions) throws Exception {
        Map<String, Object> r = MiniJson.parseObject(m.register(
                "{\"appId\":\"" + appId + "\",\"subscriptions\":" + subscriptions + "}", "tok"));
        if (!Boolean.TRUE.equals(r.get("success"))) throw new IllegalStateException("register failed: " + r);
        ActiveLinkManager.StreamHandle h = m.attachStream((String) r.get("clientId"), (String) r.get("sessionToken"));
        String hello = h.poll(2000);
        if (hello == null) throw new IllegalStateException("no hello");
        return h;
    }

    static long runEvents(int n, int count) throws Exception {
        ActiveLinkManager m = newManager(n);
        List<ActiveLinkManager.StreamHandle> hs = new ArrayList<ActiveLinkManager.StreamHandle>();
        for (int i = 0; i < n; i++) {
            hs.add(attach(m, "bench.ev." + i, "[{\"topic\":\"signal.*\",\"mode\":\"edge\"}]"));
        }
        // 预热少量发布，随后清空队列残留
        for (int i = 0; i < 20; i++) m.publishSignal("signal.warm", String.valueOf(i));
        drain(hs);
        long t0 = System.nanoTime();
        for (int i = 0; i < count; i++) {
            Map<String, Object> extra = new LinkedHashMap<String, Object>();
            extra.put("raw", "value-" + i);
            m.publishSignal("signal.bench", String.valueOf(i), extra);
        }
        long dt = System.nanoTime() - t0;
        m.shutdown();
        return dt;
    }

    static void drain(List<ActiveLinkManager.StreamHandle> hs) {
        for (ActiveLinkManager.StreamHandle h : hs) {
            try { while (h.poll(1L) != null) { } } catch (Throwable ignored) { }
        }
    }

    /**
     * 返回 [updateTelemetry 活跃耗时 ns 总和, 会话实际收到(生成)的 telemetry 帧总数]。
     * rateHz=50 -> 每 21ms 调一次 updateTelemetry；只累计调用自身耗时，不含 sleep。
     */
    static long[] runTelemetry(int n, int updates, boolean homogeneous) throws Exception {
        ActiveLinkManager m = newManager(n);
        List<ActiveLinkManager.StreamHandle> hs = new ArrayList<ActiveLinkManager.StreamHandle>();
        for (int i = 0; i < n; i++) {
            int set = homogeneous ? 0 : (i % FIELD_SETS.length);
            hs.add(attach(m, "bench.tel." + i, "[{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":50,\"fields\":"
                    + FIELD_SETS[set] + "}]"));
        }
        LinkedHashMap<String, Object> values = new LinkedHashMap<String, Object>();
        values.put("speed", 10.5); values.put("gear", "D"); values.put("batteryVoltage", 345.5);
        values.put("batteryCurrent", 0.4); values.put("steeringAngle", -2.8);
        values.put("motorCurrentURaw", 0); values.put("motorCurrentWRaw", 0); values.put("locked", Boolean.TRUE);
        long total = 0L;
        for (int i = 0; i < updates; i++) {
            values.put("speed", 10.0 + i);
            values.put("batteryVoltage", 345.0 + (i % 10) * 0.1);
            values.put("steeringAngle", -2.8 + i * 0.01);
            long a = System.nanoTime();
            m.updateTelemetry(values);
            long b = System.nanoTime();
            total += (b - a);
            if (i < updates - 1) Thread.sleep(21L);
        }
        long frames = 0;
        for (ActiveLinkManager.StreamHandle h : hs) {
            String f;
            while ((f = h.poll(1L)) != null) {
                if (f.contains("\"type\":\"telemetry\"")) frames++;
            }
        }
        m.shutdown();
        return new long[]{total, frames};
    }
}
