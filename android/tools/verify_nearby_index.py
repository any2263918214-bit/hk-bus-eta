#!/usr/bin/env python3
"""Static data-integrity gate for app/src/main/assets/nearby_index.json.gz (v2.12.19).

Checks that the offline nearby-stop index only contains static official stop /
route / scheduled-running-time metadata and never any real-time ETA values.
Run: python3 tools/verify_nearby_index.py
"""
import gzip
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSET = ROOT / "app/src/main/assets/nearby_index.json.gz"
# v2.12.41：補返 MTR（港鐵巴士 41 條 pattern），同 build_nearby_index.py 對齊
ALLOWED_OPS = {"KMB", "LWB", "CTB", "NLB", "GMB", "MTR"}


def main():
    raw = ASSET.read_bytes()
    idx = json.loads(gzip.decompress(raw).decode("utf-8"))
    assert idx["v"] == 1, idx.get("v")
    assert str(idx.get("generatedAt", "")).strip(), "missing generatedAt"
    assert "data.etabus.gov.hk/v1/transport/kmb/stop" in " ".join(idx["sources"])
    stops, routes = idx["stops"], idx["routes"]
    assert len(stops) >= 10000, len(stops)
    assert len(routes) >= 3000, len(routes)

    empty_id_stops = sum(1 for s in stops if not s[3])
    assert empty_id_stops <= len(stops) * 0.01, empty_id_stops

    for i, s in enumerate(stops):
        assert len(s) == 4 and isinstance(s[0], str) and s[0].strip(), (i, s[:1])
        lat, lon, ids = s[1], s[2], s[3]
        assert 22.15 <= lat <= 22.58 and 113.82 <= lon <= 114.45, (i, lat, lon)
        # 少量舊 RNET 站未能對應現行官方站號（stats no_match），保留座標但冇候選 ID；NearbySearch 會跳過，不會亂配。
        assert isinstance(ids, list) and all(isinstance(x, str) and x.strip() for x in ids), (i, ids)

    mtr_routes = 0
    for i, r in enumerate(routes):
        assert len(r) == 9, (i, len(r))
        op, route_no, bound, gmb_id, dest_en, seq, cum, pickup, drop = r
        assert op in ALLOWED_OPS, (i, op)
        assert isinstance(route_no, str) and route_no.strip(), (i, route_no)
        assert bound in ("1", "2"), (i, bound)
        assert len(seq) >= 2 and all(isinstance(x, int) and 0 <= x < len(stops) for x in seq), i
        assert len(cum) == len(seq) and all(isinstance(x, int) for x in cum), i
        if op == "MTR":
            # 港鐵巴士：dest_en 可空（官方站表用中文名）、冇 GMB id；pickup/drop 唔適用（空字串）
            assert isinstance(dest_en, str), (i, dest_en)
            assert gmb_id == "", (i, gmb_id)
            assert pickup == "" and drop == "", (i, pickup, drop)
            mtr_routes += 1
            continue
        if op == "NLB":
            assert isinstance(dest_en, str) and dest_en.strip(), (i, "NLB missing destEn")
        if op == "GMB":
            assert isinstance(gmb_id, str) and gmb_id.strip().isdigit(), (i, gmb_id)
        assert len(pickup) == len(seq) and len(drop) == len(seq), i
        assert set(pickup) <= {"0", "1"} and set(drop) <= {"0", "1"}, i

    assert mtr_routes >= 41, ("MTR Bus patterns missing", mtr_routes)
    assert "MTR Bus" in " ".join(idx["sources"]), "missing MTR Bus source"

    # No realtime ETA fields anywhere: only whitelisted keys at every level.
    assert set(idx.keys()) == {"v", "generatedAt", "kmbStopListTimestamp", "sources", "stops", "routes"}
    for item in routes + stops:
        if isinstance(item, dict):
            assert not ({"eta", "eta_at", "etas", "timestamp"} & {k.lower() for k in item})

    print("NEARBY INDEX CHECK: PASS | stops=%d routes=%d mtr=%d gz=%d bytes generatedAt=%s" % (
        len(stops), len(routes), mtr_routes, len(raw), idx["generatedAt"]))


if __name__ == "__main__":
    main()
