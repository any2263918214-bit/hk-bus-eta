#!/usr/bin/env python3
"""Static release gate for hk-bus-eta.

Usage:
    python3 scripts/verify_site.py          # verify source tree (repo root)
    python3 scripts/verify_site.py _site    # verify built site directory

Checks HTML metadata / single-script / syntax, the embedded __PACK data
(coordinates, names, duplicates, references, fares), manifest.json and sw.js.
Exit code 0 = all good, 1 = at least one hard failure.
"""
import base64
import gzip
import json
import os
import re
import struct
import subprocess
import sys
import tempfile

LAT_MIN, LAT_MAX = 22.0, 22.7
LON_MIN, LON_MAX = 113.7, 114.6

ERRORS = []
NOTES = []


def fail(msg):
    ERRORS.append(msg)


def note(msg):
    NOTES.append(msg)


def run_node_check(code, suffix=".js", label="script"):
    node = None
    for cand in ("node", "nodejs"):
        for p in os.environ.get("PATH", "").split(os.pathsep):
            if os.path.isfile(os.path.join(p, cand)):
                node = os.path.join(p, cand)
                break
        if node:
            break
    if not node:
        fail("node not found on PATH, cannot syntax-check " + label)
        return
    with tempfile.NamedTemporaryFile("w", suffix=suffix, delete=False, encoding="utf-8") as f:
        f.write(code)
        tmp = f.name
    try:
        r = subprocess.run([node, "--check", tmp], capture_output=True, text=True)
        if r.returncode != 0:
            fail("node --check failed for %s: %s" % (label, (r.stderr or r.stdout).strip()[:500]))
    finally:
        os.unlink(tmp)


def coord_ok(lat, lon):
    return isinstance(lat, (int, float)) and isinstance(lon, (int, float)) \
        and LAT_MIN <= lat <= LAT_MAX and LON_MIN <= lon <= LON_MAX


def check_name(name, ctx):
    if not isinstance(name, str) or not name.strip():
        fail("empty stop name: " + ctx)


def check_stop_tuples(rows, label, id_i=0, name_i=1, lat_i=2, lon_i=3):
    seen = set()
    for r in rows:
        if not isinstance(r, (list, tuple)) or len(r) <= max(id_i, name_i, lat_i, lon_i):
            fail("%s: malformed stop row %r" % (label, str(r)[:80]))
            continue
        sid = r[id_i]
        if sid in seen:
            fail("%s: duplicate stop id %s" % (label, sid))
        seen.add(sid)
        check_name(r[name_i], "%s %s" % (label, sid))
        if not coord_ok(r[lat_i], r[lon_i]):
            fail("%s: stop %s coords out of HK range (%r, %r)" % (label, sid, r[lat_i], r[lon_i]))
    return len(seen)


def check_route_keys(rows, label, key_fn):
    seen = set()
    for r in rows:
        key = key_fn(r)
        if key in seen:
            fail("%s: duplicate route key %r" % (label, key))
        seen.add(key)
    return len(seen)


