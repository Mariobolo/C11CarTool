package com.c11.cartool.adas;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;

/**
 * 车机生产用 SD 发送端：用普通 App 可用的 android.system.Os 原生 fd 绑定本机 192.168.1.3:30490，
 * 设置 SO_REUSEADDR + SO_REUSEPORT(15)，从而与系统/其它订阅者共享 30490 且能“从源端口 30490”发出
 * SOME/IP-SD SubscribeEventgroup（ADS 只接受源端口 30490 的订阅）。不含任何车控报文。
 */
final class AndroidSdSender implements AdsVisionClient.SdSender {
    private static final int SOL_SOCKET = 1;
    private static final int SO_REUSEPORT_LINUX = 15;

    private final FileDescriptor fd;
    private boolean closed = false;

    private AndroidSdSender(FileDescriptor fd) { this.fd = fd; }

    static AndroidSdSender open(InetSocketAddress local) throws Exception {
        if (local == null || local.getAddress() == null) throw new IllegalArgumentException("local endpoint required");
        FileDescriptor fd = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, 0);
        boolean ok = false;
        try {
            Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, OsConstants.SO_REUSEADDR, 1);
            Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, SO_REUSEPORT_LINUX, 1);
            Os.bind(fd, local.getAddress(), local.getPort());
            AndroidSdSender s = new AndroidSdSender(fd);
            ok = true;
            return s;
        } finally {
            if (!ok) { try { Os.close(fd); } catch (Throwable ignored) { } }
        }
    }

    @Override public void send(byte[] data, InetAddress dst, int port) throws IOException {
        if (closed) throw new IOException("SD socket closed");
        try {
            int n = Os.sendto(fd, data, 0, data.length, 0, dst, port);
            if (n != data.length) throw new IOException("short SD sendto: " + n + "/" + data.length);
        } catch (ErrnoException e) {
            throw new IOException("SD sendto failed", e);
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { Os.close(fd); } catch (Throwable ignored) { }
    }
}
