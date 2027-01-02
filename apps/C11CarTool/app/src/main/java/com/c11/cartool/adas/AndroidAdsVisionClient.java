package com.c11.cartool.adas;

import java.net.InetSocketAddress;

/**
 * 生产默认实例：本机 192.168.1.3，SD 本地/目标端口 30490，数据本地 31000，ADS 192.168.1.25，源端口 30509。
 * 只有用户显式 start() 才联网/发 SD 订阅；AndroidSdSender 保证 SO_REUSEPORT 与源端口 30490。
 */
public final class AndroidAdsVisionClient extends AdsVisionClient {
    public AndroidAdsVisionClient() {
        super(DEFAULT_LOCAL_IP, SD_PORT, DATA_PORT, DEFAULT_ADS_IP, SD_PORT, EVENT_SOURCE_PORT);
    }

    @Override protected SdSender openSdSender(InetSocketAddress local) throws Exception {
        return AndroidSdSender.open(local);
    }
}
