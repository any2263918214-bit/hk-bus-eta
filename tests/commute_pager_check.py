#!/usr/bin/env python3
"""v2.12.7 出門教練：全程最短步行路線「上班／下班」雙頁滑動 + 返程落車站／回家目的地設定。"""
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
        ctx = browser.new_context(viewport={"width": 390, "height": int(os.environ.get("PAGER_VIEWPORT_H", "844"))}, locale="zh-HK",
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
                import re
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
            elif "valhalla1.openstreetmap.de" in url:
                route.abort()
            elif "ped-tiles/" in url or "ped-router.js" in url:
                route.fulfill(status=404, content_type="text/plain", body="nope")
            elif "/v1/transport/kmb/route-stop/95/outbound/1" in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": [
                    {"co": "KMB", "route": "95", "bound": "O", "service_type": "1", "seq": s["seq"], "stop": s["id"]}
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
                       "alightStop": "KMB|" + stops[5]["id"], "walkMin": 4, "home": home},
               "days": [5], "walkMode": "auto", "walkMin": None, "bufferMin": 0, "dest": company, "savedAt": 1}
        page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
        page.reload(wait_until="domcontentloaded")
        page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
        page.evaluate("location.hash='#/commute'")
        page.wait_for_selector(".cm-route-maps", timeout=10000)

        # Both AM and PM pages exist; default visible page is AM (上班).
        assert page.eval_on_selector("#cmPager", "el => el.getAttribute('data-page')") == "am"
        tabs = page.locator(".cm-pager-tab")
        assert tabs.count() == 2, tabs.count()
        assert "上班" in tabs.nth(0).inner_text() and "下班" in tabs.nth(1).inner_text()
        assert tabs.nth(0).get_attribute("aria-selected") == "true"
        am_text = page.inner_text(".cm-pager-page[data-page='am']")
        pm_text = page.inner_text(".cm-pager-page[data-page='pm']")
        assert "出門 → 上車站" in am_text and "落車站 → 目的地" in am_text, am_text
        assert "公司 → 返程站" in pm_text and "落車站 → 回家" in pm_text, pm_text
        assert company["name"] in pm_text and home["name"] in pm_text, pm_text
        assert stops[2]["name"] in pm_text and stops[5]["name"] in pm_text, pm_text

        # All four walking legs compute and mount map slots (AM hidden page still laid out in DOM).
        page.wait_for_function("""() => ['cmMapBoard','cmMapDest','cmMapRetBoard','cmMapRetHome']
          .every(id => { const el = document.getElementById(id); return !!el && el.closest('.cm-leg-card'); })""", timeout=15000)
        import re as _re
        for leg in ("board", "dest", "retboard", "rethome"):
            card = page.locator(f".cm-leg-card[data-leg='{leg}']")
            assert card.count() == 1, leg
            stat = card.locator(".cm-leg-stat").inner_text()
            mm = _re.search(r"(\d+)\s*分鐘", stat)
            assert mm and int(mm.group(1)) > 0, (leg, stat)
            foot = card.locator(".cm-leg-foot").inner_text()
            assert "途經" in foot and len(foot.strip()) > 8, (leg, foot)
        # Labels are leg-specific.
        assert "目前位置" in page.inner_text(".cm-leg-card[data-leg='board']")
        assert company["name"] in page.inner_text(".cm-leg-card[data-leg='dest']")
        assert company["name"] in page.inner_text(".cm-leg-card[data-leg='retboard']")
        assert home["name"] in page.inner_text(".cm-leg-card[data-leg='rethome']")

        shot_dir = os.environ.get("PAGER_SHOT_DIR")
        if shot_dir:
            os.makedirs(shot_dir, exist_ok=True)
            page.screenshot(path=os.path.join(shot_dir, "am.png"), full_page=True)

        # Tap 下班 tab -> track moves to second page.
        tabs.nth(1).click()
        page.wait_for_function("document.getElementById('cmPager').getAttribute('data-page') === 'pm'")
        assert tabs.nth(1).get_attribute("aria-selected") == "true"
        tr = page.eval_on_selector("#cmPagerTrack", "el => el.style.transform")
        assert "-100%" in tr, tr
        if shot_dir:
            page.wait_for_timeout(350)
            page.screenshot(path=os.path.join(shot_dir, "pm.png"), full_page=True)

        # Swipe (touch) right -> back to 上班.
        page.evaluate("""() => {
          const p = document.getElementById('cmPager');
          const r = p.getBoundingClientRect();
          const mk = (type, x, y) => {
            const t = new Touch({identifier: 1, target: p, clientX: x, clientY: y, pageX: x, pageY: y});
            p.dispatchEvent(new TouchEvent(type, {bubbles: true, cancelable: true,
              touches: type === 'touchend' ? [] : [t], changedTouches: [t]}));
          };
          mk('touchstart', r.left + r.width * 0.2, r.top + 70);
          mk('touchend', r.left + r.width * 0.8, r.top + 72);
        }""")
        page.wait_for_function("document.getElementById('cmPager').getAttribute('data-page') === 'am'")

        # Swipe (touch) left -> 下班 again.
        page.evaluate("""() => {
          const p = document.getElementById('cmPager');
          const r = p.getBoundingClientRect();
          const mk = (type, x, y) => {
            const t = new Touch({identifier: 1, target: p, clientX: x, clientY: y, pageX: x, pageY: y});
            p.dispatchEvent(new TouchEvent(type, {bubbles: true, cancelable: true,
              touches: type === 'touchend' ? [] : [t], changedTouches: [t]}));
          };
          mk('touchstart', r.left + r.width * 0.8, r.top + 70);
          mk('touchend', r.left + r.width * 0.2, r.top + 72);
        }""")
        page.wait_for_function("document.getElementById('cmPager').getAttribute('data-page') === 'pm'")

        # Form: PM settings page is separate and return alight stop select exists and persists.
        page.evaluate("location.hash='#/commute?edit=1&part=pm'")
        page.wait_for_selector("#cmRetBoard", timeout=10000)
        page.wait_for_selector("#cmRetAlight", timeout=10000)
        assert page.locator("#cmDeadline").count() == 0, "下班設定頁不應混入上班欄位"
        assert "下班設定" in page.inner_text(".topbar .t-title"), page.inner_text(".topbar .t-title")
        assert page.eval_on_selector("#cmRetBoard", "el => el.value") == "KMB|" + stops[2]["id"]
        assert page.eval_on_selector("#cmRetAlight", "el => el.value") == "KMB|" + stops[5]["id"]
        if shot_dir:
            page.screenshot(path=os.path.join(shot_dir, "form.png"), full_page=True)
        new_alight = "KMB|" + stops[4]["id"]
        page.select_option("#cmRetAlight", new_alight)
        page.locator("#cmRetAlight").dispatch_event("change")
        page.click("[data-act='commuteSave']")
        page.wait_for_selector(".cm-hero", timeout=10000)
        saved = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
        assert saved["ret"]["alightStop"] == new_alight, saved
        assert saved["ret"]["home"]["name"] == home["name"], saved

        # Wait for re-computed maps on dashboard after save, then open PM page.
        page.wait_for_function("""() => {
          const c = document.getElementById('cmMapRetHome');
          return !!c && document.querySelector(".cm-pager-page[data-page='pm']").innerText.indexOf('""" + stops[4]["name"] + """') >= 0;
        }""", timeout=15000)

        # Form home picker: open 更改, title is home context, clear home and save.
        page.evaluate("location.hash='#/commute?edit=1&part=pm'")
        page.wait_for_selector(".cm-field [data-act='commutePlaceOpen'][data-home='1']", timeout=10000)
        page.click(".cm-field [data-act='commutePlaceOpen'][data-home='1']")
        page.wait_for_selector("#cmPlaceTitle", timeout=5000)
        assert "下班落車後" in page.inner_text("#cmPlaceTitle")
        assert "清除已選回家目的地" in page.inner_text(".cm-place-clear")
        page.click(".cm-place-clear")
        page.wait_for_selector(".cm-field [data-act='commutePlaceOpen'][data-home='1']", timeout=5000)
        page.click("[data-act='commuteSave']")
        page.wait_for_selector(".cm-hero", timeout=10000)
        saved = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
        assert saved["ret"]["home"] is None, saved

        # Dashboard PM: home CTA opens home picker in retDash context; pick current location.
        page.locator(".cm-pager-tab").nth(1).click()
        page.wait_for_function("document.getElementById('cmPager').getAttribute('data-page') === 'pm'")
        page.wait_for_function("""() => document.querySelector(".cm-leg-card[data-leg='rethome']").innerText.indexOf('設定回家目的地') >= 0""", timeout=8000)
        page.click(".cm-leg-card[data-leg='rethome'] [data-act='commutePlaceOpen'][data-home='1']")
        page.wait_for_selector("[data-act='commutePlaceUsePos']", timeout=6000)
        page.click("[data-act='commutePlaceUsePos']")
        page.wait_for_function("""() => {
          const raw = JSON.parse(localStorage.getItem('bt.commute') || '{}');
          return !!(raw.ret && raw.ret.home && raw.ret.home.name === '目前位置');
        }""")
        page.wait_for_function("""() => !!document.getElementById('cmMapRetHome')""", timeout=12000)

        assert not errors, errors
        browser.close()
    srv.shutdown()
    print("COMMUTE PAGER CHECK OK")


if __name__ == "__main__":
    main()
