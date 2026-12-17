#!/usr/bin/env python3
"""Rebuild every embedded static dataset from official Hong Kong open data.

Usage:
    python3 scripts/rebuild_static_pack.py --index index.html --workdir /tmp/nextbus-rebuild

Official sources (no scraped or invented data):
  * TD PT-GTFS              https://static.data.gov.hk/td/pt-headway-tc/gtfs.zip
  * TD routes & fares MDB   https://static.data.gov.hk/td/routes-and-fares/*.mdb
                            (downloaded through res.data.gov.hk because the static
                             bucket returns HTTP 403 from some networks)
  * CTB route / route-stop / stop  https://rt.data.gov.hk/v2/transport/citybus/...
  * NLB route / stop               https://rt.data.gov.hk/v2/transport/nlb/...
  * MTR bus stops / lines / fares  https://opendata.mtr.com.hk/data/*.csv

The script validates every dataset, then calls build_timetable_pack.py for RNET/T/F
and HOLIDAYS.  Any missing official field, unknown schema or failed download aborts
without writing the output file, so a scheduled job can never publish partial data.

Dependencies: access-parser, pyproj (pip install access-parser pyproj)
"""
import argparse
import base64
import collections
import concurrent.futures
import csv
import datetime
import gzip
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.parse
import urllib.request

from access_parser import AccessParser
from pyproj import Transformer

UA = "Mozilla/5.0 (compatible; hk-bus-eta-data-builder/1.0)"
UA_BROWSER = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36"
HK1980_TO_WGS84 = Transformer.from_crs("EPSG:2326", "EPSG:4326", always_xy=True)

TD_MDB_BASE = "https://static.data.gov.hk/td/routes-and-fares/"
TD_PROXY = "https://res.data.gov.hk/api/get-download-file?name="
TD_GTFS = "https://static.data.gov.hk/td/pt-headway-tc/gtfs.zip"
MTR_BASE = "https://opendata.mtr.com.hk/data/"
CTB_BASE = "https://rt.data.gov.hk/v2/transport/citybus/"
NLB_BASE = "https://rt.data.gov.hk/v2/transport/nlb/"


def log(*args):
    print(*args, flush=True)


def fetch_to_file(urls, dest, headers=None, timeout=90, retries=3, min_bytes=1):
    if os.path.isfile(dest) and os.path.getsize(dest) >= min_bytes:
        return dest
    if isinstance(urls, str):
        urls = [urls]
    last = None
    for attempt in range(retries):
        for url in urls:
            try:
                req = urllib.request.Request(url, headers=headers or {"User-Agent": UA})
                with urllib.request.urlopen(req, timeout=timeout) as r:
                    data = r.read()
                if len(data) < min_bytes:
                    raise RuntimeError("short response %d bytes" % len(data))
                tmp = dest + ".part"
                with open(tmp, "wb") as f:
                    f.write(data)
                os.replace(tmp, dest)
                return dest
            except Exception as e:  # noqa: BLE001
                last = e
        time.sleep(1.5 * (attempt + 1))
    raise RuntimeError("download failed %s: %s" % (urls[0], last))


def fetch_json_cached(url, cache_dir, timeout=25, retries=4, workers_sleep=None):
    os.makedirs(cache_dir, exist_ok=True)
    fn = os.path.join(cache_dir, urllib.parse.quote(url, safe="") + ".json")
    if os.path.isfile(fn):
        try:
            with open(fn, encoding="utf-8") as f:
                return json.load(f)
        except Exception:  # noqa: BLE001
            try:
                os.remove(fn)
            except OSError:
                pass
    last = None
    for attempt in range(retries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA_BROWSER})
            with urllib.request.urlopen(req, timeout=timeout) as r:
                data = json.loads(r.read().decode("utf-8"))
            tmp = fn + ".part"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False)
            os.replace(tmp, fn)
            return data
        except Exception as e:  # noqa: BLE001
            last = e
            time.sleep(0.8 * (attempt + 1))
    raise RuntimeError("API failed %s: %s" % (url, last))


