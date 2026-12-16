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

OPS = {"KMB", "CTB", "LWB", "NLB", "GMB", "KMB+CTB"}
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
    coord_map = {}
    for i, st in enumerate(S):
        coord_map[(round(float(st[1]), 5), round(float(st[2]), 5))] = i

    routes = {r["route_id"]: r for r in rows(z, "routes.txt") if r["agency_id"] in OPS}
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

    sid2idx = {}
    for st in rows(z, "stops.txt"):
        k = (round(float(st["stop_lat"]), 5), round(float(st["stop_lon"]), 5))
        if k in coord_map:
            sid2idx[st["stop_id"]] = coord_map[k]

    # Read stop_times for buses only, keeping (seq, stop_id, arrival, departure, timepoint)
    trip_stops = collections.defaultdict(list)
    with z.open("stop_times.txt") as f:
        rd = csv.reader(io.TextIOWrapper(f, encoding="utf-8-sig"))
        next(rd)
        for row in rd:
            tid = row[0]
            if tid in trips:
                if row[3] not in sid2idx:
                    raise SystemExit("unmapped stop " + row[3])
                trip_stops[tid].append((int(row[4]), sid2idx[row[3]], row[1], row[2], row[7], row[3]))

    freqs = collections.defaultdict(list)
    with z.open("frequencies.txt") as f:
        for row in csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig")):
            tid = row["trip_id"]
            if tid in trips:
                freqs[tid].append((row["start_time"], row["end_time"], int(row["headway_secs"])))

    cal = rows(z, "calendar.txt")
    cds = rows(z, "calendar_dates.txt")
    svc_mask = active_service_masks(cal, cds)

    # canonical pattern per key + stop sequence
    pats = collections.defaultdict(lambda: collections.defaultdict(list))
    for tid, meta in trips.items():
        arr = sorted(trip_stops[tid])
        seq = tuple(x[1] for x in arr)
        if len(seq) < 2:
            continue
        pats[(meta["op"], meta["no"], meta["dir"])][seq].append(tid)

    def seg_dist(a, b):
        la1, lo1 = S[a][1], S[a][2]
        la2, lo2 = S[b][1], S[b][2]
        dx = (la1 - la2) * 111320
        dy = (lo1 - lo2) * 103000
        return max(1.0, (dx * dx + dy * dy) ** 0.5)

    def alloc_minutes(weights, total_min):
        total_min = int(round(total_min))
        if total_min <= 0:
            total_min = 1
        sw = sum(weights) or 1.0
        raw = [w / sw * total_min for w in weights]
        base = [int(x) for x in raw]
        rem = total_min - sum(base)
        order = sorted(range(len(raw)), key=lambda i: raw[i] - base[i], reverse=True)
        for i in order[:rem]:
            base[i] += 1
        return base

    R = []
    T = []
    stats = {"patterns": 0, "classes": 0, "windows": 0, "exact": 0}
    old_r_rows = len(pack["RNET"]["R"])
    for key in sorted(pats, key=lambda k: (k[0], k[1], k[2])):
        for seq, tids in sorted(pats[key].items(), key=lambda kv: (-len(kv[1]), kv[0])):
            n = len(seq)
            weights = [seg_dist(seq[i], seq[i + 1]) for i in range(n - 1)]
            # gather trips: duration from first/last official timepoints, schedule per day class
            entries = []
            durations_all = []
            for tid in tids:
                arr = sorted(trip_stops[tid])
                tps = []
                for sq, si, at, dt, tp, sid in arr:
                    tt = dt or at
                    if tt:
                        tps.append((sq - 1, minute(tt)))
                if len(tps) >= 2 and tps[-1][0] > tps[0][0]:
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
                    dep = tps[0][1]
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
                cum = [0.0]
                for wgt in weights:
                    cum.append(cum[-1] + wgt)
                totw = cum[-1] or 1.0
                offs = [round(c / totw * dmed, 1) for c in cum]
                offs[-1] = round(float(dmed), 1)
                wf = []
                for w in windows:
                    wf += [w[0], w[1], w[2]]
                sched_classes.append([offs, wf, exacts])
                stats["classes"] += 1
                stats["windows"] += len(windows)
                stats["exact"] += len(exacts)

            # real median headway: weekday classes first, else all available classes
            gap_samples = []
            pick = [c for c in range(5) if sched_classes[c]] or [c for c in range(8) if sched_classes[c]]
            for cls in pick:
                dps = departures_for_day(sched_classes[cls])
                gap_samples += [dps[i + 1] - dps[i] for i in range(len(dps) - 1) if dps[i + 1] > dps[i]]
            med_h = int(round(statistics.median(gap_samples))) if gap_samples else 0
            R.append([key[0], key[1], key[2], med_h, list(seq), t_seg])
            T.append(sched_classes)
            stats["patterns"] += 1
    stats["old_pack_rows"] = old_r_rows

    # sanity: every pattern has at least one service class; all offsets monotonic
    for i, sc in enumerate(T):
        if not any(sc):
            raise SystemExit("pattern has no schedule: %r" % (R[i][:3],))
        for c in sc:
            if c and any(c[0][j + 1] < c[0][j] for j in range(len(c[0]) - 1)):
                raise SystemExit("non-monotonic offsets %r" % (R[i][:3],))
        if len(R[i][5]) != len(R[i][4]) - 1:
            raise SystemExit("bad segment t length")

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
        for seq, tids in sorted(pats[key].items(), key=lambda kv: (-len(kv[1]), kv[0])):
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
    pack["RNET"]["R"] = R
    pack["RNET"]["T"] = T
    pack["RNET"]["F"] = F
    pack["RNET"]["D"] = {}
    pack["RNET"]["V"] = "TD-GTFS"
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
