#!/usr/bin/env python3
"""Commute coach browser test with deterministic KMB 95 fixtures.

Stop names/coordinates and official timetable offsets are read from the
embedded RNET pack in index.html (no invented names or coords).  Only ETA
minutes are synthetic, so the decision states can be asserted deterministically.
"""
import base64
import functools
import gzip
import http.server
import json
import os
import re
import threading
import time
from datetime import datetime, timezone, timedelta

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
    ids = rnet["R"][ri][4]
    stops = []
    for n, sid in enumerate(ids, 1):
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
    t = datetime.now(HK_TZ) + timedelta(minutes=mins, seconds=30)
    return t.isoformat(timespec="seconds")


def main():
    rnet, ri, stops = load_rnet95()
    offsets = rnet["T"][ri][4][0]  # Friday class index 4 (0=Mon .. 5=Sat, 6=Sun, 7=holiday)
    srv, base = start_server()
    errors = []
    dialogs = []
    eta_mins = [10, 25]

    with sync_playwright() as p:
        launch_args = {"headless": True, "args": ["--no-sandbox"]}
        if CHROMIUM:
            launch_args["executable_path"] = CHROMIUM
        browser = p.chromium.launch(**launch_args)
        ctx = browser.new_context(viewport={"width": 390, "height": 844}, locale="zh-HK",
                                  geolocation={"latitude": 22.320, "longitude": 114.250},
                                  permissions=["geolocation"], service_workers="block")
        page = ctx.new_page()
        page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))
        page.on("dialog", lambda d: (dialogs.append(d.message), d.accept()))

        def route_handler(route):
            url = route.request.url
            if url.startswith(base):
                route.continue_()
            elif "/v1/transport/kmb/route-stop/95/outbound/1" in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": [
                    {"co": "KMB", "route": "95", "bound": "O", "service_type": "1", "seq": s["seq"], "stop": s["id"]}
                    for s in stops]}, ensure_ascii=False))
            elif "/v1/transport/kmb/stop-eta/" in url:
                sid = url.rsplit("/", 1)[-1]
                seq = next((s["seq"] for s in stops if s["id"] == sid), None)
                data = []
                if seq == "1" and eta_mins:
                    for k, m in enumerate(eta_mins):
                        data.append({"co": "KMB", "route": "95", "dir": "O", "service_type": 1,
                                     "seq": 1, "eta_seq": k + 1, "eta": iso_in(m),
                                     "dest_tc": "海貴路公共運輸交匯處", "rmk_tc": ""})
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": data}, ensure_ascii=False))
            elif "/v1/transport/kmb/route/?" in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": [
                    {"route": "95", "bound": "O", "service_type": "1", "orig_tc": "佐敦（渡華路）", "dest_tc": "海貴路公共運輸交匯處"}
                ]}, ensure_ascii=False))
            elif "/v1/transport/kmb/stop" in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": [
                    {"stop": s["id"], "name_tc": s["name"], "name_en": "", "lat": str(s["la"]), "long": str(s["lo"])}
                    for s in stops]}, ensure_ascii=False))
            else:
                route.abort()

        page.route("**/*", route_handler)
        page.goto(base + "/index.html", wait_until="domcontentloaded")
        page.wait_for_selector(".head", timeout=20000)
        page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
        # Wait for static KMB data to be ready.
        page.wait_for_timeout(800)
        page.wait_for_timeout(300)

        # --- pure function assertions ---
        res = page.evaluate("""() => {
          const C = window.NextBusCommute;
          const cfg = {deadline:'09:00', days:[5], bufferMin:0, walkMode:'manual', walkMin:5};
          const k = (inp) => C.decide(Object.assign({cfg, nowMin:420, wd:5, walkMin:5, rideMin:20, etas:[10,30]}, inp));
          return {
            go: k({etas:[7]}),
            wait: k({etas:[10]}),
            tight: k({etas:[6]}),
            tooSoon: k({etas:[3]}),
            arriveLate: k({etas:[110]}),
            off: k({wd:6}),
            noeta: k({etas:[]}),
            nowalk: k({walkMin:null}),
            notime: k({rideMin:null}),
            past: k({nowMin:600}),
            buffer: k({cfg:Object.assign({}, cfg, {bufferMin:4}), etas:[10]}),
            earlier: k({etas:[3,10]}),
            crossMid: C.decide({cfg:Object.assign({}, cfg, {deadline:'00:10'}), nowMin:1410, wd:5, walkMin:5, rideMin:20, etas:[10]}),
            parse: C.parse({v:1, routeKey:'KMB.95', bound:'O', boardStop:'KMB|a', alightStop:'KMB|b', deadline:'09:00', days:[5], bufferMin:99})
          };
        }""")
        assert res["go"]["state"] == "go", res["go"]
        assert res["wait"]["state"] == "wait" and res["wait"]["waitMin"] == 3, res["wait"]
        assert res["tight"]["state"] == "tight", res["tight"]
        assert res["tooSoon"]["state"] == "miss" and res["tooSoon"]["reason"] == "too_soon", res["tooSoon"]
        assert res["arriveLate"]["state"] == "miss" and res["arriveLate"]["reason"] == "arrive_late", res["arriveLate"]
        assert res["off"]["state"] == "off", res["off"]
        assert res["noeta"]["state"] == "noeta", res["noeta"]
        assert res["nowalk"]["state"] == "nowalk", res["nowalk"]
        assert res["notime"]["state"] == "notime", res["notime"]
        assert res["past"]["state"] == "miss" and res["past"]["reason"] == "past_deadline", res["past"]
        assert res["buffer"]["state"] == "tight", res["buffer"]
        assert res["earlier"]["state"] == "wait" and res["earlier"]["waitMin"] == 3 and res["earlier"]["earlierEtaMin"] == 3, res["earlier"]
        assert res["crossMid"]["state"] == "wait", res["crossMid"]
        assert res["parse"]["bufferMin"] == 30, res["parse"]

        # --- empty state -> form ---
        page.evaluate("location.hash='#/commute'")
        page.wait_for_selector(".cm-headline:has-text('出門前，一眼決定幾點走。')", timeout=5000)
        page.evaluate("location.hash='#/commute?r=KMB.95&b=O'")
        page.wait_for_selector("#cmBoard", timeout=8000)
        page.wait_for_function("document.querySelectorAll('#cmBoard option').length >= 3", timeout=8000)
        opts = page.locator("#cmBoard option").all_inner_texts()
        assert opts[1].strip().endswith(stops[0]["name"]), (opts[:2], stops[0])
        page.select_option("#cmBoard", "KMB|" + stops[0]["id"])
        page.wait_for_timeout(120)
        # Auto walk mode computes a walking estimate from the geolocation fixture
        page.wait_for_function("document.querySelector('.cm-inline') && document.querySelector('.cm-inline').innerText.indexOf('分鐘') >= 0", timeout=8000)
        page.select_option("#cmAlight", "KMB|" + stops[2]["id"])
        page.fill("#cmDeadline", "23:59")
        # manual walk 5 minutes
        page.click("[data-act='commuteWalkMode'][data-mode='manual']")
        page.wait_for_selector("#cmWalkMin", timeout=3000)
        page.fill("#cmWalkMin", "5")
        page.fill("#cmBuffer", "0")
        page.click("[data-act='commuteSave']")
        page.wait_for_selector(".cm-hero", timeout=8000)
        cfg = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
        assert cfg["routeKey"] == "KMB.95" and cfg["boardStop"] == "KMB|" + stops[0]["id"] and cfg["alightStop"] == "KMB|" + stops[2]["id"], cfg
        assert cfg["walkMode"] == "manual" and cfg["walkMin"] == 5 and cfg["bufferMin"] == 0, cfg
        # Wait for ride lookup (official timetable offset 0 -> offsets[2], rounded)
        expected_ride = round(offsets[2] - offsets[0])
        page.wait_for_function("document.querySelector('.cm-hero') && document.querySelector('.cm-hero').innerText.indexOf('等 3 分鐘') >= 0", timeout=10000)
        hero = page.inner_text(".cm-hero")
        assert "等 3 分鐘" in hero, hero
        body = page.inner_text("#screen")
        assert ("行車\n%d 分" % expected_ride) in body, (expected_ride, body[:500])
        assert "KMB 95" in body or "95" in body
        # Verify ride lookup value directly against embedded RNET (stops from fixture/RNET)
        stops_js = [{"key": "KMB|" + s["id"], "name": s["name"], "la": s["la"], "lo": s["lo"]} for s in stops]
        rl = page.evaluate("""(stops) => {
          const cfg = JSON.parse(localStorage.getItem('bt.commute'));
          return window.NextBusCommute.rideLookup(cfg.routeKey, cfg.bound, cfg.boardStop, cfg.alightStop, stops, 4);
        }""", stops_js)
        assert rl and rl["min"] == expected_ride, (rl, expected_ride)

        # persistence after reload
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".cm-hero", timeout=15000)
        page.wait_for_function("document.querySelector('.cm-hero').innerText.indexOf('等 3 分鐘') >= 0", timeout=15000)

        # ETA change -> tight then miss (the page refreshes every 20s; call refresh action)
        eta_mins[:] = [6]
        page.click("[data-act='commuteRefresh']")
        page.wait_for_function("document.querySelector('.cm-hero').innerText.indexOf('偏緊') >= 0", timeout=10000)
        eta_mins[:] = [3]
        page.click("[data-act='commuteRefresh']")
        page.wait_for_function("document.querySelector('.cm-hero').innerText.indexOf('趕唔上') >= 0", timeout=10000)

        # --- backup includes bt.commute ---
        page.evaluate("location.hash='#/settings'")
        page.wait_for_selector("[data-act='exportBackup']")
        with page.expect_download() as dl:
            page.click("[data-act='exportBackup']")
        payload = json.loads(open(dl.value.path(), encoding="utf-8").read())
        assert payload["data"].get("bt.commute", {}).get("routeKey") == "KMB.95", payload["data"].keys()

        # --- sheet back-button / Escape handling ---
        page.evaluate("localStorage.removeItem('bt.commute')")
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".topbar, .head", timeout=15000)
        page.wait_for_timeout(500)
        page.evaluate("location.hash='#/saved'")
        page.wait_for_selector(".commute-card", timeout=5000)
        page.click(".commute-card")
        page.wait_for_selector(".commute-sheet", timeout=3000)
        sheet_txt = page.inner_text(".commute-sheet")
        for text in ("NEXT BUS PRO", "我的通勤", "內測免費", "出門教練", "開始設定", "知道了"):
            assert text in sheet_txt, text
        assert "準備中" not in page.inner_text(".cs-main") if page.locator(".cs-main").count() else True
        page.go_back()
        page.wait_for_selector(".sheet-mask", state="detached", timeout=3000)
        assert page.evaluate("location.hash").startswith("#/saved"), page.evaluate("location.hash")
        # Escape closes too
        page.click(".commute-card")
        page.wait_for_selector(".commute-sheet", timeout=3000)
        page.keyboard.press("Escape")
        page.wait_for_selector(".sheet-mask", state="detached", timeout=3000)
        # CTA starts form
        page.click(".commute-card")
        page.wait_for_selector(".commute-sheet", timeout=3000)
        page.click(".commute-sheet [data-act='commuteStart']")
        page.wait_for_selector(".cm-headline:has-text('出門前，一眼決定幾點走。')", timeout=5000)
        assert page.evaluate("location.hash").startswith("#/commute"), page.evaluate("location.hash")
        # One back press must return to 我的 (sheet token entry was cleaned up)
        page.go_back()
        page.wait_for_selector(".commute-card", timeout=5000)
        assert page.evaluate("location.hash").startswith("#/saved"), page.evaluate("location.hash")

        # --- clear all local data removes bt.commute ---
        page.evaluate("localStorage.setItem('bt.commute', JSON.stringify({v:1,routeKey:'KMB.95',bound:'O',boardStop:'KMB|a',alightStop:'KMB|b',deadline:'09:00',days:[5],walkMode:'manual',walkMin:5,bufferMin:0,savedAt:1}))")
        page.evaluate("location.hash='#/settings'")
        page.wait_for_selector("[data-act='clearLocal']")
        page.click("[data-act='clearLocal']")
        page.wait_for_timeout(1000)
        alive = page.evaluate("localStorage.getItem('bt.commute')")
        assert alive is None, alive
        assert not errors, errors
        print("COMMUTE CHECK OK")

        ctx.close()
        browser.close()
    srv.shutdown()


if __name__ == "__main__":
    main()