def check_embedded_data(html):
    m = re.search(r'const __PACK="([^"]+)"', html)
    if not m:
        fail("index.html: const __PACK not found")
        return
    try:
        raw = base64.b64decode(m.group(1), validate=True)
        text = gzip.decompress(raw).decode("utf-8")
        data = json.loads(text)
    except Exception as e:  # noqa: BLE001
        fail("index.html: cannot decode __PACK: %s" % e)
        return

    required = ["CODATA", "GMB_DATA", "MTR_DATA", "FAREFULL", "MTR_RAIL", "RNET", "MTRB", "MTRFARE"]
    for k in required:
        if k not in data:
            fail("__PACK missing dataset " + k)
    if ERRORS:
        return

    codata = data["CODATA"]
    for op in ("CTB", "NLB"):
        if op not in codata:
            fail("CODATA missing " + op)
            continue

    # CTB stops/routes (lists of [id, name, lat, lon] / [route, bound, orig, dest])
    ctb = codata["CTB"]
    n = check_stop_tuples(ctb.get("stops", []), "CTB stops")
    note("CTB stops: %d" % n)
    note("CTB routes: %d" % check_route_keys(ctb.get("routes", []), "CTB routes", lambda r: (r[0], r[1])))

    # NLB stops are a dict id -> [name, lat, lon, en]
    nlb = codata["NLB"]
    nlb_stops = nlb.get("stops", {})
    if not isinstance(nlb_stops, dict):
        fail("NLB stops: expected dict")
    else:
        for sid, v in nlb_stops.items():
            if not isinstance(v, (list, tuple)) or len(v) < 4:
                fail("NLB stops: malformed row %s" % sid)
                continue
            check_name(v[0], "NLB stops %s" % sid)
            if not coord_ok(v[1], v[2]):
                fail("NLB stops: %s coords out of HK range (%r, %r)" % (sid, v[1], v[2]))
        note("NLB stops: %d" % len(nlb_stops))
    note("NLB routes: %d" % check_route_keys(nlb.get("routes", []), "NLB routes", lambda r: (r[0], r[1])))

    # GMB stops/routes: [route, routeId, bound, orig, dest, fare]
    gmb = data["GMB_DATA"]
    note("GMB stops: %d" % check_stop_tuples(gmb.get("stops", []), "GMB stops"))
    gmb_routes = gmb.get("routes", [])
    note("GMB routes: %d" % check_route_keys(gmb_routes, "GMB routes", lambda r: (r[0], r[1], r[2])))
    for r in gmb_routes:
        if len(r) < 6 or not isinstance(r[5], (int, float)) or r[5] < 0:
            fail("GMB route missing fare: %r" % (str(r)[:90],))

    # MTR bus stops/routes/seq
    mtr = data["MTR_DATA"]
    mtr_ids = set()
    for r in mtr.get("stops", []):
        mtr_ids.add(r[0])
    note("MTR bus stops: %d" % check_stop_tuples(mtr.get("stops", []), "MTR stops"))
    note("MTR bus routes: %d" % check_route_keys(mtr.get("routes", []), "MTR routes", lambda r: (r[0], r[1])))
    for r in mtr.get("routes", []):
        if len(r) < 5 or not isinstance(r[4], (int, float)) or r[4] <= 0:
            fail("MTR_DATA.routes row must be [rt,dir,orig,dest,fare>0]: %r" % (str(r)[:80],))
    seq = mtr.get("seq", {})
    refs = 0
    seq_refs = set()
    if not isinstance(seq, dict) or not seq:
        fail("MTR_DATA.seq missing/empty")
    else:
        for key, arr in seq.items():
            if not isinstance(arr, list) or len(arr) < 2:
                fail("MTR seq %s: empty/short" % key)
                continue
            for sid in arr:
                refs += 1
                seq_refs.add(sid)
                if sid not in mtr_ids:
                    fail("MTR seq %s references unknown stop %s" % (key, sid))
    orphans = mtr_ids - seq_refs
    if orphans:
        fail("MTR_DATA.stops has %d orphan stops not in primary seq: %r" % (len(orphans), sorted(orphans)[:5]))
    by_stop = mtr.get("byStop", {})
    seq_keys = set(seq.keys())
    for sid, pairs in by_stop.items():
        if sid not in mtr_ids:
            fail("MTR_DATA.byStop references unknown stop %s" % sid)
        for pair in pairs:
            if "|".join(pair) not in seq_keys:
                fail("MTR_DATA.byStop %s references unknown route %r" % (sid, pair))
    note("MTR seq keys: %d, refs: %d, orphan stops: %d" % (len(seq), refs, len(orphans)))

    # Fares
    fares = data["FAREFULL"]
    for op in ("KMB", "LWB", "CTB", "NLB", "MTR"):
        if op not in fares or not isinstance(fares[op], dict) or not fares[op]:
            fail("FAREFULL missing operator " + op)
            continue
        for rk, v in fares[op].items():
            if not isinstance(v, (int, float)) or v < 0:
                fail("FAREFULL %s.%s invalid fare %r" % (op, rk, v))
        note("FAREFULL %s: %d" % (op, len(fares[op])))

    # MTR rail data
    rail = data["MTR_RAIL"]
    lines = rail.get("LN", {})
    stops = rail.get("S", {})
    layout = rail.get("L", {})
    if len(lines) < 10:
        fail("MTR_RAIL lines: expected >=10, got %d" % len(lines))
    for sid, info in stops.items():
        if not isinstance(info, (list, tuple)) or len(info) < 5:
            fail("MTR_RAIL stop malformed: %s" % sid)
            continue
        check_name(info[0], "MTR_RAIL stop %s" % sid)
        check_name(info[1], "MTR_RAIL stop en %s" % sid)
        if not coord_ok(info[2], info[3]):
            fail("MTR_RAIL stop %s coords out of HK range (%r, %r)" % (sid, info[2], info[3]))
    for ln in lines:
        if ln not in layout:
            fail("MTR_RAIL layout missing line " + ln)
            continue
        for sid in layout[ln].get("dt", []):
            if sid not in stops:
                fail("MTR_RAIL line %s references unknown stop %s" % (ln, sid))
    note("MTR_RAIL lines: %d, stops: %d" % (len(lines), len(stops)))
    # MTR official Octopus adult fares matrix
    mf = data.get("MTRFARE") or {}
    mf_s = mf.get("s"); mf_f = mf.get("f")
    if not isinstance(mf_s, list) or set(mf_s) != set(stops):
        fail("MTRFARE station list does not match MTR_RAIL stops")
    elif not isinstance(mf_f, list) or len(mf_f) != len(mf_s) * len(mf_s):
        fail("MTRFARE matrix length mismatch")
    else:
        n_known = 0
        for v in mf_f:
            if v is None:
                continue
            if not isinstance(v, (int, float)) or v < 0:
                fail("MTRFARE invalid fare value %r" % (v,))
                break
            n_known += 1
        if n_known < 9000:
            fail("MTRFARE too few known station pairs: %d" % n_known)
        note("MTRFARE stations: %d, known pairs: %d" % (len(mf_s), n_known))

    # Route network for planner
    rnet = data["RNET"]
    if not isinstance(rnet.get("S"), list) or len(rnet["S"]) < 100:
        fail("RNET.S too small")
    if not isinstance(rnet.get("R"), list) or len(rnet["R"]) < 100:
        fail("RNET.R too small")
    for s in rnet.get("S", [])[:5000]:
        if not isinstance(s, (list, tuple)) or len(s) < 3:
            fail("RNET.S malformed row")
            break
        check_name(s[0], "RNET stop")
        if not coord_ok(s[1], s[2]):
            fail("RNET stop coords out of HK range: %r" % (str(s)[:80],))
            break
    rrows = rnet.get("R", [])
    note("RNET stops: %d, routes: %d" % (len(rnet.get("S", [])), len(rrows)))
    # canonical pattern uniqueness + official timetable pack invariants
    seen_pat = set()
    for i, r in enumerate(rrows):
        if not isinstance(r, (list, tuple)) or len(r) != 9:
            fail("RNET.R row %d must have 9 fields [op,no,dir,h,seq,t,rid,pu,do]" % i)
            break
        if not isinstance(r[0], str) or not isinstance(r[1], str) or str(r[2]) not in ("1", "2"):
            fail("RNET.R row %d op/no/dir malformed (dir must be official GTFS 1/2)" % i)
            break
        if not isinstance(r[3], (int, float)) or not (1 <= r[3] <= 60):
            fail("RNET.R row %d fallback headway out of 1..60: %r" % (i, r[3]))
            break
        if not isinstance(r[4], list) or len(r[4]) < 2 or not isinstance(r[5], list) or len(r[5]) != len(r[4]) - 1:
            fail("RNET.R row %d stop/timing length mismatch" % i)
            break
        if any(not isinstance(x, (int, float)) or x <= 0 for x in r[5]):
            fail("RNET.R row %d has zero/negative segment time" % i)
            break
        for fi, label in ((7, "pickup"), (8, "drop_off")):
            if not isinstance(r[fi], str) or len(r[fi]) != len(r[4]) or any(c not in "01" for c in r[fi]):
                fail("RNET.R row %d bad %s flag string" % (i, label))
                break
        if r[0] != "GMB" and r[6] not in ("", None):
            fail("RNET.R row %d non-GMB rid should be empty" % i)
            break
        if r[0] == "GMB" and r[3] == 0:
            fail("RNET.R GMB row %d headway zero" % i)
            break
        key = (r[0], r[1], r[2], tuple(r[4]), tuple(r[5]), r[7], r[8])
        if key in seen_pat:
            fail("RNET.R duplicate canonical pattern %r" % (key[:3],))
        seen_pat.add(key)
    # Verify flag coverage: official GTFS has pickup/drop_off restrictions;
    # these strings must not be all-permissive if the source has restrictions.
    n_no_pick = sum(r[7].count("0") for r in rrows if len(r) == 9)
    n_no_drop = sum(r[8].count("0") for r in rrows if len(r) == 9)
    if n_no_pick == 0 or n_no_drop == 0:
        fail("RNET pickup/drop_off restrictions missing (no_pick=%d no_drop=%d)" % (n_no_pick, n_no_drop))
    note("RNET pickup-forbidden positions: %d, drop-forbidden positions: %d" % (n_no_pick, n_no_drop))
    # Non-CTB feeds: consecutive same-name platforms within 150 m must have been
    # collapsed by the builder (CTB/joint-CTB rows keep the official API list,
    # which itself contains same-name consecutive platforms, e.g. 22S).
    def _adj_norm(v):
        v = re.sub(r"<[^>]+>", "", str(v or ""))
        v = v.replace("（", "(").replace("）", ")").replace("(", "").replace(")", "")
        return re.sub(r"[\s,，.。;；:：、·\-\/|!?！？'\"“”‘’]", "", v).lower()
    S_all = rnet.get("S", [])
    adj_bad = 0
    for r in rrows:
        if len(r) != 9 or r[0] not in ("KMB", "LWB", "NLB", "GMB"):
            continue
        seq = r[4]
        for j in range(len(seq) - 1):
            a, b = S_all[seq[j]], S_all[seq[j + 1]]
            if _adj_norm(a[0]) == _adj_norm(b[0]):
                dx = (float(a[1]) - float(b[1])) * 111320
                dy = (float(a[2]) - float(b[2])) * 103000
                if (dx * dx + dy * dy) ** 0.5 <= 150.0:
                    adj_bad += 1
                    if adj_bad == 1:
                        fail("RNET adjacent duplicate stop not collapsed: %s %s %r" % (r[0], r[1], a[0]))
    if adj_bad == 0:
        note("RNET adjacent same-name stops within 150m (non-CTB): 0")
    rtabs = rnet.get("T")
    if not isinstance(rtabs, list) or len(rtabs) != len(rrows):
        fail("RNET.T missing or length mismatch (R=%d, T=%r)" % (len(rrows), len(rtabs) if isinstance(rtabs, list) else None))
    else:
        for i, sc in enumerate(rtabs):
            if not isinstance(sc, list) or len(sc) != 8 or not any(sc):
                fail("RNET.T row %d must have 8 service classes with at least one active" % i)
                break
            stops_n = len(rrows[i][4])
            for cls, c in enumerate(sc):
                if c is None:
                    continue
                if not isinstance(c, list) or len(c) != 3:
                    fail("RNET.T row %d class %d malformed" % (i, cls))
                    break
                offs, wf, exact = c
                if not isinstance(offs, list) or len(offs) != stops_n:
                    fail("RNET.T row %d class %d offsets length != stops" % (i, cls))
                    break
                if any(offs[j + 1] < offs[j] for j in range(len(offs) - 1)):
                    fail("RNET.T row %d class %d non-monotonic offsets" % (i, cls))
                    break
                if any(offs[j + 1] - offs[j] <= 0 for j in range(len(offs) - 1)):
                    fail("RNET.T row %d class %d has zero-minute offset segment" % (i, cls))
                    break
                if not isinstance(wf, list) or len(wf) % 3:
                    fail("RNET.T row %d class %d windows malformed" % (i, cls))
                    break
                for w in range(0, len(wf), 3):
                    if not (isinstance(wf[w], (int, float)) and isinstance(wf[w + 1], (int, float)) and isinstance(wf[w + 2], (int, float))) or wf[w + 1] <= wf[w] or wf[w + 2] <= 0:
                        fail("RNET.T row %d class %d invalid window" % (i, cls))
                        break
                if not isinstance(exact, list) or any(exact[j] >= exact[j + 1] for j in range(len(exact) - 1)):
                    fail("RNET.T row %d class %d exact departures not sorted/unique" % (i, cls))
                    break
                if not wf and not exact:
                    fail("RNET.T row %d class %d empty schedule" % (i, cls))
                    break
    ftabs = rnet.get("F")
    if not isinstance(ftabs, list) or len(ftabs) != len(rrows):
        fail("RNET.F missing or length mismatch")
    else:
        for i, fr in enumerate(ftabs):
            n = len(rrows[i][4])
            if not isinstance(fr, list) or len(fr) != n - 1:
                fail("RNET.F row %d must have one fare row per boarding stop" % i)
                break
            for row in fr:
                if not isinstance(row, list):
                    fail("RNET.F row %d malformed boarding row" % i)
                    break
                if not row:
                    continue  # official feed has no positive fare for this boarding stop; treat as unknown
                last = 0
                for run in row:
                    if not isinstance(run, list) or len(run) != 2 or not isinstance(run[0], int) or run[0] <= last or run[0] > n - 1 or not isinstance(run[1], (int, float)) or run[1] <= 0:
                        fail("RNET.F row %d malformed fare run" % i)
                        break
                    last = run[0]
                if last != n - 1:
                    fail("RNET.F row %d fare runs do not cover final stop" % i)
                    break
        note("RNET.T timetable rows: %d, RNET.F fare rows: %d" % (len(rtabs or []), len(ftabs or [])))

    # MTR bus shape rows
    mtrb = data.get("MTRB", [])
    if not isinstance(mtrb, list) or len(mtrb) < 10:
        fail("MTRB too small")
    else:
        for row in mtrb[:50]:
            if not isinstance(row, list) or len(row) < 4 or not isinstance(row[3], list) or not row[3]:
                fail("MTRB malformed row")
                break
            for pt in row[3]:
                if len(pt) < 3 or not coord_ok(pt[0], pt[1]):
                    fail("MTRB stop coords out of HK range")
                    break
    note("MTRB: %d" % len(mtrb))