def parallel_json(urls, cache_dir, workers=16):
    out = {}
    failed = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as ex:
        futs = {ex.submit(fetch_json_cached, u, cache_dir, 25, 4): u for u in urls}
        done = 0
        for fut in concurrent.futures.as_completed(futs):
            u = futs[fut]
            done += 1
            try:
                out[u] = fut.result()
            except Exception as e:  # noqa: BLE001
                failed.append((u, str(e)))
            if done % 300 == 0:
                log("  fetched %d/%d" % (done, len(urls)))
    if failed:
        raise RuntimeError("parallel API failures: %r" % failed[:5])
    return out


def read_mdb(path, table):
    db = AccessParser(path)
    data = db.parse_table(table)
    if not data:
        raise RuntimeError("empty MDB table %s in %s" % (table, path))
    cols = list(data.keys())
    n = len(data[cols[0]])
    for c in cols:
        if len(data[c]) != n:
            raise RuntimeError("MDB column length mismatch %s.%s" % (path, c))
    return data, n


def s(v):
    if v is None:
        return ""
    if isinstance(v, bytes):
        return v.decode("utf-8", "replace").strip()
    return str(v).strip()


def num(v):
    t = s(v)
    if t in ("", "None", "NULL"):
        return None
    return float(t)


def rows_of(mdb, i):
    return {k: mdb[k][i] for k in mdb}


# ---------------------------------------------------------------------------
# NLB
# ---------------------------------------------------------------------------
def build_nlb(cache_dir):
    rl = fetch_json_cached(NLB_BASE + "route.php?action=list", cache_dir)
    routes_in = rl.get("routes")
    if not isinstance(routes_in, list) or not routes_in:
        raise RuntimeError("NLB route list missing")
    urls = [NLB_BASE + "stop.php?action=list&routeId=" + urllib.parse.quote(str(r["routeId"])) for r in routes_in]
    stop_lists = parallel_json(urls, cache_dir, workers=8)
    stops = {}
    routes = []
    for r, su in zip(routes_in, urls):
        rname_c = s(r.get("routeName_c"))
        rname_e = s(r.get("routeName_e"))
        if ">" not in rname_c or ">" not in rname_e:
            raise RuntimeError("NLB route name lacks '>': %r" % (r,))
        orig = rname_c.split(">")[0].strip()
        dest = rname_c.split(">")[-1].strip()
        dest_en = rname_e.split(">")[-1].strip()
        routes.append([s(r.get("routeNo")), s(r.get("routeId")), orig, dest, dest_en])
        sl = stop_lists[su].get("stops")
        if not isinstance(sl, list) or not sl:
            raise RuntimeError("NLB route %s has no stops" % r.get("routeId"))
        for st in sl:
            sid = s(st.get("stopId"))
            if not sid:
                raise RuntimeError("NLB stop missing stopId")
            lat = round(float(st["latitude"]), 6)
            lon = round(float(st["longitude"]), 6)
            stops[sid] = [s(st.get("stopName_c")), lat, lon, s(st.get("stopName_e"))]
    if len(routes) != len(rl["routes"]):
        raise RuntimeError("NLB route count mismatch")
    log("NLB: %d routes, %d stops" % (len(routes), len(stops)))
    return {"stops": stops, "routes": routes}


