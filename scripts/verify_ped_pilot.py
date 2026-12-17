#!/usr/bin/env python3
"""Verify the Kwai Chung / Tsuen Wan walking-graph pilot before deploy."""
import json
import math
import os
import subprocess
import sys

ROOT = os.path.abspath(sys.argv[1]) if len(sys.argv) > 1 else os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TILES = [
    "22.360_114.120", "22.360_114.130", "22.360_114.140",
    "22.370_114.120", "22.370_114.130", "22.370_114.140",
]
DEST = {"lat": 22.36736, "lon": 114.134946}
ORIGIN = {"lat": 22.3655, "lon": 114.136}


def fail(msg):
    print("FAIL:", msg, file=sys.stderr)
    sys.exit(1)


def main():
    base = os.path.join(ROOT, "ped-tiles")
    manifest_path = os.path.join(base, "index.json")
    if not os.path.isfile(manifest_path):
        fail("missing ped-tiles/index.json")
    manifest = json.load(open(manifest_path, encoding="utf-8"))
    if len(manifest.get("tiles", [])) != len(TILES):
        fail("manifest tile count != %d" % len(TILES))
    total_nodes = total_edges = 0
    for tid in TILES:
        p = os.path.join(base, tid + ".json")
        if not os.path.isfile(p):
            fail("missing tile " + tid)
        t = json.load(open(p, encoding="utf-8"))
        if t.get("tile") != tid or not t.get("nodes") or not t.get("edges"):
            fail("bad tile " + tid)
        for n in t["nodes"]:
            la, lo = n[0] / 1e6, n[1] / 1e6
            if not (22.34 <= la <= 22.39 and 114.10 <= lo <= 114.16):
                fail("node out of pilot range in %s: %r" % (tid, n))
        for e in t["edges"]:
            if not (0 <= e["a"] < len(t["nodes"]) and 0 <= e["b"] < len(t["nodes"])):
                fail("edge endpoint out of range in " + tid)
        total_nodes += len(t["nodes"])
        total_edges += len(t["edges"])
    print("tiles ok: %d tiles, %d raw nodes, %d raw edges" % (len(TILES), total_nodes, total_edges))

    html = open(os.path.join(ROOT, "ped-pilot.html"), encoding="utf-8").read()
    for needle in ("ped-router.js", "maplibre-gl.js", "地政總署"):
        if needle not in html:
            fail("ped-pilot.html missing " + needle)
    router_js = open(os.path.join(ROOT, "ped-router.js"), encoding="utf-8").read()
    if "ped-tiles/" not in router_js:
        fail("ped-router.js missing ped-tiles/ default path")
    index_html = open(os.path.join(ROOT, "index.html"), encoding="utf-8").read()
    for needle in ("PED_SCRIPT='ped-router.js'", "function fetchGov", "function govTable",
                   "return {get:get, route:route, best:best, table:table, tableBest:tableBest",
                   "destinations='+destIdx.join(';')"):
        if needle not in index_html:
            fail("index.html missing Phase 2 integration marker: " + needle)

    js = r'''
const fs = require('fs');
const PedRouter = require('./ped-router.js');
const ids = %s;
const tiles = ids.map(id => JSON.parse(fs.readFileSync('ped-tiles/' + id + '.json', 'utf8')));
const g = PedRouter.buildGraph(tiles);
const r = PedRouter.route(g, {lat:%s, lon:%s}, {lat:%s, lon:%s});
if (!r) { console.error('no route'); process.exit(1); }
if (!(r.dist > 200 && r.dist < 300)) { console.error('unexpected dist', r.dist); process.exit(1); }
if (!(r.min >= 1 && r.min <= 5)) { console.error('unexpected min', r.min); process.exit(1); }
const near = r.path.some(p => Math.hypot((p[0]-22.3660)*110540, (p[1]-114.1356)*102500) < 45);
if (!near) { console.error('path does not cross the Po Sing / Kwai Sing block shortcut'); process.exit(1); }
if (!r.via.join(',').includes('行人道')) { console.error('via missing 行人道', r.via); process.exit(1); }
const r2 = PedRouter.route(g, {lat:22.363, lon:114.136}, {lat:%s, lon:%s});
if (!r2 || !(r2.dist > 400 && r2.dist < 700)) { console.error('unexpected south route', r2 && r2.dist); process.exit(1); }
console.log(JSON.stringify({dist:r.dist, min:r.min, appMin:r.appMin, via:r.via, snap:r.snap, south:r2.dist, nodes:g.nodes.length, edges:g.edges.size}));
''' % (json.dumps(TILES), ORIGIN["lat"], ORIGIN["lon"], DEST["lat"], DEST["lon"], DEST["lat"], DEST["lon"])
    r = subprocess.run(["node", "-e", js], cwd=ROOT, capture_output=True, text=True)
    if r.returncode != 0:
        fail("node route check failed: " + (r.stderr or r.stdout).strip()[:400])
    print("A* route ok:", r.stdout.strip())
    print("PED PILOT VERIFY OK")


if __name__ == "__main__":
    main()