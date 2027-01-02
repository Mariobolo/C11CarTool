package com.c11.dvr.remote;

/**
 * [0.1.0-rc.24 远程查看准备] 远程查看控制面状态机（纯 Java，无 Android/网络/相机实现）。
 *
 * <p>设计依据：车友 LpCam 的按需查看流程——网页下发 watch{channel,seq}/stop，车机才开始取流/编码，
 * 最后一位观看者离开后释放相机；命令带单调序号防异步乱序。本类为自研纯状态机，不照搬代码。</p>
 *
 * <p><b>安全默认</b>：{@code enabled=false}，必须由本机用户显式 {@link #setEnabled(boolean,long)} 后才接受
 * watch；禁用立即停止当前流并拒绝新 watch。通道白名单默认 {0,1,2}（车内/环视/正前，具体映射由上层决定），
 * 不在白名单的通道直接拒绝。{@link Port} 仅抽象启停，不含真实相机/编码器/WebSocket/TLS/鉴权实现；
 * 未接入任何现有流程，不改变本地录制行为。</p>
 *
 * <p>语义：</p>
 * <ul>
 *   <li>序号必须严格大于已接受序号，否则视为陈旧命令忽略；</li>
 *   <li>watch 同一活动通道只续期、不重启；watch 不同通道先 stop 旧通道再 start 新通道；</li>
 *   <li>start 失败保持 IDLE 且不残留 activeChannel；stop 异常仍尽量清除活动状态（best-effort）；</li>
 *   <li>stop 立即释放；超过 idleStopMs（默认 4000ms）没有新的 watch/同通道续期则 tick() 自动停流；</li>
 *   <li>对端断开 {@link #onPeerDisconnected(long)} 停止当前流并复位序号（新连接从 1 重新开始）。</li>
 * </ul>
 */
public final class RemoteViewSession {
    public enum State { IDLE, STREAMING }

    /** 相机/编码/推流的启停端口（真实实现由后续接线提供；测试用假端口）。 */
    public interface Port {
        /** 启动指定通道取流/编码；true=成功，false/异常=失败。 */
        boolean startChannel(int channel);
        /** 停止并释放当前取流/编码（应幂等，可抛异常）。 */
        void stopChannel();
    }

    public static final int[] DEFAULT_CHANNELS = {0, 1, 2};
    public static final long DEFAULT_IDLE_STOP_MS = 4000L;

    private final Port port;
    private final int[] allowedChannels;
    private final long idleStopMs;

    private boolean enabled = false;
    private State state = State.IDLE;
    private int activeChannel = -1;
    private int lastSeq = 0;
    private long lastViewerAtMs = -1L;
    private String lastError = "";

    public RemoteViewSession(Port port) {
        this(port, DEFAULT_CHANNELS, DEFAULT_IDLE_STOP_MS);
    }

    public RemoteViewSession(Port port, int[] allowedChannels, long idleStopMs) {
        if (port == null) throw new IllegalArgumentException("port required");
        this.port = port;
        this.allowedChannels = (allowedChannels == null || allowedChannels.length == 0)
                ? DEFAULT_CHANNELS.clone() : allowedChannels.clone();
        this.idleStopMs = Math.max(0L, idleStopMs);
    }

    private boolean allowed(int channel) {
        for (int c : allowedChannels) if (c == channel) return true;
        return false;
    }

    /** 本机用户总开关（默认 false）。禁用立即停流、复位序号并拒绝后续 watch。 */
    public synchronized void setEnabled(boolean on, long nowMs) {
        if (!on) {
            if (activeChannel != -1) stopActiveInternal();
            enabled = false;
            lastSeq = 0;
            lastViewerAtMs = -1L;
            lastError = "disabled";
        } else {
            enabled = true;
            if (state == State.STREAMING && activeChannel == -1) state = State.IDLE;
            lastError = "";
        }
    }

    public synchronized boolean isEnabled() { return enabled; }
    public synchronized State state() { return state; }
    public synchronized int activeChannel() { return activeChannel; }
    public synchronized int lastSeq() { return lastSeq; }
    public synchronized long lastViewerAtMs() { return lastViewerAtMs; }
    public synchronized String lastError() { return lastError; }
    public synchronized long idleStopMs() { return idleStopMs; }

    /**
     * 处理 watch 命令。
     *
     * @return true=已在该通道取流（含同通道续期）；false=被拒绝（未启用/序号陈旧/通道不允许/启动失败）
     */
    public synchronized boolean onWatch(int channel, int seq, long nowMs) {
        if (!enabled) { lastError = "remote view disabled"; return false; }
        if (seq <= lastSeq) { lastError = "stale sequence"; return false; }
        if (!allowed(channel)) { lastError = "channel not allowed"; return false; }
        lastSeq = seq;
        if (activeChannel == channel) {
            lastViewerAtMs = nowMs;
            lastError = "";
            return true;
        }
        if (activeChannel != -1) stopActiveInternal();
        boolean ok = false;
        try {
            ok = port.startChannel(channel);
        } catch (Throwable t) {
            lastError = "start failed: " + t.getClass().getSimpleName();
        }
        if (ok) {
            activeChannel = channel;
            state = State.STREAMING;
            lastViewerAtMs = nowMs;
            lastError = "";
            return true;
        }
        activeChannel = -1;
        state = State.IDLE;
        lastViewerAtMs = -1L;
        if (lastError == null || lastError.isEmpty()) lastError = "start channel failed";
        return false;
    }

    /**
     * 处理 stop 命令：立即停流。陈旧序号忽略；无活动流时接受命令但不调用端口。
     */
    public synchronized boolean onStop(int seq, long nowMs) {
        if (seq <= lastSeq) { lastError = "stale sequence"; return false; }
        lastSeq = seq;
        lastError = "";
        if (activeChannel != -1) stopActiveInternal();
        return true;
    }

    /**
     * 周期调用：活动流超过 idleStopMs 无新 watch/续期则自动停流释放。
     *
     * @return true=本次 tick 触发了停流
     */
    public synchronized boolean tick(long nowMs) {
        if (!enabled || activeChannel == -1 || lastViewerAtMs < 0 || idleStopMs <= 0) return false;
        if (nowMs - lastViewerAtMs < idleStopMs) return false;
        stopActiveInternal();
        lastError = "idle timeout";
        return true;
    }

    /**
     * 对端连接断开：停止当前流并复位序号/观看时间，避免旧序号阻塞新连接；不自动禁用本机总开关。
     */
    public synchronized void onPeerDisconnected(long nowMs) {
        if (activeChannel != -1) stopActiveInternal();
        lastSeq = 0;
        lastViewerAtMs = -1L;
        lastError = "peer disconnected";
    }

    private void stopActiveInternal() {
        try {
            port.stopChannel();
        } catch (Throwable t) {
            lastError = "stop failed: " + t.getClass().getSimpleName();
        }
        activeChannel = -1;
        state = State.IDLE;
        lastViewerAtMs = -1L;
    }
}