# ---------------------------------------------------------------------------
# CTB
# ---------------------------------------------------------------------------
def build_ctb(cache_dir):
    rl = fetch_json_cached(CTB_BASE + "route/CTB", cache_dir).get("data")
    if not isinstance(rl, list) or not rl:
        raise RuntimeError("CTB route list missing")
    # Two route-stop calls per route are cheap enough; fetch them concurrently.
    jobs = []
    for r in rl:
        rt = s(r.get("route"))
        for dr in ("outbound", "inbound"):
            jobs.append((rt, dr, CTB_BASE + "route-stop/CTB/" + urllib.parse.quote(rt, safe="") + "/" + dr))
    log("CTB: fetching %d route-stop lists..." % len(jobs))
    rs_data = parallel_json([u for _, _, u in jobs], cache_dir, workers=16)
    pairs = {}
    stop_ids = set()
    for rt, dr, u in jobs:
        arr = (rs_data[u] or {}).get("data")
        if arr is None:
            raise RuntimeError("CTB route-stop missing data for %s %s" % (rt, dr))
        pairs[(rt, dr)] = arr
        for x in arr:
            sid = s(x.get("stop"))
            if sid:
                stop_ids.add(sid)
    log("CTB: %d non-empty route directions, %d unique stops" % (sum(1 for v in pairs.values() if v), len(stop_ids)))
    stop_urls = [CTB_BASE + "stop/" + urllib.parse.quote(sid, safe="") for sid in sorted(stop_ids)]
    stop_data = parallel_json(stop_urls, cache_dir, workers=16)
    stops = []
    for sid, u in zip(sorted(stop_ids), stop_urls):
        d = (stop_data[u] or {}).get("data")
        if not d:
            raise RuntimeError("CTB stop missing: " + sid)
        stops.append([sid, s(d.get("name_tc")), round(float(d.get("lat")), 6), round(float(d.get("long")), 6)])
    routes = []
    for r in rl:
        rt = s(r.get("route"))
        orig = s(r.get("orig_tc"))
        dest = s(r.get("dest_tc"))
        if pairs.get((rt, "outbound")):
            routes.append([rt, "O", orig, dest])
        if pairs.get((rt, "inbound")):
            routes.append([rt, "I", dest, orig])
    log("CTB: %d routes, %d stops" % (len(routes), len(stops)))
    return {"stops": stops, "routes": routes}


# ---------------------------------------------------------------------------
# GMB (TD MDB)
# ---------------------------------------------------------------------------
def build_gmb(mdb_dir):
    route_db, rn = read_mdb(os.path.join(mdb_dir, "ROUTE_GMB.mdb"), "ROUTE")
    rstop_db, sn = read_mdb(os.path.join(mdb_dir, "RSTOP_GMB.mdb"), "RSTOP")
    stop_db, pn = read_mdb(os.path.join(mdb_dir, "STOP_GMB.mdb"), "STOP")

    coords = {}
    for i in range(pn):
        sid = s(stop_db["STOP_ID"][i])
        x, y = num(stop_db["X"][i]), num(stop_db["Y"][i])
        if x is None or y is None:
            raise RuntimeError("GMB stop %s missing X/Y" % sid)
        lon, lat = HK1980_TO_WGS84.transform(x, y)
        coords[sid] = [round(lat, 6), round(lon, 6)]

    stop_name = {}
    seqs = collections.defaultdict(set)
    stop_order = []
    for i in range(sn):
        sid = s(rstop_db["STOP_ID"][i])
        nm = s(rstop_db["STOP_NAMEC"][i])
        if sid not in stop_name:
            stop_name[sid] = nm
            stop_order.append(sid)
        rid = s(rstop_db["ROUTE_ID"][i])
        seqs[rid].add(int(num(rstop_db["ROUTE_SEQ"][i]) or 0))

    missing = [sid for sid in coords if sid not in stop_name]
    if missing:
        raise RuntimeError("GMB stops without Chinese name in RSTOP: %r" % missing[:5])
    stops = []
    for sid in stop_order:
        if sid not in coords:
            raise RuntimeError("GMB RSTOP stop %s missing in STOP_GMB" % sid)
        lat, lon = coords[sid]
        stops.append([sid, stop_name[sid], lat, lon])
    if len(stops) != len(coords):
        raise RuntimeError("GMB stop mismatch: used %d of %d" % (len(stops), len(coords)))

    routes = []
    for i in range(rn):
        rid = s(route_db["ROUTE_ID"][i])
        name = s(route_db["ROUTE_NAMEC"][i])
        fare_raw = num(route_db["FULL_FARE"][i])
        if fare_raw is None:
            raise RuntimeError("GMB route %s missing FULL_FARE" % rid)
        fare = round(fare_raw / 10000.0, 2)
        a = s(route_db["LOC_START_NAMEC"][i])
        b = s(route_db["LOC_END_NAMEC"][i])
        if not rid or not name or not a or not b:
            raise RuntimeError("GMB route %s has empty required field" % rid)
        has = seqs.get(rid)
        if not has:
            raise RuntimeError("GMB route %s has no RSTOP rows" % rid)
        if 1 in has:
            routes.append([name, rid, 1, a, b, fare])
        if 2 in has:
            routes.append([name, rid, 2, b, a, fare])
    routes.sort(key=lambda r: (r[0], r[1], r[2]))
    if len(routes) == 0:
        raise RuntimeError("GMB routes empty")
    log("GMB: %d routes, %d stops" % (len(routes), len(stops)))
    return {"stops": stops, "routes": routes}


