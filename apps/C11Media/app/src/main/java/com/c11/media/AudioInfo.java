package com.c11.media;

import android.content.Context;
import android.util.Log;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/* loaded from: C:\Users\Mario\AppData\Local\Temp\jadx-1359269748651475135.dex */
public final class AudioInfo {
    private static final String TAG = "C11WHEEL";
    private static Context app;
    private static volatile Info last;
    private static long mapAt;
    private static volatile boolean started;
    private static final Pattern PLAYER_UID = Pattern.compile("u/pid:(\\d+)/\\d+.*state:started");
    private static final Pattern FOCUS_PKG = Pattern.compile("pack:\\s*([\\w\\.]+)");
    private static final Pattern PKG_UID = Pattern.compile("package:(\\S+)\\s+uid:(\\d+)");
    private static Map<Integer, String> uidToPkg = new HashMap();

    /* loaded from: C:\Users\Mario\AppData\Local\Temp\jadx-1359269748651475135.dex */
    public static final class Info {
        public String focusPkg;
        public String playerPkg;
    }

    private AudioInfo() {
    }

    public static Info current(Context context) {
        ensure(context);
        return last;
    }

    public static String source(Context context) {
        Info current = current(context);
        if (current == null) {
            return null;
        }
        return current.playerPkg;
    }

    private static void ensure(Context context) {
        if (context != null && app == null) {
            synchronized (AudioInfo.class) {
                if (app != null) {
                    return;
                }
                app = context.getApplicationContext();
                startWorker();
            }
        }
    }

    private static void startWorker() {
        synchronized (AudioInfo.class) {
            if (started) {
                return;
            }
            started = true;
            Thread thread = new Thread(new Runnable() { // from class: com.c11.media.AudioInfo.1
                @Override // java.lang.Runnable
                public void run() {
                    long j = 8000;   // [v0.1.0 修复]
                    while (true) {
                        Context context = AudioInfo.app;
                        try {
                            if (context != null) {
                                try {
                                } catch (Throwable th) {
                                    Log.w(AudioInfo.TAG, "audio loop fail: " + th);
                                    j = 8000;
                                }
                                if (Shell.available(context)) {
                                    j = AudioInfo.refresh(context);
                                    Thread.sleep(j);
                                }
                            }
                            Thread.sleep(j);
                        } catch (InterruptedException unused) {
                        }
                        Info unused2 = AudioInfo.last = null;
                        j = 30000;
                    }
                }
            }, "audio-info");
            thread.setDaemon(true);
            thread.start();
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static long refresh(Context context) {
        String run = Shell.run(context, "dumpsys audio | grep -E 'state:started|-- pack:'");
        if (run == null || run.isEmpty()) {
            return 4000L;
        }
        Info info = new Info();
        Matcher matcher = FOCUS_PKG.matcher(run);
        if (matcher.find()) {
            info.focusPkg = matcher.group(1);
        }
        Matcher matcher2 = PLAYER_UID.matcher(run);
        String str = null;
        while (true) {
            if (!matcher2.find()) {
                break;
            }
            try {
                int parseInt = Integer.parseInt(matcher2.group(1));
                String str2 = uidToPkg.get(Integer.valueOf(parseInt));
                if (str2 == null) {
                    str2 = lookup(context, parseInt);
                }
                if (str2 == null) {
                    continue;
                } else if (!PlayerList.isWhitelisted(str2)) {
                    info.playerPkg = str2;
                    break;
                } else if (str == null) {
                    str = str2;
                }
            } catch (Throwable unused) {
            }
        }
        if (info.playerPkg == null) {
            info.playerPkg = str;
        }
        last = info;
        return 2000L;
    }

    private static String lookup(Context context, int i) {
        if (System.currentTimeMillis() - mapAt > 600000 || uidToPkg.isEmpty()) {
            HashMap hashMap = new HashMap();
            String run = Shell.run(context, "pm list packages -U");
            if (run != null) {
                Matcher matcher = PKG_UID.matcher(run);
                while (matcher.find()) {
                    try {
                        hashMap.put(Integer.valueOf(Integer.parseInt(matcher.group(2))), matcher.group(1));
                    } catch (Throwable unused) {
                    }
                }
            }
            if (!hashMap.isEmpty()) {
                uidToPkg = hashMap;
                mapAt = System.currentTimeMillis();
            }
        }
        return uidToPkg.get(Integer.valueOf(i));
    }
}
