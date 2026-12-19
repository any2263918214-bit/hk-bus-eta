#!/usr/bin/env python3
"""Build the offline nearby-stop index for the Android widget.

All inputs are official Hong Kong transport data:
  1. The web app's embedded PT-GTFS pack (Transport Department PT-GTFS:
     RNET route patterns / stop coordinates / scheduled running-time segments;
     CODATA CTB & NLB stops/routes; GMB_DATA GMB stops/routes).
  2. KMB/LWB official stop list from data.etabus.gov.hk (used only to map
     RNET stop coordinates to the official stop IDs expected by stop-eta).

The output contains NO live ETA values.  It only maps near-user stops to
candidate route patterns and their official stop IDs; live arrivals are always
fetched at runtime from the official operator ETA endpoints.
"""
import base64, gzip, json, math, re, sys, time, urllib.request
from pathlib import Path

MAX_STOP_MATCH_M = 110.0
KEEP_PER_OPERATOR = 3
SUPPORTED = {"KMB", "LWB", "CTB", "NLB", "GMB"}

def norm_name(s: str) -> str:
    return re.sub(r"[\s,，、.。()（）\-–—_·・/]", "", (s or "").lower())

def dm(la1, lo1, la2, lo2):
    dx = (la1 - la2) * 111320.0
    dy = (lo1 - lo2) * 103000.0
    return math.hypot(dx, dy)

def load_pack(repo_index: Path):
    s = repo_index.read_text(encoding="utf-8")
    m = re.search(r'const __PACK="([^"]+)"', s)
    if not m:
        raise SystemExit("embedded __PACK not found")
    return json.loads(gzip.decompress(base64.b64decode(m.group(1))))

def fetch_kmb_stops():
    url = "https://data.etabus.gov.hk/v1/transport/kmb/stop"
    req = urllib.request.Request(url, headers={"User-Agent": "HKNextBusIndexBuilder/1.0"})
    with urllib.request.urlopen(req, timeout=30) as r:
        d = json.loads(r.read().decode("utf-8"))
    out = []
    for x in d.get("data", []):
        try:
            out.append((str(x["stop"]), x.get("name_tc", ""), float(x["lat"]), float(x["long"])))
        except Exception:
            continue
    return out, d.get("generated_timestamp", "")

class Grid:
    def __init__(self, rows):
        # rows: (id, name, lat, lon)
        self.rows = rows
        self.cell = 0.003
        self.g = {}
        for idx, (sid, name, la, lo) in enumerate(rows):
            key = (int(la / self.cell), int(lo / self.cell))
            self.g.setdefault(key, []).append(idx)

    def candidates(self, la, lo, radius_m=MAX_STOP_MATCH_M):
        ci, cj = int(la / self.cell), int(lo / self.cell)
        # 0.003 deg lat ~ 334m; lon ~ 300m -> one cell each side covers > radius
        out = []
        dlat = radius_m / 111320.0
        dlon = radius_m / (103000.0 * max(0.2, math.cos(math.radians(la))))
        span_i = max(1, int(dlat / self.cell) + 1)
        span_j = max(1, int(dlon / self.cell) + 1)
        for a in range(-span_i, span_i + 1):
            for b in range(-span_j, span_j + 1):
                for idx in self.g.get((ci + a, cj + b), ()):
                    sid, name, sla, slo = self.rows[idx]
                    d = dm(la, lo, sla, slo)
                    if d > radius_m:
                        continue
                    nn = norm_name(name)
                    rn = self._rn
                    nm_ok = bool(nn and rn and (nn == rn or (len(nn) >= 3 and (nn in rn or rn in nn))))
                    if d > 40 and not nm_ok:
                        continue
                    score = d - (25.0 if nm_ok else 0.0)
                    out.append((score, d, sid))
        out.sort(key=lambda x: (x[0], x[1]))
        return [x[2] for x in out[:KEEP_PER_OPERATOR]]

    def match(self, name, la, lo):
        self._rn = norm_name(name)
        return self.candidates(la, lo)

