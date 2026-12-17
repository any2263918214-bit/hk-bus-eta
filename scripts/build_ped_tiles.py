#!/usr/bin/env python3
"""Build compact 1km walking-graph tiles from the LandsD 3D Pedestrian Network.

Source: CSDI MapServer Feature Layer 0 (landsd_rcd_1637222018065_52265),
        "3D Pedestrian Network / PedestrianRoute" (quarterly updated).

Modes:
    python3 scripts/build_ped_tiles.py --all
        Fetch every feature in the Hong Kong bounding box once (paginated by
        OBJECTID), assign each line segment to every 0.01-degree tile it
        actually intersects, then write all non-empty tiles.

    python3 scripts/build_ped_tiles.py --tiles 22.360_114.130 22.370_114.130
        Legacy per-tile fetch/rebuild for a small subset (cached in /tmp).

The --all mode verifies that the number of fetched features equals the
server-side count and records audit totals in ped-tiles/index.json.
"""
import argparse
import concurrent.futures
import gzip
import hashlib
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
HK_BBOX = (22.10, 113.80, 22.60, 114.50)  # lat0, lon0, lat1, lon1 (covers all HK features)
OUT_FIELDS = ("OBJECTID,FeatureType,AliasNameTC,StreetNameTC,WeatherProof,"
              "Direction,WheelchairAccess,Location,Enabled,PedestrianRouteID")
TILE_DEG = 0.01          # ~1.1 km north/south, ~1.03 km east/west
PAD_LAT = 0.0016         # legacy per-tile query padding
PAD_LON = 0.0017
PAGE = 3000              # server maxRecordCount
OUT_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "ped-tiles")
CACHE_DIR = "/tmp/ped-tile-cache"
PAGE_CACHE_DIR = "/tmp/ped-full-pages"


def tile_id_to_bbox(tid):
    la, lo = tid.split("_")
    la, lo = float(la), float(lo)
    return (la, lo, la + TILE_DEG, lo + TILE_DEG)


def fmt_tile(v):
    return (round(v * 1000) / 1000)


def tile_key(lat, lon):
    la = math.floor((lat + 1e-9) / TILE_DEG) * TILE_DEG
    lo = math.floor((lon + 1e-9) / TILE_DEG) * TILE_DEG
    return "%.3f_%.3f" % (fmt_tile(la), fmt_tile(lo))


