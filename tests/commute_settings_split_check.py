#!/usr/bin/env python3
"""v2.12.9 出門教練：上班設定／下班設定獨立分頁，下班 CTA 直接入下班設定，頁面明確標示模式。"""
import functools
import http.server
import json
import os
import re
import threading
from datetime import datetime, timezone, timedelta

from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
CHROMIUM = os.environ.get("CHROMIUM_PATH") or ("/usr/local/bin/chromium" if os.path.exists("/usr/local/bin/chromium") else None)
HK_TZ = timezone(timedelta(hours=8))


def load_rnet95():
    import base64, gzip
    html = open(os.path.join(ROOT, "index.html"), encoding="utf-8").read()
    m = re.search(r'const __PACK="([^"]+)"', html)
    pack = json.loads(gzip.decompress(base64.b64decode(m.group(1))).decode("utf-8"))
    rnet = pack["RNET"]
    ri = next(i for i, r in enumerate(rnet["R"]) if r[0] == "KMB" and r[1] == "95" and r[2] == "1")
    stops = []
    for n, sid in enumerate(rnet["R"][ri][4], 1):
        name, la, lo = rnet["S"][sid]
        stops.append({"seq": str(n), "id": "T95-%02d" % n, "name": name, "la": la, "lo": lo})
    return stops


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass


def start_server():
    handler = functools.partial(QuietHandler, directory=ROOT)
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, "http://127.0.0.1:%d" % srv.server_address[1]


