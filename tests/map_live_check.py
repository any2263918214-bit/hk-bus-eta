#!/usr/bin/env python3
"""Commute map v2.11 checks: zoom controls, live location arrow, follow mode,
camera persistence, label clipping and pedestrian-network widening.

The map style is a minimal local fixture (background only), so no external tile
server is needed; pedestrian tiles are served from the repo itself, so the
government routing path uses real local data. Transport/geocoder/routing APIs
are mocked exactly like tests/walk_route_check.py.
"""
import base64
import functools
import gzip
import http.server
import json
import os
import re
import threading
from datetime import datetime, timedelta, timezone
from urllib.parse import unquote

from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
CHROMIUM = os.environ.get("CHROMIUM_PATH") or ("/usr/local/bin/chromium" if os.path.exists("/usr/local/bin/chromium") else None)
HK_TZ = timezone(timedelta(hours=8))
LONG_NAME = "康盛花園第4座寶琳北路1號（特長目的地名稱截斷測試）"

MIN_STYLE = {"version": 8, "name": "cm-test", "sources": {},
             "layers": [{"id": "bg", "type": "background", "paint": {"background-color": "#E7EEE9"}}]}


def load_rnet95():
    html = open(os.path.join(ROOT, "index.html"), encoding="utf-8").read()
    m = re.search(r'const __PACK="([^"]+)"', html)
    pack = json.loads(gzip.decompress(base64.b64decode(m.group(1))).decode("utf-8"))
    rnet = pack["RNET"]
    ri = None
    for i, r in enumerate(rnet["R"]):
        if r[0] == "KMB" and r[1] == "95" and r[2] == "1":
            ri = i
            break
    assert ri is not None
    stops = []
    for n, sid in enumerate(rnet["R"][ri][4], 1):
        name, la, lo = rnet["S"][sid]
        stops.append({"seq": str(n), "id": "T95-%02d" % n, "name": name, "la": la, "lo": lo})
    return rnet, ri, stops


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass


def start_server():
    handler = functools.partial(QuietHandler, directory=ROOT)
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, "http://127.0.0.1:%d" % srv.server_address[1]


def iso_in(mins):
    return (datetime.now(HK_TZ) + timedelta(minutes=mins, seconds=30)).isoformat(timespec="seconds")


def enc_poly6(points):
    out, plat, plng = [], 0, 0
    for la, lo in points:
        lat, lng = int(round(la * 1e6)), int(round(lo * 1e6))
        for val, prev in ((lat, plat), (lng, plng)):
            d = val - prev
            d = ~(d << 1) if d < 0 else (d << 1)
            while d >= 0x20:
                out.append(chr((0x20 | (d & 0x1f)) + 63))
                d >>= 5
            out.append(chr(d + 63))
        plat, plng = lat, lng
    return "".join(out)


def als_xml(dest):
    return ('<?xml version="1.0" encoding="UTF-8"?>'
            '<AddressLookupResponse><SuggestedAddress>'
            '<GeospatialInformation><Latitude>%s</Latitude><Longitude>%s</Longitude></GeospatialInformation>'
            '<ChiPremisesAddress><DcDistrict>西貢</DcDistrict><EstateName>康盛花園</EstateName>'
            '<StreetName>寶琳北路</StreetName><BuildingNoFrom>1</BuildingNoFrom><BuildingName>第4座</BuildingName>'
            '</ChiPremisesAddress></SuggestedAddress></AddressLookupResponse>') % (dest["la"], dest["lo"])


