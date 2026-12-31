package com.c11.cartool.dashboard;

import org.json.JSONArray;
import org.json.JSONObject;

/** 纯 Java 的 flicker 透明度关键帧，规范周期由宿主控制；不替换 blink/pulse 时钟。 */
final class FlickerPolicy {
    static final int MAX_FRAMES = 32;
    static final class Clip {
        final int count;
        final long periodMs, atMs;
        final float base;
        final int[] durationMs;
        final float[] alpha;
        static final Clip IDLE = new Clip(200,0,1,0,new int[0],new float[0]);
        private Clip(long periodMs, long atMs, float base, int count, int[] durationMs, float[] alpha) {
            this.periodMs=periodMs;this.atMs=atMs;this.base=base;this.count=count;this.durationMs=durationMs;this.alpha=alpha;
        }
        long activeMs() { long t=0;for(int i=0;i<count;i++)t+=durationMs[i];return t; }
    }
    private static double finite(Object v) { return v instanceof Number?((Number)v).doubleValue():Double.NaN; }
    private static double number(JSONObject o,String k,double def,double low,double high) {
        double d=finite(o.opt(k));return Double.isFinite(d)?Math.max(low,Math.min(high,d)):def;
    }
    /** 不修改主题 JSON；空帧或非 flicker 的原时钟不替换。钳制后保留必须的变化边界。 */
    static Clip compile(JSONObject anim) {
        if(anim==null||!"flicker".equals(String.valueOf(anim.opt("type")==null?"":anim.opt("type")).trim().toLowerCase(java.util.Locale.US)))return null;
        JSONArray frames=anim.optJSONArray("frames");
        if(frames==null||frames.length()==0)return Clip.IDLE;
        int[] ds=new int[MAX_FRAMES];float[] os=new float[MAX_FRAMES];int kept=0;
        for(int i=0;i<frames.length()&&kept<MAX_FRAMES;i++) {
            JSONArray pair=frames.optJSONArray(i);
            if(pair==null||pair.length()<2)continue;
            double d=finite(pair.opt(0)),a=finite(pair.opt(1));
            if(!Double.isFinite(d)||!Double.isFinite(a))continue;
            ds[kept]=(int)Math.round(Math.max(33,Math.min(10000,d)));
            os[kept]=(float)Math.max(0,Math.min(1,a));
            kept++;
        }
        if(kept==0)return Clip.IDLE;
        int[] ts=new int[kept];float[] as=new float[kept];
        System.arraycopy(ds,0,ts,0,kept);System.arraycopy(os,0,as,0,kept);
        long period=Math.round(number(anim,"periodMs",200,200,60000));
        long at=Math.round(number(anim,"atMs",0,-60000,60000));
        float base=(float)number(anim,"base",1,0,1);
        return new Clip(period,at,base,kept,ts,as);
    }
    /** 规范周期内的局部相位；atMs 负值同样前复核对。 */
    static float alphaAt(Clip a,long localMs) {
        if(a==null||a.count==0)return 1f;
        long phase=mod(localMs+a.atMs,a.periodMs);
        for(int i=0;i<a.count;i++) {
            int d=a.durationMs[i];
            if(phase<d)return a.alpha[i];
            phase-=d;
        }
        return a.base;
    }
    static long nextDelta(Clip a,long localMs) {
        if(a==null||a.count==0)return Long.MAX_VALUE;
        long active=a.activeMs(),period=mod(localMs+a.atMs,a.periodMs);
        if(period<active) {
            long p=period;
            for(int d:a.durationMs) { if(p<d)return d-p;p-=d; }
            return Long.MAX_VALUE;
        }
        return a.periodMs-period;
    }
    static long mod(long a,long p) { long r=a%p;return r<0?r+p:r; }
    /** 每个渲染实例独立单调时钟；大步前进不重放漏掉的关键帧；回退不往回播放。 */
    static final class Clock {
        boolean started;
        long sampleAt, localAt, localMs;
        void start(long nowMs) { started=true;sampleAt=nowMs;localAt=0;localMs=0; }
        /** 仅原生计时器/真实主机时钟调用；非单调帧不会倒退；暂停间隔只补一次低频相位。 */
        void advance(long nowMs) {
            if(!started) { start(nowMs);return; }
            long elapsed=nowMs-sampleAt;
            if(elapsed>=0) { localMs+=Math.min(elapsed,1000);sampleAt=nowMs; }
        }
        /** 只读采样：单调时钟给当前相位；同时间重复绘制不增加相位。 */
        long localAt(long nowMs) {
            if(!started) return 0;
            long elapsed=nowMs-sampleAt;
            return elapsed>=0?localMs+Math.min(elapsed,1000):localMs;
        }
    }
}
