#!/usr/bin/env python3
"""Verify the full Hong Kong 3D Pedestrian Network tile set and app integration.

Checks:
  - manifest audit totals match the actual tile files on disk
  - every tile is non-empty, internally consistent, and inside Hong Kong bounds
  - all source features in the manifest audit metadata were fetched (no missing)
  - walking routes and district coverage work through PedRouter
  - the main app and pilot page still contain the integration markers
"""
import json
import math
import os
import subprocess
import sys

ROOT = os.path.abspath(sys.argv[1]) if len(sys.argv) > 1 else os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HK_LAT = (22.05, 22.65)
HK_LON = (113.75, 114.55)

DEST = {"lat": 22.36736, "lon": 114.134946}
ORIGIN = {"lat": 22.3655, "lon": 114.136}

# One walking-network sample point per district / major area.
DISTRICT_POINTS = [
    ("Central", 22.2819, 114.1582),
    ("Wan Chai", 22.2776, 114.1733),
    ("Causeway Bay", 22.2800, 114.1850),
    ("North Point", 22.2914, 114.1999),
    ("Chai Wan", 22.2646, 114.2370),
    ("Tsim Sha Tsui", 22.2976, 114.1722),
    ("Mong Kok", 22.3193, 114.1694),
    ("Wong Tai Sin", 22.3400, 114.1940),
    ("Kwun Tong", 22.3120, 114.2260),
    ("Sha Tin", 22.3828, 114.1885),
    ("Tai Po", 22.4500, 114.1700),
    ("Fanling", 22.4920, 114.1380),
    ("Sheung Shui", 22.5010, 114.1280),
    ("Yuen Long", 22.4460, 114.0350),
    ("Tuen Mun", 22.3940, 113.9730),
    ("Tsuen Wan", 22.3718, 114.1100),
    ("Kwai Fong", 22.3570, 114.1270),
    ("Tsing Yi", 22.3580, 114.1060),
    ("Tung Chung", 22.2890, 113.9430),
    ("Sai Kung", 22.3820, 114.2720),
    ("Stanley", 22.2180, 114.2120),
    ("Lamma Island", 22.2265, 114.1120),
]


def fail(msg):
    print("FAIL:", msg, file=sys.stderr)
    sys.exit(1)