def fetch_page(bbox, offset, page=PAGE, out_fields="*", where="1=1", cache=True):
    params = {
        "f": "geojson",
        "where": where,
        "geometry": json.dumps({
            "xmin": bbox[1], "ymin": bbox[0], "xmax": bbox[3], "ymax": bbox[2],
            "spatialReference": {"wkid": 4326},
        }, separators=(",", ":")),
        "geometryType": "esriGeometryEnvelope",
        "inSR": "4326",
        "outSR": "4326",
        "returnZ": "true",
        "returnGeometry": "true",
        "outFields": out_fields,
        "orderByFields": "OBJECTID ASC",
        "resultOffset": str(offset),
        "resultRecordCount": str(page),
    }
    url = SERVICE + "?" + urllib.parse.urlencode(params)
    key = hashlib.sha1(url.encode("utf-8")).hexdigest()[:10]
    cache_path = os.path.join(PAGE_CACHE_DIR, "page_%06d_%d_%s.json.gz" % (offset, page, key)) if cache else None
    if cache_path and os.path.isfile(cache_path):
        try:
            with gzip.open(cache_path, "rt", encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            pass
    last = None
    for attempt in range(6):
        try:
            req = urllib.request.Request(url, headers={
                "User-Agent": "NextBusHK-ped-builder/2.0",
                "Accept-Encoding": "gzip",
            })
            with urllib.request.urlopen(req, timeout=120) as r:
                data = r.read()
                enc = (r.headers.get("Content-Encoding") or "").lower()
            if enc == "gzip" or data[:2] == b"\x1f\x8b":
                data = gzip.decompress(data)
            j = json.loads(data)
            if "error" in j:
                raise RuntimeError(str(j["error"])[:300])
            if cache_path:
                os.makedirs(PAGE_CACHE_DIR, exist_ok=True)
                with gzip.open(cache_path, "wt", encoding="utf-8") as f:
                    json.dump(j, f, ensure_ascii=False, separators=(",", ":"))
            return j
        except Exception as e:  # noqa: BLE001
            last = e
            print("  retry offset=%s attempt=%d: %s" % (offset, attempt + 1, str(e)[:120]), flush=True)
            time.sleep(min(8 + attempt * 8, 45))
    raise last


def fetch_count(where="1=1"):
    params = {"f": "json", "where": where, "returnCountOnly": "true"}
    url = SERVICE + "?" + urllib.parse.urlencode(params)
    with urllib.request.urlopen(url, timeout=45) as r:
        j = json.loads(r.read())
    if "error" in j:
        raise RuntimeError(str(j["error"])[:300])
    return int(j["count"])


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


def clean_coords(line):
    out = []
    for c in line:
        if not isinstance(c, (list, tuple)) or len(c) < 2:
            continue
        try:
            lon = float(c[0]); lat = float(c[1])
        except (TypeError, ValueError):
            continue
        if not (-90 <= lat <= 90 and -180 <= lon <= 180):
            continue
        z = 0.0
        if len(c) > 2 and c[2] is not None:
            try:
                z = float(c[2])
            except (TypeError, ValueError):
                z = 0.0
        out.append((lat, lon, z))
    return out


def seg_intersects_rect(x0, y0, x1, y1, xmin, ymin, xmax, ymax):
    """Liang-Barsky segment/rectangle intersection in (lon, lat) coordinates."""
    dx = x1 - x0
    dy = y1 - y0
    t0, t1 = 0.0, 1.0
    for p, q in ((-dx, x0 - xmin), (dx, xmax - x0), (-dy, y0 - ymin), (dy, ymax - y0)):
        if abs(p) < 1e-15:
            if q < 0:
                return False
        else:
            r = q / p
            if p < 0:
                if r > t1:
                    return False
                if r > t0:
                    t0 = r
            else:
                if r < t0:
                    return False
                if r < t1:
                    t1 = r
    return t0 <= t1 + 1e-12


def line_tile_ids(coords):
    """All 0.01-degree tiles whose rectangle intersects this line."""
    tiles = set()
    for i in range(len(coords) - 1):
        la0, lo0, _ = coords[i]
        la1, lo1, _ = coords[i + 1]
        minla, maxla = min(la0, la1), max(la0, la1)
        minlo, maxlo = min(lo0, lo1), max(lo0, lo1)
        r0 = int(math.floor((minla + 1e-9) / TILE_DEG))
        r1 = int(math.floor((maxla + 1e-9) / TILE_DEG))
        c0 = int(math.floor((minlo + 1e-9) / TILE_DEG))
        c1 = int(math.floor((maxlo + 1e-9) / TILE_DEG))
        for r in range(r0, r1 + 1):
            la_t = r * TILE_DEG
            for c in range(c0, c1 + 1):
                lo_t = c * TILE_DEG
                if seg_intersects_rect(lo0, la0, lo1, la1,
                                       lo_t, la_t, lo_t + TILE_DEG, la_t + TILE_DEG):
                    tiles.add("%.3f_%.3f" % (round(la_t, 3), round(lo_t, 3)))
    return tiles


class TileBuilder:
    def __init__(self, tid):
        self.tid = tid
        self.bbox = tile_id_to_bbox(tid)
        self.ni = NodeIndex()
        self.edges = []
        self.names = []
        self.name_idx = {}
        self.disabled = 0

    def add_line(self, line_pts, eid, pr):
        # line_pts: [(lat,lon,z),...]
        if len(line_pts) < 2:
            return False
        name = (pr.get("AliasNameTC") or pr.get("StreetNameTC") or "").strip()
        if name not in self.name_idx:
            self.name_idx[name] = len(self.names)
            self.names.append(name)
        nidx = self.name_idx[name]
        try:
            ft = int(pr.get("FeatureType") or 0)
            wp = int(pr.get("WeatherProof") or 0)
            dr = int(pr.get("Direction") if pr.get("Direction") is not None else 0)
            wa = int(pr.get("WheelchairAccess") or 0)
            loc = int(pr.get("Location") or 0)
            enabled = int(pr.get("Enabled") if pr.get("Enabled") is not None else 1)
        except (TypeError, ValueError):
            ft = wp = dr = wa = loc = 0
            enabled = 1
        a = self.ni.add(line_pts[0])
        b = self.ni.add(line_pts[-1])
        # Keep closed loops and very short segments whose endpoints merge to
        # the same node: they are still real source features and may carry
        # useful interior geometry / snapping points.
        length = 0.0
        for p, q in zip(line_pts, line_pts[1:]):
            length += dist3(p, q)
        path = None
        if len(line_pts) > 2:
            flat = []
            for p in line_pts[1:-1]:
                flat.extend([int(round(p[0] * 1e6)), int(round(p[1] * 1e6))])
            path = flat
        e = {
            "e": int(eid), "a": a, "b": b, "l": round(length, 1),
            "f": ft, "w": wp, "d": dr, "c": wa, "o": loc, "n": nidx,
        }
        if path:
            e["p"] = path
        if enabled == 2:
            e["x"] = 1
            self.disabled += 1
        self.edges.append(e)
        return True

    def finish(self, source_meta=None):
        out = {
            "v": 1,
            "tile": self.tid,
            "bbox": [round(v, 10) for v in self.bbox],
            "source": "Lands Department 3D Pedestrian Network (CSDI)",
            "nodes": self.ni.nodes,
            "edges": self.edges,
            "names": self.names,
            "stats": {"kept": len(self.edges), "disabled": self.disabled},
        }
        if source_meta:
            out["sourceMeta"] = source_meta
        return out


# ---------- legacy per-tile mode (used by the original 6-tile pilot) ----------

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
        j = fetch_page(qbox, offset, page=2000, out_fields="*")
        got = j.get("features") or []
        feats.extend(got)
        print("  %s offset=%d got=%d" % (tid, offset, len(got)), flush=True)
        if not got or not j.get("exceededTransferLimit") or len(got) < 2000:
            break
        offset += len(got)
    result = {"type": "FeatureCollection", "features": feats}
    os.makedirs(CACHE_DIR, exist_ok=True)
    with open(cache_path, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, separators=(",", ":"))
    return result


def build_tile(tid, fc):
    la0, lo0, la1, lo1 = tile_id_to_bbox(tid)
    tb = TileBuilder(tid)
    kept = skipped = 0
    for f in fc.get("features", []):
        pr = f.get("properties") or {}
        eid = pr.get("OBJECTID") or pr.get("PedestrianRouteID")
        if eid is None:
            skipped += 1
            continue
        lines = geom_lines(f.get("geometry"))
        if not lines:
            skipped += 1
            continue
        pts_lines = []
        in_tile = False
        for line in lines:
            pts = clean_coords(line)
            if len(pts) < 2:
                continue
            pts_lines.append(pts)
            for lat, lon, _ in pts:
                if (la0 - 1e-5 <= lat <= la1 + 1e-5) and (lo0 - 1e-5 <= lon <= lo1 + 1e-5):
                    in_tile = True
                    break
        if not pts_lines:
            skipped += 1
            continue
        if not in_tile:
            continue
        for pi, pts in enumerate(pts_lines):
            if tb.add_line(pts, int(eid) * 1000 + pi, pr):
                kept += 1
    return tb.finish(), kept, skipped


def run_subset(tids, out_dir):
    os.makedirs(out_dir, exist_ok=True)
    manifest = {"v": 1, "tileDeg": TILE_DEG, "source": "LandsD 3D Pedestrian Network (CSDI)",
                "generated": time.strftime("%Y-%m-%d"), "tiles": []}
    for tid in tids:
        t0 = time.time()
        print("TILE", tid, flush=True)
        fc = fetch_tile(tid)
        tile, kept, skipped = build_tile(tid, fc)
        raw = json.dumps(tile, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        with open(os.path.join(out_dir, tid + ".json"), "wb") as f:
            f.write(raw)
        manifest["tiles"].append({
            "id": tid, "bbox": tile["bbox"], "nodes": len(tile["nodes"]),
            "edges": len(tile["edges"]), "bytes": len(raw),
        })
        print("  -> %d nodes, %d edges, %.0f KB, %.1fs" % (
            len(tile["nodes"]), len(tile["edges"]), len(raw) / 1024, time.time() - t0), flush=True)
    with open(os.path.join(out_dir, "index.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    print("DONE", len(manifest["tiles"]), "tiles ->", out_dir)


# ---------- full Hong Kong mode ----------

def run_all(out_dir, workers=4, clean=False):
    os.makedirs(out_dir, exist_ok=True)
    if clean:
        for fn in os.listdir(out_dir):
            if fn.endswith(".json") or fn.endswith(".json.gz"):
                os.remove(os.path.join(out_dir, fn))

    t_start = time.time()
    total_expected = fetch_count()
    print("source total count:", total_expected, flush=True)
    offsets = list(range(0, total_expected, PAGE))
    print("fetching %d pages with %d workers..." % (len(offsets), workers), flush=True)

    bbox = HK_BBOX
    builders = {}
    seen_ids = set()
    stats = {
        "fetched": 0, "uniqueIds": 0, "noId": 0, "noGeom": 0,
        "emptyLines": 0, "enabled": 0, "disabled": 0,
        "featureTileAssignments": 0, "lineParts": 0,
    }

    def process_feature(f):
        stats["fetched"] += 1
        pr = f.get("properties") or {}
        oid = pr.get("OBJECTID")
        try:
            oid_int = int(oid)
        except (TypeError, ValueError):
            stats["noId"] += 1
            return
        if oid_int in seen_ids:
            raise RuntimeError("duplicate OBJECTID in source pagination: %s" % oid_int)
        seen_ids.add(oid_int)
        try:
            enabled = int(pr.get("Enabled") if pr.get("Enabled") is not None else 1)
        except (TypeError, ValueError):
            enabled = 1
        if enabled == 2:
            stats["disabled"] += 1
        else:
            stats["enabled"] += 1
        lines = geom_lines(f.get("geometry"))
        if not lines:
            stats["noGeom"] += 1
            return
        parts = []
        for line in lines:
            pts = clean_coords(line)
            if len(pts) >= 2:
                parts.append(pts)
        if not parts:
            stats["emptyLines"] += 1
            return
        stats["lineParts"] += len(parts)
        assigned_any = False
        for pi, pts in enumerate(parts):
            tids = line_tile_ids(pts)
            if not tids:
                continue
            assigned_any = True
            eid = oid_int * 1000 + pi
            for tid in tids:
                tb = builders.get(tid)
                if tb is None:
                    tb = TileBuilder(tid)
                    builders[tid] = tb
                if tb.add_line(pts, eid, pr):
                    stats["featureTileAssignments"] += 1
        if not assigned_any:
            raise RuntimeError("feature %s has no tile assignment" % oid_int)

    # Sliding-window parallel fetch preserving page order.
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as ex:
        pending = {}
        next_submit = 0
        window = max(workers * 2, 2)

        def submit_next():
            nonlocal next_submit
            if next_submit < len(offsets):
                off = offsets[next_submit]
                pending[next_submit] = ex.submit(fetch_page, bbox, off, PAGE, OUT_FIELDS)
                next_submit += 1

        while len(pending) < window:
            submit_next()
        for idx in range(len(offsets)):
            fut = pending.pop(idx)
            j = fut.result()
            submit_next()
            got = j.get("features") or []
            for f in got:
                process_feature(f)
            if (idx + 1) % 10 == 0 or idx + 1 == len(offsets):
                print("  page %d/%d fetched=%d unique=%d tiles=%d" % (
                    idx + 1, len(offsets), stats["fetched"], len(seen_ids), len(builders)), flush=True)

    if stats["fetched"] != total_expected:
        raise RuntimeError("fetched %d != server count %d" % (stats["fetched"], total_expected))
    if len(seen_ids) != total_expected:
        raise RuntimeError("unique ids %d != server count %d" % (len(seen_ids), total_expected))
    print("fetch complete: %d features, %d enabled, %d disabled, %d tiles" % (
        stats["fetched"], stats["enabled"], stats["disabled"], len(builders)), flush=True)

    source_meta = {
        "service": "CSDI landsd_rcd_1637222018065_52265 PedestrianRoute",
        "where": "1=1",
        "bbox": list(bbox),
        "serverCount": total_expected,
        "fetched": stats["fetched"],
        "uniqueIds": len(seen_ids),
        "enabled": stats["enabled"],
        "disabled": stats["disabled"],
        "generated": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
    }

    manifest_tiles = []
    total_nodes = total_edges = total_disabled = 0
    t_build = time.time()
    for i, tid in enumerate(sorted(builders.keys())):
        tb = builders[tid]
        tile = tb.finish(source_meta)
        raw = json.dumps(tile, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        with open(os.path.join(out_dir, tid + ".json"), "wb") as f:
            f.write(raw)
        manifest_tiles.append({
            "id": tid, "bbox": tile["bbox"], "nodes": len(tile["nodes"]),
            "edges": len(tile["edges"]), "disabled": tile["stats"]["disabled"],
            "bytes": len(raw),
        })
        total_nodes += len(tile["nodes"])
        total_edges += len(tile["edges"])
        total_disabled += tile["stats"]["disabled"]
        if (i + 1) % 25 == 0 or i + 1 == len(builders):
            print("  wrote %d/%d tiles" % (i + 1, len(builders)), flush=True)

    manifest = {
        "v": 2,
        "tileDeg": TILE_DEG,
        "scope": "Hong Kong",
        "source": "Lands Department 3D Pedestrian Network (CSDI)",
        "sourceMeta": source_meta,
        "generated": time.strftime("%Y-%m-%d"),
        "totals": {
            "tiles": len(manifest_tiles),
            "nodes": total_nodes,
            "edges": total_edges,
            "disabledEdges": total_disabled,
            "bytes": sum(t["bytes"] for t in manifest_tiles),
            "fetchedFeatures": stats["fetched"],
            "enabledFeatures": stats["enabled"],
            "disabledFeatures": stats["disabled"],
            "lineParts": stats["lineParts"],
            "featureTileAssignments": stats["featureTileAssignments"],
            "noGeom": stats["noGeom"],
            "emptyLines": stats["emptyLines"],
            "noId": stats["noId"],
        },
        "tiles": manifest_tiles,
    }
    with open(os.path.join(out_dir, "index.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    print("DONE %d tiles, %d nodes, %d edges, %.1f MB, fetch+build %.1fs / write %.1fs" % (
        len(manifest_tiles), total_nodes, total_edges,
        manifest["totals"]["bytes"] / 1024 / 1024,
        t_build - t_start, time.time() - t_build), flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--all", action="store_true", help="build all Hong Kong tiles from full dataset")
    ap.add_argument("--tiles", nargs="*", default=None)
    ap.add_argument("--out", default=OUT_DIR)
    ap.add_argument("--workers", type=int, default=1)
    ap.add_argument("--clean", action="store_true")
    args = ap.parse_args()
    if args.all:
        run_all(args.out, workers=args.workers, clean=args.clean)
    else:
        tids = args.tiles if args.tiles is not None else DEFAULT_TILES
        if not tids:
            ap.error("provide --all or --tiles ...")
        run_subset(tids, args.out)


if __name__ == "__main__":
    sys.exit(main())