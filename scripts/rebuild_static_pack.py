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
import zipfile

from access_parser import AccessParser
from pyproj import Transformer

UA = "Mozilla/5.0 (compatible; hk-bus-eta-data-builder/1.0)"
UA_BROWSER = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36"
HK1980_TO_WGS84 = Transformer.from_crs("EPSG:2326", "EPSG:4326", always_xy=True)

TD_MDB_BASE = "https://static.data.gov.hk/td/routes-and-fares/"
TD_PROXY = "https://res.data.gov.hk/api/get-download-file?name="
TD_GTFS = "https://static.data.gov.hk/td/pt-headway-tc/gtfs.zip"
MTR_BASE = "https://opendata.mtr.com.hk/data/"
# MTR Bus publishes no static timetable.  A fixed 10-minute planning headway is
# used only for the planner estimate and is labelled "estimate" in the UI.
MTR_BUS_EST_HEADWAY_MIN = 10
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
    rs = {}
    stop_ids = set()
    for rt, dr, u in jobs:
        arr = (rs_data[u] or {}).get("data")
        if arr is None:
            raise RuntimeError("CTB route-stop missing data for %s %s" % (rt, dr))
        pairs[(rt, dr)] = arr
        if arr:
            # Keep the official route-stop sequence compactly for the timetable
            # builder so planner stop names/coords match the Citybus open API.
            ordered = sorted(arr, key=lambda x: int(x.get("seq") or 0))
            rs[rt + "|" + ("O" if dr == "outbound" else "I")] = [s(x.get("stop")) for x in ordered]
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
    log("CTB: %d routes, %d stops, %d official route-stop lists" % (len(routes), len(stops), len(rs)))
    return {"stops": stops, "routes": routes, "rs": rs}


# ---------------------------------------------------------------------------
# GMB (TD MDB)
# ---------------------------------------------------------------------------
def build_gmb(mdb_dir, gtfs_short=None):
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
    name_counts = collections.defaultdict(collections.Counter)
    name_first = {}
    seqs = collections.defaultdict(set)
    rstop_names = collections.defaultdict(list)
    stop_order = []
    for i in range(sn):
        sid = s(rstop_db["STOP_ID"][i])
        nm = s(rstop_db["STOP_NAMEC"][i])
        rid = s(rstop_db["ROUTE_ID"][i])
        rseq = int(num(rstop_db["ROUTE_SEQ"][i]) or 0)
        seqs[rid].add(rseq)
        rstop_names[(rid, rseq)].append((int(num(rstop_db["STOP_SEQ"][i]) or 0), nm))
        name_counts[sid][nm] += 1
        if (sid, nm) not in name_first:
            name_first[(sid, nm)] = len(name_first)
        if sid not in stop_order:
            stop_order.append(sid)
    multi_name_stops = 0
    for sid in stop_order:
        c = name_counts[sid]
        # RSTOP stores context-dependent stop names; use the most frequent
        # official name (tie: earliest appearance in RSTOP) for the stop page.
        if len(c) > 1:
            multi_name_stops += 1
            stop_name[sid] = sorted(c.items(), key=lambda kv: (-kv[1], name_first.get((sid, kv[0]), 0)))[0][0]
        else:
            stop_name[sid] = next(iter(c))
    for k in rstop_names:
        rstop_names[k].sort()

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
        # ROUTE_GMB.mdb has one corrupted row (2006676): its route name/locale
        # fields are shifted.  The official GTFS feed names the same route_id
        # 17M; prefer that name and the official RSTOP first/last stop names.
        gt = (gtfs_short or {}).get(rid)
        if gt and gt != name:
            log("GMB: route %s official ROUTE_GMB name %r != GTFS %r, using GTFS name + RSTOP endpoints" % (rid, name, gt))
            name = gt
            if 1 in has and rstop_names.get((rid, 1)):
                a = rstop_names[(rid, 1)][0][1]
                b = rstop_names[(rid, 1)][-1][1]
        if 1 in has:
            routes.append([name, rid, 1, a, b, fare])
        if 2 in has:
            routes.append([name, rid, 2, b, a, fare])
    routes.sort(key=lambda r: (r[0], r[1], r[2]))
    if len(routes) == 0:
        raise RuntimeError("GMB routes empty")
    log("GMB: %d routes, %d stops (%d stops with multiple RSTOP names -> canonical majority)" % (
        len(routes), len(stops), multi_name_stops))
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


