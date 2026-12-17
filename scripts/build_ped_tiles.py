#!/usr/bin/env python3
"""Build compact 1km walking-graph tiles from the LandsD 3D Pedestrian Network.

Pilot scope: Kwai Chung / Tsuen Wan East (6 tiles around the route-31 case).
Source: CSDI MapServer Feature Layer 0 (landsd_rcd_1637222018065_52265),
        "3D Pedestrian Network / PedestrianRoute" (quarterly updated).

Usage:
    python3 scripts/build_ped_tiles.py
    python3 scripts/build_ped_tiles.py --tiles 22.360_114.130 22.370_114.130

Output: ped-tiles/<tile>.json + ped-tiles/index.json
"""
import argparse
import gzip
import json
import math
import os
import sys
import time
import urllib.parse
import urllib.request

SERVICE = ("https://portal.csdi.gov.hk/server/rest/services/common/"
           "landsd_rcd_1637222018065_52265/MapServer/0/query")
DEFAULT_TILES = [
    "22.360_114.120", "22.360_114.130", "22.360_114.140",
    "22.370_114.120", "22.370_114.130", "22.370_114.140",
]
TILE_DEG = 0.01          # ~1.1 km north/south, ~1.03 km east/west
PAD_LAT = 0.0016         # query padding so edges crossing a tile border are included
PAD_LON = 0.0017
PAGE = 2000
OUT_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "ped-tiles")
CACHE_DIR = "/tmp/ped-tile-cache"


def tile_id_to_bbox(tid):
    la, lo = tid.split("_")
    la, lo = float(la), float(lo)
    return (la, lo, la + TILE_DEG, lo + TILE_DEG)


def fetch_page(bbox, offset):
    params = {
        "f": "geojson",
        "where": "1=1",
        "geometry": json.dumps({
            "xmin": bbox[1], "ymin": bbox[0], "xmax": bbox[3], "ymax": bbox[2],
            "spatialReference": {"wkid": 4326},
        }, separators=(",", ":")),
        "geometryType": "esriGeometryEnvelope",
        "inSR": "4326",
        "outSR": "4326",
        "returnZ": "true",
        "outFields": "*",
        "orderByFields": "OBJECTID ASC",
        "resultOffset": str(offset),
        "resultRecordCount": str(PAGE),
    }
    url = SERVICE + "?" + urllib.parse.urlencode(params)
    last = None
    for attempt in range(4):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "NextBusHK-ped-pilot/1.0"})
            with urllib.request.urlopen(req, timeout=120) as r:
                data = r.read()
            j = json.loads(data)
            if "error" in j:
                raise RuntimeError(str(j["error"])[:300])
            return j
        except Exception as e:  # noqa: BLE001
            last = e
            print("  retry %d: %s" % (attempt + 1, str(e)[:120]), flush=True)
            time.sleep(2 + attempt * 2)
    raise last


def fetch_tile(tid):
    la0, lo0, la1, lo1 = tile_id_to_bbox(tid)
    qbox = (la0 - PAD_LAT, lo0 - PAD_LON, la1 + PAD_LAT, lo1 + PAD_LON)
    cache_path = os.path.join(CACHE_DIR, tid + ".json")
    if os.path.isfile(cache_path):
        with open(cache_path, encoding="utf-8") as f:
            return json.load(f)
    feats = []
    offset = 0
    while True:
        j = fetch_page(qbox, offset)
        got = j.get("features") or []
        feats.extend(got)
        print("  %s offset=%d got=%d" % (tid, offset, len(got)), flush=True)
        if not got or not j.get("exceededTransferLimit") or len(got) < PAGE:
            break
        offset += len(got)
    result = {"type": "FeatureCollection", "features": feats}
    os.makedirs(CACHE_DIR, exist_ok=True)
    with open(cache_path, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, separators=(",", ":"))
    return result


def dist3(a, b):
    """Haversine horizontal metres + vertical difference."""
    lat1, lon1, z1 = a
    lat2, lon2, z2 = b
    R = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = p2 - p1
    dl = math.radians(lon2 - lon1)
    h = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    horiz = 2 * R * math.asin(min(1.0, math.sqrt(h)))
    return math.sqrt(horiz * horiz + (z2 - z1) ** 2)


class NodeIndex:
    def __init__(self):
        self.nodes = []          # [lat_e6, lon_e6, z_e1]
        self.grid = {}

    def add(self, p):
        la, lo, z = p
        gx, gy = int(round(la * 1e5)), int(round(lo * 1e5))
        for ix in (gx - 1, gx, gx + 1):
            for iy in (gy - 1, gy, gy + 1):
                for idx in self.grid.get((ix, iy), ()):
                    q = self.nodes[idx]
                    q3 = (q[0] / 1e6, q[1] / 1e6, q[2] / 10.0)
                    if abs(q3[2] - z) <= 0.8 and dist3((la, lo, z), q3) <= 1.15:
                        return idx
        idx = len(self.nodes)
        self.nodes.append([int(round(la * 1e6)), int(round(lo * 1e6)), int(round(z * 10))])
        self.grid.setdefault((gx, gy), []).append(idx)
        return idx