# ---------------------------------------------------------------------------
# FAREFULL (TD ROUTE_BUS / ROUTE_GMB route-level full fares)
# ---------------------------------------------------------------------------
def pick_fare(candidates, prev):
    """Return an official full fare.  If the previous value is still one of the
    official values for this route (same route can have short-working variants)
    keep it to avoid arbitrary churn; otherwise prefer the regular (SPECIAL_TYPE=0)
    and lowest ROUTE_ID record."""
    vals = [c[0] for c in candidates]
    if prev is not None and any(abs(prev - v) < 1e-9 for v in vals):
        return prev
    cands = sorted(candidates, key=lambda c: (c[1] != 0, int(c[2])))
    return cands[0][0]


def build_farefull(mdb_dir, prev_farefull):
    route_db, rn = read_mdb(os.path.join(mdb_dir, "ROUTE_BUS.mdb"), "ROUTE")
    groups = {
        "KMB": {"KMB", "KMB+CTB"},
        "LWB": {"LWB", "LWB+CTB"},
        "CTB": {"CTB", "KMB+CTB", "LWB+CTB"},
        "NLB": {"NLB"},
        "MTR": {"LRTFeeder"},
    }
    cands = {k: collections.defaultdict(list) for k in groups}
    for i in range(rn):
        co = s(route_db["COMPANY_CODE"][i])
        name = s(route_db["ROUTE_NAMEC"][i])
        fare = num(route_db["FULL_FARE"][i])
        if fare is None or not name:
            continue
        special = int(num(route_db["SPECIAL_TYPE"][i]) or 0)
        rid = s(route_db["ROUTE_ID"][i])
        fare = round(fare / 10000.0, 2)
        for target, codes in groups.items():
            if co in codes:
                cands[target][name].append((fare, special, rid))
    out = {}
    changes = 0
    for target in groups:
        prev = (prev_farefull or {}).get(target, {}) or {}
        cur = {}
        for name in sorted(cands[target]):
            old = prev.get(name)
            old = float(old) if isinstance(old, (int, float)) else None
            val = pick_fare(cands[target][name], old)
            if old is None or abs(old - val) > 1e-9:
                changes += 1
            cur[name] = val
        if not cur:
            raise RuntimeError("FAREFULL %s empty" % target)
        out[target] = cur
    log("FAREFULL: %s (changed %d)" % ({k: len(v) for k, v in out.items()}, changes))
    return out


