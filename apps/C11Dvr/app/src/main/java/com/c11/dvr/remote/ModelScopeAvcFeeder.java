package com.c11.dvr.remote;

import java.util.Arrays;
import java.util.List;

/**
 * [0.1.0-rc.36 远程发布准备] H.264 Annex-B 访问单元 → 魔搭/LpCam 设备桥喂流器（纯 Java，无 Android/相机/编码器依赖）。
 *
 * <p>用途：任何产出 H.264 Annex-B access unit（含关键帧/SPS/PPS 与 ptsUs）的编码器回调，都可通过本类
 * 调 {@link ModelScopeDeviceBridge#offerConfig(byte[])} / {@link ModelScopeDeviceBridge#offerFrame(boolean,long,byte[])}：
 * 复用 {@link AvccFraming} 提取 SPS/PPS 生成 AVCDecoderConfigurationRecord、剥离配置 NAL 并转 4 字节长度前缀 AVCC，
 * 识别含 IDR(5) 的关键帧。</p>
 *
 * <ul>
 *   <li><b>配置安全</b>：在收到 SPS+PPS 之前，所有帧（含关键帧）都不会提交给桥，避免浏览器收到不可解码的 IDR；
 *       配置变化（SPS/PPS 字节不同）会更新缓存，在该帧关键帧前使用新配置。</li>
 *   <li><b>每个关键帧前重发配置</b>：桥的 {@code RemoteStreamQueue} 在 stop/切通道/重连后被清空并重新等待 IDR；
 *       在关键帧前调用 {@code offerConfig} 可确保新队列/新桥都有正确配置。{@code offerConfig} 后紧接
 *       {@code offerFrame(key)}；若发送线程抢先单独发出一份配置，属合法重复配置且无害。</li>
 *   <li><b>失败语义</b>：桥为空/已关闭/未激活或队列拒绝时返回 false 并计数，不抛异常；非关键帧在配置缺失或
 *       等 IDR 时由队列/喂流器丢弃，不阻塞编码线程（仅内存与快速调用）。</li>
 *   <li><b>统计</b>：inputUnits/configUpdates/configSent/keyframesForwarded/framesForwarded/
 *       droppedEmpty/droppedNoConfig/droppedNoTarget/droppedByBridge。</li>
 * </ul>
 *
 * <p>边界：仅 H.264 Annex-B 字节层与桥调用适配，不采集/编码画面、不启动线程、不建网络连接；未接入真实
 * MediaCodec/AIS 取流编码器，未在车机验证；帧率/码率/时延/时钟回绕由真实编码调用方负责。</p>
 */
public final class ModelScopeAvcFeeder {
    public static final class Stats {
        public final long inputUnits;
        public final long configUpdates;
        public final long configSent;
        public final long keyframesForwarded;
        public final long framesForwarded;
        public final long droppedEmpty;
        public final long droppedNoConfig;
        public final long droppedNoTarget;
        public final long droppedByBridge;
        public final boolean hasConfig;
        public final int configBytes;

        Stats(ModelScopeAvcFeeder f) {
            this.inputUnits = f.inputUnits;
            this.configUpdates = f.configUpdates;
            this.configSent = f.configSent;
            this.keyframesForwarded = f.keyframesForwarded;
            this.framesForwarded = f.framesForwarded;
            this.droppedEmpty = f.droppedEmpty;
            this.droppedNoConfig = f.droppedNoConfig;
            this.droppedNoTarget = f.droppedNoTarget;
            this.droppedByBridge = f.droppedByBridge;
            this.hasConfig = f.config != null;
            this.configBytes = f.config == null ? 0 : f.config.length;
        }
    }

    private byte[] config;
    private long inputUnits = 0;
    private long configUpdates = 0;
    private long configSent = 0;
    private long keyframesForwarded = 0;
    private long framesForwarded = 0;
    private long droppedEmpty = 0;
    private long droppedNoConfig = 0;
    private long droppedNoTarget = 0;
    private long droppedByBridge = 0;

    /** 兼容直接传 supervisor：使用其当前 bridge（无则按 droppedNoTarget 处理）。 */
    public synchronized boolean feed(ModelScopeDeviceSupervisor supervisor, byte[] annexB, long ptsUs) {
        return feed(supervisor == null ? null : supervisor.current(), annexB, ptsUs);
    }

    /**
     * 喂入一个 H.264 Annex-B 访问单元。返回 true=该访问单元已提交给桥（关键帧已先提交配置）；false=被丢弃/未提交，
     * 原因见统计计数。
     */
    public synchronized boolean feed(ModelScopeDeviceBridge bridge, byte[] annexB, long ptsUs) {
        inputUnits++;
        if (annexB == null || annexB.length == 0) { droppedEmpty++; return false; }
        List<byte[]> nals = AvccFraming.splitNalUnits(annexB);
        if (nals.isEmpty()) { droppedEmpty++; return false; }
        byte[] newConfig = AvccFraming.configRecordFromAnnexB(annexB);
        if (newConfig != null && (config == null || !Arrays.equals(config, newConfig))) {
            config = newConfig;
            configUpdates++;
        }
        boolean hasVcl = false;
        for (byte[] nal : nals) {
            int t = AvccFraming.nalType(nal);
            if (t >= 1 && t <= 5) { hasVcl = true; break; }
        }
        if (!hasVcl) {
            // 仅配置/SEI/AUD/filler 等非图像数据：只更新配置缓存，不提交帧。
            droppedEmpty++;
            return false;
        }
        AvccFraming.AccessUnit au = AvccFraming.toAvccAccessUnit(annexB);
        if (au == null || au.nalCount <= 0 || au.avcc == null || au.avcc.length == 0) {
            droppedEmpty++;
            return false;
        }
        if (config == null) { droppedNoConfig++; return false; }
        if (bridge == null || bridge.isClosed()) { droppedNoTarget++; return false; }
        if (au.keyframe) {
            if (!bridge.offerConfig(config)) { droppedByBridge++; return false; }
            configSent++;
            if (!bridge.offerFrame(true, ptsUs, au.avcc)) { droppedByBridge++; return false; }
            keyframesForwarded++;
            return true;
        }
        if (!bridge.offerFrame(false, ptsUs, au.avcc)) { droppedByBridge++; return false; }
        framesForwarded++;
        return true;
    }

    public synchronized Stats stats() { return new Stats(this); }
    public synchronized boolean hasConfig() { return config != null; }
    /** 返回当前缓存的 AVCDecoderConfigurationRecord 副本（无则 null）。 */
    public synchronized byte[] configRecordCopy() { return config == null ? null : config.clone(); }
    /** 丢掉缓存配置（例如编码器重建后）：之后的关键帧需等到新的 SPS/PPS 才会被转发。 */
    public synchronized void clearConfig() { config = null; }
}
