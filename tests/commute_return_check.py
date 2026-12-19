#!/usr/bin/env python3
"""v2.12.6 出門教練：上班中／下班第一班／休息中 同通用返程設定 browser test.

Uses a fixed Hong Kong clock (Friday 2026-12-18) and KMB 95 stop fixtures read
from the embedded RNET pack. Return route is independently configured on the
route detail page (+ 返程), not derived from the outbound route.
"""
import functools
import http.server
import json
import os
import threading
from datetime import datetime, timezone, timedelta

from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
CHROMIUM = os.environ.get("CHROMIUM_PATH") or ("/usr/local/bin/chromium" if os.path.exists("/usr/local/bin/chromium") else None)
HK_TZ = timezone(timedelta(hours=8))
H = 3600 * 1000


def load_rnet95():
    import base64, gzip, re
    html = open(os.path.join(ROOT, "index.html"), encoding="utf-8").read()
    m = re.search(r'const __PACK="([^"]+)"', html)
    pack = json.loads(gzip.decompress(base64.b64decode(m.group(1))).decode("utf-8"))
    rnet = pack["RNET"]
    ri = next(i for i, r in enumerate(rnet["R"]) if r[0] == "KMB" and r[1] == "95" and r[2] == "1")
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


def main():
    rnet, ri, stops = load_rnet95()
    srv, base = start_server()
    mock_now = {"ms": int(datetime(2026, 12, 18, 8, 0, tzinfo=HK_TZ).timestamp() * 1000)}
    eta_state = {"morning": [10, 25], "return": [10, 30]}
    errors = []

    def iso_rel(mins):
        t = datetime.fromtimestamp(mock_now["ms"] / 1000.0, HK_TZ) + timedelta(minutes=mins, seconds=30)
        return t.isoformat(timespec="seconds")

    def set_time(h, m):
        t = datetime(2026, 12, 18, h, m, tzinfo=HK_TZ)
        mock_now["ms"] = int(t.timestamp() * 1000)

    with sync_playwright() as p:
        args = {"headless": True, "args": ["--no-sandbox"]}
        if CHROMIUM:
            args["executable_path"] = CHROMIUM
        browser = p.chromium.launch(**args)
        ctx = browser.new_context(viewport={"width": 390, "height": 844}, locale="zh-HK", service_workers="block")
        page = ctx.new_page()
        page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))
        page.on("dialog", lambda d: d.accept())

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
                if seq == stops[0]["seq"]:
                    for k, m in enumerate(eta_state["morning"]):
                        data.append({"co": "KMB", "route": "95", "dir": "O", "service_type": 1,
                                     "seq": 1, "eta_seq": k + 1, "eta": iso_rel(m),
                                     "dest_tc": "海貴路公共運輸交匯處", "rmk_tc": ""})
                elif seq == stops[2]["seq"]:
                    for k, m in enumerate(eta_state["return"]):
                        data.append({"co": "KMB", "route": "95", "dir": "O", "service_type": 1,
                                     "seq": 3, "eta_seq": k + 1, "eta": iso_rel(m),
                                     "dest_tc": "海貴路公共運輸交匯處", "rmk_tc": ""})
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": data}, ensure_ascii=False))
            elif "search.kmb.hk" in url and "action=getjtbyfromtostop" in url:
                route.fulfill(status=200, content_type="application/json",
                              headers={"Access-Control-Allow-Origin": "*"},
                              body=json.dumps({"data": {"Journey_time": "780"}, "result": True}))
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
        page.add_init_script("window.__fixedNow = %d; Date.now = function(){ return window.__fixedNow; };" % mock_now["ms"])
        page.goto(base + "/index.html", wait_until="domcontentloaded")
        page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
        page.wait_for_timeout(900)

        cfg = {"v": 1, "routeKey": "KMB.95", "bound": "O",
               "boardStop": "KMB|" + stops[0]["id"], "alightStop": "KMB|" + stops[2]["id"],
               "deadline": "09:00", "offWork": "", "ret": None, "days": [5],
               "walkMode": "manual", "walkMin": 5, "bufferMin": 0, "dest": None, "savedAt": 1}
        page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
        page.reload(wait_until="domcontentloaded")
        page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
        page.wait_for_timeout(500)
        page.evaluate("location.hash='#/commute?edit=1&part=pm'")
        page.wait_for_selector("#cmOffWork", timeout=8000)
        assert page.locator("#cmDeadline").count() == 0, "下班設定頁不應混入上班欄位"
        assert page.locator("[data-act='commuteRetPickStart']").count() >= 1

        # --- 1) configure off-work time + an explicit independent return route via route detail ---
        page.fill("#cmOffWork", "18:00")
        page.locator("#cmOffWork").blur()
        page.wait_for_selector("[data-act='commuteRetPickStart']", timeout=5000)
        page.click("[data-act='commuteRetPickStart']")
        page.wait_for_timeout(300)
        ret_stop_key = "KMB|" + stops[2]["id"]
        page.evaluate("u => { location.hash = u; }", "#/route/KMB.95?b=O&s=" + ret_stop_key)
        page.wait_for_selector("[data-act='commuteAdd']", timeout=10000)
        assert "+ 返程" in page.inner_text("[data-act='commuteAdd']"), page.inner_text("[data-act='commuteAdd']")
        page.click("[data-act='commuteAdd']")
        page.wait_for_function("location.hash.indexOf('/commute?edit=1&part=pm') > -1", timeout=8000)
        page.wait_for_selector("#cmRetBoard", timeout=10000)
        assert page.locator("#cmDeadline").count() == 0, "由返程路線返回後仍應是獨立下班設定頁"
        assert page.eval_on_selector("#cmRetBoard", "el => el.value") == ret_stop_key
        page.fill("#cmRetWalk", "4")
        page.click("[data-act='commuteSave']")
        page.wait_for_selector(".cm-hero", timeout=8000)
        saved = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
        assert saved["deadline"] == "09:00", saved
        assert saved["offWork"] == "18:00", saved
        assert saved["ret"] and saved["ret"]["routeKey"] == "KMB.95" and saved["ret"]["bound"] == "O", saved
        assert saved["ret"]["boardStop"] == ret_stop_key and saved["ret"]["walkMin"] == 4, saved
        snap = page.evaluate("window.NextBusCommute.snapshot()")
        assert snap and snap["offWork"] == "18:00" and snap["retRouteKey"] == "KMB.95", snap
        assert snap["retBoardStopId"] == stops[2]["id"] and snap["retWalkMin"] == 4, snap

        # --- 2) Friday 08:00 → normal morning coach ---
        page.wait_for_function("document.querySelector('.cm-hero').innerText.indexOf('等 3 分鐘') >= 0", timeout=12000)

        # --- 3) Friday 09:00 → 上班中 ---
        set_time(9, 0)
        page.evaluate("ms => { window.__fixedNow = ms; }", mock_now["ms"])
        page.locator("[data-act='commuteRefresh']").first.click()
        page.wait_for_function("document.querySelector('.cm-hero').innerText.indexOf('上班中') >= 0", timeout=10000)
        hero = page.inner_text(".cm-hero")
        assert "已到返工／返學時間 09:00" in hero, hero
        assert "等 3 分鐘" not in hero, hero

        # --- 4) Friday 18:00 → 下班第一班 (return stop ETA 10 min; walk 4 min; 18:10 is first catchable) ---
        set_time(18, 0)
        page.evaluate("ms => { window.__fixedNow = ms; }", mock_now["ms"])
        page.locator("[data-act='commuteRefresh']").first.click()
        page.wait_for_function("document.querySelector('.cm-hero').innerText.indexOf('下班第一班') >= 0", timeout=12000)
        hero = page.inner_text(".cm-hero")
        assert "18:10 到站" in hero and "仲有 10 分鐘" in hero, hero
        body = page.inner_text("#screen")
        assert "下班第一班" in body and "4 分鐘到" in body, body[:700]
        rf = page.evaluate("JSON.parse(localStorage.getItem('bt.commuteRetFirst.v1') || 'null')")
        assert rf and rf["abs"] == 18 * 60 + 10, rf

        # --- 5) Friday 18:11 → first return bus has passed → 休息中, never show next bus as first ---
        set_time(18, 11)
        page.evaluate("ms => { window.__fixedNow = ms; }", mock_now["ms"])
        eta_state["return"] = [10, 20]
        page.locator("[data-act='commuteRefresh']").first.click()
        page.wait_for_function("document.querySelector('.cm-hero').innerText.indexOf('休息中') >= 0", timeout=12000)
        hero = page.inner_text(".cm-hero")
        assert "下班第一班已過" in hero, hero
        assert "下班第一班 18:21" not in hero, hero

        # --- 6) Cold start late (19:30) with no persisted first bus → rest, not mislabel next bus ---
        page.evaluate("localStorage.removeItem('bt.commuteRetFirst.v1')")
        set_time(19, 30)
        page.evaluate("ms => { window.__fixedNow = ms; }", mock_now["ms"])
        eta_state["return"] = [5, 20]
        page.locator("[data-act='commuteRefresh']").first.click()
        page.wait_for_function("document.querySelector('.cm-hero').innerText.indexOf('休息中') >= 0", timeout=12000)
        hero = page.inner_text(".cm-hero")
        assert "已過下班／放學趕車時間" in hero, hero
        assert "下班第一班" not in hero, hero

        assert not errors, errors
        browser.close()
    srv.shutdown()
    print("COMMUTE RETURN CHECK OK")


if __name__ == "__main__":
    main()
