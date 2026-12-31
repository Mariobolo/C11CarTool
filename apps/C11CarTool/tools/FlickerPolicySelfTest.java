package com.c11.cartool.dashboard;

import org.json.JSONArray;
import org.json.JSONObject;

/** v1.17 flicker 纯 JVM 门禁、定时计算与时钟隔离；不是 Android 实机帧率测试。 */
public final class FlickerPolicySelfTest {
    private static int pass, fail;
    private static void ok(String name, boolean v) {
        if(v)pass++;else fail++;
        System.out.println((v ? "PASS " : "FAIL ")+name);
    }
    private static void near(String name, double actual, double expect, double tol) {
        ok(name, Double.isFinite(actual) && Math.abs(actual-expect) <= tol);
    }
    private static FlickerPolicy.Clip compile(String x) throws Exception {
        return FlickerPolicy.compile(new JSONObject(x));
    }
    public static void main(String[] args) throws Exception {
        FlickerPolicy.Clip c = compile("{\"type\":\"flicker\",\"periodMs\":400,\"atMs\":0,\"base\":0.8,\"frames\":[[40,0.1],[60,0.65]]}");
        ok("compile 2-clip flicker", c != null && c.count==2 && c.periodMs==400 && c.atMs==0 && c.activeMs()==100);
        near("burst start is first alpha", FlickerPolicy.alphaAt(c,0),0.1f,0);
        near("end first instant in second alpha", FlickerPolicy.alphaAt(c,40),0.65f,0);
        near("after burst uses base", FlickerPolicy.alphaAt(c,100),0.8f,0);
        near("base continues to period end", FlickerPolicy.alphaAt(c,399),0.8f,0);
        near("next period begins again", FlickerPolicy.alphaAt(c,400),0.1f,0);
        near("data is not mutated by rendering", Float.intBitsToFloat(Float.floatToIntBits(FlickerPolicy.alphaAt(c,40))),0.65f,0);
        near("next wake hits burst end", FlickerPolicy.nextDelta(c,0),40,0);
        near("next wake hits base return", FlickerPolicy.nextDelta(c,40),60,0);
        near("idle base waits a continuous period", FlickerPolicy.nextDelta(c,100),300,0);
        near("late idle countdown", FlickerPolicy.nextDelta(c,399),1,0);
        FlickerPolicy.Clip neg = compile("{\"type\":\"flicker\",\"periodMs\":400,\"atMs\":-300,\"base\":0.2,\"frames\":[[33,0.85],[67,0.1]]}");
        near("negative atMs wrapped to in-burst base", FlickerPolicy.alphaAt(neg,0),0.2f,0);
        near("negative atMs falls in second clip", FlickerPolicy.alphaAt(neg,33),0.2f,0);
        // -300ms mod 400ms is 100ms, already inside the both-clip active span after a negative offset. Next actual change is next period's burst start at 233ms.
        near("at phase 0 after negative offset, base holds for 100ms", FlickerPolicy.alphaAt(neg,100),0.2f,0);
        // Flicker occurs at local 200..300; on the following 300..320 base, a burst reentry happens at 320.
        near("at end of second clip next state is base", FlickerPolicy.nextDelta(neg,133),167,0);
        near("next burst reenters at first clip", FlickerPolicy.alphaAt(neg,300),0.85f,0);
        near("next burst enters second clip", FlickerPolicy.alphaAt(neg,333),0.1f,0);
        near("clip boundary delay after reentry", FlickerPolicy.nextDelta(neg,300),33,0);
        FlickerPolicy.Clip one = compile("{\"type\":\"flicker\",\"frames\":[[50,0.25]]}");
        ok("one frame accepted and defaults period 200", one.count==1 && one.periodMs==200 && one.base==1);
        ok("non-flicker uses original behavior", compile("{\"type\":\"blink\",\"periodMs\":500,\"frames\":[[50,0.25]]}")==null);
        FlickerPolicy.Clip input = compile("{\"type\":\"flicker\",\"periodMs\":90000,\"atMs\":-70000,\"base\":7,\"frames\":[[40.4,2],[1],[1.2,-3],[490,3],null,[400,5],[\"x\",1]]}");
        // 缺少成对数值的项忽略，越界值钳制；40.4→40,1.2→33,490→490,400→400 共4帧。
        ok("clamps period, at and base", input.periodMs==60000 && input.atMs==-60000 && input.base==1);
        ok("clamps key durations 33..10000 and opacity 0..1", input.count==4 && input.durationMs[0]==40 && input.durationMs[1]==33 && input.durationMs[2]==490 && input.alpha[1]==0f && input.alpha[2]==1f);
        FlickerPolicy.Clip blocked=compile("{\"type\":\"flicker\",\"frames\":[]}");
        ok("empty frames become inert clip, not a blink", blocked!=null && blocked.count==0 && FlickerPolicy.alphaAt(blocked,12)==1);
        ok("inert clip never schedules", FlickerPolicy.nextDelta(blocked,12)==Long.MAX_VALUE);
        // JSONObject.NULL is not treated as missing: no frames means an unrecognized animation, not effective flicker.
        FlickerPolicy.Clip absent=compile("{\"type\":\"flicker\"}");
        ok("absent frames are inert and not a blink", absent!=null && absent.count==0 && FlickerPolicy.nextDelta(absent,0)==Long.MAX_VALUE);
        boolean malformedObjectRejected=false; try { ThemeModel.parse(model("{\"type\":\"flicker\",\"frames\":[{\"durationMs\":50}]}")); } catch (Exception expected) { malformedObjectRejected=true; }
        ok("ThemeModel rejects objects as frame pairs", malformedObjectRejected);
        ok("ThemeModel accepts canonical flicker", ThemeModel.parse(model("{\"type\":\"flicker\",\"periodMs\":300,\"atMs\":-100,\"frames\":[[50,0.25],[70,1.0]]}")).layers != null);
        ok("ThemeModel normalizes type spelling", ThemeModel.parse(model("{\"type\":\" Flicker \",\"frames\":[[50,0.4]]}")).layers != null);
        for (String bad : new String[]{"{\"type\":\"flicker\",\"frames\":[]}","{\"type\":\"flicker\",\"frames\":[50,0.25]}","{\"type\":\"flicker\",\"frames\":[[50,0.25,3]]}","{\"type\":\"flicker\",\"frames\":[70,\"wrong\"]}","{\"type\":\"flicker\",\"periodMs\":\"Unsafe\",\"frames\":[[50,0.4]]}","{\"type\":\"flicker\",\"periodMs\":true,\"frames\":[[50,0.4]]}"}) {
            boolean rejected=false; try { ThemeModel.parse(model(bad)); } catch (Exception expected) { rejected=true; }
            ok("ThemeModel rejects malformed "+bad, rejected);
        }
        FlickerPolicy.Clip limited=compile("{\"type\":\"flicker\",\"frames\":["+"[40,0.5],".repeat(40)+"[40,0.5]]}");
        ok("Theme limits flicker to first 32 clips", limited.count==32 && limited.activeMs()==1280);
        FlickerPolicy.Clock clock = new FlickerPolicy.Clock();
        near("unstarted local clock does not inherit host epoch",clock.localAt(100_000),0,0);
        clock.start(100_000);
        clock.advance(100_016);
        near("monotonic advance",clock.localAt(100_016),16,0);
        near("duplicate timestamp adds no playback",clock.localAt(100_016),16,0);
        near("clock rollback freezes time",clock.localAt(99_990),16,0);
        clock.advance(100_016); clock.advance(150_000);
        near("large background pause clamps to 1s for periodic ticker",clock.localAt(150_000),1016,0);
        FlickerPolicy.Clock other=new FlickerPolicy.Clock(); other.start(100_000);
        near("separate theme clock never inherits phase",other.localAt(100_016),16,0);
        near("first clock independent after another starts",clock.localAt(150_016),1032,0);
        System.out.println("RESULT pass="+pass+" fail="+fail);
        if(fail!=0)System.exit(1);
    }
    private static String model(String anim) {
        return "{\"schemaVersion\":1,\"minEngineVersion\":\"1.19\",\"meta\":{\"id\":\"flicker_test\",\"name\":\"flicker_test\",\"author\":\"test\",\"version\":\"1\",\"description\":\"flicker policy regression fixture\"},\"tokens\":{\"dark\":{\"glow\":\"#44FFFFFF\"}},\"layers\":[{\"id\":\"glow\",\"type\":\"rect\",\"x\":0,\"y\":0,\"w\":32,\"h\":32,\"fill\":\"@glow\",\"anim\":"+anim+"}]}";
    }
}
