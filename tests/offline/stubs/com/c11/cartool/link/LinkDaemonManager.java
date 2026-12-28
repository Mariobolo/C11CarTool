package com.c11.cartool.link;
import android.content.Context;
public final class LinkDaemonManager {
    private static final LinkDaemonManager INSTANCE = new LinkDaemonManager();
    public static volatile boolean active = false;
    public static LinkDaemonManager getInstance(Context ctx) { return INSTANCE; }
    public boolean isActive() { return active; }
}