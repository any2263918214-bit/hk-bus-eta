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
    seq = mtr.get("seq", {})
    refs = 0
    if not isinstance(seq, dict) or not seq:
        fail("MTR_DATA.seq missing/empty")
    else:
        for key, arr in seq.items():
            if not isinstance(arr, list) or not arr:
                fail("MTR seq %s: empty" % key)
                continue
            for sid in arr:
                refs += 1
                if sid not in mtr_ids:
                    fail("MTR seq %s references unknown stop %s" % (key, sid))
    note("MTR seq keys: %d, refs: %d" % (len(seq), refs))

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
        if not isinstance(r, (list, tuple)) or len(r) < 6:
            fail("RNET.R malformed row %d" % i)
            break
        key = (r[0], r[1], r[2], tuple(r[4]))
        if key in seen_pat:
            fail("RNET.R duplicate canonical pattern %r" % (key[:3],))
        seen_pat.add(key)
        if not isinstance(r[4], list) or len(r[4]) < 2 or not isinstance(r[5], list) or len(r[5]) != len(r[4]) - 1:
            fail("RNET.R row %d stop/timing length mismatch" % i)
            break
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
        if len(scripts) != 1 or len(closes) != 1:
            fail("index.html: expected exactly one inline <script>, got %d open / %d close" % (len(scripts), len(closes)))
        else:
            a = html.index(">", html.index("<script")) + 1
            b = html.rindex("</script>")
            js = html[a:b]
            run_node_check(js, label="index.html inline script")
            if "const __PACK=" not in js:
                fail("index.html: __PACK missing inside script")
            check_embedded_data(html)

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