# ---------------------------------------------------------------------------
# MTR bus
# ---------------------------------------------------------------------------
def read_csv(path):
    with open(path, encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def build_mtr_bus(mtr_dir):
    stops_rows = read_csv(os.path.join(mtr_dir, "mtr_bus_stops.csv"))
    routes_rows = read_csv(os.path.join(mtr_dir, "mtr_bus_routes.csv"))
    if not stops_rows or not routes_rows:
        raise RuntimeError("MTR bus CSV empty")

    # ROUTE_ID+DIRECTION can contain special-trip variants appended with a
    # different REFERENCE_ID (e.g. K52-1).  Current MTR_DATA/MTRB represent the
    # primary service, which is exactly REFERENCE_ID == ROUTE_ID.
    seq_rows = collections.defaultdict(list)
    primary_rows = []
    for r in stops_rows:
        if s(r.get("REFERENCE_ID")) != s(r.get("ROUTE_ID")):
            continue
        primary_rows.append(r)
        seq_rows[(s(r.get("ROUTE_ID")), s(r.get("DIRECTION")))].append(r)
    if len(seq_rows) != len(routes_rows):
        raise RuntimeError("MTR bus primary route-direction %d != routes.csv %d" % (len(seq_rows), len(routes_rows)))
    for k in seq_rows:
        seq_rows[k].sort(key=lambda r: int(float(s(r.get("STATION_SEQNO")) or 0)))
        nums = [int(float(s(r.get("STATION_SEQNO")) or 0)) for r in seq_rows[k]]
        # Official feed occasionally skips a sequence number (e.g. K73 inbound
        # jumps 5 -> 7); require strictly increasing positive numbers only.
        if not nums or nums[0] < 1 or any(b <= a for a, b in zip(nums, nums[1:])):
            raise RuntimeError("MTR bus bad STATION_SEQNO order for %r: %r" % (k, nums))

    stops = {}
    for r in stops_rows:
        sid = s(r.get("STATION_ID"))
        if not sid:
            raise RuntimeError("MTR bus stop missing STATION_ID")
        if sid not in stops:
            stops[sid] = [sid, s(r.get("STATION_NAME_CHI")), round(float(r.get("STATION_LATITUDE")), 6),
                          round(float(r.get("STATION_LONGITUDE")), 6)]
    mtr_stops = sorted(stops.values(), key=lambda x: x[0])

    mtr_routes = []
    seq = {}
    by_stop = collections.defaultdict(list)
    mtrb = []
    for r in stops_rows:
        sid = s(r.get("STATION_ID"))
        pair = [s(r.get("ROUTE_ID")), s(r.get("DIRECTION"))]
        if pair not in by_stop[sid]:
            by_stop[sid].append(pair)
    for (rt, dr), rows in sorted(seq_rows.items()):
        ids = [s(r.get("STATION_ID")) for r in rows]
        names = [s(r.get("STATION_NAME_CHI")) for r in rows]
        mtr_routes.append([rt, dr, names[0], names[-1]])
        seq[rt + "|" + dr] = ids
        mtrb.append([rt, dr, len(ids), [[float(r.get("STATION_LATITUDE")), float(r.get("STATION_LONGITUDE")),
                                         s(r.get("STATION_NAME_CHI"))] for r in rows]])
    # Ensure every stop is mapped in byStop; report orphans as failure.
    orphan = [sid for sid in stops if sid not in by_stop]
    if orphan:
        raise RuntimeError("MTR bus stops not referenced by primary seq: %r" % orphan[:5])
    log("MTR bus: %d routes, %d stops" % (len(mtr_routes), len(mtr_stops)))
    return {"stops": mtr_stops, "routes": mtr_routes, "seq": seq, "byStop": dict(by_stop)}, mtrb


# ---------------------------------------------------------------------------
# MTR rail
# ---------------------------------------------------------------------------
def norm(sv):
    return re.sub(r"[^a-z0-9]", "", (sv or "").lower())


def build_mtr_rail(mtr_dir, prev_rail):
    rows = [r for r in read_csv(os.path.join(mtr_dir, "mtr_lines_and_stations.csv")) if s(r.get("Line Code"))]
    prev_S = (prev_rail or {}).get("S", {})
    prev_L = (prev_rail or {}).get("L", {})
    prev_LN = (prev_rail or {}).get("LN", {})
    prev_ORD = (prev_rail or {}).get("ORD", [])

    by = collections.defaultdict(list)
    for r in rows:
        by[(s(r["Line Code"]), s(r["Direction"]))].append(r)
    for k in by:
        by[k].sort(key=lambda r: float(s(r["Sequence"])))

    official_codes = []
    seen = set()
    zh_names = {}
    en_names = {}
    lines_of = collections.defaultdict(list)
    for r in rows:
        code = s(r["Station Code"])
        if not code:
            continue
        if code not in seen:
            seen.add(code)
            official_codes.append(code)
        zh_names[code] = s(r["Chinese Name"]).replace("茘", "荔")
        en_names[code] = s(r["English Name"])
        ln = s(r["Line Code"])
        if ln not in lines_of[code]:
            lines_of[code].append(ln)
    lines_official = sorted(set(k[0] for k in by))
    if set(lines_official) != set(prev_LN.keys()):
        raise RuntimeError("MTR lines changed: official=%r previous=%r" % (lines_official, sorted(prev_LN.keys())))

    # RAC (Racecourse) is intentionally absent from MTR's published line/station CSV.
    extras = set(prev_S.keys()) - set(official_codes)
    if extras != {"RAC"}:
        raise RuntimeError("unexpected MTR rail station delta (need coordinate review): %r" % sorted(extras))
    new_codes = set(official_codes) - set(prev_S.keys())
    if new_codes:
        raise RuntimeError("new MTR station codes lack coordinates, update script/source: %r" % sorted(new_codes))

    L = {}
    for ln in prev_ORD:
        dt = [s(r["Station Code"]) for r in by.get((ln, "DT"), [])]
        ut = [s(r["Station Code"]) for r in by.get((ln, "UT"), [])]
        if not dt or not ut:
            raise RuntimeError("MTR line %s missing DT/UT" % ln)
        v = {"dt": dt, "ut": ut}
        br_keys = sorted(d for (l2, d) in by if l2 == ln and d not in ("DT", "UT"))
        if br_keys:
            v["br"] = [[d, [s(r["Station Code"]) for r in by[(ln, d)]]] for d in br_keys]
        L[ln] = v

    order = [c for c in prev_S.keys() if c in official_codes or c in extras]
    order += [c for c in official_codes if c not in order]
    S = {}
    for code in order:
        if code in extras:
            S[code] = prev_S[code]
            continue
        if code not in prev_S:
            raise RuntimeError("missing coordinates for MTR station " + code)
        info = prev_S[code]
        S[code] = [zh_names[code], en_names[code], info[2], info[3], lines_of[code]]
    # Validate every L reference points to a station.
    for ln, v in L.items():
        for sid in v.get("dt", []) + v.get("ut", []) + [x for b in v.get("br", []) for x in b[1]]:
            if sid not in S:
                raise RuntimeError("MTR layout %s references unknown station %s" % (ln, sid))
    log("MTR rail: %d lines, %d stations (preserved RAC coords)" % (len(L), len(S)))
    return {"LN": prev_LN, "ORD": prev_ORD, "S": S, "L": L}


def build_mtrfare(S, mtr_dir):
    codes = list(S.keys())
    by_name = {norm(v[1]): k for k, v in S.items()}
    fares = {}
    dropped = 0
    for r in read_csv(os.path.join(mtr_dir, "mtr_lines_fares.csv")):
        a = by_name.get(norm(r.get("SRC_STATION_NAME", "")))
        b = by_name.get(norm(r.get("DEST_STATION_NAME", "")))
        if not a or not b:
            dropped += 1
            continue
        try:
            v = float(r["OCT_ADT_FARE"])
        except (KeyError, TypeError, ValueError):
            dropped += 1
            continue
        if v >= 0:
            fares[(a, b)] = v
    for r in read_csv(os.path.join(mtr_dir, "airport_express_fares.csv")):
        a = by_name.get(norm(r.get("ST_FROM", "")))
        b = by_name.get(norm(r.get("ST_TO", "")))
        if not a or not b:
            dropped += 1
            continue
        try:
            v = float(r["OCT_ADT_FARE"])
        except (KeyError, TypeError, ValueError):
            dropped += 1
            continue
        if v >= 0:
            fares[(a, b)] = v
    if len(fares) < 9000:
        raise RuntimeError("too few MTR fares parsed: %d" % len(fares))
    flat = [fares.get((a, b)) for a in codes for b in codes]
    log("MTRFARE: %d stations, %d pairs, dropped %d, matrix %d" % (len(codes), len(fares), dropped, len(flat)))
    return {"s": codes, "f": flat, "v": "MTR-OpenData-Octopus-Adult"}


def read_td_date(workdir):
    p = os.path.join(workdir, "DATA_LAST_UPDATED_DATE.csv")
    fetch_to_file([TD_PROXY + urllib.parse.quote(TD_MDB_BASE + "DATA_LAST_UPDATED_DATE.csv", safe="")],
                  p, headers={"User-Agent": UA_BROWSER}, timeout=30, min_bytes=10)
    lines = [x.strip() for x in open(p, encoding="utf-8-sig").read().splitlines() if x.strip()]
    for line in reversed(lines):
        if re.match(r"^\d{4}-\d{2}-\d{2}$", line):
            return line
    raise RuntimeError("cannot parse TD data date from %r" % lines)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--index", default="index.html")
    ap.add_argument("--workdir", default="/tmp/nextbus-rebuild")
    ap.add_argument("--out", default=None)
    ap.add_argument("--keep-going-ctb-cache", action="store_true", help="reuse existing CTB JSON cache in workdir")
    args = ap.parse_args()

    t0 = time.time()
    index_path = os.path.abspath(args.index)
    workdir = os.path.abspath(args.workdir)
    os.makedirs(workdir, exist_ok=True)
    mdb_dir = os.path.join(workdir, "td_mdb")
    mtr_dir = os.path.join(workdir, "mtr")
    ctb_cache = os.path.join(workdir, "ctb_cache")
    nlb_cache = os.path.join(workdir, "nlb_cache")
    os.makedirs(mdb_dir, exist_ok=True)
    os.makedirs(mtr_dir, exist_ok=True)

    html = open(index_path, encoding="utf-8").read()
    m = re.search(r'const __PACK="([^"]+)"', html)
    if not m:
        raise SystemExit("const __PACK not found in " + index_path)
    pack = json.loads(gzip.decompress(base64.b64decode(m.group(1))).decode("utf-8"))
    for k in ("CODATA", "GMB_DATA", "MTR_DATA", "FAREFULL", "MTR_RAIL", "RNET", "MTRB", "MTRFARE"):
        if k not in pack:
            raise SystemExit("current pack missing " + k)

    # 1) Official downloads (cached per workdir; CI starts empty each run).
    gtfs_path = os.path.join(workdir, "gtfs.zip")
    log("Downloading TD GTFS...")
    fetch_to_file([TD_GTFS], gtfs_path, headers={"User-Agent": UA_BROWSER}, timeout=120, min_bytes=1_000_000)
    for name in ("ROUTE_BUS.mdb", "ROUTE_GMB.mdb", "RSTOP_GMB.mdb", "STOP_GMB.mdb"):
        log("Downloading TD %s..." % name)
        fetch_to_file([TD_PROXY + urllib.parse.quote(TD_MDB_BASE + name, safe="")],
                      os.path.join(mdb_dir, name), headers={"User-Agent": UA_BROWSER}, timeout=120, min_bytes=100_000)
    for name in ("mtr_bus_stops.csv", "mtr_bus_routes.csv", "mtr_lines_and_stations.csv",
                 "mtr_lines_fares.csv", "airport_express_fares.csv"):
        log("Downloading MTR %s..." % name)
        dest = os.path.join(mtr_dir, name)
        direct = MTR_BASE + name
        proxy = TD_PROXY + urllib.parse.quote(direct, safe="")
        fetch_to_file([direct, proxy], dest, headers={"User-Agent": UA_BROWSER}, timeout=90, min_bytes=100)
    fare_date = read_td_date(workdir)
    log("TD data revision date:", fare_date)

    # 2) Rebuild every component.
    log("Building CTB...")
    ctb = build_ctb(ctb_cache)
    log("Building NLB...")
    nlb = build_nlb(nlb_cache)
    log("Building GMB...")
    gmb = build_gmb(mdb_dir)
    log("Building FAREFULL...")
    farefull = build_farefull(mdb_dir, pack.get("FAREFULL"))
    log("Building MTR bus...")
    mtr_data, mtrb = build_mtr_bus(mtr_dir)
    log("Building MTR rail...")
    mtr_rail = build_mtr_rail(mtr_dir, pack.get("MTR_RAIL"))
    mtrfare = build_mtrfare(mtr_rail["S"], mtr_dir)

    if not ctb["stops"] or not ctb["routes"] or not nlb["stops"] or not nlb["routes"]:
        raise RuntimeError("empty CODATA after rebuild")
    pack["CODATA"] = {"CTB": ctb, "NLB": nlb}
    pack["GMB_DATA"] = gmb
    pack["MTR_DATA"] = mtr_data
    pack["FAREFULL"] = farefull
    pack["MTR_RAIL"] = mtr_rail
    pack["MTRB"] = mtrb
    pack["MTRFARE"] = mtrfare

    raw = json.dumps(pack, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    b64 = base64.b64encode(gzip.compress(raw, compresslevel=9)).decode("ascii")
    new_html, n = re.subn(r'const __PACK="[^"]+"', 'const __PACK="' + b64 + '"', html, count=1)
    if n != 1:
        raise SystemExit("failed to replace __PACK")
    new_html, n = re.subn(r"const FARE_DATA_AT = '[^']*';", "const FARE_DATA_AT = '%s';" % fare_date, new_html, count=1)
    if n != 1:
        raise SystemExit("failed to replace FARE_DATA_AT")
    new_html = re.sub(r"/\* 車資資料：運輸署 FARE_BUS / ROUTE_BUS，[0-9-]+ 版 \*/",
                      "/* 車資資料：運輸署 ROUTE_BUS / ROUTE_GMB，%s 版 */" % fare_date, new_html, count=1)

    stage = os.path.abspath(args.out) if args.out else os.path.join(workdir, "index.stage.html")
    with open(stage, "w", encoding="utf-8") as f:
        f.write(new_html)

    # 3) Timetable pack (official GTFS) runs on the staged file.
    log("Rebuilding TD GTFS timetable (RNET R/T/F + HOLIDAYS)...")
    cmd = [sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "build_timetable_pack.py"),
           "--gtfs", gtfs_path, "--index", stage, "--out", stage]
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode != 0:
        sys.stderr.write(r.stdout + "\n" + r.stderr)
        raise SystemExit("build_timetable_pack failed")
    log(r.stdout.strip())

    final_out = os.path.abspath(args.out) if args.out else index_path
    if final_out != stage:
        shutil.copyfile(stage, final_out)
        os.remove(stage)
    # Print compact stats for CI logs.
    print(json.dumps({
        "fare_data_at": fare_date,
        "ctb_routes": len(ctb["routes"]), "ctb_stops": len(ctb["stops"]),
        "nlb_routes": len(nlb["routes"]), "nlb_stops": len(nlb["stops"]),
        "gmb_routes": len(gmb["routes"]), "gmb_stops": len(gmb["stops"]),
        "mtr_routes": len(mtr_data["routes"]), "mtr_stops": len(mtr_data["stops"]),
        "farefull": {k: len(v) for k, v in farefull.items()},
        "mtr_rail_stops": len(mtr_rail["S"]), "mtrfare_pairs": sum(1 for x in mtrfare["f"] if x is not None),
        "seconds": round(time.time() - t0, 1), "output": final_out,
    }, ensure_ascii=False))


if __name__ == "__main__":
    main()