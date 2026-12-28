#!/usr/bin/env python3
"""C11 drive capture v5: lightweight live/raw capture + new-candidate matrix.
No logcat, no SSE spam. Uses base HTTP via adb forward (tcp:18092 -> tcp:8092).

Usage:
  python tools/drive_capture5.py --device 10.175.144.14:5555 --duration 1800 --out drive_capture5
  (or run without --device if 127.0.0.1:18092 is already forwarded)
Stop early: create file STOP in the output directory.
"""
import argparse, json, os, subprocess, sys, time, urllib.request
from datetime import datetime

CAND = {1100,1101,1102,1103,1104,1105,1107,1120,1121,1149,1150,1200,2102,2103,2104,2105,2106,2120,2122,2123,2124,2125,2126,2127,2132,2133,2134,2135,2136,2150,2152,2153,2155,3132,3133,3153,5106,5107,5108,5109,33109,32110,18117,11310,11311,11312,14174,14240,14241,14242,14243,17159,21177,36174}
ADB = os.environ.get("ADB", r"C:\Users\Mario\AppData\Local\Android\Sdk\platform-tools\adb.exe")
BASE = "http://127.0.0.1:18092"

def log(path, msg):
    line = "[%s] %s" % (datetime.now().strftime("%H:%M:%S.%f")[:-3], msg)
    with open(path, "a", encoding="utf-8") as f:
        f.write(line + "\n")
    print(line, flush=True)

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--device", default="", help="adb serial for forward setup; empty = assume forwarded")
    ap.add_argument("--duration", type=int, default=1800)
    ap.add_argument("--out", default="drive_capture5")
    ap.add_argument("--rate", type=float, default=0.25)
    a = ap.parse_args()
    out = os.path.abspath(a.out); os.makedirs(out, exist_ok=True)
    logf = os.path.join(out, "capture.log"); dataf = os.path.join(out, "live_raw.jsonl")
    if a.device:
        subprocess.run([ADB, "-s", a.device, "forward", "tcp:18092", "tcp:8092"], capture_output=True, timeout=15)
    log(logf, "CAPTURE5 START out=%s duration=%ss rate=%.2fs" % (out, a.duration, a.rate))
    seen = {}; n = 0; t0 = time.time(); last_log = 0.0
    while time.time() - t0 < a.duration:
        if os.path.exists(os.path.join(out, "STOP")):
            log(logf, "STOP file found"); break
        try:
            live = json.loads(urllib.request.urlopen(BASE + "/api/state?source=live", timeout=3).read().decode())
            raw = json.loads(urllib.request.urlopen(BASE + "/api/state?source=raw", timeout=3).read().decode())
        except Exception as e:
            if time.time() - last_log > 10:
                log(logf, "ERR %s" % str(e)[:100]); last_log = time.time()
            time.sleep(1); continue
        rmap = raw.get("raw") or {}; tel = live.get("telemetry") or {}; n += 1
        rec = {"t": int(time.time() * 1000), "live": live, "raw": raw}
        with open(dataf, "a", encoding="utf-8") as f:
            f.write(json.dumps(rec, ensure_ascii=False, separators=(",", ":")) + "\n")
        for k, v in rmap.items():
            try: eid = int(k.split(".")[-1])
            except Exception: continue
            if eid in CAND:
                ent = seen.get(eid)
                if ent is None:
                    seen[eid] = {"first": time.strftime("%H:%M:%S"), "count": 1, "sample": v}
                    log(logf, "NEW %d %s" % (eid, str(v)[:120]))
                else:
                    ent["count"] += 1; ent["last"] = time.strftime("%H:%M:%S"); ent["sample"] = v
        if time.time() - last_log >= 10:
            last_log = time.time()
            log(logf, "SUM n=%d rawKeys=%d new=%s speed=%s gear=%s power=%s throttle=%s" % (
                n, len(rmap), sorted(seen), tel.get("speed"), tel.get("gear"), tel.get("batteryPowerKw"), tel.get("throttlePositionRaw")))
        time.sleep(a.rate)
    with open(os.path.join(out, "candidates.json"), "w", encoding="utf-8") as f:
        json.dump(seen, f, ensure_ascii=False, indent=2)
    log(logf, "CAPTURE5 STOP n=%d new=%s" % (n, sorted(seen)))

if __name__ == "__main__":
    main()
