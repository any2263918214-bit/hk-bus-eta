#!/usr/bin/env python3
"""Rebuild RNET route patterns and real timetable from official TD PT-GTFS.

Usage:
    python3 scripts/build_timetable_pack.py --gtfs /path/to/ptgtfs.zip --index index.html

The script only uses trips present in the official zip.  It replaces duplicate
route-sequence rows with one canonical row per (operator, route, direction,
stop sequence), matches GTFS stop coordinates to the existing Chinese-named
RNET stop list, and embeds exact calendars, frequency windows and departure
lists in RNET.T.  No placeholder headways or heuristic all-day service windows
are generated.
"""
import argparse, base64, collections, csv, datetime, gzip, io, json, os, re, statistics, zipfile

OPS = {"KMB", "CTB", "LWB", "NLB", "GMB", "KMB+CTB", "LWB+CTB"}
CTB_OPS = {"CTB", "KMB+CTB", "LWB+CTB"}
# KMB GTFS feed mislabels these MTR Bus routes as KMB; the real MTR Bus
# routes come from the official MTR CSV (MTR_DATA / MTRB).
KMB_PSEUDO={'K12','K14','K17','K18','91R'}
WD = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
# Representative non-holiday dates for Mon..Sun plus a public-holiday date.
REP_DATES = ["20261214", "20261215", "20261216", "20261217", "20261218", "20261219", "20261220", "20261225"]


