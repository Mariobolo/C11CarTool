#!/usr/bin/env python3
"""驻车 1004 隔离探测（通过底座 /api/someip native）。
用法: python someip_1004_probe.py --profile meditation|iqiyi --value 1|0 [--base http://127.0.0.1:18092] [--group N]
注意: 仅在驻车、有人观察原仪表时使用；1 后若冻结，务必再发 0 恢复。
"""
import argparse, json, urllib.parse, urllib.request, sys
P = {
 "meditation": {"app":"meditation_pub","service":36935,"instance":36936,"group":37168,"prestop":"com.leapmotor.meditation","event":1004},
 "iqiyi": {"app":"iqiyi_pub","service":36913,"instance":36913,"group":37168,"event":1004},
}
def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--profile", choices=list(P), default="meditation"); ap.add_argument("--value", choices=["0","1"], required=True); ap.add_argument("--base", default="http://127.0.0.1:18092"); ap.add_argument("--group", type=int); ap.add_argument("--event", type=int); a = ap.parse_args()
    c = dict(P[a.profile]);
    if a.group is not None: c["group"] = a.group
    if a.event is not None: c["event"] = a.event
    base = a.base.rstrip("/")
    info = json.loads(urllib.request.urlopen(base + "/api/info", timeout=5).read().decode())
    tok = (info.get("auth") or {}).get("token", "")
    q = {"native":"1","app":c["app"],"service":c["service"],"instance":c["instance"],"group":c["group"],"event":c["event"],"value":a.value}
    if c.get("prestop"): q["prestop"] = c["prestop"]
    if tok: q["t"] = tok
    url = base + "/api/someip?" + urllib.parse.urlencode(q)
    try:
        body = urllib.request.urlopen(url, timeout=60).read().decode(); print(body[:600])
    except Exception as e:
        print("ERR", e); sys.exit(1)
if __name__ == "__main__": main()