def geom_lines(geom):
    if not geom:
        return []
    t = geom.get("type")
    c = geom.get("coordinates") or []
    if t == "LineString":
        return [c]
    if t == "MultiLineString":
        return c
    return []


def build_tile(tid, fc):
    la0, lo0, la1, lo1 = tile_id_to_bbox(tid)
    ni = NodeIndex()
    edges = []
    names = []
    name_idx = {}
    kept = 0
    skipped = 0
    for f in fc.get("features", []):
        pr = f.get("properties") or {}
        if pr.get("Enabled") == 2:
            skipped += 1
            continue
        eid = pr.get("OBJECTID") or pr.get("PedestrianRouteID")
        if eid is None:
            skipped += 1
            continue
        lines = geom_lines(f.get("geometry"))
        if not lines:
            skipped += 1
            continue
        # Does the feature intersect the core tile (not just the query padding)?
        in_tile = False
        for line in lines:
            for c in line:
                if (la0 - 1e-5 <= c[1] <= la1 + 1e-5) and (lo0 - 1e-5 <= c[0] <= lo1 + 1e-5):
                    in_tile = True
                    break
            if in_tile:
                break
        if not in_tile:
            continue
        name = (pr.get("AliasNameTC") or pr.get("StreetNameTC") or "").strip()
        if name not in name_idx:
            name_idx[name] = len(names)
            names.append(name)
        nidx = name_idx[name]
        ft = int(pr.get("FeatureType") or 0)
        wp = int(pr.get("WeatherProof") or 0)
        dr = int(pr.get("Direction") if pr.get("Direction") is not None else 0)
        wa = int(pr.get("WheelchairAccess") or 0)
        loc = int(pr.get("Location") or 0)
        for line in lines:
            if len(line) < 2:
                continue
            pts = []
            for c in line:
                if len(c) < 2:
                    continue
                z = c[2] if len(c) > 2 and c[2] is not None else 0.0
                pts.append((float(c[1]), float(c[0]), float(z)))
            if len(pts) < 2:
                continue
            # only keep line segments touching the core tile; currently keep whole line
            a = ni.add(pts[0])
            b = ni.add(pts[-1])
            if a == b:
                continue
            length = 0.0
            for p, q in zip(pts, pts[1:]):
                length += dist3(p, q)
            # compact path for drawing: quantized [lat6,lon6] pairs only if >2 vertices
            path = None
            if len(pts) > 2:
                flat = []
                for p in pts[1:-1]:
                    flat.extend([int(round(p[0] * 1e6)), int(round(p[1] * 1e6))])
                path = flat
            edges.append({
                "e": int(eid), "a": a, "b": b, "l": round(length, 1),
                "f": ft, "w": wp, "d": dr, "c": wa, "o": loc, "n": nidx,
            })
            if path:
                edges[-1]["p"] = path
            kept += 1
    out = {
        "v": 1,
        "tile": tid,
        "bbox": [la0, lo0, la1, lo1],
        "source": "Lands Department 3D Pedestrian Network (CSDI)",
        "nodes": ni.nodes,
        "edges": edges,
        "names": names,
        "stats": {"kept": kept, "skipped": skipped},
    }
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tiles", nargs="*", default=DEFAULT_TILES)
    ap.add_argument("--out", default=OUT_DIR)
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    manifest = {"v": 1, "tileDeg": TILE_DEG, "source": "LandsD 3D Pedestrian Network (CSDI)",
                "generated": time.strftime("%Y-%m-%d"), "tiles": []}
    for tid in args.tiles:
        t0 = time.time()
        print("TILE", tid, flush=True)
        fc = fetch_tile(tid)
        tile = build_tile(tid, fc)
        raw = json.dumps(tile, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        gz = gzip.compress(raw, 9)
        p = os.path.join(args.out, tid + ".json")
        with open(p, "wb") as f:
            f.write(raw)
        gp = p + ".gz"
        with open(gp, "wb") as f:
            f.write(gz)
        manifest["tiles"].append({
            "id": tid, "bbox": tile["bbox"], "nodes": len(tile["nodes"]),
            "edges": len(tile["edges"]), "bytes": len(raw), "gzip": len(gz),
        })
        print("  -> %d nodes, %d edges, %.0f KB raw / %.0f KB gz, %.1fs" % (
            len(tile["nodes"]), len(tile["edges"]), len(raw) / 1024, len(gz) / 1024,
            time.time() - t0), flush=True)
    with open(os.path.join(args.out, "index.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    print("DONE", len(manifest["tiles"]), "tiles ->", args.out)


if __name__ == "__main__":
    sys.exit(main())