def main():
    base = os.path.join(ROOT, "ped-tiles")
    manifest_path = os.path.join(base, "index.json")
    if not os.path.isfile(manifest_path):
        fail("missing ped-tiles/index.json")
    manifest = json.load(open(manifest_path, encoding="utf-8"))
    if manifest.get("scope") != "Hong Kong" or manifest.get("v") != 2:
        fail("manifest is not a full Hong Kong v2 manifest")
    tiles = manifest.get("tiles") or []
    if len(tiles) < 500:
        fail("manifest tile count looks incomplete: %d" % len(tiles))
    meta = manifest.get("sourceMeta") or {}
    for k in ("serverCount", "fetched", "uniqueIds"):
        if k not in meta:
            fail("manifest sourceMeta missing " + k)
    if not (meta["serverCount"] == meta["fetched"] == meta["uniqueIds"]):
        fail("manifest source count mismatch: %r" % meta)
    if meta["fetched"] < 465000:
        fail("manifest fetched feature count unexpectedly low: %d" % meta["fetched"])
    if meta.get("enabled", 0) + meta.get("disabled", 0) != meta["fetched"]:
        fail("enabled + disabled != fetched in sourceMeta")
    totals = manifest.get("totals") or {}
    for k in ("noGeom", "emptyLines", "noId"):
        if totals.get(k, 0) != 0:
            fail("builder skipped source features: %s=%r" % (k, totals.get(k)))
    if totals.get("featureTileAssignments", 0) < totals.get("fetchedFeatures", 0):
        fail("feature tile assignments < fetched features")

    ids = set()
    total_nodes = total_edges = total_disabled = total_bytes = 0
    expected_files = set()
    for entry in tiles:
        tid = entry.get("id") or ""
        if tid in ids:
            fail("duplicate tile id in manifest: " + tid)
        ids.add(tid)
        if not tid or "_" not in tid:
            fail("bad tile id in manifest: %r" % tid)
        p = os.path.join(base, tid + ".json")
        expected_files.add(tid + ".json")
        if not os.path.isfile(p):
            fail("missing tile file " + tid)
        raw = open(p, "rb").read()
        if entry.get("bytes") and len(raw) != entry["bytes"]:
            fail("tile byte size mismatch for " + tid)
        total_bytes += len(raw)
        t = json.loads(raw.decode("utf-8"))
        if t.get("tile") != tid:
            fail("tile id mismatch inside " + tid)
        if not t.get("nodes") or not t.get("edges"):
            fail("empty tile " + tid)
        nodes = t["nodes"]
        names = t.get("names") or []
        la0, lo0 = tid.split("_")
        la0, lo0 = float(la0), float(lo0)
        if not (HK_LAT[0] <= la0 <= HK_LAT[1] and HK_LON[0] <= lo0 <= HK_LON[1]):
            fail("tile bbox outside Hong Kong: " + tid)
        seen_e = set()
        disabled = 0
        for n in nodes:
            la, lo = n[0] / 1e6, n[1] / 1e6
            if not (HK_LAT[0] <= la <= HK_LAT[1] and HK_LON[0] <= lo <= HK_LON[1]):
                fail("node out of Hong Kong range in %s: %r" % (tid, n))
        for e in t["edges"]:
            if not (0 <= e["a"] < len(nodes) and 0 <= e["b"] < len(nodes)):
                fail("edge endpoint out of range in " + tid)
            if not (0 <= e.get("n", 0) < max(1, len(names))):
                fail("edge name index out of range in " + tid)
            eid = e.get("e")
            if eid in seen_e:
                fail("duplicate edge id %s inside tile %s" % (eid, tid))
            seen_e.add(eid)
            if e.get("x"):
                disabled += 1
            if not (math.isfinite(e.get("l", 0)) and e.get("l", 0) >= 0 and e.get("l", 0) < 20000):
                fail("bad edge length in " + tid)
        if disabled != entry.get("disabled", 0):
            fail("disabled edge count mismatch in " + tid)
        total_nodes += len(nodes)
        total_edges += len(t["edges"])
        total_disabled += disabled

    actual_files = {f for f in os.listdir(base) if f.endswith(".json") and f != "index.json"}
    extra = actual_files - expected_files
    missing = expected_files - actual_files
    if missing:
        fail("manifest lists missing files: %s" % sorted(missing)[:5])
    if extra:
        fail("unexpected extra tile files: %s" % sorted(extra)[:5])
    if totals.get("tiles") != len(tiles):
        fail("manifest totals.tiles mismatch")
    if totals.get("nodes") != total_nodes or totals.get("edges") != total_edges:
        fail("manifest totals nodes/edges mismatch")
    if totals.get("bytes") != total_bytes:
        fail("manifest totals bytes mismatch")
    if totals.get("disabledEdges") != total_disabled:
        fail("manifest totals disabledEdges mismatch")
    print("tiles ok: %d tiles, %d raw nodes, %d raw edges, %.1f MB, source features %d (%d enabled / %d disabled)" % (
        len(tiles), total_nodes, total_edges, total_bytes / 1024 / 1024,
        meta["fetched"], meta.get("enabled", 0), meta.get("disabled", 0)))

    html = open(os.path.join(ROOT, "ped-pilot.html"), encoding="utf-8").read()
    for needle in ("ped-router.js", "maplibre-gl.js", "地政總署"):
        if needle not in html:
            fail("ped-pilot.html missing " + needle)
    router_js = open(os.path.join(ROOT, "ped-router.js"), encoding="utf-8").read()
    for needle in ("ped-tiles/", "if (e.x) return;", "function loadFull", "function parseFull",
                   "function fullSnapCandidates", "function routeFull", "snapFullAll: fullSnapCandidates"):
        if needle not in router_js:
            fail("ped-router.js missing full-graph marker: " + needle)
    index_html = open(os.path.join(ROOT, "index.html"), encoding="utf-8").read()
    for needle in ("PED_SCRIPT='ped-router.js", "function ensurePedGraph", "function govRoute", "function govTable",
                   "snapFullAll", "snappedFromList", "return {get:get, route:route, best:best, table:table, tableBest:tableBest",
                   "ped-graph.bin"):
        if needle not in index_html:
            fail("index.html missing full-graph integration marker: " + needle)
    meta_path = os.path.join(ROOT, "ped-graph.meta.json")
    graph_path = os.path.join(ROOT, "ped-graph.bin")
    if not os.path.isfile(meta_path) or not os.path.isfile(graph_path):
        fail("missing ped-graph.bin / ped-graph.meta.json (official full HK pedestrian graph)")
    gmeta = json.load(open(meta_path, encoding="utf-8"))
    if gmeta.get("format") != "PEDG" or gmeta.get("version") != 1:
        fail("unexpected ped-graph.meta format")
    if os.path.getsize(graph_path) != gmeta.get("bytes"):
        fail("ped-graph.bin size mismatch")
    if gmeta.get("sourceMeta", {}).get("serverCount") != 465892:
        fail("official source feature count mismatch in ped-graph.meta.json")

    js = r'''
const fs = require('fs');
const PedRouter = require('./ped-router.js');
const dir = 'ped-tiles/';
const manifest = JSON.parse(fs.readFileSync(dir + 'index.json', 'utf8'));
const have = new Set(manifest.tiles.map(t => t.id));
function loadIds(ids){ return ids.filter(id => have.has(id)).map(id => JSON.parse(fs.readFileSync(dir + id + '.json', 'utf8'))); }
function graphAround(a, b){
  const ids = PedRouter.tileIdsForBBox(Math.min(a[0],b[0]), Math.min(a[1],b[1]), Math.max(a[0],b[0]), Math.max(a[1],b[1]), 0.0006);
  return PedRouter.buildGraph(loadIds(ids));
}
// 1. Official full-HK graph: Kwai Chung complaint regression (S -> D must use direct 屏麗徑/打磚坪街 route)
{
  const buf = fs.readFileSync('ped-graph.bin');
  const g = PedRouter.parseFull(buf.buffer.slice(buf.byteOffset, buf.byteOffset + buf.byteLength));
  if (g.nE !== 465892 || g.nN !== 365073) { console.error('unexpected official graph totals', g.nN, g.nE); process.exit(1); }
  const a = [22.36736, 114.134946], b = [22.36759, 114.13708];
  const r = PedRouter.routeFull(g, {lat:a[0], lon:a[1]}, {lat:b[0], lon:b[1]}, {allowPaid:false});
  if (!r) { console.error('no Kwai Chung full-graph route'); process.exit(1); }
  const total = Math.round(r.dist + r.snap.start.dist + r.snap.end.dist);
  if (total < 295 || total > 315) { console.error('unexpected Kwai full-graph total', total); process.exit(1); }
  if (!r.via.includes('屏麗徑') || !r.via.includes('打磚坪街')) { console.error('via mismatch', r.via); process.exit(1); }
  if (r.via.includes('屏富徑')) { console.error('still taking southern 屏富徑 detour', r.via); process.exit(1); }
  if (r.snap.end.edge === 76016) { console.error('destination still snapped to suspicious edge 76016'); process.exit(1); }
  console.log('Kwai Chung official full-graph route ok:', JSON.stringify({total:total, via:r.via, snap:r.snap}));
}
// 2. Cross-tile boundary route in Central (legacy tile API still usable for pilot page)
{
  const a = [22.2870, 114.1492], b = [22.2860, 114.1510];
  const g = graphAround(a, b);
  const r = PedRouter.route(g, {lat:a[0], lon:a[1]}, {lat:b[0], lon:b[1]}, {allowPaid:false});
  if (!r || !(r.dist > 100 && r.dist < 800)) { console.error('unexpected Central cross-tile route', r && r.dist); process.exit(1); }
  console.log('Central cross-tile route ok:', r.dist);
}
// 3. District coverage: every sample point must have a tile and snap to the network
{
  const pts = %s;
  let failed = [];
  for (const p of pts) {
    const id = PedRouter.tileIdFor(p[1], p[2]);
    if (!have.has(id)) { failed.push(p[0] + ': missing ' + id); continue; }
    const g = PedRouter.buildGraph(JSON.parse(fs.readFileSync(dir + id + '.json', 'utf8')));
    const s = PedRouter.snap(g, p[1], p[2], {allowPaid:false});
    if (!s || s.d > 150) failed.push(p[0] + ': snap ' + (s ? Math.round(s.d) : 'none'));
  }
  if (failed.length) { console.error('district coverage failed:', failed.join('; ')); process.exit(1); }
  console.log('district coverage ok:', pts.length, 'points');
}
// 4. Disabled edges are stored but never routable in the legacy graph builder
{
  let checked = 0;
  for (const e of manifest.tiles) {
    if (!e.disabled) continue;
    const t = JSON.parse(fs.readFileSync(dir + e.id + '.json', 'utf8'));
    const disabled = t.edges.filter(x => x.x);
    if (!disabled.length) { console.error('disabled count mismatch in', e.id); process.exit(1); }
    checked += disabled.length;
  }
  if (checked !== %d) { console.error('disabled edge audit mismatch', checked); process.exit(1); }
  console.log('disabled edge preservation ok:', checked);
}
console.log('FULL HK ROUTER CHECK OK');
''' % (json.dumps(DISTRICT_POINTS), meta.get("disabled", 0))
    r = subprocess.run(["node", "-e", js], cwd=ROOT, capture_output=True, text=True)
    if r.returncode != 0:
        fail("node route check failed: " + (r.stderr or r.stdout).strip()[:500])
    print(r.stdout.strip())
    print("FULL HK PED VERIFY OK")


if __name__ == "__main__":
    main()