def check_constants(html, data):
    """Validate hardcoded/snapshot constants and GEO fallback index."""
    # FARE / FARE_DATA_AT / FARE_VARIANTS
    mdate = re.search(r"const FARE_DATA_AT = '(\d{4}-\d{2}-\d{2})';", html)
    if not mdate:
        fail("FARE_DATA_AT missing/invalid")
    mf = re.search(r"^const FARE = (\{.*\});\s*$", html, re.M)
    if not mf:
        fail("const FARE not found")
        fare = {}
    else:
        try:
            fare = json.loads(mf.group(1))
        except Exception as e:  # noqa: BLE001
            fail("const FARE invalid JSON: %s" % e)
            fare = {}
        if len(fare) < 100:
            fail("FARE suspiciously small: %d" % len(fare))
        n_zero = 0
        for k, v in fare.items():
            if not isinstance(v, dict) or not isinstance(v.get("f"), (int, float)) or v["f"] <= 0 or not isinstance(v.get("d"), list):
                fail("FARE entry malformed/zero: %s" % k)
                break
            if v["f"] <= 0:
                n_zero += 1
        if n_zero:
            fail("FARE has zero fares: %d" % n_zero)
    mv = re.search(r"^const FARE_VARIANTS = (\{.*\});\s*$", html, re.M)
    if not mv:
        fail("const FARE_VARIANTS not found")
    else:
        try:
            variants = json.loads(mv.group(1))
        except Exception as e:  # noqa: BLE001
            fail("FARE_VARIANTS invalid JSON: %s" % e)
            variants = {}
        farefull = data.get("FAREFULL", {})
        expected = {}
        vals = {}
        for k, v in fare.items():
            rt = k.split("|", 1)[0]
            vals.setdefault(rt, set()).add(round(float(v["f"]), 2))
        for op in ("KMB", "LWB"):
            for rt, f in (farefull.get(op) or {}).items():
                if rt in vals:
                    vals[rt].add(round(float(f), 2))
        for rt, vs in sorted(vals.items()):
            if len(vs) > 1:
                expected[rt] = sorted(vs)
        if variants != expected:
            fail("FARE_VARIANTS does not match FARE/FAREFULL special-service conflicts: stored=%r expected=%r" % (variants, expected))
        note("FARE keys: %d, special-service fare variants: %d %s" % (len(fare), len(variants), sorted(variants)))
    if "function fareCard(" in html:
        fail("dead fareCard() still present")

    # MTRSVC snapshot format + references
    ms = re.search(r"const MTRSVC=(\[.*?\]);", html, re.S)
    if not ms:
        fail("MTRSVC not found")
    else:
        try:
            mtrsvc = json.loads(ms.group(1))
        except Exception as e:  # noqa: BLE001
            fail("MTRSVC invalid JSON: %s" % e)
            mtrsvc = []
        rail = data.get("MTR_RAIL", {})
        rs = rail.get("S", {})
        rlines = rail.get("LN", {})
        layout = rail.get("L", {})
        seen = set()
        bad = 0
        for i, row in enumerate(mtrsvc):
            if not isinstance(row, list) or len(row) != 5 or any(not isinstance(x, str) for x in row):
                fail("MTRSVC row %d malformed" % i)
                bad += 1
                break
            fr, ln, to, t0, t1 = row
            if fr not in rs or ln not in rlines:
                fail("MTRSVC row %d unknown station/line: %r" % (i, row))
                bad += 1
                break
            if to not in ("*F", "*R") and to not in rs:
                fail("MTRSVC row %d unknown destination: %r" % (i, row))
                bad += 1
                break
            if to not in ("*F", "*R"):
                dt = (layout.get(ln) or {}).get("dt", [])
                if fr in dt and to in dt:
                    pass
            for t in (t0, t1):
                if not re.fullmatch(r"\d{4}", t) or int(t[:2]) > 23 or int(t[2:]) > 59:
                    fail("MTRSVC row %d invalid time %r" % (i, t))
                    bad += 1
                    break
            if bad:
                break
            k = (fr, ln, to)
            if k in seen:
                fail("MTRSVC duplicate key %r" % (k,))
                break
            seen.add(k)
        note("MTRSVC snapshot rows: %d" % len(mtrsvc))

    # MTR estimate constants: key coverage and range
    for name, pat, lo, hi in (
        ("MTR_SEGMIN", r"const MTR_SEGMIN\s*=\s*(\{.*?\});", 0.5, 10),
        ("MTR_TOTAL", r"const MTR_TOTAL\s*=\s*(\{.*?\});", 2, 120),
        ("MTR_HW", r"const MTR_HW\s*=\s*(\{.*?\});", 1, 15),
    ):
        mm = re.search(pat, html)
        if not mm:
            fail(name + " not found")
            continue
        try:
            js_txt = re.sub(r"([{,])\s*([A-Za-z0-9_]+)\s*:", r'\1"\2":', mm.group(1))
            obj = json.loads(js_txt)
        except Exception as e:  # noqa: BLE001
            fail("%s invalid JSON-like object: %s" % (name, e))
            continue
        rline_keys = set((data.get("MTR_RAIL", {}).get("LN") or {}).keys())
        if set(obj.keys()) != rline_keys:
            fail("%s line keys != MTR_RAIL lines: missing=%r extra=%r" % (name, sorted(rline_keys - set(obj)), sorted(set(obj) - rline_keys)))
        for k, v in obj.items():
            if not isinstance(v, (int, float)) or not (lo <= v <= hi):
                fail("%s.%s value out of range %s..%s: %r" % (name, k, lo, hi, v))
    note("MTR estimate constants checked (MTR_SEGMIN/MTR_TOTAL/MTR_HW)")

    # GEO_IDX_STR: no null, no duplicate, only current route keys for embedded ops
    mg = re.search(r'const GEO_IDX_STR="([^"]*)"', html)
    if not mg:
        fail("GEO_IDX_STR not found")
    else:
        allowed = {
            "CTB": set(str(r[0]) for r in data["CODATA"]["CTB"]["routes"]),
            "NLB": set(str(r[0]) for r in data["CODATA"]["NLB"]["routes"]),
            "GMB": set(str(r[0]) for r in data["GMB_DATA"]["routes"]),
            "MTR": set(str(r[0]) for r in data["MTR_DATA"]["routes"]),
        }
        seen = set()
        cnt = 0
        n_null = n_stale = n_bad = 0
        for item in mg.group(1).split(";"):
            if not item:
                continue
            cnt += 1
            if "," not in item:
                n_bad += 1
                continue
            k, v = item.rsplit(",", 1)
            if v in ("", "null"):
                n_null += 1
                continue
            # v2.12.67: 值允許數字官方 ROUTE_ID，或 d 代表本地走線包為該方向提供按官方站序推算的道路走線；
            # 聯營路線以 KMB+CTB / LWB+CTB 作 key 前綴。
            if not re.fullmatch(r"(\d+|d)", v) or not re.fullmatch(r"(KMB|LWB|CTB|NLB|GMB|MTR)(\+CTB)?\.[^|,]+\|(O|I)", k):
                n_bad += 1
                continue
            if k in seen:
                n_bad += 1
                continue
            seen.add(k)
            op, rest = k.split(".", 1)
            tok = rest.split("|", 1)[0]
            if op in allowed and tok not in allowed[op]:
                n_stale += 1
        if n_null or n_bad or n_stale:
            fail("GEO_IDX_STR invalid: null=%d bad/dup=%d stale=%d" % (n_null, n_bad, n_stale))
        note("GEO_IDX_STR fallback keys: %d (null=0, stale=0)" % len(seen))
    if "canBoard(" not in html or "canAlight(" not in html:
        fail("pickup/drop_off enforcement helpers missing")


