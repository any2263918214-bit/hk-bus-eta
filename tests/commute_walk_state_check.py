#!/usr/bin/env python3
"""Commute board-leg walk route state machine checks (v2.11.3).

Regression target: the board leg used to sit on "正在比對最短可行走路線…"
forever because
  (a) a failed attempt had no backoff, so every render restarted it;
  (b) the in-flight guard was shorter than the compute budget;
  (c) nothing was painted from the last good route on a cold start.

Assertions:
  1  baseline: both legs reach ok
  2  cold start paints the cached board route with walking APIs blocked
  3  failure shows the honest error, and auto renders do NOT restart it (backoff)
  4  a hanging request turns into an error instead of an endless spinner
"""
import json
import os
import sys
import time

from playwright.sync_api import sync_playwright

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import map_live_check as M  # noqa: E402

import functools
import http.server
import threading

GATE = {"walk": "ok", "hits": 0}


def start_slow_server():
    """Serves the static site and a /slow endpoint that answers after ?ms=."""
    class H(http.server.SimpleHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_GET(self):
            if self.path.startswith("/slow"):
                import urllib.parse as up
                q = up.parse_qs(up.urlparse(self.path).query)
                ms = min(20000, int(q.get("ms", ["3000"])[0])) / 1000.0
                body = q.get("body", ["osrm"])[0]
                time.sleep(ms)
                if body == "valhalla":
                    pts = [(22.3229, 114.2492), (22.3220, 114.2500), (22.3181, 114.2543)]
                    payload = {"trip": {"status": 0, "summary": {"length": 0.42, "time": 310},
                               "legs": [{"shape": M.enc_poly6(pts),
                                         "maneuvers": [{"street_names": ["翠琳路"], "length": 0.42}]}]}}
                else:
                    payload = {"code": "Ok", "routes": [{
                        "distance": 430, "duration": 330,
                        "geometry": {"type": "LineString",
                                     "coordinates": [[114.2492, 22.3229], [114.2500, 22.3220], [114.2543, 22.3181]]},
                        "legs": [{"steps": [{"name": "翠琳路", "distance": 120, "maneuver": {"type": "turn"}}]}]}]}
                raw = json.dumps(payload).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)
                return
            super().do_GET()

    handler = functools.partial(H, directory=M.ROOT)
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, "http://127.0.0.1:%d" % srv.server_address[1]


SLOW = ""