def main():
    stops = load_rnet95()
    srv, base = start_server()
    now_ms = int(datetime(2026, 12, 18, 8, 0, tzinfo=HK_TZ).timestamp() * 1000)
    errors = []

    def iso_rel(mins):
        t = datetime.fromtimestamp(now_ms / 1000.0, HK_TZ) + timedelta(minutes=mins, seconds=30)
        return t.isoformat(timespec="seconds")

    with sync_playwright() as p:
        args = {"headless": True, "args": ["--no-sandbox"]}
        if CHROMIUM:
            args["executable_path"] = CHROMIUM
        browser = p.chromium.launch(**args)
        ctx = browser.new_context(viewport={"width": 390, "height": 844}, locale="zh-HK",
                                  has_touch=True,
                                  geolocation={"latitude": stops[0]["la"] + 0.0007, "longitude": stops[0]["lo"] + 0.0007},
                                  permissions=["geolocation"], service_workers="block")
        page = ctx.new_page()
        page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))
        page.on("dialog", lambda d: d.accept())

        def route_handler(route):
            url = route.request.url
            if url.startswith(base):
                route.continue_()
            elif "routing.openstreetmap.de/routed-foot/route/v1/foot/" in url:
                from urllib.parse import unquote
                m = re.search(r"/routed-foot/route/v1/foot/([^?]+)", url)
                coords = unquote(m.group(1)).split(";")
                lon1, lat1 = [float(x) for x in coords[0].split(",")]
                lon2, lat2 = [float(x) for x in coords[1].split(",")]
                mid = [round((lon1 + lon2) / 2, 6), round((lat1 + lat2) / 2, 6)]
                body = {"code": "Ok", "routes": [{
                    "distance": 320, "duration": 240,
                    "geometry": {"type": "LineString", "coordinates": [[lon1, lat1], mid, [lon2, lat2]]},
                    "legs": [{"steps": [{"name": "測試天橋", "distance": 60}, {"name": "測試天橋", "distance": 260}]}]
                }]}
                route.fulfill(status=200, content_type="application/json",
                              headers={"Access-Control-Allow-Origin": "*"}, body=json.dumps(body, ensure_ascii=False))
            elif "valhalla1.openstreetmap.de" in url or "ped-tiles/" in url or "ped-router.js" in url:
                route.abort()
            elif "/v1/transport/kmb/route-stop/95/" in url:
                bound = "I" if "/95/inbound/" in url else "O"
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": [
                    {"co": "KMB", "route": "95", "bound": bound, "service_type": "1", "seq": s["seq"], "stop": s["id"]}
                    for s in stops]}, ensure_ascii=False))
            elif "/v1/transport/kmb/stop-eta/" in url:
                sid = url.rsplit("/", 1)[-1]
                seq = next((s["seq"] for s in stops if s["id"] == sid), None)
                data = []
                if seq in (stops[0]["seq"], stops[2]["seq"]):
                    for k, m in enumerate([10, 25]):
                        data.append({"co": "KMB", "route": "95", "dir": "O", "service_type": 1,
                                     "seq": int(seq), "eta_seq": k + 1, "eta": iso_rel(m),
                                     "dest_tc": "海貴路公共運輸交匯處", "rmk_tc": ""})
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": data}, ensure_ascii=False))
            elif "search.kmb.hk" in url and "action=getjtbyfromtostop" in url:
                route.fulfill(status=200, content_type="application/json", headers={"Access-Control-Allow-Origin": "*"},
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
        page.add_init_script("window.__fixedNow = %d; Date.now = function(){ return window.__fixedNow; };" % now_ms)
        page.goto(base + "/index.html", wait_until="domcontentloaded")
        page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
        page.wait_for_timeout(500)
        company = {"name": "公司（測試）", "la": stops[3]["la"] + 0.0005, "lo": stops[3]["lo"] + 0.0005, "src": "other"}
        home = {"name": "和豐工業中心", "la": stops[5]["la"] + 0.0012, "lo": stops[5]["lo"] + 0.0009, "src": "other"}
        cfg = {"v": 1, "routeKey": "KMB.95", "bound": "O",
               "boardStop": "KMB|" + stops[0]["id"], "alightStop": "KMB|" + stops[2]["id"],
               "deadline": "09:00", "offWork": "18:00",
               "ret": {"routeKey": "KMB.95", "bound": "O", "boardStop": "KMB|" + stops[2]["id"],
                       "alightStop": "", "walkMin": 4, "home": home},
               "days": [5], "walkMode": "manual", "walkMin": 5, "bufferMin": 0, "dest": company, "savedAt": 1}
        page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
        page.reload(wait_until="domcontentloaded")
        page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
        page.evaluate("location.hash='#/commute'")
        page.wait_for_selector(".cm-route-maps", timeout=10000)

        # Bottom actions are split too, no combined "修改設定".
        action_btns = page.locator(".cm-actions.three button")
        assert action_btns.count() == 3, action_btns.count()
        action_text = page.inner_text(".cm-actions.three")
        assert "上班設定" in action_text and "下班設定" in action_text, action_text
        assert "修改設定" not in action_text, action_text

        # 下班 page: CTA for missing return alight stop goes directly to PM settings, not combined form.
        page.locator(".cm-pager-tab").nth(1).click()
        page.wait_for_function("document.getElementById('cmPager').getAttribute('data-page') === 'pm'")
        cta = page.locator(".cm-leg-card[data-leg='rethome'] .cm-dest-unlock")
        assert cta.count() == 1
        assert "設定返程落車站" in cta.inner_text(), cta.inner_text()
        assert cta.get_attribute("data-href") == "#/commute?edit=1&part=pm", cta.get_attribute("data-href")
        cta.click()

        # PM settings page is clearly labelled and contains ONLY PM fields.
        page.wait_for_selector("#cmRetAlight", timeout=10000)
        assert page.evaluate("location.hash") == "#/commute?edit=1&part=pm", page.evaluate("location.hash")
        assert "下班設定" in page.inner_text(".topbar .t-title"), page.inner_text(".topbar .t-title")
        banner_pm = page.locator(".cm-mode-banner[data-mode-banner='pm']")
        assert banner_pm.count() == 1
        assert "而家設定：下班／放學" in banner_pm.inner_text(), banner_pm.inner_text()
        assert page.locator(".cm-mode-tab.pm.on").count() == 1
        assert page.locator(".cm-mode-tab.am.on").count() == 0
        for sel in ("#cmBoard", "#cmAlight", "#cmDeadline", "#cmWalkMin", "#cmBuffer", ".cm-days"):
            assert page.locator(sel).count() == 0, "下班設定頁混入上班欄位: " + sel
        assert page.eval_on_selector("#cmOffWork", "el => el.value") == "18:00"
        assert page.eval_on_selector("#cmRetBoard", "el => el.value") == "KMB|" + stops[2]["id"]
        shot_dir = os.environ.get("SPLIT_SHOT_DIR")
        if shot_dir:
            os.makedirs(shot_dir, exist_ok=True)
            page.screenshot(path=os.path.join(shot_dir, "pm-form.png"), full_page=True)
            page.eval_on_selector(".screen", "el => el.scrollTo(0, el.scrollHeight)")
            page.wait_for_timeout(150)
            page.screenshot(path=os.path.join(shot_dir, "pm-form-bottom.png"), full_page=True)
            page.eval_on_selector(".screen", "el => el.scrollTo(0, 0)")

        # Save PM setting -> returns to PM pager page; morning fields remain untouched.
        new_alight = "KMB|" + stops[4]["id"]
        page.select_option("#cmRetAlight", new_alight)
        page.locator("#cmRetAlight").dispatch_event("change")
        page.click("[data-act='commuteSave']")
        page.wait_for_selector(".cm-route-maps", timeout=10000)
        assert page.eval_on_selector("#cmPager", "el => el.getAttribute('data-page')") == "pm"
        saved = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
        assert saved["ret"]["alightStop"] == new_alight, saved
        assert saved["deadline"] == "09:00" and saved["offWork"] == "18:00", saved
        assert saved["boardStop"] == "KMB|" + stops[0]["id"] and saved["alightStop"] == "KMB|" + stops[2]["id"], saved
        assert saved["dest"] and saved["dest"]["name"] == company["name"], saved

        # PM page-head "設定" also opens PM settings directly.
        page.locator(".cm-pager-page[data-page='pm'] .cm-page-edit").click()
        page.wait_for_selector("#cmOffWork", timeout=8000)
        assert page.evaluate("location.hash") == "#/commute?edit=1&part=pm"
        assert page.locator(".cm-mode-banner[data-mode-banner='pm']").count() == 1

        # Switch to AM settings tab: clearly labelled, only AM fields, no return fields.
        page.click(".cm-mode-tab.am")
        page.wait_for_selector("#cmDeadline", timeout=10000)
        assert page.evaluate("location.hash") == "#/commute?edit=1&part=am", page.evaluate("location.hash")
        assert "上班設定" in page.inner_text(".topbar .t-title"), page.inner_text(".topbar .t-title")
        banner_am = page.locator(".cm-mode-banner[data-mode-banner='am']")
        assert banner_am.count() == 1 and "而家設定：上班／返學" in banner_am.inner_text(), banner_am.inner_text()
        assert page.locator(".cm-mode-tab.am.on").count() == 1
        assert page.locator(".cm-mode-tab.pm.on").count() == 0
        for sel in ("#cmOffWork", "#cmRetBoard", "#cmRetAlight", "#cmRetWalk", "[data-act='commuteRetPickStart']"):
            assert page.locator(sel).count() == 0, "上班設定頁混入下班欄位: " + sel
        assert page.locator(".cm-sec-head:has-text('下班／放學返程')").count() == 0
        if shot_dir:
            page.screenshot(path=os.path.join(shot_dir, "am-form.png"), full_page=True)
            page.eval_on_selector(".screen", "el => el.scrollTo(0, el.scrollHeight)")
            page.wait_for_timeout(150)
            page.screenshot(path=os.path.join(shot_dir, "am-form-bottom.png"), full_page=True)
            page.eval_on_selector(".screen", "el => el.scrollTo(0, 0)")

        # Save AM setting: PM config is preserved intact.
        page.fill("#cmDeadline", "08:45")
        page.click("[data-act='commuteSave']")
        page.wait_for_selector(".cm-route-maps", timeout=10000)
        assert page.eval_on_selector("#cmPager", "el => el.getAttribute('data-page')") == "am"
        saved = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
        assert saved["deadline"] == "08:45", saved
        assert saved["offWork"] == "18:00", saved
        assert saved["ret"]["alightStop"] == new_alight and saved["ret"]["routeKey"] == "KMB.95", saved
        assert saved["ret"]["home"] and saved["ret"]["home"]["name"] == home["name"], saved

        assert not errors, errors
        browser.close()
    srv.shutdown()
    print("COMMUTE SETTINGS SPLIT CHECK OK")


if __name__ == "__main__":
    main()