def check_png(path, expect):
    if not os.path.isfile(path):
        fail("missing icon: " + path)
        return
    with open(path, "rb") as f:
        head = f.read(24)
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        fail("not a PNG: " + path)
        return
    w, h = struct.unpack(">II", head[16:24])
    if (w, h) != (expect, expect):
        fail("%s: expected %dx%d, got %dx%d" % (path, expect, expect, w, h))


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    root = os.path.abspath(root)
    site_mode = bool(sys.argv[1:])

    html_path = os.path.join(root, "index.html")
    if not os.path.isfile(html_path):
        fail("missing index.html in " + root)
    else:
        html = open(html_path, encoding="utf-8").read()
        note("index.html bytes: %d" % os.path.getsize(html_path))
        for asset, min_size in (("maplibre-gl.js", 500000), ("maplibre-gl.css", 20000)):
            ap = os.path.join(root, asset)
            if not os.path.isfile(ap):
                fail("missing local map asset: " + asset)
            elif os.path.getsize(ap) < min_size:
                fail("local map asset too small: %s" % asset)
            else:
                note("%s bytes: %d" % (asset, os.path.getsize(ap)))

        for bad in ("data-inspector-id", "bytednsdoc.com", "doubao.link"):
            if bad in html:
                fail("index.html still contains host residue: " + bad)
        if re.search(r"<base\b", html, re.I):
            fail("index.html contains <base>")
        if 'lang="zh-HK"' not in html:
            fail('index.html: <html lang="zh-HK"> missing')
        if '<link rel="preload" as="script" href="sw.js"' in html:
            fail("index.html still preloads sw.js as script")
        if 'inflate' in html and 'DecompressionStream' not in html:
            fail("index.html: async DecompressionStream decode missing")
        if "sc.integrity" not in html or 'integrity="sha384-' not in html:
            fail("index.html: MapLibre SRI missing")
        if "地圖暫時無法顯示" not in html or "地圖載入逾時" not in html:
            fail("index.html: map failure fallback missing")
        if "maplibre-gl.js" not in html or "maplibre-gl.css" not in html:
            fail("index.html: local MapLibre assets not referenced")
        if "privacy.html" not in html:
            fail("index.html: privacy policy link missing")
        if "NextBusDiag" not in html or "backupCollect" not in html:
            fail("index.html: diagnostics/backup hooks missing")

        scripts = re.findall(r"<script\b[^>]*>", html, re.I)
        closes = re.findall(r"</script>", html, re.I)
        blocks = re.findall(r"<script\b[^>]*>([\s\S]*?)</script>", html, re.I)
        if len(scripts) != len(closes) or not blocks:
            fail("index.html: inline <script> blocks unbalanced, got %d open / %d close" % (len(scripts), len(closes)))
        else:
            for bi, block in enumerate(blocks):
                run_node_check(block, label="index.html inline script #%d" % (bi + 1))
            js = "\n".join(blocks)
            if "const __PACK=" not in js:
                fail("index.html: __PACK missing inside script")
            check_embedded_data(html)
            mpack = re.search(r'const __PACK="([^"]+)"', html)
            if mpack:
                try:
                    _d = json.loads(gzip.decompress(base64.b64decode(mpack.group(1))).decode("utf-8"))
                    check_constants(html, _d)
                except Exception as e:  # noqa: BLE001
                    fail("cannot decode pack for constants check: %s" % e)

    man_path = os.path.join(root, "manifest.json")
    if not os.path.isfile(man_path):
        fail("missing manifest.json")
    else:
        try:
            man = json.load(open(man_path, encoding="utf-8"))
        except Exception as e:  # noqa: BLE001
            fail("manifest.json invalid: %s" % e)
            man = {}
        if man.get("display") != "standalone":
            fail("manifest: display must be standalone")
        icons = {i.get("sizes"): i.get("src") for i in man.get("icons", []) if isinstance(i, dict)}
        if "192x192" not in icons or "512x512" not in icons:
            fail("manifest: 192/512 icons missing")
        any_icons = {i.get("sizes"): i.get("src") for i in man.get("icons", []) if isinstance(i, dict) and i.get("purpose") == "any"}
        mask_icons = {i.get("sizes"): i.get("src") for i in man.get("icons", []) if isinstance(i, dict) and i.get("purpose") == "maskable"}
        for sz in ("192x192", "512x512"):
            if sz not in any_icons or sz not in mask_icons:
                fail("manifest: %s any/maskable declaration missing" % sz)
            elif any_icons[sz] == mask_icons[sz]:
                fail("manifest: maskable %s must use a dedicated safe-zone icon" % sz)
            elif "maskable" not in str(mask_icons[sz]):
                fail("manifest: maskable %s filename should identify safe-zone artwork" % sz)
        if not man.get("start_url"):
            fail("manifest: start_url missing")

    sw_path = os.path.join(root, "sw.js")
    if not os.path.isfile(sw_path):
        fail("missing sw.js")
    else:
        sw = open(sw_path, encoding="utf-8").read()
        run_node_check(sw, label="sw.js")
        if "addEventListener('fetch'" not in sw and 'addEventListener("fetch"' not in sw:
            fail("sw.js: fetch handler missing")

    if site_mode:
        if not os.path.isfile(os.path.join(root, "manifest.json")):
            fail("site: manifest.json missing")
        if not os.path.isfile(os.path.join(root, "sw.js")):
            fail("site: sw.js missing")
        for asset in ("maplibre-gl.js", "maplibre-gl.css"):
            if not os.path.isfile(os.path.join(root, asset)):
                fail("site: %s missing" % asset)
        check_png(os.path.join(root, "icon-192.png"), 192)
        check_png(os.path.join(root, "icon-512.png"), 512)
        check_png(os.path.join(root, "icon-maskable-192.png"), 192)
        check_png(os.path.join(root, "icon-maskable-512.png"), 512)
        if not os.path.isfile(os.path.join(root, "privacy.html")):
            fail("site: privacy.html missing")

    print("\n".join("  - " + n for n in NOTES))
    if ERRORS:
        print("\nVERIFY FAILED (%d):" % len(ERRORS))
        for e in ERRORS:
            print("  [ERR] " + e)
        sys.exit(1)
    print("VERIFY OK (%s)" % ("site" if site_mode else "source"))


if __name__ == "__main__":
    main()