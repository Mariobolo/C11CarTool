#!/usr/bin/env python3
"""Baidu A-route test helper: install patched APK (assets/mik_baidufly='2') and verify
whether com.baidu.naviauto's PRESENTATION lands on display 2.

Usage:
  python tools/baidu_d2_install.py --device 8.134.126.23:25500
  python tools/baidu_d2_install.py --device 8.134.126.23:25500 --check-only
  python tools/baidu_d2_install.py --device ... --restore-apk <original .32 modified apk>

Notes:
- Uses ShellInstall 0x40 (LpCam archive shellinstall.dex) because adb install may hit -116.
- Grants READ/WRITE_EXTERNAL_STORAGE + SYSTEM_ALERT_WINDOW BEFORE first launch so
  MikFloat can read /storage/emulated/0/Download/gaodeDF.txt (previous test failed without it).
- Only works on a parked/sentry car; never unlocks the vehicle.
"""
import argparse, os, re, subprocess, sys, time

ADB = os.environ.get("ADB", r"C:\Users\Mario\AppData\Local\Android\Sdk\platform-tools\adb.exe")
DEFAULT_APK = r"D:\Stu\Android\00_知识库\归档_分享包\_SHARE_百度飞屏_20261224\百度地图V22.2.1.32-车机-飞屏悬浮-默认屏幕2-20261225.apk"
DEX = r"D:\Stu\Android\00_知识库\归档_分享包\_SHARE_LpCam_20261224\extracted\LpCamOpenSource\car\tools\shellinstall.dex"
PKG = "com.baidu.naviauto"
ACT = "com.baidu.naviauto/.SlashActivity.DefaultActivity"

def run(args, timeout=90, check=False):
    p = subprocess.run([ADB] + args, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout)
    if check and p.returncode != 0:
        print(p.stdout); print(p.stderr, file=sys.stderr); raise SystemExit(p.returncode)
    return p.stdout + p.stderr

def sh(dev, cmd, timeout=30):
    return run(["-s", dev, "shell", cmd], timeout=timeout)

def dump_baidu_windows(dev):
    out = run(["-s", dev, "shell", "dumpsys window windows"], timeout=30)
    rows = []
    for b in re.split(r"(?=  Window #)", out):
        if "baidu.naviauto" in b:
            first = b.splitlines()[0].strip()[:100]
            m = re.search(r"mDisplayId=(\d+)", b)
            a = re.search(r"mAttrs=([^\n]+)", b)
            base = re.search(r"mBaseLayer=(\d+)", b)
            on = re.search(r"isOnScreen=(\w+)", b)
            rows.append((first, m.group(1) if m else "?", (a.group(1)[:110] if a else ""), base.group(1) if base else "?", on.group(1) if on else "?"))
    return rows

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--device", required=True)
    ap.add_argument("--apk", default=DEFAULT_APK)
    ap.add_argument("--dex", default=DEX)
    ap.add_argument("--check-only", action="store_true")
    ap.add_argument("--restore-apk", help="restore another APK (e.g. original modified .32)")
    a = ap.parse_args(); dev = a.device
    if a.check_only:
        print("== current baidu windows ==")
        for r in dump_baidu_windows(dev): print(" | ".join(r))
        return
    apk = a.restore_apk or a.apk
    if not os.path.exists(apk): raise SystemExit("APK missing: " + apk)
    if not os.path.exists(a.dex): raise SystemExit("shellinstall.dex missing: " + a.dex)
    print("== install", os.path.basename(apk), "->", dev, "==")
    sh(dev, f"am force-stop {PKG}; pm uninstall {PKG}", timeout=30)
    run(["-s", dev, "push", apk, "/data/local/tmp/baidu_test.apk"], timeout=180)
    run(["-s", dev, "push", a.dex, "/data/local/tmp/si.dex"], timeout=30)
    print(sh(dev, "CLASSPATH=/data/local/tmp/si.dex app_process /system ShellInstall /data/local/tmp/baidu_test.apk " + PKG, timeout=90))
    # permissions BEFORE launch: critical for MikFloat reading gaodeDF.txt
    sh(dev, f"pm enable --user 0 {PKG}; pm grant {PKG} android.permission.READ_EXTERNAL_STORAGE; pm grant {PKG} android.permission.WRITE_EXTERNAL_STORAGE; appops set {PKG} SYSTEM_ALERT_WINDOW allow; rm -f /data/local/tmp/baidu_test.apk /data/local/tmp/si.dex", timeout=30)
    print("== launch ==")
    print(sh(dev, f"am start -n {ACT}", timeout=20))
    for i in range(6):
        time.sleep(3)
        rows = dump_baidu_windows(dev)
        pres = [r for r in rows if "PRESENTATION" in r[2]]
        print(f"[{(i+1)*3}s] windows={len(rows)} presentation={[(r[0][:40], r[1]) for r in pres]}")
        if pres and pres[0][1] == "2":
            print("RESULT: PRESENTATION on display 2 -> SUCCESS"); break
    else:
        print("RESULT: PRESENTATION not on display 2 (see rows above)")
        for r in dump_baidu_windows(dev): print(" | ".join(r))
    print("== logcat MikFloat/Baidu tail ==")
    print(sh(dev, "logcat -d -t 400 2>/dev/null | grep -aE 'MikFloat|baidu.naviauto|FATAL EXCEPTION' | tail -25", timeout=20))

if __name__ == "__main__":
    main()