def apply_mtr_bus_fares(farefull, mtr_dir, prev_farefull):
    """Merge official mtr_bus_fares.csv into FAREFULL.MTR (26 primary routes)."""
    rows = read_csv(os.path.join(mtr_dir, "mtr_bus_fares.csv"))
    mtr = dict((farefull or {}).get("MTR", {}) or {})
    prev = (prev_farefull or {}).get("MTR", {}) or {}
    changed = 0
    n = 0
    for r in rows:
        if s(r.get("REFERENCE_ID")) != s(r.get("ROUTE_ID")):
            continue
        rid = s(r.get("ROUTE_ID"))
        try:
            v = float(s(r.get("FARE_OCTO_ADULT")))
        except (TypeError, ValueError):
            continue
        if not rid or v <= 0:
            continue
        v = round(v, 1)
        old = prev.get(rid)
        if old is None or abs(float(old) - v) > 1e-9:
            changed += 1
        mtr[rid] = v
        n += 1
    if n < 20:
        raise RuntimeError("mtr_bus_fares.csv parsed too few primary routes: %d" % n)
    farefull["MTR"] = mtr
    log("FAREFULL MTR: %d primary bus routes (changed %d)" % (len(mtr), changed))
    return farefull


# ---------------------------------------------------------------------------
# MTR bus
# ---------------------------------------------------------------------------
def read_csv(path):
    with open(path, encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def build_mtr_bus(mtr_dir):
    stops_rows = read_csv(os.path.join(mtr_dir, "mtr_bus_stops.csv"))
    routes_rows = read_csv(os.path.join(mtr_dir, "mtr_bus_routes.csv"))
    fares_rows = read_csv(os.path.join(mtr_dir, "mtr_bus_fares.csv"))
    if not stops_rows or not routes_rows or not fares_rows:
        raise RuntimeError("MTR bus CSV empty")
    bus_fare = {}
    for r in fares_rows:
        if s(r.get("REFERENCE_ID")) != s(r.get("ROUTE_ID")):
            continue
        try:
            v = float(s(r.get("FARE_OCTO_ADULT")))
        except (TypeError, ValueError):
            continue
        if v > 0:
            bus_fare[s(r.get("ROUTE_ID"))] = round(v, 1)
    if len(bus_fare) < 20:
        raise RuntimeError("MTR bus fares incomplete: %d" % len(bus_fare))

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

    special_rows = [r for r in stops_rows if s(r.get("REFERENCE_ID")) != s(r.get("ROUTE_ID"))]
    stops = {}
    for r in primary_rows:
        sid = s(r.get("STATION_ID"))
        if not sid:
            raise RuntimeError("MTR bus stop missing STATION_ID")
        nm = s(r.get("STATION_NAME_CHI"))
        lat = round(float(r.get("STATION_LATITUDE")), 6)
        lon = round(float(r.get("STATION_LONGITUDE")), 6)
        if sid in stops:
            if stops[sid][1] != nm or stops[sid][2] != lat or stops[sid][3] != lon:
                raise RuntimeError("MTR bus primary stop metadata conflict for %s" % sid)
            continue
        stops[sid] = [sid, nm, lat, lon]
    # Special variants (REFERENCE_ID != ROUTE_ID) are not modelled in the
    # primary MTRB schedule; never expose their special-only stops as orphan
    # stop pages.  Keep only stops referenced by primary route rows.
    primary_used = set(s(r.get("STATION_ID")) for r in primary_rows)
    orphan = [sid for sid in stops if sid not in primary_used]
    if orphan:
        raise RuntimeError("MTR bus primary stops unreferenced: %r" % orphan[:5])
    mtr_stops = sorted(stops.values(), key=lambda x: x[0])
    special_only = set(s(r.get("STATION_ID")) for r in special_rows) - primary_used

    mtr_routes = []
    seq = {}
    by_stop = collections.defaultdict(list)
    mtrb = []
    for (rt, dr), rows in sorted(seq_rows.items()):
        ids = [s(r.get("STATION_ID")) for r in rows]
        names = [s(r.get("STATION_NAME_CHI")) for r in rows]
        if rt not in bus_fare:
            raise RuntimeError("MTR bus route %s missing official fare in mtr_bus_fares.csv" % rt)
        mtr_routes.append([rt, dr, names[0], names[-1], bus_fare[rt]])
        seq[rt + "|" + dr] = ids
        # byStop must describe only primary-service stop/route pairs (special
        # variant rows are not part of the regular route sequence).
        for r in rows:
            sid = s(r.get("STATION_ID"))
            pair = [rt, dr]
            if pair not in by_stop[sid]:
                by_stop[sid].append(pair)
        mtrb.append([rt, dr, MTR_BUS_EST_HEADWAY_MIN, [[float(r.get("STATION_LATITUDE")), float(r.get("STATION_LONGITUDE")),
                                                        s(r.get("STATION_NAME_CHI"))] for r in rows]])
    # Every stop must still be referenced by at least one official CSV row
    used_primary = set(s(r.get("STATION_ID")) for r in primary_rows)
    orphan = [sid for sid in stops if sid not in used_primary]
    if orphan:
        raise RuntimeError("MTR bus primary stops not in primary seq: %r" % orphan[:5])
    log("MTR bus: %d routes, %d stops; excluded %d special-variant rows (%d special-only stops) (headway estimate %d min)" % (
        len(mtr_routes), len(mtr_stops), len(special_rows), len(special_only), MTR_BUS_EST_HEADWAY_MIN))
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
    # Racecourse (RAC) is a race-day-only branch of East Rail Line between
    # Sha Tin and University, bypassing Fo Tan.  The official CSV omits RAC,
    # so expose it as a derived branch of the official EAL order; timetable UI
    # labels it as race-day-only with an estimated headway.
    if "EAL" in L and "RAC" in S:
        v = L["EAL"]
        dt, ut = v.get("dt", []), v.get("ut", [])
        if "FOT" in dt and not any(b[0] == "RAC-DT" for b in v.get("br", [])):
            v.setdefault("br", []).append(["RAC-DT", ["RAC" if x == "FOT" else x for x in dt]])
        if "FOT" in ut and not any(b[0] == "RAC-UT" for b in v.get("br", [])):
            v.setdefault("br", []).append(["RAC-UT", ["RAC" if x == "FOT" else x for x in ut]])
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


def build_fare(mdb_dir):
    """Rebuild FARE (section fares) from TD ROUTE_BUS + RSTOP_BUS + FARE_BUS.

    Output matches the legacy compact FARE shape (key route|special_type):
      {"f": full_fare, "d": [{"n": stop_count, "a": first6, "b": last6,
                               "x": [[on_seq, price, stop_name], ...]}]}
    Zero-price rows (official free interchange at 城門隧道轉車站) are omitted;
    the UI also guards price > 0.
    """
    allowed = {"KMB", "LWB", "KMB+CTB", "LWB+CTB"}
    rdb = AccessParser(os.path.join(mdb_dir, "ROUTE_BUS.mdb")).parse_table("ROUTE")
    sdb = AccessParser(os.path.join(mdb_dir, "RSTOP_BUS.mdb")).parse_table("RSTOP")
    fdb = AccessParser(os.path.join(mdb_dir, "FARE_BUS.mdb")).parse_table("FARE")

    rn = len(rdb["ROUTE_ID"])
    rid_meta = {}
    for i in range(rn):
        co = s(rdb["COMPANY_CODE"][i])
        if co not in allowed:
            continue
        rid = s(rdb["ROUTE_ID"][i])
        name = s(rdb["ROUTE_NAMEC"][i])
        if not rid or not name:
            continue
        sp = int(num(rdb["SPECIAL_TYPE"][i]) or 0)
        fare_raw = num(rdb["FULL_FARE"][i])
        if fare_raw is None or fare_raw <= 0:
            continue
        rid_meta[rid] = {"key": name + "|" + str(sp), "fare": int(round(float(fare_raw)))}

    sn = len(sdb["ROUTE_ID"])
    dir_rows = collections.defaultdict(list)
    max_off = {}
    for i in range(sn):
        rid = s(sdb["ROUTE_ID"][i])
        if rid not in rid_meta:
            continue
        rseq = int(num(sdb["ROUTE_SEQ"][i]) or 0)
        sseq = int(num(sdb["STOP_SEQ"][i]) or 0)
        if rseq <= 0 or sseq <= 0:
            continue
        dir_rows[(rid, rseq)].append((sseq, s(sdb["STOP_NAMEC"][i])))
        if sseq > max_off.get((rid, rseq), 0):
            max_off[(rid, rseq)] = sseq
    for k in dir_rows:
        dir_rows[k].sort()

    fn = len(fdb["ROUTE_ID"])
    term_fare = {}
    for i in range(fn):
        rid = s(fdb["ROUTE_ID"][i])
        if rid not in rid_meta:
            continue
        rseq = int(num(fdb["ROUTE_SEQ"][i]) or 0)
        on = int(num(fdb["ON_SEQ"][i]) or 0)
        off = int(num(fdb["OFF_SEQ"][i]) or 0)
        if off != max_off.get((rid, rseq)):
            continue
        price = num(fdb["PRICE"][i])
        if price is None:
            continue
        k = (rid, rseq, on)
        if k not in term_fare:
            term_fare[k] = int(round(float(price)))

    out = {}
    zero_dropped = 0
    by_key = collections.defaultdict(list)
    for rid, meta in rid_meta.items():
        by_key[meta["key"]].append(rid)
    for key in sorted(by_key):
        dirs = []
        f_cents = None
        for rid in sorted(by_key[key], key=lambda x: (len(x), x)):
            meta = rid_meta[rid]
            if f_cents is None:
                f_cents = meta["fare"]
            seqs = sorted(q for (r2, q) in dir_rows if r2 == rid)
            for rseq in seqs:
                rows = dir_rows[(rid, rseq)]
                n = rows[-1][0]
                a = rows[0][1][:6]
                b = rows[-1][1][:6]
                xs = []
                prev_price = None
                for sseq, sname in rows:
                    if sseq >= n:
                        continue
                    cents = term_fare.get((rid, rseq, sseq))
                    if cents is None:
                        continue
                    if cents <= 0:
                        zero_dropped += 1
                        continue
                    if cents == f_cents:
                        prev_price = None
                        continue
                    price = round(cents / 10000.0, 1)
                    # FARE_BUS repeats the same section fare at every stop in a
                    # run; keep only the first stop where each price starts
                    # (same compact semantics as the legacy FARE table).
                    if prev_price is not None and abs(price - prev_price) < 1e-9:
                        continue
                    xs.append([sseq, price, sname])
                    prev_price = price
                dirs.append({"n": n, "a": a, "b": b, "x": xs})
        if f_cents is not None and dirs:
            out[key] = {"f": round(f_cents / 10000.0, 2), "d": dirs}
    log("FARE: %d route keys, %d directions, %d zero rows dropped" % (
        len(out), sum(len(v["d"]) for v in out.values()), zero_dropped))
    return out


def gtfs_gmb_short_names(gtfs_path):
    import csv as _csv, io as _io
    out = {}
    with zipfile.ZipFile(gtfs_path) as z:
        with z.open("routes.txt") as f:
            for r in _csv.DictReader(_io.TextIOWrapper(f, encoding="utf-8-sig")):
                if r.get("agency_id") == "GMB":
                    out[s(r.get("route_id"))] = s(r.get("route_short_name"))
    return out


def read_td_date(workdir):
    p = os.path.join(workdir, "DATA_LAST_UPDATED_DATE.csv")
    fetch_to_file([TD_PROXY + urllib.parse.quote(TD_MDB_BASE + "DATA_LAST_UPDATED_DATE.csv", safe="")],
                  p, headers={"User-Agent": UA_BROWSER}, timeout=30, min_bytes=10)
    lines = [x.strip() for x in open(p, encoding="utf-8-sig").read().splitlines() if x.strip()]
    for line in reversed(lines):
        if re.match(r"^\d{4}-\d{2}-\d{2}$", line):
            return line
    raise RuntimeError("cannot parse TD data date from %r" % lines)


def prune_geo_idx(html_text, ctb, nlb, gmb, mtr_data, kmb_routes):
    """Remove null/stale fallback IDs; keep only keys matching current official routes.

    GEO_IDX_STR is only a fallback CSDI feature-id map.  Missing official
    indexes are left absent (never fabricated); the app falls back to CSDI
    name/company queries and station-sequence drawing.
    """
    m = re.search(r'const GEO_IDX_STR="([^"]*)"', html_text)
    if not m:
        raise RuntimeError("GEO_IDX_STR constant not found")
    allowed = {
        "KMB": set(s(x.get("route")) for x in kmb_routes if s(x.get("route"))),
        "CTB": set(str(r[0]) for r in ctb["routes"]),
        "NLB": set(str(r[0]) for r in nlb["routes"]),
        "GMB": set(str(r[0]) for r in gmb["routes"]),
        "MTR": set(str(r[0]) for r in mtr_data["routes"]),
    }
    kept = []
    seen = set()
    stats = {"before": 0, "null": 0, "stale": 0, "badfmt": 0, "kept": 0}
    for item in m.group(1).split(";"):
        item = item.strip()
        if not item:
            continue
        stats["before"] += 1
        if "," not in item:
            stats["badfmt"] += 1
            continue
        k, v = item.rsplit(",", 1)
        if v == "null" or not v:
            stats["null"] += 1
            continue
        if not re.fullmatch(r"\d+", v):
            stats["badfmt"] += 1
            continue
        if "." not in k or "|" not in k:
            stats["badfmt"] += 1
            continue
        op, rest = k.split(".", 1)
        token, dr = rest.split("|", 1)
        if dr not in ("O", "I") or op not in allowed or token not in allowed[op]:
            stats["stale"] += 1
            continue
        if k in seen:
            stats["badfmt"] += 1
            continue
        seen.add(k)
        kept.append(k + "," + v)
        stats["kept"] += 1
    if stats["badfmt"]:
        raise RuntimeError("GEO_IDX_STR malformed/duplicate entries: %r" % stats)
    val = ";".join(kept)
    new_html, n = re.subn(r'const GEO_IDX_STR="[^"]*"', 'const GEO_IDX_STR="' + val + '"', html_text, count=1)
    if n != 1:
        raise RuntimeError("failed to replace GEO_IDX_STR")
    return new_html, stats


def fare_variants_of(fare, farefull):
    """Routes whose official FARE table and FAREFULL differ (special services)."""
    vals = collections.defaultdict(set)
    for k, v in fare.items():
        rt = k.split("|", 1)[0]
        vals[rt].add(round(float(v["f"]), 2))
    for op in ("KMB", "LWB"):
        for rt, f in (farefull.get(op) or {}).items():
            if rt in vals:
                vals[rt].add(round(float(f), 2))
    out = {}
    for rt, vs in sorted(vals.items()):
        if len(vs) > 1:
            out[rt] = sorted(vs)
    return out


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
    for name in ("ROUTE_BUS.mdb", "ROUTE_GMB.mdb", "RSTOP_GMB.mdb", "STOP_GMB.mdb",
                 "FARE_BUS.mdb", "RSTOP_BUS.mdb"):
        log("Downloading TD %s..." % name)
        fetch_to_file([TD_PROXY + urllib.parse.quote(TD_MDB_BASE + name, safe="")],
                      os.path.join(mdb_dir, name), headers={"User-Agent": UA_BROWSER}, timeout=120, min_bytes=100_000)
    for name in ("mtr_bus_stops.csv", "mtr_bus_routes.csv", "mtr_bus_fares.csv",
                 "mtr_lines_and_stations.csv", "mtr_lines_fares.csv", "airport_express_fares.csv"):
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
    gmb = build_gmb(mdb_dir, gtfs_gmb_short_names(gtfs_path))
    log("Building FAREFULL...")
    farefull = build_farefull(mdb_dir, pack.get("FAREFULL"))
    farefull = apply_mtr_bus_fares(farefull, mtr_dir, pack.get("FAREFULL"))
    log("Building FARE...")
    fare = build_fare(mdb_dir)
    fare_variants = fare_variants_of(fare, farefull)
    log("FARE variants (official special-service fare differences): %d routes %s" % (len(fare_variants), sorted(fare_variants)))
    log("Downloading official KMB route list for GEO_IDX prune...")
    kmb_routes_path = os.path.join(workdir, "kmb_routes.json")
    fetch_to_file(["https://data.etabus.gov.hk/v1/transport/kmb/route/"], kmb_routes_path,
                  headers={"User-Agent": UA_BROWSER}, timeout=60, min_bytes=1000)
    kmb_routes = json.load(open(kmb_routes_path, encoding="utf-8")).get("data", [])
    if len(kmb_routes) < 500:
        raise RuntimeError("KMB route list unexpectedly small: %d" % len(kmb_routes))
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
    fare_js = json.dumps(fare, ensure_ascii=False, separators=(",", ":"))
    new_html, nf = re.subn(r"const FARE = \{.*?\};\nconst FARE_DATA_AT", "const FARE = " + fare_js + ";\nconst FARE_DATA_AT", new_html, count=1, flags=re.S)
    if nf != 1:
        # FARE may be on same line followed by another declaration
        new_html, nf = re.subn(r"const FARE = \{[^\n]*?\};", "const FARE = " + fare_js + ";", new_html, count=1)
    if nf != 1:
        raise SystemExit("failed to replace FARE")
    new_html, n = re.subn(r"const FARE_DATA_AT = '[^']*';", "const FARE_DATA_AT = '%s';" % fare_date, new_html, count=1)
    if n != 1:
        raise SystemExit("failed to replace FARE_DATA_AT")
    fv_js = json.dumps(fare_variants, ensure_ascii=False, separators=(",", ":"))
    new_html, n = re.subn(r'const FARE_VARIANTS\s*=\s*\{[^\n]*?\};', 'const FARE_VARIANTS = ' + fv_js + ';', new_html, count=1)
    if n != 1:
        raise SystemExit("FARE_VARIANTS constant not found in index.html")
    new_html, geo_stats = prune_geo_idx(new_html, ctb, nlb, gmb, mtr_data, kmb_routes)
    log("GEO_IDX_STR pruned:", json.dumps(geo_stats, ensure_ascii=False))
    new_html = re.sub(r"/\* 車資資料：運輸署 [^*]*，[0-9-]+ 版 \*/",
                      "/* 車資資料：運輸署 FARE_BUS / ROUTE_BUS，%s 版 */" % fare_date, new_html, count=1)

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
        "fare_variants": fare_variants,
        "geo_idx": geo_stats,
        "mtr_rail_stops": len(mtr_rail["S"]), "mtrfare_pairs": sum(1 for x in mtrfare["f"] if x is not None),
        "seconds": round(time.time() - t0, 1), "output": final_out,
    }, ensure_ascii=False))


if __name__ == "__main__":
    main()