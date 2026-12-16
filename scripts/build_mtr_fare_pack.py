#!/usr/bin/env python3
"""Embed official MTR adult Octopus fares from MTR Open Data into index.html __PACK.

Sources (downloaded automatically when --lines-csv / --ael-csv are omitted):
  https://opendata.mtr.com.hk/data/mtr_lines_fares.csv
  https://opendata.mtr.com.hk/data/airport_express_fares.csv
"""
import argparse, base64, csv, gzip, json, os, re, urllib.request

URLS = {
    "lines": "https://opendata.mtr.com.hk/data/mtr_lines_fares.csv",
    "ael": "https://opendata.mtr.com.hk/data/airport_express_fares.csv",
}


def norm(s):
    return re.sub(r"[^a-z0-9]", "", (s or "").lower())


def load_csv(path, url):
    if path and os.path.isfile(path):
        return open(path, encoding="utf-8-sig").read()
    req = urllib.request.Request(url, headers={"User-Agent": "hk-bus-eta-fare-builder/1.0"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.read().decode("utf-8-sig")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--index", required=True)
    ap.add_argument("--lines-csv", default="")
    ap.add_argument("--ael-csv", default="")
    args = ap.parse_args()
    html = open(args.index, encoding="utf-8").read()
    m = re.search(r'const __PACK="([^"]+)"', html)
    if not m:
        raise SystemExit("const __PACK not found")
    pack = json.loads(gzip.decompress(base64.b64decode(m.group(1))).decode("utf-8"))
    rail = pack["MTR_RAIL"]["S"]
    codes = list(rail.keys())
    by_name = {norm(v[1]): k for k, v in rail.items()}
    fares = {}
    dropped = 0
    for r in csv.DictReader(load_csv(args.lines_csv, URLS["lines"]).splitlines()):
        a = by_name.get(norm(r.get("SRC_STATION_NAME", "")))
        b = by_name.get(norm(r.get("DEST_STATION_NAME", "")))
        if not a or not b:
            dropped += 1
            continue
        try:
            v = float(r["OCT_ADT_FARE"])
        except (KeyError, ValueError):
            dropped += 1
            continue
        if v >= 0:
            fares[(a, b)] = v
    for r in csv.DictReader(load_csv(args.ael_csv, URLS["ael"]).splitlines()):
        a = by_name.get(norm(r.get("ST_FROM", "")))
        b = by_name.get(norm(r.get("ST_TO", "")))
        if not a or not b:
            dropped += 1
            continue
        try:
            v = float(r["OCT_ADT_FARE"])
        except (KeyError, ValueError):
            dropped += 1
            continue
        if v >= 0:
            fares[(a, b)] = v
    if not fares:
        raise SystemExit("no MTR fares parsed")
    flat = []
    for a in codes:
        for b in codes:
            flat.append(fares.get((a, b)))
    pack["MTRFARE"] = {
        "s": codes,
        "f": flat,
        "v": "MTR-OpenData-Octopus-Adult",
    }
    raw = json.dumps(pack, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    b64 = base64.b64encode(gzip.compress(raw, compresslevel=9)).decode("ascii")
    new_html, n = re.subn(r'const __PACK="[^"]+"', 'const __PACK="' + b64 + '"', html, count=1)
    if n != 1:
        raise SystemExit("failed to replace __PACK")
    with open(args.index, "w", encoding="utf-8") as f:
        f.write(new_html)
    print(json.dumps({"stations": len(codes), "pairs": len(fares), "missing": len(codes) ** 2 - len(fares), "dropped": dropped}, ensure_ascii=False))


if __name__ == "__main__":
    main()
