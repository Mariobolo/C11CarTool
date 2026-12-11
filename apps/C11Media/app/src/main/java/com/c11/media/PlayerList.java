package com.c11.media;

/* loaded from: C:\Users\Mario\AppData\Local\Temp\jadx-1359269748651475135.dex */
public final class PlayerList {
    private static final String[] WHITELIST_EXACT = {"com.leapmotor.multimedia", "com.leapmotor.kugouapp", "com.netease.cloudmusic.iot", "com.migu.car.music", "com.tencent.qqmusiccar", "com.android.bluetooth"};
    private static final String[] WHITELIST_PREFIX = {"com.ximalaya."};

    private PlayerList() {
    }

    public static boolean isWhitelisted(String str) {
        if (str == null || str.isEmpty()) {
            return true;
        }
        for (String str2 : WHITELIST_EXACT) {
            if (str2.equals(str)) {
                return true;
            }
        }
        for (String str3 : WHITELIST_PREFIX) {
            if (str.startsWith(str3)) {
                return true;
            }
        }
        return false;
    }

    public static int vendorType(String str) {
        if (str == null) {
            return 12;
        }
        str.hashCode();
        char c = 65535;
        switch (str.hashCode()) {
            case -839024076:
                if (str.equals("com.migu.car.music")) {
                    c = 0;
                    break;
                }
                break;
            case -242817659:
                if (str.equals("com.tencent.qqmusiccar")) {
                    c = 1;
                    break;
                }
                break;
            case -155761492:
                if (str.equals("com.leapmotor.kugouapp")) {
                    c = 2;
                    break;
                }
                break;
            case 177899289:
                if (str.equals("com.leapmotor.multimedia")) {
                    c = 3;
                    break;
                }
                break;
            case 1123275392:
                if (str.equals("com.netease.cloudmusic.iot")) {
                    c = 4;
                    break;
                }
                break;
            case 1948807874:
                if (str.equals("com.android.bluetooth")) {
                    c = 5;
                    break;
                }
                break;
        }
        switch (c) {
            case 0:
                return 13;
            case 1:
                return 29;
            case 2:
                return 0;
            case 3:
                return 12;
            case 4:
                return 7;
            case 5:
                return 2;
            default:
                return str.startsWith("com.ximalaya.") ? 3 : 12;
        }
    }
}
