#!/usr/bin/env python3
"""Build the full-HK compact routing graph from LandsD 3D Pedestrian Network tiles.

Source tiles: ped-tiles/*.json (built from CSDI landsd_rcd_1637222018065_52265
PedestrianRoute, 465,892 official features, snapshot 2026-12-17).

Output: ped-graph.bin + ped-graph.meta.json
Binary layout (little-endian, all sections contiguous, offsets in header):
  header: magic 'PEDG' (4s), version u32, nNodes u32, nEdges u32, nArcs u32,
          nGeom u32, nNames u32, namesBytes u32, totalBytes u32, reserved u32
  every section is zero-padded to a 4-byte boundary so typed-array views stay aligned
  sections in fixed order:
    nodeLat i32[nNodes], nodeLon i32[nNodes], nodeZ i16[nNodes]
    edgeA u32[nEdges], edgeB u32[nEdges], edgeLen f32[nEdges],
    edgeFlags u8[nEdges] (bits0-1 dir: 0 both,1 a->b,2 b->a; bit2 disabled; bit3 paid),
    edgeName i32[nEdges], edgeGeomOff u32[nEdges], edgeGeomCnt u16[nEdges]
    geomLat i32[nGeom], geomLon i32[nGeom]
    namesOff u32[nNames+1], namesBlob bytes[namesBytes]
    adjOff u32[nNodes+1], adjTo u32[nArcs], adjEdge u32[nArcs], adjW f32[nArcs]
All lat/lon are degrees*1e6; geometry excludes edge endpoints (stored as nodes).
"""
import os, json, math, struct, hashlib, array, time, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PED = os.path.join(ROOT, 'ped-tiles')
OUT_BIN = os.path.join(ROOT, 'ped-graph.bin')
OUT_META = os.path.join(ROOT, 'ped-graph.meta.json')
KX = 111320 * math.cos(22.366 * math.pi / 180)
KY = 110540
MAGIC = b'PEDG'
VERSION = 1