def main():
    repo_index = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("/home/user/Doubao/chats/38460649211934210/hk-bus-eta-repo/index.html")
    out_path = Path(sys.argv[2]) if len(sys.argv) > 2 else Path(__file__).resolve().parents[1] / "app/src/main/assets/nearby_index.json.gz"
    pack = load_pack(repo_index)
    rnet = pack["RNET"]
    S, R = rnet["S"], rnet["R"]

    # Official stop lists
    kmb_rows, kmb_ts = fetch_kmb_stops()
    ctb_rows = [(str(x[0]), x[1], float(x[2]), float(x[3])) for x in pack["CODATA"]["CTB"]["stops"]]
    nlb_rows = [(str(k), v[0], float(v[1]), float(v[2])) for k, v in pack["CODATA"]["NLB"]["stops"].items()]
    gmb_rows = [(str(x[0]), x[1], float(x[2]), float(x[3])) for x in pack["GMB_DATA"]["stops"]]
    grids = {
        "KMB": Grid(kmb_rows),
        "CTB": Grid(ctb_rows),
        "NLB": Grid(nlb_rows),
        "GMB": Grid(gmb_rows),
    }

    # official NLB route metadata for direction filter via English destination
    nlb_meta = []
    for x in pack["CODATA"]["NLB"]["routes"]:
        # [routeNo, routeId, orig_tc, dest_tc, dest_en]
        if len(x) >= 5:
            nlb_meta.append((str(x[0]), str(x[1]), x[2], x[3], x[4]))

    def nlb_dest_en(route_no, first_name, last_name):
        fn, ln = norm_name(first_name), norm_name(last_name)
        same = [m for m in nlb_meta if m[0] == str(route_no)]
        for m in same:
            if norm_name(m[3]) == ln and norm_name(m[2]) == fn:
                return m[4]
        for m in same:
            if norm_name(m[3]) == ln or norm_name(m[2]) == fn:
                return m[4]
        # single direction route: still require destination to resemble last stop
        if len(same) == 1 and (ln in norm_name(same[0][3]) or norm_name(same[0][3]) in ln):
            return same[0][4]
        return ""

    routes = []
    used_stops = {}
    stats = {"patterns": 0, "skipped_nlb_dest": 0, "no_match_by_op": {}}

    def remap_stop(old_idx, op):
        key = int(old_idx)
        grid_op = "KMB" if op in ("KMB", "LWB") else op
        # RNET nodes can be shared by operators; keep candidate official stop IDs per operator.
        cache_key = (key, grid_op)
        if cache_key in used_stops:
            return used_stops[cache_key]
        nm, la, lo = S[key][0], float(S[key][1]), float(S[key][2])
        cand = grids[grid_op].match(nm, la, lo)
        if not cand:
            stats["no_match_by_op"][grid_op] = stats["no_match_by_op"].get(grid_op, 0) + 1
        pos = len(stop_list)
        used_stops[cache_key] = pos
        stop_list.append([nm, round(la, 6), round(lo, 6), cand])
        return pos

    stop_list = []
    for r in R:
        op, no, d, h, seq, segs = r[0], str(r[1]), str(r[2]), r[3], r[4], r[5]
        if op not in SUPPORTED or len(seq) < 2 or len(segs) != len(seq) - 1:
            continue
        pickup = str(r[7]) if len(r) > 7 else ""
        dropoff = str(r[8]) if len(r) > 8 else ""
        dest_en = ""
        if op == "NLB":
            dest_en = nlb_dest_en(no, S[seq[0]][0], S[seq[-1]][0])
            if not dest_en:
                stats["skipped_nlb_dest"] += 1
                continue
        # cumulative scheduled running time in tenths of a minute
        cum = [0]
        for v in segs:
            try:
                x = float(v)
            except Exception:
                x = 0.0
            cum.append(cum[-1] + max(0, int(round(x * 10))))
        new_seq = [remap_stop(x, op) for x in seq]
        gmb_id = str(r[6]) if op == "GMB" and len(r) > 6 else ""
        # [co, routeNo, dir(1/2), gmbId, destEn, [stopRefs], [cumTenths], pickupMask, dropMask]
        routes.append([op, no, d, gmb_id, dest_en, new_seq, cum, pickup, dropoff])
        stats["patterns"] += 1

    # 港鐵巴士（官方 mtr_bus_stops.csv，內嵌 MTR_DATA）：補上附近替代嘅港鐵巴士路線。
    # 站名／座標／站序／官方站 ID 全部嚟自官方站表；行車時間只係按站距估算（介面標明「預計」，
    # 實時到站時間一律由 EtaClient 經官方 getSchedule 即時取得）。
    mtr_bus_routes = 0
    mtr_data = pack.get("MTR_DATA") or {}
    mr_stops = mtr_data.get("stops") or []
    mr_routes = mtr_data.get("routes") or []
    mr_seq = mtr_data.get("seq") or {}
    mr_coord = {}
    for x in mr_stops:
        try:
            mr_coord[str(x[0])] = (x[1], float(x[2]), float(x[3]))
        except Exception:
            continue
    mr_ref = {}
    def mtr_stop_ref(sid):
        if sid in mr_ref:
            return mr_ref[sid]
        info = mr_coord.get(sid)
        if not info:
            return None
        nm, la, lo = info
        pos = len(stop_list)
        stop_list.append([nm, round(la, 6), round(lo, 6), [sid]])
        mr_ref[sid] = pos
        return pos
    for r in mr_routes:
        try:
            no, d = str(r[0]), str(r[1])
            seq_ids = mr_seq.get(str(no) + "|" + d) or []
            if len(seq_ids) < 2:
                continue
            refs = []
            ok = True
            for sid in seq_ids:
                ref = mtr_stop_ref(str(sid))
                if ref is None:
                    ok = False
                    break
                refs.append(ref)
            if not ok:
                continue
            cum = [0]
            for i in range(1, len(refs)):
                a = stop_list[refs[i - 1]]
                b = stop_list[refs[i]]
                dist_km = math.hypot((a[1] - b[1]) * 111.32, (a[2] - b[2]) * 103.0)
                seg_min = max(1, int(round(dist_km * 3.3)))
                cum.append(cum[-1] + seg_min * 10)
            d_code = "2" if d.upper() == "I" else "1"
            routes.append(["MTR", no, d_code, "", str(r[3] if len(r) > 3 else ""), refs, cum, "", ""])
            mtr_bus_routes += 1
        except Exception:
            continue
    stats["mtrBusPatterns"] = mtr_bus_routes

    out = {
        "v": 1,
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "sources": [
            "TD PT-GTFS via embedded RNET (routes, stop coords, scheduled segment durations)",
            "KMB/LWB official stop list data.etabus.gov.hk/v1/transport/kmb/stop",
            "CTB/NLB official stop data (CODATA in embedded pack)",
            "GMB official stop data (GMB_DATA in embedded pack)",
            "MTR Bus official stop/route table (MTR_DATA, mtr_bus_stops.csv); ride times are distance-based estimates, live ETA from official getSchedule",
        ],
        "kmbStopListTimestamp": kmb_ts,
        "stops": stop_list,
        "routes": routes,
    }
    out_path.parent.mkdir(parents=True, exist_ok=True)
    raw = json.dumps(out, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    with gzip.open(out_path, "wb", compresslevel=9) as f:
        f.write(raw)
    print(f"wrote {out_path} bytes={out_path.stat().st_size} raw={len(raw)}")
    print("stats", json.dumps(stats, ensure_ascii=False))

if __name__ == "__main__":
    main()