def rows(z, name):
    with z.open(name) as f:
        return list(csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig")))


def minute(t):
    if not t:
        return None
    h, m, s = t.split(":")
    return int(h) * 60 + int(m) + int(s) / 60.0


def active_service_masks(cal, cds):
    exc = collections.defaultdict(dict)
    for r in cds:
        exc[r["date"]][r["service_id"]] = r["exception_type"]
    sets = []
    for ds in REP_DATES:
        d = datetime.datetime.strptime(ds, "%Y%m%d").date()
        s = set(r["service_id"] for r in cal
                if r["start_date"] <= ds <= r["end_date"] and r[WD[d.weekday()]] == "1")
        for sid, typ in exc.get(ds, {}).items():
            if typ == "1":
                s.add(sid)
            elif typ == "2":
                s.discard(sid)
        sets.append(s)
    union = set().union(*sets)
    masks = {}
    for sid in union:
        m = 0
        for i, s in enumerate(sets):
            if sid in s:
                m |= 1 << i
        masks[sid] = m
    return masks


def merge_windows(windows):
    """Remove duplicate/contained windows and merge touching equal-headway windows."""
    ws = sorted(set((int(round(a)), int(round(b)), int(round(h))) for a, b, h in windows if b > a and h > 0))
    out = []
    for a, b, h in ws:
        if out and out[-1][1] == a and out[-1][2] == h:
            out[-1][1] = b
        elif out and out[-1][2] == h and a >= out[-1][0] and b <= out[-1][1]:
            continue
        else:
            out.append([a, b, h])
    return out


def departures_for_day(sched):
    """Expand a compact class schedule to sorted origin departure minutes (used only for QA/metrics)."""
    if not sched:
        return []
    _, wf, exact = sched
    out = set(exact)
    for i in range(0, len(wf), 3):
        s, e, h = wf[i], wf[i + 1], wf[i + 2]
        t = s
        while t < e:
            out.add(t)
            t += h
    return sorted(out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--gtfs", required=True)
    ap.add_argument("--index", required=True)
    ap.add_argument("--out", default=None)
    args = ap.parse_args()
    z = zipfile.ZipFile(args.gtfs)
    index_path = os.path.abspath(args.index)
    html = open(index_path, encoding="utf-8").read()
    m = re.search(r'const __PACK="([^"]+)"', html)
    if not m:
        raise SystemExit("const __PACK not found")
    pack = json.loads(gzip.decompress(base64.b64decode(m.group(1))).decode("utf-8"))
    S = pack["RNET"]["S"]

    def norm_name(v):
        v = re.sub(r"\[[^\]]+\]", "", v or "")
        v = re.sub(r"<[^>]+>", "", v)
        # Keep parenthetical content (e.g. 昇薈(南行) vs 昇薈(北行), 科學園(第一期)
        # vs 科學園第一期) so distinct official stop names are never merged.
        v = v.replace("（", "(").replace("）", ")").replace("(", "").replace(")", "")
        v = re.sub(r"[\s,，.。;；:：、·\-\/|!?！？'\"“”‘’]", "", v)
        return v.lower()

    def name_parts(raw, op):
        """Extract operator-specific Chinese names from a multi-agency GTFS stop_name.

        TD GTFS packs one stop_id as e.g. "[CTB] A|[KMB+CTB] B/<BR>C|[KMB] D".
        Using the raw string would merge different names at the same coordinates;
        use the operator's own part (and for GMB, the pipe-separated aliases).
        """
        parts = [p.strip() for p in (raw or "").split("|") if p.strip()]
        tagged = []
        untagged = []
        for p in parts:
            m2 = re.match(r"^\[([^\]]+)\]\s*(.*)$", p)
            if m2:
                tagged.append((m2.group(1).strip(), m2.group(2).strip()))
            else:
                untagged.append(p)
        op_keys = {
            "KMB": {"KMB"}, "LWB": {"LWB"}, "NLB": {"NLB"},
            "LRTFeeder": {"LRTFeeder", "MTR"}, "MTR": {"LRTFeeder", "MTR"},
            "KMB+CTB": {"KMB", "KMB+CTB"}, "LWB+CTB": {"LWB", "LWB+CTB"},
            "CTB": {"CTB"},
        }.get(op, set())
        names = [nm for tag, nm in tagged if tag in op_keys and nm]
        if op not in CTB_OPS:
            names += untagged
        if not names:
            names = [nm for _tag, nm in tagged if nm] or untagged
        return [nm for nm in names if nm]

    # Coordinate/name aware stop matching: never overwrite a same-coordinate
    # RNET node that has a different name.  Matching requires both coordinate
    # proximity and an exact normalised name (or one of the operator aliases).
    coord_map = collections.defaultdict(list)
    name_idx = collections.defaultdict(list)
    for i, st in enumerate(S):
        coord_map[(round(float(st[1]), 5), round(float(st[2]), 5))].append(i)
        name_idx[norm_name(st[0])].append(i)

    coord_merge_prevented = 0
    node_for_stop_added = 0
    node_renamed_alias = 0
    node_claimed = {}

    def lcs_len(a, b):
        if not a or not b:
            return 0
        dp = [0] * (len(b) + 1)
        best = 0
        for ch in a:
            for j in range(len(b), 0, -1):
                if ch == b[j - 1]:
                    dp[j] = dp[j - 1] + 1
                    if dp[j] > best:
                        best = dp[j]
        return best

    def approx_dist(lat1, lon1, lat2, lon2):
        dx = (lat1 - lat2) * 111320
        dy = (lon1 - lon2) * 103000
        return (dx * dx + dy * dy) ** 0.5

    def find_named_node(raw_names, lat, lon):
        cand_indices = set()
        for nm in raw_names:
            nn = norm_name(nm)
            if not nn:
                continue
            cand_indices.update(name_idx.get(nn, []))
        best = None
        for i in cand_indices:
            st = S[i]
            d = approx_dist(lat, lon, float(st[1]), float(st[2]))
            if d <= 8.0 and (best is None or d < best[0]):
                best = (d, i)
        return best[1] if best else None

    def rename_node(idx, new_name, lat, lon):
        old_norm = norm_name(S[idx][0])
        lst = name_idx.get(old_norm, [])
        if idx in lst:
            lst.remove(idx)
        S[idx][0] = new_name
        k = (round(lat, 5), round(lon, 5))
        coord_map.setdefault(k, []).append(idx) if idx not in coord_map.get(k, []) else None
        name_idx[norm_name(new_name)].append(idx)

    def node_for_stop(raw_sid, op):
        nonlocal coord_merge_prevented, node_for_stop_added, node_renamed_alias
        cache_key = (raw_sid, op)
        if cache_key in stop_node_cache:
            return stop_node_cache[cache_key]
        gname, lat, lon = gtfs_stops[raw_sid]
        names = name_parts(gname, op)
        primary = names[0] if names else gname
        idx = find_named_node(names, lat, lon)
        if idx is not None:
            node_claimed.setdefault(idx, op)
        if idx is None:
            k = (round(lat, 5), round(lon, 5))
            cands = coord_map.get(k, [])
            # Only an unclaimed legacy node (no GTFS stop has used it yet) may
            # be renamed in place to the official GTFS alias.  Once a node is
            # claimed by any stop, another stop name at the same coordinate
            # must become its own node (never overwrite 昇薈(南行)/昇薈(北行)
            # or same-operator GMB stops sharing one coordinate).
            if len(cands) == 1 and cands[0] not in node_claimed:
                only = cands[0]
                oldnm = norm_name(S[only][0])
                if any(lcs_len(norm_name(nm), oldnm) >= 2 for nm in names):
                    rename_node(only, primary, lat, lon)
                    node_claimed[only] = op
                    node_renamed_alias += 1
                    stop_node_cache[cache_key] = only
                    return only
            if cands:
                coord_merge_prevented += 1
            idx = len(S)
            S.append([primary, lat, lon])
            coord_map[k].append(idx)
            name_idx[norm_name(primary)].append(idx)
            node_claimed[idx] = op
            node_for_stop_added += 1
        stop_node_cache[cache_key] = idx
        return idx

    stop_node_cache = {}

    routes = {}
    skipped_pseudo = 0
    for r in rows(z, "routes.txt"):
        if r["agency_id"] not in OPS:
            continue
        if r["agency_id"] == "KMB" and r["route_short_name"] in KMB_PSEUDO:
            skipped_pseudo += 1
            continue
        routes[r["route_id"]] = r
    trips = {}
    for t in rows(z, "trips.txt"):
        if t["route_id"] in routes:
            p = t["trip_id"].split("-")
            if len(p) != 4:
                raise SystemExit("unexpected trip_id " + t["trip_id"])
            r = routes[t["route_id"]]
            trips[t["trip_id"]] = {
                "op": r["agency_id"], "no": r["route_short_name"], "dir": p[1],
                "svc": t["service_id"], "rid": t["route_id"]
            }

    gtfs_stops = {}
    for st in rows(z, "stops.txt"):
        lat, lon = float(st["stop_lat"]), float(st["stop_lon"])
        gtfs_stops[st["stop_id"]] = (st["stop_name"], lat, lon)
    sid2idx = {}

    # ---- Citybus (CTB) official route-stop alignment ---------------------
    # GTFS CTB patterns can differ in stop spelling/coordinates and combine
    # directions; align every CTB trip to the Citybus open API route-stop
    # sequence so planner stop names/coords are the official API values.
    ctb_raw = (pack.get("CODATA", {}) or {}).get("CTB", {}) or {}
    ctb_rs = ctb_raw.get("rs")
    if not ctb_rs:
        raise SystemExit("CODATA.CTB.rs missing; run rebuild_static_pack.py first")
    ctb_stop_info = {x[0]: x for x in ctb_raw.get("stops", [])}

    norm_nm = norm_name

    def clean_ctb_name(raw):
        parts = [x.strip() for x in (raw or "").split("|") if x.strip()]
        for part in parts:
            m2 = re.match(r"^\[(?:CTB|KMB\+CTB)\]\s*(.+)$", part)
            if m2:
                return m2.group(1).strip()
        for part in parts:
            m2 = re.match(r"^\[[^\]]+\]\s*(.+)$", part)
            if m2:
                return m2.group(1).strip()
        return (parts[0] if parts else (raw or "")).strip()

    def dist_m(a, b):
        la1, lo1 = a; la2, lo2 = b
        dx = (la1 - la2) * 111320
        dy = (lo1 - lo2) * 103000
        return (dx * dx + dy * dy) ** 0.5

    ctb_official = {}
    for key_rs, sids in ctb_rs.items():
        seqo = []
        for sid in sids:
            info = ctb_stop_info.get(sid)
            if not info:
                raise SystemExit("CTB route-stop references unknown stop %s" % sid)
            seqo.append((sid, norm_nm(info[1]), (float(info[2]), float(info[3]))))
        ctb_official[key_rs] = seqo

    # Normalised name lookup over current RNET.S nodes so official CTB stops
    # reuse existing nodes when name+coords agree; otherwise append new nodes.
    s_norm = None
    ctb_node_by_sid = {}
    ctb_nodes_added = 0

    def ctb_node_for(sid):
        nonlocal ctb_nodes_added, s_norm
        if s_norm is None:
            s_norm = collections.defaultdict(list)
            for si2, st2 in enumerate(S):
                s_norm[norm_nm(st2[0])].append(si2)
        if sid in ctb_node_by_sid:
            return ctb_node_by_sid[sid]
        info = ctb_stop_info[sid]
        nm, lat, lon = info[1], float(info[2]), float(info[3])
        coord = (lat, lon)
        best = None
        for si in s_norm.get(norm_nm(nm), []):
            d = dist_m(coord, (float(S[si][1]), float(S[si][2])))
            if d <= 25.0 and (best is None or d < best[0]):
                best = (d, si)
        if best is not None:
            idx = best[1]
        else:
            idx = len(S)
            S.append([nm, lat, lon])
            s_norm[norm_nm(nm)].append(idx)
            ctb_nodes_added += 1
        ctb_node_by_sid[sid] = idx
        return idx

    def match_score(gnorm, gcoord, onorm, ocoord, odist):
        if odist > 450:
            return 0
        if gnorm and onorm and gnorm == onorm and odist <= 250:
            return 4
        if gnorm and onorm and (gnorm.startswith(onorm) or onorm.startswith(gnorm)) and min(len(gnorm), len(onorm)) >= 2 and odist <= 250:
            return 3
        if odist <= 90:
            return 2
        return 0

    def align_ctb_trip(route_no, arr, start_dir):
        dirs = ["O", "I"]
        # Prefer starting direction order passed in; fallback if missing.
        order = [start_dir, "I" if start_dir == "O" else "O"]
        if not any(route_no + "|" + d in ctb_official for d in order):
            return None
        if start_dir not in order or route_no + "|" + start_dir not in ctb_official:
            start_dir = "I" if start_dir == "O" else "O"
        cur = start_dir
        if route_no + "|" + cur not in ctb_official:
            return None
        pos = 0
        kept = []
        skipped = 0
        last_score_sum = 0
        for ent in arr:
            sq, si, at, dt, tp, raw_sid, pu, do = ent
            gname, glat, glon = gtfs_stops[raw_sid]
            gname = clean_ctb_name(gname)
            gnorm = norm_nm(gname)
            gcoord = (glat, glon)
            seqo = ctb_official.get(route_no + "|" + cur, [])
            chosen = None
            best = None
            for idx in range(pos, len(seqo)):
                sid, onorm, ocoord = seqo[idx]
                odist = dist_m(gcoord, ocoord)
                sc = match_score(gnorm, gcoord, onorm, ocoord, odist)
                if sc <= 0:
                    continue
                rank = (sc, -odist, -idx)
                if best is None or rank > best[0]:
                    best = (rank, idx, sid, sc)
            if best is None and pos >= max(1, len(seqo) - 1):
                other = "I" if cur == "O" else "O"
                seqo2 = ctb_official.get(route_no + "|" + other, [])
                for idx in range(0, len(seqo2)):
                    sid, onorm, ocoord = seqo2[idx]
                    odist = dist_m(gcoord, ocoord)
                    sc = match_score(gnorm, gcoord, onorm, ocoord, odist)
                    if sc <= 0:
                        continue
                    rank = (sc, -odist, -idx)
                    if best is None or rank > best[0]:
                        best = (rank, idx, sid, sc, other)
                if best is not None:
                    cur = best[4]
                    pos = best[1] + 1
                    chosen = best
            if best is None:
                skipped += 1
                continue
            if chosen is None:
                pos = best[1] + 1
                sid = best[2]
                last_score_sum += best[3]
            else:
                sid = best[2]
                last_score_sum += best[3]
            kept.append((sq, ctb_node_for(sid), at, dt, tp, raw_sid, pu, do))
        return kept, skipped, last_score_sum, cur

    # Parse stop_times; CTB stop times must not fail sid2idx if a GTFS stop
    # coordinate is missing, because CTB is aligned by name/coord below.
    trip_stops = collections.defaultdict(list)
    with z.open("stop_times.txt") as f:
        rd = csv.reader(io.TextIOWrapper(f, encoding="utf-8-sig"))
        next(rd)
        for row in rd:
            tid = row[0]
            if tid in trips:
                if len(row) < 8:
                    raise SystemExit("stop_times has too few columns")
                pu, do = row[5], row[6]
                if pu not in ("0", "1") or do not in ("0", "1"):
                    raise SystemExit("unexpected pickup/drop_off value: %r %r" % (pu, do))
                if trips[tid]["op"] in CTB_OPS:
                    si = -1
                else:
                    si = node_for_stop(row[3], trips[tid]["op"])
                    sid2idx[row[3]] = si
                trip_stops[tid].append((int(row[4]), si, row[1], row[2], row[7], row[3], pu, do))

    # Preserve each trip's original first departure and run duration before any
    # CTB alignment drops variant-only stops (e.g. 12A short-loop trips whose
    # return terminus is absent from the official route-stop list).
    trip_dep = {}
    trip_dur = {}
    for tid, arr0 in trip_stops.items():
        arr0 = sorted(arr0)
        if len(arr0) >= 2 and arr0[0][3]:
            dep0 = minute(arr0[0][3])
            last_tt = None
            for ent0 in reversed(arr0):
                if ent0[2] or ent0[3]:
                    last_tt = minute(ent0[2] or ent0[3])
                    break
            if dep0 is not None:
                trip_dep[tid] = dep0
                if last_tt is not None and last_tt > dep0:
                    trip_dur[tid] = last_tt - dep0
    ctb_stats = {"aligned": 0, "fallback": 0, "skipped_stops": 0, "missing_official": 0,
                 "dropped_short": 0, "dropped_stale": 0, "dropped_unaligned": 0}
    tids_drop = set()
    # Align every CTB-operated trip (including KMB+CTB and LWB+CTB joint
    # routes) against the official Citybus route-stop lists.  GTFS-only
    # residual routes (not present in CODATA.CTB) are stale and dropped.
    for tid, meta in trips.items():
        if meta["op"] not in CTB_OPS:
            continue
        arr = sorted(trip_stops[tid])
        if len(arr) < 2:
            continue
        rt = meta["no"]
        if (rt + "|O") not in ctb_official and (rt + "|I") not in ctb_official:
            ctb_stats["missing_official"] += 1
            ctb_stats["dropped_stale"] += 1
            tids_drop.add(tid)
            continue
        best = None
        for sd in ("O", "I"):
            res = align_ctb_trip(rt, arr, sd)
            if res is None:
                continue
            kept, skipped, score, endd = res
            rank = (-skipped, score, len(kept))
            if best is None or rank > best[0]:
                best = (rank, kept, skipped)
        if best is None or len(best[1]) < 2:
            ctb_stats["fallback"] += 1
            ctb_stats["dropped_unaligned"] += 1
            tids_drop.add(tid)
            continue
        kept = best[1]
        trip_stops[tid] = kept
        ctb_stats["aligned"] += 1
        ctb_stats["skipped_stops"] += best[2]
    for tid in tids_drop:
        trips.pop(tid, None)
        trip_stops.pop(tid, None)


    freqs = collections.defaultdict(list)
    with z.open("frequencies.txt") as f:
        for row in csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig")):
            tid = row["trip_id"]
            if tid in trips:
                freqs[tid].append((row["start_time"], row["end_time"], int(row["headway_secs"])))

    cal = rows(z, "calendar.txt")
    cds = rows(z, "calendar_dates.txt")
    svc_mask = active_service_masks(cal, cds)

    # Collapse consecutive same-name platform pairs within 150 m for
    # non-CTB operators (GTFS feeds often list two platform IDs for the same
    # stop, e.g. 屯門公路轉車站 / 城門隧道轉車站).  Boarding/alighting flags are
    # OR-ed so a merged stop keeps both permissions.  CTB (and joint CTB)
    # sequences stay byte-for-byte aligned to the official Citybus route-stop
    # API (which itself lists e.g. two 香港兒童醫院 stops on 22S).
    adjacent_dup_merged = 0

    def collapse_adjacent_dups(arr, op):
        nonlocal adjacent_dup_merged
        if op in CTB_OPS or len(arr) < 2:
            return arr
        out = []
        for ent in arr:
            if out:
                prev = out[-1]
                # node id already remapped? at this stage si is RNET.S index
                n1 = norm_name(S[prev[1]][0])
                n2 = norm_name(S[ent[1]][0])
                if n1 and n1 == n2:
                    a, b = S[prev[1]], S[ent[1]]
                    dx = (float(a[1]) - float(b[1])) * 111320
                    dy = (float(a[2]) - float(b[2])) * 103000
                    if (dx * dx + dy * dy) ** 0.5 <= 150.0:
                        pu_raw = "0" if (prev[6] == "0" or ent[6] == "0") else "1"
                        do_raw = "0" if (prev[7] == "0" or ent[7] == "0") else "1"
                        out[-1] = (prev[0], prev[1], prev[2] or ent[2], prev[3] or ent[3],
                                   prev[4], prev[5], pu_raw, do_raw)
                        adjacent_dup_merged += 1
                        continue
            out.append(ent)
        return out

    for _tid in list(trip_stops.keys()):
        trip_stops[_tid] = collapse_adjacent_dups(trip_stops[_tid], trips[_tid]["op"])

    # canonical pattern per key + stop sequence
    pats = collections.defaultdict(lambda: collections.defaultdict(list))
    for tid, meta in trips.items():
        arr = sorted(trip_stops[tid])
        seq = tuple(x[1] for x in arr)
        if len(seq) < 2:
            continue
        # For CTB-operated routes, keep the original (sequence, GTFS stop_id)
        # signature and route_id in the pattern key so official fare_rules stay
        # homogeneous within a pattern.
        flag_sig = tuple((x[6], x[7]) for x in arr)
        if meta["op"] in CTB_OPS:
            raw_sig = tuple((x[0], x[5]) for x in arr)
            pkey = (seq, raw_sig, flag_sig)
        elif meta["op"] == "GMB":
            # Keep GMB route_id in the pattern key so each pattern can resolve
            # its own official ROUTE_GMB FULL_FARE (source variants may differ).
            pkey = (seq, (meta["rid"],), flag_sig)
        else:
            pkey = (seq, (), flag_sig)
        pats[(meta["op"], meta["no"], meta["dir"])][pkey].append(tid)

    def seg_dist(a, b):
        la1, lo1 = S[a][1], S[a][2]
        la2, lo2 = S[b][1], S[b][2]
        dx = (la1 - la2) * 111320
        dy = (lo1 - lo2) * 103000
        return max(1.0, (dx * dx + dy * dy) ** 0.5)

    def alloc_minutes(weights, total_min):
        """Split total_min into 0.1-minute units, with at least 0.1 min per segment.

        TD GTFS only has two timepoints per trip (first/last), so intermediate
        segment times are distance-proportional estimates.  Allocating tenths
        and enforcing >=0.1 min removes zero-minute segments caused by integer
        rounding while keeping the official trip duration total unchanged.
        """
        n = len(weights)
        if n == 0:
            return []
        total_min = max(float(total_min or 0), n * 0.1)
        total10 = max(n, int(round(total_min * 10)))
        sw = sum(weights) or 1.0
        rem = total10 - n
        extra = [w / sw * rem for w in weights]
        add = [int(x) for x in extra]
        left = rem - sum(add)
        if left > 0:
            order = sorted(range(n), key=lambda i: (extra[i] - add[i], weights[i]), reverse=True)
            for i in order[:left]:
                add[i] += 1
        return [round((1 + add[i]) / 10.0, 1) for i in range(n)]

    R = []
    T = []
    stats = {"patterns": 0, "classes": 0, "windows": 0, "exact": 0,
             "h_capped_60": 0, "h_fallback_60": 0, "zero_segments_t": 0, "zero_segments_offs": 0}
    old_r_rows = len(pack["RNET"]["R"])
    s_initial = len(S)
    for key in sorted(pats, key=lambda k: (k[0], k[1], k[2])):
        for pkey, tids in sorted(pats[key].items(), key=lambda kv: (-len(kv[1]), kv[0])):
            seq = pkey[0]
            flag_sig = pkey[2]
            pu_str = "".join("1" if x[0] == "0" else "0" for x in flag_sig)
            do_str = "".join("1" if x[1] == "0" else "0" for x in flag_sig)
            n = len(seq)
            weights = [seg_dist(seq[i], seq[i + 1]) for i in range(n - 1)]
            # gather trips: duration from first/last official timepoints, schedule per day class
            entries = []
            durations_all = []
            for tid in tids:
                arr = sorted(trip_stops[tid])
                tps = []
                for pos_idx, ent in enumerate(arr):
                    sq, si, at, dt, tp, sid, pu, do = ent
                    tt = dt or at
                    if tt:
                        tps.append((pos_idx, minute(tt)))
                if tid in trip_dur:
                    dur = trip_dur[tid]
                elif len(tps) >= 2 and tps[-1][0] > tps[0][0]:
                    dur = tps[-1][1] - tps[0][1]
                else:
                    dur = None
                if dur and dur > 0:
                    durations_all.append(dur)
                entries.append((trip_stops[tid], tps, dur))
            if not durations_all:
                raise SystemExit("trip pattern lacks a usable duration: %s %r" % (key, seq[:3]))
            med_all = statistics.median(durations_all)
            t_seg = alloc_minutes(weights, med_all)
            stats["zero_segments_t"] += sum(1 for x in t_seg if x <= 0)

            raw_cls = [[] for _ in range(8)]
            for tid, (arr, tps, dur) in zip(tids, entries):
                mask = svc_mask.get(trips[tid]["svc"], 0)
                if not mask:
                    continue
                if tid in freqs:
                    for st, en, hs in freqs[tid]:
                        s, e, h = minute(st), minute(en), hs / 60.0
                        if h > 0 and e > s:
                            for cls in range(8):
                                if mask & (1 << cls):
                                    raw_cls[cls].append(("w", s, e, h, dur))
                elif tps:
                    dep = trip_dep.get(tid, tps[0][1])
                    for cls in range(8):
                        if mask & (1 << cls):
                            raw_cls[cls].append(("d", dep, dur))

            sched_classes = []
            for cls in range(8):
                items = raw_cls[cls]
                if not items:
                    sched_classes.append(None)
                    continue
                ds = [x[-1] for x in items if x[-1]]
                dmed = statistics.median(ds) if ds else med_all
                windows = []
                exacts = set()
                for it in items:
                    if it[0] == "w":
                        windows.append((it[1], it[2], it[3]))
                    else:
                        exacts.add(int(round(it[1])))
                windows = merge_windows(windows)
                exacts = sorted(exacts)
                # Official start/end timepoints define the trip duration; the
                # intermediate offsets use the same tenths allocation so a
                # positive-duration pattern never contains zero-minute hops.
                t_cls = alloc_minutes(weights, dmed)
                offs = [0.0]
                for seg_min in t_cls:
                    offs.append(round(offs[-1] + seg_min, 1))
                offs[-1] = round(sum(t_cls), 1)
                if any(offs[j + 1] <= offs[j] for j in range(len(offs) - 1)):
                    raise SystemExit("zero/negative offset segment: %r" % (R[:1],))
                stats["zero_segments_offs"] += sum(1 for j in range(len(offs) - 1) if offs[j + 1] - offs[j] <= 0)
                wf = []
                for w in windows:
                    wf += [w[0], w[1], w[2]]
                sched_classes.append([offs, wf, exacts])
                stats["classes"] += 1
                stats["windows"] += len(windows)
                stats["exact"] += len(exacts)

            # Fallback headway reference (never used for scheduled real trips,
            # which use official exact departures/windows): prefer median of
            # official frequency-window headways; otherwise median departure gap.
            # Clamp to 1..60 min so the fallback stays bounded and non-zero.
            hw_vals = []
            gap_samples = []
            pick = [c for c in range(5) if sched_classes[c]] or [c for c in range(8) if sched_classes[c]]
            for cls in pick:
                sc_cls = sched_classes[cls]
                wf_cls = sc_cls[1]
                for wi in range(0, len(wf_cls), 3):
                    if wf_cls[wi + 2] > 0:
                        hw_vals.append(wf_cls[wi + 2])
                dps = departures_for_day(sc_cls)
                gap_samples += [dps[i + 1] - dps[i] for i in range(len(dps) - 1) if dps[i + 1] > dps[i]]
            if hw_vals:
                med_h = int(round(statistics.median(hw_vals)))
            elif gap_samples:
                med_h = int(round(statistics.median(gap_samples)))
            else:
                med_h = 60
                stats["h_fallback_60"] += 1
            if med_h < 1:
                med_h = 1
            elif med_h > 60:
                med_h = 60
                stats["h_capped_60"] += 1
            rid_val = ""
            if key[0] == "GMB":
                rids_p = set(trips[tid]["rid"] for tid in tids)
                rid_val = sorted(rids_p)[0] if len(rids_p) == 1 else ""
            rrow = [key[0], key[1], key[2], med_h, list(seq), t_seg, rid_val, pu_str, do_str]
            R.append(rrow)
            T.append(sched_classes)
            stats["patterns"] += 1
    stats["old_pack_rows"] = old_r_rows
    stats["coord_merge_prevented"] = coord_merge_prevented
    stats["nodes_added_by_name"] = node_for_stop_added
    stats["nodes_renamed_alias"] = node_renamed_alias
    stats["adjacent_dup_merged"] = adjacent_dup_merged

    # sanity: every pattern has at least one service class; all offsets monotonic
    for i, sc in enumerate(T):
        if not any(sc):
            raise SystemExit("pattern has no schedule: %r" % (R[i][:3],))
        for c in sc:
            if c and any(c[0][j + 1] < c[0][j] for j in range(len(c[0]) - 1)):
                raise SystemExit("non-monotonic offsets %r" % (R[i][:3],))
            if c and any(c[0][j + 1] - c[0][j] <= 0 for j in range(len(c[0]) - 1)):
                raise SystemExit("zero-minute offset segment %r" % (R[i][:3],))
        if len(R[i][5]) != len(R[i][4]) - 1:
            raise SystemExit("bad segment t length")
        if len(R[i]) != 9 or len(R[i][7]) != len(R[i][4]) or len(R[i][8]) != len(R[i][4]):
            raise SystemExit("bad pickup/drop flags length")
        if R[i][3] < 1 or R[i][3] > 60:
            raise SystemExit("bad fallback headway %r" % (R[i][:4],))

    # Official stop-to-stop fares from GTFS fare_rules/fare_attributes for every canonical pattern.
    # Each pattern gets a compact run table per boarding stop: [[last_dest_idx, price], ...].
    fare_attr = {}
    with z.open("fare_attributes.txt") as f:
        for r in csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig")):
            try:
                fare_attr[r["fare_id"]] = float(r["price"])
            except (KeyError, TypeError, ValueError):
                pass
    rids = set(meta["rid"] for meta in trips.values())
    rules = collections.defaultdict(dict)
    with z.open("fare_rules.txt") as f:
        for r in csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig")):
            rid = r["route_id"]
            if rid not in rids:
                continue
            price = fare_attr.get(r["fare_id"])
            if price is None:
                continue
            parts = r["fare_id"].split("-")
            if len(parts) != 4:
                raise SystemExit("unexpected fare_id format %r" % (r["fare_id"],))
            try:
                fdir, osq, dsq = parts[1], int(parts[2]), int(parts[3])
            except ValueError:
                raise SystemExit("unexpected fare_id sequence %r" % (r["fare_id"],))
            k = (fdir, osq, dsq, r["origin_id"], r["destination_id"])
            old = rules[rid].get(k)
            if old is None:
                rules[rid][k] = price
            elif abs(old - price) > 1e-6:
                raise SystemExit("conflicting official fare rules for %s %r" % (rid, k))
    F = []
    pat_fare_missing = 0
    for key in sorted(pats, key=lambda k: (k[0], k[1], k[2])):
        for pkey, tids in sorted(pats[key].items(), key=lambda kv: (-len(kv[1]), kv[0])):
            sid_seqs = set(tuple((x[0], x[5]) for x in sorted(trip_stops[tid])) for tid in tids)
            if len(sid_seqs) != 1:
                raise SystemExit("pattern merges different stop ids/sequences: %r" % (key,))
            seq_sids = next(iter(sid_seqs))
            pat_rids = set(trips[tid]["rid"] for tid in tids)
            pdir = key[2]
            n = len(seq_sids)
            od = {}
            for rid in pat_rids:
                rr = rules.get(rid, {})
                for i in range(n - 1):
                    osq, oid = seq_sids[i]
                    for j in range(i + 1, n):
                        dsq, did = seq_sids[j]
                        p_val = rr.get((pdir, osq, dsq, oid, did))
                        if p_val is None or p_val <= 0:
                            # Official feed uses 0.0000 for a few unprovided/special rows; never show $0 as a fare.
                            continue
                        old = od.get((i, j))
                        if old is not None and abs(old - p_val) > 1e-6:
                            raise SystemExit("conflicting fares across merged routes %r" % (key,))
                        od[(i, j)] = p_val
            runs = []
            for i in range(n - 1):
                known = [od.get((i, j)) for j in range(i + 1, n)]
                # A row is either completely known (all positive prices) or completely absent (all official 0/missing).
                if all(v is None for v in known):
                    runs.append([])
                    pat_fare_missing += 1
                    continue
                if any(v is None for v in known):
                    raise SystemExit("partial fare row for pattern %r origin %d" % (key, i))
                row = []
                last = None
                for off, p_val in enumerate(known):
                    j = i + 1 + off
                    if last is None or abs(p_val - last) > 1e-6:
                        row.append([j, p_val])
                        last = p_val
                    else:
                        row[-1][0] = j
                runs.append(row)
            F.append(runs)
    if len(F) != len(R):
        raise SystemExit("fare table length mismatch")
    stats["fare_patterns"] = len(F)
    stats["fare_runs"] = sum(len(row) for frow in F for row in frow)
    stats["fare_empty_origin_rows"] = pat_fare_missing
    for i, fr in enumerate(F):
        if len(fr) != len(R[i][4]) - 1:
            raise SystemExit("bad fare row length")

    # Replace old embedded srv rows and old placeholder headway with canonical rows + real schedule.
    # Drop S nodes no longer referenced by any R pattern and remap indices.
    used_nodes = sorted(set(i for r in R for i in r[4]))
    if len(used_nodes) != len(S):
        remap = {old_i: new_i for new_i, old_i in enumerate(used_nodes)}
        for r in R:
            r[4] = [remap[i] for i in r[4]]
        S_pruned = [S[i] for i in used_nodes]
    else:
        S_pruned = S
    pack["RNET"]["S"] = S_pruned
    pack["RNET"]["R"] = R
    pack["RNET"]["T"] = T
    pack["RNET"]["F"] = F
    pack["RNET"]["D"] = {}
    pack["RNET"]["V"] = "TD-GTFS"
    stats["kmb_pseudo_skipped"] = skipped_pseudo
    stats["ctb"] = ctb_stats
    stats["ctb_nodes_added"] = ctb_nodes_added
    stats["s_before"] = len(S)
    stats["s_after"] = len(S_pruned)
    # Update public-holiday list from official calendar exception dates (all are same 8th signature day).
    hol_dates = sorted(set(r["date"] for r in cds))
    hol_js = json.dumps(hol_dates, separators=(",", ":"))
    new_html, nhsub = re.subn(r'const HOLIDAYS=\[[^\]]*\];', 'const HOLIDAYS=' + hol_js + ';', html, count=1)
    if nhsub != 1:
        raise SystemExit("HOLIDAYS constant not found in index.html")

    raw = json.dumps(pack, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    b64 = base64.b64encode(gzip.compress(raw, compresslevel=9)).decode("ascii")
    new_html, nsub = re.subn(r'const __PACK="[^"]+"', 'const __PACK="' + b64 + '"', new_html, count=1)
    if nsub != 1:
        raise SystemExit("failed to replace __PACK")
    out_path = os.path.abspath(args.out) if args.out else index_path
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(new_html)
    print(json.dumps(stats, ensure_ascii=False))
    print("wrote", out_path, "html_bytes", len(new_html), "pack_raw", len(raw))


if __name__ == "__main__":
    main()
