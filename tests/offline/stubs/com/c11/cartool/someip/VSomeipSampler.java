package com.c11.cartool.someip;
import android.content.Context;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
public final class VSomeipSampler {
    public static final AtomicInteger CALLS = new AtomicInteger();
    public static volatile long delayMs = 0L;
    public static volatile Map<Integer, String> result = new LinkedHashMap<Integer, String>();
    public static Map<Integer, String> sampleCan(Context ctx, int[] events, int seconds) {
        CALLS.incrementAndGet();
        try { Thread.sleep(delayMs); } catch (InterruptedException ignored) { }
        return new LinkedHashMap<Integer, String>(result);
    }
}