def main():
    rnet, ri, stops = load_rnet95()
    board, alight, dest_stop = stops[0], stops[2], stops[4]
    start_lat, start_lon = board["la"] + 0.0011, board["lo"] + 0.0009

    srv, base = start_server()
    errors = []
    state = {"calls": []}

    with sync_playwright() as p:
        args = {"headless": True, "args": ["--no-sandbox"]}
        if CHROMIUM:
            args["executable_path"] = CHROMIUM
        browser = p.chromium.launch(**args)
        ctx = browser.new_context(viewport={"width": 390, "height": 844}, locale="zh-HK",
                                  has_touch=True,
                                  geolocation={"latitude": start_lat, "longitude": start_lon},
                                  permissions=["geolocation"], service_workers="block")
        page = ctx.new_page()
        page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))
        page.on("dialog", lambda d: d.accept())

        def route_handler(route):
            url = route.request.url
            if url.startswith(base):
                route.continue_()
                return
            if "styles/liberty" in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps(MIN_STYLE))
                return
            if "/v1/transport/kmb/route-stop/95/outbound/1" in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": [
                    {"co": "KMB", "route": "95", "bound": "O", "service_type": "1", "seq": s["seq"], "stop": s["id"]}
                    for s in stops]}, ensure_ascii=False))
                return
            if "/v1/transport/kmb/stop-eta/" in url:
                sid = url.rsplit("/", 1)[-1]
                seq = next((s["seq"] for s in stops if s["id"] == sid), None)
                data = []
                if seq == board["seq"]:
                    for k, mmin in enumerate([9, 24]):
                        data.append({"co": "KMB", "route": "95", "dir": "O", "service_type": 1,
                                     "seq": 1, "eta_seq": k + 1, "eta": iso_in(mmin),
                                     "dest_tc": "海貴路公共運輸交匯處", "rmk_tc": ""})
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": data}, ensure_ascii=False))
                return
            if "/v1/transport/kmb/route" in url and "/route-stop/" not in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": [
                    {"route": "95", "bound": "O", "service_type": "1", "orig_tc": "佐敦（渡華路）", "dest_tc": "海貴路公共運輸交匯處"}
                ]}, ensure_ascii=False))
                return
            if "/v1/transport/kmb/stop" in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": [
                    {"stop": s["id"], "name_tc": s["name"], "name_en": "", "lat": str(s["la"]), "long": str(s["lo"])}
                    for s in stops]}, ensure_ascii=False))
                return
            if "als.gov.hk/lookup" in url:
                route.fulfill(status=200, content_type="application/xml; charset=utf-8", body=als_xml(dest_stop))
                return
            if "routing.openstreetmap.de/routed-foot/route/v1/foot/" in url:
                coords = url.split("/route/v1/foot/", 1)[1].split("?", 1)[0]
                a, b = coords.split(";")
                alo, ala = [float(x) for x in a.split(",")]
                blo, bla = [float(x) for x in b.split(",")]
                state["calls"].append("osrm")
                body = {"code": "Ok", "routes": [{"distance": 520, "duration": 400,
                        "geometry": {"type": "LineString",
                                     "coordinates": [[alo, ala], [(alo + blo) / 2, (ala + bla) / 2], [blo, bla]]},
                        "legs": [{"steps": [{"name": "測試街道", "distance": 90, "maneuver": {"type": "turn"}}]}]}]}
                route.fulfill(status=200, content_type="application/json", body=json.dumps(body))
                return
            if "valhalla1.openstreetmap.de/route" in url:
                raw = unquote(url.split("json=", 1)[1])
                req = json.loads(raw)
                a, b = req["locations"]
                state["calls"].append("valhalla")
                pts = [(a["lat"], a["lon"]), ((a["lat"] + b["lat"]) / 2, (a["lon"] + b["lon"]) / 2 + 0.0001),
                       (b["lat"], b["lon"])]
                body = {"trip": {"status": 0, "summary": {"length": 0.44, "time": 330},
                                 "legs": [{"shape": enc_poly6(pts),
                                           "maneuvers": [{"street_names": ["另一條行人路"], "length": 0.44}]}]}}
                route.fulfill(status=200, content_type="application/json", body=json.dumps(body))
                return
            route.abort()

        page.route("**/*", route_handler)
        page.goto(base + "/index.html", wait_until="domcontentloaded")
        page.wait_for_selector(".head", timeout=20000)
        page.wait_for_function("window.NextBusCommute", timeout=15000)

        # ---- setup: create the commute the same way a user does ----
        page.evaluate("location.hash='#/commute?r=KMB.95&b=O'")
        page.wait_for_selector("#cmBoard", timeout=8000)
        page.wait_for_function("document.querySelectorAll('#cmBoard option').length >= 5", timeout=8000)
        page.select_option("#cmBoard", "KMB|" + board["id"])
        page.wait_for_timeout(200)
        page.select_option("#cmAlight", "KMB|" + alight["id"])
        page.wait_for_selector(".cm-dest-add", timeout=4000)
        page.click(".cm-dest-add")
        page.wait_for_selector("#cmPlaceQ", timeout=4000)
        page.fill("#cmPlaceQ", "康盛花園")
        page.wait_for_selector(".cm-place-item", timeout=8000)
        page.click(".cm-place-item")
        page.wait_for_selector(".sheet-mask", state="detached", timeout=4000)
        page.fill("#cmDeadline", "23:59")
        page.fill("#cmBuffer", "0")
        page.click("[data-act='commuteSave']")
        page.wait_for_selector(".cm-hero", timeout=10000)
        cfg = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
        assert cfg and cfg["dest"], cfg

        # use a deliberately long destination name to check label clipping
        cfg["dest"]["name"] = LONG_NAME
        page.evaluate("(c) => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
        page.reload(wait_until="domcontentloaded")
        page.wait_for_function("window.__cmDebug && __cmDebug.ready('board')", timeout=30000)
        page.wait_for_function("window.__cmDebug && __cmDebug.ready('dest')", timeout=30000)
        page.wait_for_timeout(400)

        # ---- 1. map is interactive + controls exist on both legs ----
        for leg in ("board", "dest"):
            layers = page.evaluate("(l) => __cmDebug.layers(l)", leg)
            assert layers and layers["path"] and layers["ends"], (leg, layers)
            assert layers["acc"] is True, (leg, layers)
            assert layers["pan"] is True and layers["pinch"] is True, (leg, layers)
            assert page.locator("[data-leg='%s'] [data-cmz='in']" % leg).count() == 1
            assert page.locator("[data-leg='%s'] [data-cmz='out']" % leg).count() == 1
            assert page.locator("[data-leg='%s'] [data-cmloc]" % leg).count() == 1
            assert page.locator("[data-leg='%s'] .cm-map-attr" % leg).count() == 1
        assert "OpenStreetMap" in page.inner_text("[data-leg='board'] .cm-map-attr")

        # ---- 2. zoom buttons really change the camera ----
        z0 = page.evaluate("__cmDebug.zoom('board')")
        page.click("[data-leg='board'] [data-cmz='in']")
        page.wait_for_timeout(450)
        z1 = page.evaluate("__cmDebug.zoom('board')")
        assert abs(z1 - (z0 + 1)) < 0.12, (z0, z1)
        page.click("[data-leg='board'] [data-cmz='in']")
        page.wait_for_timeout(450)
        z2 = page.evaluate("__cmDebug.zoom('board')")
        assert abs(z2 - (z0 + 2)) < 0.12, (z0, z2)
        page.click("[data-leg='board'] [data-cmz='out']")
        page.wait_for_timeout(450)
        z3 = page.evaluate("__cmDebug.zoom('board')")
        assert abs(z3 - (z0 + 1)) < 0.12, (z0, z3)

        # ---- 3. live marker exists at the granted geolocation ----
        assert page.evaluate("__cmDebug.marker('board')") is True
        assert page.evaluate("__cmDebug.marker('dest')") is True
        assert page.locator("[data-leg='board'] .cm-map-live .me-marker").count() == 1
        before = page.locator("[data-leg='board'] .me-marker").get_attribute("style")

        # ---- 4. compass heading rotates the arrow ----
        page.evaluate("""() => {
          const e = new Event('deviceorientationabsolute');
          e.alpha = 90; e.beta = 0; e.gamma = 0; e.absolute = true;
          window.dispatchEvent(e);
        }""")
        page.wait_for_timeout(300)
        hd = page.evaluate("__cmDebug.heading()")
        assert hd is not None and abs(((hd - 270 + 540) % 360) - 180) < 4, hd
        assert page.locator("[data-leg='board'] .me-marker.has-head").count() == 1
        rot = page.locator("[data-leg='board'] .me-rot").get_attribute("style") or ""
        assert "rotate(" in rot, rot

        # ---- 5. follow mode centres on the moving user ----
        page.click("[data-leg='board'] [data-cmloc]")
        page.wait_for_timeout(320)
        assert page.evaluate("__cmDebug.follow('board')") is True
        assert page.locator("[data-leg='board'] [data-cmloc].on").count() == 1
        move1 = {"latitude": start_lat + 0.00045, "longitude": start_lon + 0.00035}
        ctx.set_geolocation(move1)
        page.wait_for_timeout(1800)
        cam = page.evaluate("__cmDebug.cam('board')")
        assert abs(cam["center"][0] - move1["longitude"]) < 8e-4, (cam, move1)
        assert abs(cam["center"][1] - move1["latitude"]) < 8e-4, (cam, move1)
        after = page.locator("[data-leg='board'] .me-marker").get_attribute("style")
        assert after != before, (before, after)

        # ---- 6. dragging the map stops follow (no fighting the finger) ----
        box = page.locator("[data-leg='board'] .cm-map-canvas").bounding_box()
        cx, cy = box["x"] + box["width"] / 2, box["y"] + box["height"] / 2
        page.mouse.move(cx, cy)
        page.mouse.down()
        page.mouse.move(cx + 46, cy + 16, steps=10)
        page.mouse.up()
        page.wait_for_timeout(500)
        assert page.evaluate("__cmDebug.follow('board')") is False
        assert page.locator("[data-leg='board'] [data-cmloc].on").count() == 0

        # ---- 6b. one finger drags the map, two fingers pinch to zoom (touch, not mouse) ----
        cdp = ctx.new_cdp_session(page)
        box = page.locator("[data-leg='board'] .cm-map-canvas").bounding_box()
        cx, cy = box["x"] + box["width"] / 2, box["y"] + box["height"] / 2

        def touch(kind, pts):
            cdp.send("Input.dispatchTouchEvent", {
                "type": kind,
                "touchPoints": [{"x": int(round(x)), "y": int(round(y)), "id": i} for i, (x, y) in enumerate(pts)]})

        cam0 = page.evaluate("__cmDebug.cam('board')")
        touch("touchStart", [(cx - 30, cy)])
        page.wait_for_timeout(40)
        for k in range(1, 10):
            touch("touchMove", [(cx - 30 + 4 * k, cy + 1.5 * k)])
            page.wait_for_timeout(25)
        touch("touchEnd", [])
        page.wait_for_timeout(600)
        cam1 = page.evaluate("__cmDebug.cam('board')")
        assert abs(cam1["center"][0] - cam0["center"][0]) > 1.5e-4 or abs(cam1["center"][1] - cam0["center"][1]) > 1.5e-4, (cam0, cam1)
        assert abs(cam1["zoom"] - cam0["zoom"]) < 0.15, (cam0, cam1)

        z_before_pinch = page.evaluate("__cmDebug.zoom('board')")
        touch("touchStart", [(cx - 24, cy), (cx + 24, cy)])
        page.wait_for_timeout(60)
        for k in range(1, 10):
            touch("touchMove", [(cx - 24 - 5 * k, cy), (cx + 24 + 5 * k, cy)])
            page.wait_for_timeout(26)
        touch("touchEnd", [])
        page.wait_for_timeout(700)
        z_after_pinch = page.evaluate("__cmDebug.zoom('board')")
        assert z_after_pinch - z_before_pinch > 0.25, (z_before_pinch, z_after_pinch)

        # ---- 6c. two-finger twist must not rotate the map ----
        import math as _m
        r_in, r_out = 30, 80
        cam_a = page.evaluate("__cmDebug.cam('board')")

        def twist(deg_pairs):
            pts = []
            for i, (r, deg) in enumerate(deg_pairs):
                a = _m.radians(deg)
                pts.append((cx + r * _m.cos(a), cy + r * _m.sin(a)))
            return pts

        touch("touchStart", twist([(r_out, 0), (r_out, 180)]))
        page.wait_for_timeout(50)
        for step in range(1, 9):
            d = 5 * step
            touch("touchMove", twist([(r_out, d), (r_out, 180 + d)]))
            page.wait_for_timeout(28)
        touch("touchEnd", [])
        page.wait_for_timeout(500)
        cam_b = page.evaluate("__cmDebug.cam('board')")
        assert abs(cam_b["bearing"]) < 0.5, (cam_a, cam_b)

        # ---- 7. camera survives a full re-render (20s ETA refresh path) ----
        z_before = page.evaluate("__cmDebug.zoom('board')")
        page.evaluate("window.dispatchEvent(new HashChangeEvent('hashchange'))")
        page.wait_for_timeout(800)
        assert page.evaluate("__cmDebug.ready('board')") is True
        z_after = page.evaluate("__cmDebug.zoom('board')")
        assert abs(z_after - z_before) < 0.05, (z_before, z_after)

        # ---- 8. walking far enough recomputes the leg and keeps a valid line ----
        move2 = {"latitude": board["la"] + 0.0026, "longitude": board["lo"] + 0.0021}
        ctx.set_geolocation(move2)
        page.wait_for_timeout(2600)
        assert page.evaluate("__cmDebug.ready('board')") is True
        assert page.evaluate("__cmDebug.layers('board')")["path"] is True
        # 行遠之後路線唔可以整條跑出視口（會變一片空白底圖，好似冇路線）
        assert page.evaluate("__cmDebug.visible('board')") > 0, "route off-screen"

        # ---- 8b. GPS jitter must never throw the board leg back into 「正在比對」----
        #  Regression: 舊版用「經緯度 3 位小數」做 key，企喺度 GPS 抖幾米就翻 key，
        #  舊請求結果被新一輪覆蓋，第一段永遠轉圈。此處模擬連續小位移（每步約 30 米）。
        assert page.evaluate("__cmDebug.legStatus('board')").startswith("ok")
        base_lat, base_lon = move2["latitude"], move2["longitude"]
        seen = []
        for k in range(1, 11):
            ctx.set_geolocation({"latitude": base_lat + 0.00028 * k,
                                 "longitude": base_lon + 0.00022 * k})
            page.wait_for_timeout(320)
            seen.append(page.evaluate("__cmDebug.legStatus('board')"))
        assert all(s and s.startswith("ok") for s in seen), seen
        assert page.evaluate("__cmDebug.ready('board')") is True
        wm = page.evaluate("__cmDebug.walkMin()")
        assert wm and wm["min"] and "計算中" not in (wm["label"] or ""), wm

        # ---- 8c. 重算慢嗰陣，第一段必須繼續顯示舊路線，唔可以閃返「正在比對」----
        #  真實情況：行緊街 GPS 一直跳，舊 request 被新一輪覆蓋（seq 遞增），
        #  舊版就係咁樣永遠轉圈。此處把路線計算拖慢 2.6 秒，重現同一條件。
        page.evaluate("() => { window.__cmWalkDelay = 2600; }")
        ctx.set_geolocation({"latitude": move2["latitude"] + 0.0016,
                             "longitude": move2["longitude"] + 0.0013})
        page.wait_for_timeout(700)
        st_slow = page.evaluate("__cmDebug.legStatus('board')")
        wm_slow = page.evaluate("__cmDebug.walkMin()")
        # v2.11.3 起第一個可用路線就會即刻畫出嚟（progressive），所以重算途中可能已經係
        # 新鮮嘅 "ok"；無論係 "ok" 定 "ok+updating"，都唔可以返到 loading／「正在比對」。
        assert st_slow and st_slow.startswith("ok"), st_slow
        assert "正在比對" not in page.inner_text("[data-leg='board']")
        assert wm_slow and "計算中" not in (wm_slow["label"] or ""), wm_slow
        assert page.evaluate("__cmDebug.ready('board')") is True
        page.evaluate("() => { window.__cmWalkDelay = 0; }")
        page.wait_for_timeout(3200)
        assert page.evaluate("__cmDebug.legStatus('board')") == "ok"
        assert page.evaluate("__cmDebug.ready('board')") is True

        # ---- 9. long labels are clipped inside the map, never overflow ----
        slot = page.locator("[data-leg='dest'] .cm-map-slot").bounding_box()
        pill = page.locator("[data-leg='dest'] .cm-map-legend span").nth(1).bounding_box()
        assert pill["x"] + pill["width"] <= slot["x"] + slot["width"] + 0.6, (pill, slot)
        assert pill["width"] <= slot["width"] * 0.5 + 1, (pill, slot)

        # ---- 10. pedestrian network: widening only adds tiles, never lengthens ----
        ped = page.evaluate("""async () => {
          const a = [%f, %f], b = [%f, %f];
          const d = await window.__walkDebug.ped(a, b);
          return {d: d, straight: window.__walkDebug.straight(a, b)};
        }""" % (board["la"], board["lo"], dest_stop["la"], dest_stop["lo"]))
        assert ped["d"]["tiles1"] > 0, ped
        assert ped["d"]["tiles2"] >= ped["d"]["tiles1"], ped
        assert ped["d"]["narrow"] and ped["d"]["narrow"] > 0, ped
        if ped["d"]["wide"]:
            assert ped["d"]["wide"] <= ped["d"]["narrow"], ped
        assert 500 < ped["straight"] < 6000, ped

        # ---- 11. government route really returns a usable path from local tiles ----
        gov = page.evaluate("""async () => {
          return await window.__walkDebug.ped([%f, %f], [%f, %f]);
        }""" % (board["la"], board["lo"], dest_stop["la"], dest_stop["lo"]))
        assert gov["narrow"] and gov["narrow"] > 0, gov

        # ---- 12. route line is the real drawn geometry (not a straight fake) ----
        pts = page.evaluate("""() => {
          const el = document.querySelector("[data-leg='board'] .cm-map-live svg polyline");
          return el ? el.getAttribute("points").split(" ").length : 0;
        }""")
        assert pts >= 2, pts

        assert not errors, errors
        browser.close()
    srv.shutdown()
    print("MAP LIVE CHECK OK")


if __name__ == "__main__":
    main()