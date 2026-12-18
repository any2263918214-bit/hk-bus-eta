#!/usr/bin/env python3
"""Commute walk-route browser test (v2.10).

Uses real KMB 95 stop names/coordinates from the embedded RNET pack.
Only network responses (ETA minutes, geocoder XML, OSRM/Valhalla routes)
are deterministic fixtures so every assertion is reproducible offline.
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
    out = []
    plat = 0
    plng = 0
    for la, lo in points:
        lat = int(round(la * 1e6))
        lng = int(round(lo * 1e6))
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
    board, alight, dest = stops[0], stops[2], stops[4]
    srv, base = start_server()
    errors = []
    state = {"fail_walk": False, "calls": [], "eta_mins": [10, 25]}

    with sync_playwright() as p:
        args = {"headless": True, "args": ["--no-sandbox"]}
        if CHROMIUM:
            args["executable_path"] = CHROMIUM
        browser = p.chromium.launch(**args)
        ctx = browser.new_context(viewport={"width": 390, "height": 844}, locale="zh-HK",
                                  geolocation={"latitude": 22.320, "longitude": 114.250},
                                  permissions=["geolocation"], service_workers="block")
        page = ctx.new_page()
        page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))
        page.on("dialog", lambda d: d.accept())

        def is_dest_leg(a, b):
            return abs(b[0] - dest["la"]) < 1e-5 and abs(b[1] - dest["lo"]) < 1e-5

        def route_handler(route):
            url = route.request.url
            if "/ped-tiles/" in url:
                route.abort()
                return
            if url.startswith(base):
                route.continue_()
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
                if seq == "1" and state["eta_mins"]:
                    for k, m in enumerate(state["eta_mins"]):
                        data.append({"co": "KMB", "route": "95", "dir": "O", "service_type": 1,
                                     "seq": 1, "eta_seq": k + 1, "eta": iso_in(m),
                                     "dest_tc": "海貴路公共運輸交匯處", "rmk_tc": ""})
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": data}, ensure_ascii=False))
                return
            if "/v1/transport/kmb/route/?" in url or "/v1/transport/kmb/route?" in url:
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
                route.fulfill(status=200, content_type="application/xml; charset=utf-8", body=als_xml(dest))
                return
            if "routing.openstreetmap.de/routed-foot/route/v1/foot/" in url:
                coords = url.split("/route/v1/foot/", 1)[1].split("?", 1)[0]
                a, b = coords.split(";")
                alo, ala = [float(x) for x in a.split(",")]
                blo, bla = [float(x) for x in b.split(",")]
                if state["fail_walk"]:
                    route.abort()
                    return
                state["calls"].append("osrm")
                dest_leg = is_dest_leg((ala, alo), (bla, blo))
                dist = 350 if dest_leg else 500
                dur = 260 if dest_leg else 360
                mid = [alo + (blo - alo) * 0.5 + 0.0002, ala + (bla - ala) * 0.5]
                body = {"code": "Ok", "routes": [{
                    "distance": dist, "duration": dur,
                    "geometry": {"type": "LineString", "coordinates": [[alo, ala], mid, [blo, bla]]},
                    "legs": [{"steps": [{"name": "測試路線街" if not dest_leg else "目的地街", "distance": 80,
                                         "maneuver": {"type": "turn"}}]}]
                }]}
                route.fulfill(status=200, content_type="application/json", body=json.dumps(body))
                return
            if "valhalla1.openstreetmap.de/route" in url:
                if state["fail_walk"]:
                    route.abort()
                    return
                raw = unquote(url.split("json=", 1)[1])
                req = json.loads(raw)
                a, b = req["locations"]
                dest_leg = is_dest_leg((a["lat"], a["lon"]), (b["lat"], b["lon"]))
                if dest_leg:
                    route.fulfill(status=500, content_type="application/json", body="{}")
                    return
                state["calls"].append("valhalla")
                pts = [(a["lat"], a["lon"]), ((a["lat"] + b["lat"]) / 2 + 0.0001, (a["lon"] + b["lon"]) / 2),
                       (b["lat"], b["lon"])]
                body = {"trip": {"status": 0, "summary": {"length": 0.42, "time": 310},
                                 "legs": [{"shape": enc_poly6(pts),
                                           "maneuvers": [{"street_names": ["最短行人路"], "length": 0.42}]}]}}
                route.fulfill(status=200, content_type="application/json", body=json.dumps(body))
                return
            route.abort()

        page.route("**/*", route_handler)
        page.goto(base + "/index.html", wait_until="domcontentloaded")
        page.wait_for_selector(".head", timeout=20000)
        page.wait_for_function("window.NextBusCommute", timeout=15000)
        page.wait_for_timeout(700)

        # ---- pure function: parse validates dest; decide includes post-walk ----
        pure = page.evaluate("""() => {
          const C = window.NextBusCommute;
          const base = {v:1, routeKey:'KMB.95', bound:'O', boardStop:'KMB|a', alightStop:'KMB|b',
            deadline:'09:00', days:[5], bufferMin:0, walkMode:'manual', walkMin:5};
          const good = C.parse(Object.assign({}, base, {dest:{name:'康盛花園第4座', la:22.3179, lo:114.2661, src:'als'}}));
          const bad = C.parse(Object.assign({}, base, {dest:{name:'x', la:0, lo:0, src:'als'}}));
          const cfgD = {deadline:'09:00', days:[5], bufferMin:0, walkMode:'manual', walkMin:5,
            dest:{name:'康盛花園第4座', la:22.3179, lo:114.2661, src:'als'}};
          const noDest = C.decide({cfg:{deadline:'09:00', days:[5], bufferMin:0, walkMode:'manual', walkMin:5},
            nowMin:420, wd:5, walkMin:5, rideMin:20, etas:[10]});
          const nod = C.decide({cfg:cfgD, nowMin:420, wd:5, walkMin:5, rideMin:20, etas:[10], postWalkMin:null});
          const late = C.decide({cfg:cfgD, nowMin:420, wd:5, walkMin:5, rideMin:20, etas:[10], postWalkMin:100});
          const ok = C.decide({cfg:cfgD, nowMin:420, wd:5, walkMin:5, rideMin:20, etas:[10], postWalkMin:20});
          return {good:good, bad:bad, noDest:noDest, nod:nod, late:late, ok:ok};
        }""")
        assert pure["good"]["dest"]["name"] == "康盛花園第4座", pure["good"]
        assert pure["bad"]["dest"] is None, pure["bad"]
        assert pure["noDest"]["state"] == "wait" and pure["noDest"]["arriveMin"] == 450, pure["noDest"]
        assert pure["nod"]["state"] == "nodestwalk", pure["nod"]
        assert pure["late"]["state"] == "miss" and pure["late"]["reason"] == "arrive_late", pure["late"]
        assert pure["ok"]["state"] == "wait" and pure["ok"]["arriveMin"] == 470 and pure["ok"]["postWalkMin"] == 20, pure["ok"]

        # ---- form -> open destination sheet -> search ALS -> pick -> save ----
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
        item_txt = page.inner_text(".cm-place-item")
        assert "康盛花園" in item_txt and "官方地址" in item_txt, item_txt
        page.click(".cm-place-item")
        page.wait_for_selector(".sheet-mask", state="detached", timeout=4000)
        assert "康盛花園" in page.inner_text("#screen"), "picked destination should show on form"
        page.wait_for_selector(".cm-dest-picked", timeout=4000)
        page.fill("#cmDeadline", "23:59")
        page.fill("#cmBuffer", "0")
        # keep auto walking so the first leg also uses WALK_ROUTE.best
        page.click("[data-act='commuteSave']")
        page.wait_for_selector(".cm-hero", timeout=8000)
        page.wait_for_function("document.querySelector('.cm-hero') && document.querySelector('.cm-hero').innerText.indexOf('等 3 分鐘') >= 0", timeout=15000)
        cfg = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
        assert cfg and cfg["dest"] and cfg["dest"]["src"] == "als", cfg
        assert abs(cfg["dest"]["la"] - dest["la"]) < 1e-6 and abs(cfg["dest"]["lo"] - dest["lo"]) < 1e-6, cfg

        # Wait both route maps rendered from WALK_ROUTE.best (with SVG fallback even if tiles are offline)
        page.wait_for_selector("[data-leg='board'] .cm-map-live svg.cm-map-fallback", timeout=15000)
        page.wait_for_selector("[data-leg='dest'] .cm-map-live svg.cm-map-fallback", timeout=15000)
        page.wait_for_function("document.querySelector('.cm-hero').innerText.indexOf('落車行 4 分鐘') >= 0", timeout=10000)
        board_card = page.inner_text("[data-leg='board']")
        dest_card = page.inner_text("[data-leg='dest']")
        hero = page.inner_text(".cm-hero")
        body = page.inner_text("#screen")
        assert "Valhalla" in board_card and "420" in board_card, board_card
        assert "OSRM" in dest_card and "350" in dest_card and "康盛花園" in dest_card, dest_card
        assert "落車步行\n4 分" in body, body[:600]
        assert "落車行 4 分鐘" in hero and dest_card.count("4") >= 1, hero
        assert "預計" in hero and "康盛花園" in hero, hero
        assert page.locator("[data-leg='board'] .cm-map-live svg polyline").count() == 2
        assert page.locator("[data-leg='dest'] .cm-map-live svg polyline").count() == 2
        board_legend = page.inner_text("[data-leg='board'] .cm-map-legend")
        dest_legend = page.inner_text("[data-leg='dest'] .cm-map-legend")
        assert board["name"] in board_legend and "目前位置" in board_legend, board_legend
        assert alight["name"] in dest_legend and "康盛花園" in dest_legend, dest_legend
        assert state["calls"].count("valhalla") >= 1 and state["calls"].count("osrm") >= 2, state["calls"]

        # ---- reload persists destination + maps ----
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".cm-hero", timeout=15000)
        page.wait_for_selector("[data-leg='dest'] .cm-map-live svg.cm-map-fallback", timeout=15000)
        assert "康盛花園" in page.inner_text("[data-leg='dest']")

        # ---- dashboard quick-add flow (config without dest) ----
        cfg2 = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
        cfg2["dest"] = None
        page.evaluate("(c) => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg2)
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".cm-leg-cta", timeout=15000)
        page.click(".cm-leg-cta [data-act='commutePlaceOpen']")
        page.wait_for_selector("#cmPlaceQ", timeout=4000)
        page.fill("#cmPlaceQ", "康盛花園")
        page.wait_for_selector(".cm-place-item", timeout=8000)
        # Background refresh/render while the sheet is open must not break picking
        page.evaluate("document.querySelector('[data-act=commuteRefresh]').click()")
        page.wait_for_timeout(500)
        assert page.locator(".cm-place-sheet .cm-place-item").count() >= 1
        page.click(".cm-place-item")
        page.wait_for_selector(".sheet-mask", state="detached", timeout=4000)
        page.wait_for_selector("[data-leg='dest'] .cm-map-live svg.cm-map-fallback", timeout=15000)
        cfg3 = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
        assert cfg3["dest"] and cfg3["dest"]["name"].startswith("康盛花園"), cfg3

        # ---- failure is honest + retry recovers ----
        state["fail_walk"] = True
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector("[data-leg='dest'] .cm-map-state", timeout=15000)
        dest_err = page.inner_text("[data-leg='dest']")
        assert "未能取得最短步行路線" in dest_err and page.locator("[data-leg='dest'] .cm-map-live").count() == 0, dest_err
        page.wait_for_function("document.querySelector('.cm-hero') && document.querySelector('.cm-hero').innerText.indexOf('未能計算落車後步行') >= 0", timeout=10000)
        hero_err = page.inner_text(".cm-hero")
        assert "未能計算落車後步行" in hero_err, hero_err
        state["fail_walk"] = False
        page.click("[data-leg='dest'] [data-act='commuteRetryLeg']")
        page.wait_for_selector("[data-leg='dest'] .cm-map-live svg.cm-map-fallback", timeout=15000)
        assert "OSRM" in page.inner_text("[data-leg='dest']")

        assert not errors, errors
        browser.close()
    srv.shutdown()
    print("WALK ROUTE CHECK OK")


if __name__ == "__main__":
    main()