def main():
    t0 = time.time()
    man = json.load(open(os.path.join(PED, 'index.json'), encoding='utf-8'))
    tiles = man['tiles']
    nodes = []
    grid = {}
    edges = {}
    names = []
    name_idx = {}

    for ti, tm in enumerate(tiles):
        tid = tm['id']
        t = json.load(open(os.path.join(PED, tid + '.json'), encoding='utf-8'))
        local = [-1] * len(t['nodes'])
        for i, n in enumerate(t['nodes']):
            la = n[0] / 1e6; lo = n[1] / 1e6; z = n[2] / 10.0
            gx = int(math.floor(la * 1e5 + 0.5)); gy = int(math.floor(lo * 1e5 + 0.5))
            found = -1
            for ix in (gx - 1, gx, gx + 1):
                for iy in (gy - 1, gy, gy + 1):
                    for idx in grid.get((ix, iy), ()):
                        q = nodes[idx]
                        qla = q[0] / 1e6; qlo = q[1] / 1e6; qz = q[2] / 10.0
                        if abs(qz - z) <= 0.8 and math.hypot((qla - la) * KY, (qlo - lo) * KX) <= 1.2:
                            found = idx
                            break
                    if found >= 0: break
                if found >= 0: break
            if found < 0:
                found = len(nodes)
                nodes.append(n)
                grid.setdefault((gx, gy), []).append(found)
            local[i] = found
        tnames = t.get('names') or []
        for e in t.get('edges') or []:
            eid = e['e']
            if eid in edges:
                continue
            nm = tnames[e['n']] if e.get('n') is not None and 0 <= e['n'] < len(tnames) else ''
            if nm not in name_idx:
                name_idx[nm] = len(names); names.append(nm)
            edges[eid] = {
                'a': local[e['a']], 'b': local[e['b']], 'l': float(e.get('l') or 0),
                'd': int(e.get('d') or 0), 'x': int(e.get('x') or 0), 'o': int(e.get('o') or 0),
                'n': name_idx[nm], 'p': e.get('p') or [],
            }
    print('merged', len(nodes), 'nodes', len(edges), 'edges', len(names), 'names', round(time.time() - t0, 1), 's', flush=True)

    edge_list = [edges[k] for k in sorted(edges.keys())]
    nN = len(nodes); nE = len(edge_list); nNames = len(names)
    # Flatten geometry
    geom_lat = array.array('i'); geom_lon = array.array('i')
    geom_off = array.array('I'); geom_cnt = array.array('H')
    for e in edge_list:
        p = e['p']
        if len(p) % 2: p = p[:-1]
        cnt = len(p) // 2
        if cnt > 65535:
            raise SystemExit('geometry too long')
        geom_off.append(len(geom_lat))
        geom_cnt.append(cnt)
        geom_lat.extend(p[0::2]); geom_lon.extend(p[1::2])
    nGeom = len(geom_lat)
    assert len(geom_lon) == nGeom

    # Build CSR adjacency (skip disabled and self-loops)
    arcs = []  # (u, v, edge_idx, weight)
    for ei, e in enumerate(edge_list):
        if e['x']:
            continue
        a, b, l, d = e['a'], e['b'], e['l'], e['d']
        if a == b:
            continue
        if d == 1:
            arcs.append((a, b, ei, l))
        elif d == -1:
            arcs.append((b, a, ei, l))
        else:
            arcs.append((a, b, ei, l)); arcs.append((b, a, ei, l))
    arcs.sort(key=lambda x: (x[0], x[1], x[2]))
    nA = len(arcs)
    adj_off = [0] * (nN + 1)
    for u, _, _, _ in arcs:
        adj_off[u + 1] += 1
    for i in range(nN):
        adj_off[i + 1] += adj_off[i]
    assert adj_off[nN] == nA

    # Names UTF-8 blob
    names_blob = bytearray()
    names_off = array.array('I')
    for nm in names:
        names_off.append(len(names_blob))
        names_blob.extend(nm.encode('utf-8'))
    names_off.append(len(names_blob))

    sections = []
    def add_padded(b):
        pad = (-len(b)) % 4
        sections.append(b + (b'\x00' * pad))
        return len(b) + pad
    def add_array(a):
        b = bytes(a) if isinstance(a, (bytes, bytearray)) else a.tobytes()
        return add_padded(b)

    total_hdr = 40
    sec_bytes = 0
    sec_bytes += add_array(array.array('i', [n[0] for n in nodes]))
    sec_bytes += add_array(array.array('i', [n[1] for n in nodes]))
    sec_bytes += add_array(array.array('h', [max(-32768, min(32767, int(round(n[2])))) for n in nodes]))
    sec_bytes += add_array(array.array('I', [e['a'] for e in edge_list]))
    sec_bytes += add_array(array.array('I', [e['b'] for e in edge_list]))
    sec_bytes += add_array(array.array('f', [int(round(e['l'] * 10)) / 10.0 for e in edge_list]))
    flags = bytearray(nE)
    for i, e in enumerate(edge_list):
        dcode = 1 if e['d'] == 1 else (2 if e['d'] == -1 else 0)
        fl = dcode | (4 if e['x'] else 0) | (8 if e['o'] == 3 else 0)
        flags[i] = fl
    sec_bytes += add_array(flags)
    sec_bytes += add_array(array.array('i', [e['n'] for e in edge_list]))
    sec_bytes += add_array(geom_off)
    sec_bytes += add_array(geom_cnt)
    sec_bytes += add_array(geom_lat)
    sec_bytes += add_array(geom_lon)
    sec_bytes += add_array(names_off)
    sec_bytes += add_padded(bytes(names_blob))
    sec_bytes += add_array(array.array('I', adj_off))
    sec_bytes += add_array(array.array('I', [a[1] for a in arcs]))
    sec_bytes += add_array(array.array('I', [a[2] for a in arcs]))
    sec_bytes += add_array(array.array('f', [a[3] for a in arcs]))
    total = total_hdr + sec_bytes
    header = struct.pack('<4s9I', MAGIC, VERSION, nN, nE, nA, nGeom, nNames, len(names_blob), total, 0)
    assert len(header) == total_hdr
    with open(OUT_BIN, 'wb') as f:
        f.write(header)
        for b in sections: f.write(b)
    assert os.path.getsize(OUT_BIN) == total
    h = hashlib.sha256(open(OUT_BIN, 'rb').read()).hexdigest()
    meta = {
        'format': 'PEDG', 'version': VERSION, 'bytes': total, 'sha256': h,
        'generated': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
        'source': man.get('source'),
        'sourceMeta': man.get('sourceMeta'),
        'tileManifest': {'tiles': len(tiles), **man.get('totals', {})},
        'unique': {'nodes': nN, 'edges': nE, 'arcs': nA, 'geomPoints': nGeom, 'names': nNames},
        'sectionsBytes': {
            'header': total_hdr,
            'nodes': nN * (4 + 4 + 2),
            'edges': nE * (4 + 4 + 4 + 1 + 4 + 4 + 2),
            'geometry': nGeom * 8,
            'names': len(names_blob) + (nNames + 1) * 4,
            'adjacency': (nN + 1) * 4 + nA * 12,
        }
    }
    json.dump(meta, open(OUT_META, 'w', encoding='utf-8'), ensure_ascii=False, indent=2)
    print('WROTE', OUT_BIN, total, 'bytes', 'sha256', h, 'in', round(time.time() - t0, 1), 's')
    print('unique nodes/edges/arcs/geom/names', nN, nE, nA, nGeom, nNames)

if __name__ == '__main__':
    main()
