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
    jt_mock = {"fail": False, "sec": 780}
    now_hk = datetime.now(HK_TZ)
    js_wd = (now_hk.weekday() + 1) % 7  # JS getDay: 0=Sunday, 6=Saturday
    test_deadline = (now_hk + timedelta(minutes=60)).strftime("%H:%M")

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
            elif "search.kmb.hk" in url and "action=getjtbyfromtostop" in url:
                # Official KMB journey time fixture: 780s = 13 min (old RNET distance estimate is 4 min).
                assert "route=95" in url and "bound=1" in url and "serviceType=1" in url, url
                assert "seq1=1" in url and "seq2=3" in url, url
                if jt_mock["fail"]:
                    route.abort()
                else:
                    route.fulfill(status=200, content_type="application/json",
                                  headers={"Access-Control-Allow-Origin": "*"},
                                  body=json.dumps({"data": {"Journey_time": str(jt_mock["sec"])}, "result": True}))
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
            atDeadline: k({nowMin:540}),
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
        assert res["past"]["state"] == "working" and res["past"]["headline"] == "上班中", res["past"]
        assert res["atDeadline"]["state"] == "working", res["atDeadline"]
        assert res["buffer"]["state"] == "tight", res["buffer"]
        assert res["earlier"]["state"] == "wait" and res["earlier"]["waitMin"] == 3 and res["earlier"]["earlierEtaMin"] == 3, res["earlier"]
        assert res["crossMid"]["state"] == "wait", res["crossMid"]
        assert res["parse"]["bufferMin"] == 30, res["parse"]

        # --- pure assertions: v2.12.6 working / return-first / rest phases ---
        phase = page.evaluate("""() => {
          const C = window.NextBusCommute;
          const base = {deadline:'09:00', offWork:'18:00', days:[5], bufferMin:0, walkMode:'manual', walkMin:5,
            ret:{routeKey:'KMB.95', bound:'O', boardStop:'KMB|b', walkMin:4}};
          const k = (inp) => C.decide(Object.assign({cfg:base, nowMin:1080, wd:5, walkMin:5, rideMin:20, etas:[],
            retEtas:null, retWalkMin:4, firstReturnAbs:null}, inp));
          const parsed = C.parse({v:1, routeKey:'KMB.95', bound:'O', boardStop:'KMB|a', alightStop:'KMB|b',
            deadline:'09:00', offWork:'18:00', ret:{routeKey:'KMB.95', bound:'I', boardStop:'KMB|c', walkMin:6},
            days:[5], walkMode:'manual', walkMin:5, bufferMin:0});
          return {
            beforeDeadline: k({nowMin:500, etas:[10]}),
            workingAt: k({nowMin:540}),
            workingMid: k({nowMin:600}),
            retLoading: k({nowMin:1080, retEtas:null}),
            retFirst: k({nowMin:1080, retEtas:[10,30]}),
            retSkipEarly: k({nowMin:1080, retEtas:[2,10]}),
            retSameMinute: k({nowMin:1090, retEtas:[5], firstReturnAbs:1090}),
            restPassed: k({nowMin:1091, retEtas:[10,30], firstReturnAbs:1090}),
            restNoBus: k({nowMin:1080, retEtas:[]}),
            restLate: k({nowMin:1200, retEtas:[5]}),
            restNoCfg: C.decide(Object.assign({cfg:Object.assign({}, base, {ret:null}), nowMin:1080, wd:5, walkMin:5, rideMin:20, etas:[], retEtas:[], retWalkMin:0, firstReturnAbs:null})),
            offDay: k({wd:6, nowMin:600}),
            badOffBeforeDeadline: C.decide(Object.assign({cfg:Object.assign({}, base, {offWork:'08:00'}), nowMin:540, wd:5, walkMin:5, rideMin:20, etas:[]})),
            parsed: parsed
          };
        }""")
        assert phase["beforeDeadline"]["state"] == "wait" and phase["beforeDeadline"]["waitMin"] == 3, phase["beforeDeadline"]
        assert phase["workingAt"]["state"] == "working" and phase["workingAt"]["headline"] == "上班中", phase["workingAt"]
        assert phase["workingMid"]["state"] == "working", phase["workingMid"]
        assert phase["retLoading"]["state"] == "retloading", phase["retLoading"]
        assert phase["retFirst"]["state"] == "return" and phase["retFirst"]["retFirstAbs"] == 1090 and phase["retFirst"]["retWaitMin"] == 10, phase["retFirst"]
        assert phase["retSkipEarly"]["state"] == "return" and phase["retSkipEarly"]["retFirstAbs"] == 1090, phase["retSkipEarly"]
        assert phase["retSameMinute"]["state"] == "return" and phase["retSameMinute"]["retWaitMin"] == 0, phase["retSameMinute"]
        assert phase["restPassed"]["state"] == "rest" and phase["restPassed"]["headline"] == "休息中" and phase["restPassed"]["reason"] == "ret_passed", phase["restPassed"]
        assert phase["restNoBus"]["state"] == "rest" and phase["restNoBus"]["reason"] == "ret_none", phase["restNoBus"]
        assert phase["restLate"]["state"] == "rest" and phase["restLate"]["reason"] == "ret_late", phase["restLate"]
        assert phase["restNoCfg"]["state"] == "rest" and phase["restNoCfg"]["reason"] == "ret_nocfg", phase["restNoCfg"]
        assert phase["offDay"]["state"] == "off", phase["offDay"]
        assert phase["badOffBeforeDeadline"]["state"] == "working", phase["badOffBeforeDeadline"]
        assert phase["parsed"]["offWork"] == "18:00" and phase["parsed"]["ret"]["routeKey"] == "KMB.95" and phase["parsed"]["ret"]["bound"] == "I" and phase["parsed"]["ret"]["walkMin"] == 6, phase["parsed"]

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
        page.fill("#cmDeadline", test_deadline)
        # Ensure today is an active commute day (default is Mon-Fri; tests may run on weekends).
        if page.locator(".cm-day.on[data-d='%d']" % js_wd).count() == 0:
            page.click("[data-act='commuteDay'][data-d='%d']" % js_wd)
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
        # Wait for official KMB journey time (fixture 780s -> 13 min; RNET distance estimate is 4 min).
        estimate_ride = round(offsets[2] - offsets[0])
        expected_ride = round(780 / 60)
        assert expected_ride != estimate_ride, (expected_ride, estimate_ride)
        page.wait_for_function("document.querySelector('.cm-hero') && document.querySelector('.cm-hero').innerText.indexOf('等 3 分鐘') >= 0", timeout=10000)
        hero = page.inner_text(".cm-hero")
        assert "等 3 分鐘" in hero, hero
        body = page.inner_text("#screen")
        assert ("行車\n%d 分" % expected_ride) in body, (expected_ride, body[:500])
        assert "官方行車時間" in body, body[:500]
        assert "KMB 95" in body or "95" in body
        # Legacy RNET distance lookup stays available as a helper, but dashboard must not use its estimate.
        stops_js = [{"key": "KMB|" + s["id"], "name": s["name"], "la": s["la"], "lo": s["lo"]} for s in stops]
        rl = page.evaluate("""(stops) => {
          const cfg = JSON.parse(localStorage.getItem('bt.commute'));
          return window.NextBusCommute.rideLookup(cfg.routeKey, cfg.bound, cfg.boardStop, cfg.alightStop, stops, 4);
        }""", stops_js)
        assert rl and rl["min"] == estimate_ride, (rl, estimate_ride)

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

        # --- official API failure: must show error, never fall back to distance estimate ---
        jt_mock["fail"] = True
        page.evaluate("location.hash='#/commute'")
        page.evaluate("localStorage.removeItem('bt.jtTime.v1')")
        fail_cfg = {"v": 1, "routeKey": "KMB.95", "bound": "O",
                    "boardStop": "KMB|" + stops[0]["id"], "alightStop": "KMB|" + stops[2]["id"],
                    "deadline": test_deadline, "days": [0, 1, 2, 3, 4, 5, 6],
                    "walkMode": "manual", "walkMin": 5, "bufferMin": 0, "dest": None, "savedAt": 1}
        page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", fail_cfg)
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".cm-hero", timeout=15000)
        page.wait_for_function("document.querySelector('#screen').innerText.indexOf('官方行車時間讀取失敗') >= 0", timeout=10000)
        page.wait_for_function("document.querySelector('.cm-hero').innerText.indexOf('未有官方行車時間') >= 0", timeout=10000)
        fail_body = page.inner_text("#screen")
        assert "行車\n—" in fail_body, fail_body[:600]
        assert ("行車\n%d 分" % estimate_ride) not in fail_body, fail_body[:600]
        assert "官方行車時間讀取失敗" in fail_body, fail_body[:600]
        assert "未有官方行車時間" in page.inner_text(".cm-hero"), page.inner_text(".cm-hero")
        jt_mock["fail"] = False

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