def main():
    global SLOW
    rnet, ri, stops = M.load_rnet95()
    board, alight, dest = stops[0], stops[2], stops[5]
    start_lat, start_lon = board["la"] + 0.0011, board["lo"] + 0.0009
    srv, base = M.start_server()
    srv2, SLOW = start_slow_server()
    errors = []

    with sync_playwright() as p:
        args = {"headless": True, "args": ["--no-sandbox"]}
        if M.CHROMIUM:
            args["executable_path"] = M.CHROMIUM
        browser = p.chromium.launch(**args)
        ctx = browser.new_context(viewport={"width": 390, "height": 844}, locale="zh-HK",
                                  geolocation={"latitude": start_lat, "longitude": start_lon},
                                  permissions=["geolocation"], service_workers="block")
        page = ctx.new_page()
        page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))

        def walk(route, kind):
            GATE["hits"] += 1
            g = GATE["walk"]
            if g == "abort":
                route.abort()
                return True
            if g == "hang":
                return True          # never answer: the request stalls
            if g == "hanggov" and kind == "gov":
                return True          # pedestrian tiles stall: only OSRM/Valhalla answer
            if kind == "osrm":
                coords = route.request.url.split("/route/v1/foot/", 1)[1].split("?", 1)[0]
                a, b = coords.split(";")
                alo, ala = [float(x) for x in a.split(",")]
                blo, bla = [float(x) for x in b.split(",")]
                route.fulfill(status=200, content_type="application/json", body=json.dumps({
                    "code": "Ok", "routes": [{
                        "distance": 430, "duration": 330,
                        "geometry": {"type": "LineString",
                                     "coordinates": [[alo, ala], [(alo + blo) / 2, (ala + bla) / 2], [blo, bla]]},
                        "legs": [{"steps": [{"name": "翠琳路", "distance": 120, "maneuver": {"type": "turn"}}]}]}]}))
                return True
            if kind == "valhalla":
                raw = __import__("urllib.parse", fromlist=["unquote"]).unquote(route.request.url.split("json=", 1)[1])
                req = json.loads(raw)
                a, b = req["locations"]
                pts = [(a["lat"], a["lon"]), ((a["lat"] + b["lat"]) / 2, (a["lon"] + b["lon"]) / 2 + 0.0001),
                       (b["lat"], b["lon"])]
                route.fulfill(status=200, content_type="application/json", body=json.dumps({
                    "trip": {"status": 0, "summary": {"length": 0.41, "time": 300},
                             "legs": [{"shape": M.enc_poly6(pts),
                                       "maneuvers": [{"street_names": ["翠琳路"], "length": 0.41}]}]}}))
                return True
            return False

        def handler(route):
            url = route.request.url
            if url.startswith(base):
                if "/ped-tiles/" in url:
                    if walk(route, "gov"):
                        return
                route.continue_()
                return
            if "styles/liberty" in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps(M.MIN_STYLE))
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
                    data.append({"co": "KMB", "route": "95", "dir": "O", "service_type": 1, "seq": 1,
                                 "eta_seq": 1, "eta": M.iso_in(9), "dest_tc": "海貴路公共運輸交匯處", "rmk_tc": ""})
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
                route.fulfill(status=200, content_type="application/xml; charset=utf-8", body=M.als_xml(dest))
                return
            if "routing.openstreetmap.de/routed-foot/route/v1/foot/" in url:
                if walk(route, "osrm"):
                    return
            if "valhalla1.openstreetmap.de/route" in url:
                if walk(route, "valhalla"):
                    return
            route.abort()

        page.route("**/*", handler)
        page.goto(base + "/index.html", wait_until="domcontentloaded")
        page.wait_for_selector(".head", timeout=20000)
        page.wait_for_function("window.NextBusCommute", timeout=15000)

        # ---- setup like a user ----
        page.evaluate("location.hash='#/commute?r=KMB.95&b=O'")
        page.wait_for_selector("#cmBoard", timeout=10000)
        page.wait_for_function("document.querySelectorAll('#cmBoard option').length>=5", timeout=10000)
        page.select_option("#cmBoard", "KMB|" + board["id"])
        page.wait_for_timeout(250)
        page.select_option("#cmAlight", "KMB|" + alight["id"])
        page.wait_for_selector(".cm-dest-add", timeout=5000)
        page.click(".cm-dest-add")
        page.wait_for_selector("#cmPlaceQ", timeout=5000)
        page.fill("#cmPlaceQ", "康盛花園")
        page.wait_for_selector(".cm-place-item", timeout=8000)
        page.click(".cm-place-item")
        page.wait_for_selector(".sheet-mask", state="detached", timeout=5000)
        page.fill("#cmDeadline", "23:59")
        page.fill("#cmBuffer", "0")
        page.click("[data-act='commuteSave']")
        page.wait_for_selector(".cm-hero", timeout=10000)

        def wait_status(leg, want, timeout=20.0):
            end = time.time() + timeout
            last = None
            while time.time() < end:
                last = page.evaluate("(l)=>__cmDebug.legStatus(l)", leg)
                if last and last.split("+")[0] == want:
                    return last
                page.wait_for_timeout(150)
            raise AssertionError("leg %s expected %s, got %s" % (leg, want, last))

        # ---- 1. baseline ----
        wait_status("board", "ok")
        wait_status("dest", "ok")
        assert page.evaluate("!!localStorage.getItem('bt.cmWalk.v1')") is True, "board route not cached"
        print("1 ok: baseline both legs ok, board route cached")

        # ---- 2. cold start paints cache even when walking APIs are dead ----
        GATE["walk"] = "abort"
        hits0 = GATE["hits"]
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".cm-hero", timeout=15000)
        st = wait_status("board", "ok", timeout=4.0)
        txt = page.inner_text("[data-leg='board']")
        assert "正在比對" not in txt, txt[:160]
        assert page.evaluate("__cmDebug.ready('board')") is True, "cached route did not mount a map"
        print("2 ok: cached board route painted instantly (%s), walk hits since reload=%d" % (st, GATE["hits"] - hits0))

        # ---- 3. failure is honest and does not restart on every render ----
        page.evaluate("localStorage.removeItem('bt.cmWalk.v1')")
        ctx.set_geolocation({"latitude": start_lat + 0.0012, "longitude": start_lon + 0.0012})
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".cm-hero", timeout=15000)
        wait_status("board", "err", timeout=25.0)
        assert "未能取得最短步行路線" in page.inner_text("[data-leg='board']"), "no honest error shown"
        seen = []
        for _ in range(6):
            page.evaluate("location.hash='#/nearby'")
            page.wait_for_timeout(120)
            page.evaluate("location.hash='#/commute'")
            page.wait_for_timeout(260)
            seen.append(page.evaluate("__cmDebug.legStatus('board')"))
        assert all(s and not s.startswith("loading") for s in seen), seen
        print("3 ok: err stays err across 6 renders (backoff), statuses=%s" % sorted(set(seen)))

        # ---- 4. hanging request degrades to error, never an endless spinner ----
        GATE["walk"] = "hang"
        page.click("[data-act='commuteRetryLeg'][data-leg='board']")
        page.wait_for_timeout(2500)
        mid = page.evaluate("__cmDebug.legStatus('board')")
        assert mid == "loading", mid
        wait_status("board", "err", timeout=16.0)
        txt = page.inner_text("[data-leg='board']")
        assert "正在比對" not in txt, txt[:160]
        assert page.locator("[data-act='commuteRetryLeg'][data-leg='board']").count() == 1
        print("4 ok: hang -> loading then honest err with retry button")

        # ---- 5. an 7.8 s slow answer must land ok without flashing an error ----
        GATE["walk"] = "ok"
        page.add_init_script("window.__cmWalkDelay=7800")
        page.evaluate("localStorage.removeItem('bt.cmWalk.v1')")
        ctx.set_geolocation({"latitude": start_lat + 0.0018, "longitude": start_lon + 0.0016})
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".cm-hero", timeout=15000)
        seen, end = [], time.time() + 15
        while time.time() < end:
            st = page.evaluate("__cmDebug.legStatus('board')")
            if st:
                seen.append(st.split("+")[0])
            if st and st.split("+")[0] == "ok":
                break
            page.wait_for_timeout(100)
        assert seen and seen[-1] == "ok", seen[-6:]
        assert "err" not in seen, seen
        print("5 ok: 7.8s slow answer -> ok with no error flash")

        # ---- 6. progressive first paint: OSRM answers while pedestrian tiles stall ----
        GATE["walk"] = "hanggov"
        page.add_init_script("window.__cmWalkDelay=0")
        page.evaluate("localStorage.removeItem('bt.cmWalk.v1')")
        ctx.set_geolocation({"latitude": start_lat + 0.0022, "longitude": start_lon + 0.0020})
        t0 = time.time()
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".cm-hero", timeout=15000)
        first = wait_status("board", "ok", timeout=4.0)
        dt = time.time() - t0
        assert dt < 3.5, dt
        assert page.evaluate("__cmDebug.ready('board')") is True
        print("6 ok: first walk route painted in %.1fs while gov tiles stalled" % dt)

        assert not errors, errors
        page.screenshot(path="/tmp/cm_walk_state.png")
        browser.close()
    srv.shutdown()
    srv2.shutdown()
    print("ALL PASS")


if __name__ == "__main__":
    main()