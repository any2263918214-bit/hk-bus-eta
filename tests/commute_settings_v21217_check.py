#!/usr/bin/env python3
"""v2.12.17 通勤設定「行程摘要版」：摘要、三張折疊卡、固定儲存列、動態資料與完整欄位保存檢查。"""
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


def run_context(browser, base, stops, cfg, start_hash, viewport=(390, 844)):
    now_ms = int(datetime(2026, 12, 19, 8, 0, tzinfo=HK_TZ).timestamp() * 1000)

    def iso_rel(mins):
        t = datetime.fromtimestamp(now_ms / 1000.0, HK_TZ) + timedelta(minutes=mins, seconds=30)
        return t.isoformat(timespec="seconds")

    errors, console = [], []
    ctx = browser.new_context(
        viewport={"width": viewport[0], "height": viewport[1]},
        locale="zh-HK", has_touch=True,
        geolocation={"latitude": stops[0]["la"] + 0.0007, "longitude": stops[0]["lo"] + 0.0007},
        permissions=["geolocation"], service_workers="block",
    )
    page = ctx.new_page()
    page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))
    page.on("console", lambda m: console.append(m.text) if m.type == "error" and "ERR_FAILED" not in m.text else None)
    page.on("dialog", lambda d: d.accept())

    def route_handler(route):
        url = route.request.url
        if url.startswith(base):
            route.continue_()
        elif "routing.openstreetmap.de/routed-foot/route/v1/foot/" in url:
            mm = re.search(r"/routed-foot/route/v1/foot/([^?]+)", url)
            coords = unquote(mm.group(1)).split(";")
            lon1, lat1 = [float(x) for x in coords[0].split(",")]
            lon2, lat2 = [float(x) for x in coords[1].split(",")]
            body = {"code": "Ok", "routes": [{
                "distance": 320, "duration": 240,
                "geometry": {"type": "LineString", "coordinates": [[lon1, lat1], [(lon1 + lon2) / 2, (lat1 + lat2) / 2], [lon2, lat2]]},
                "legs": [{"steps": [{"name": "測試天橋", "distance": 60}]}],
            }]}
            route.fulfill(status=200, content_type="application/json",
                          headers={"Access-Control-Allow-Origin": "*"}, body=json.dumps(body, ensure_ascii=False))
        elif "valhalla" in url or "ped-tiles/" in url or "ped-router.js" in url:
            route.abort()
        elif "/v1/transport/kmb/route-stop/95/" in url:
            bound = "I" if "/95/inbound/" in url else "O"
            route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": [
                {"co": "KMB", "route": "95", "bound": bound, "service_type": "1", "seq": s["seq"], "stop": s["id"]}
                for s in stops]}, ensure_ascii=False))
        elif "/v1/transport/kmb/stop-eta/" in url:
            route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": []}))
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
    if cfg is not None:
        page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
    page.reload(wait_until="domcontentloaded")
    page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
    page.evaluate("h => location.hash = h", start_hash)
    page.wait_for_selector(".cms .journey", timeout=10000)
    return ctx, page, errors, console


def assert_no_overflow(page, label):
    m = page.evaluate("""() => {
      const screen = document.querySelector('.screen');
      const cms = document.querySelector('.cms');
      const sb = document.querySelector('.savebar');
      const r = sb ? sb.getBoundingClientRect() : null;
      return {iw: innerWidth, sw: document.documentElement.scrollWidth,
              screenSw: screen ? screen.scrollWidth : 0, screenCw: screen ? screen.clientWidth : 0,
              cmsSw: cms ? cms.scrollWidth : 0, cmsCw: cms ? cms.clientWidth : 0,
              sbRight: r ? r.right : 0, sbLeft: r ? r.left : 0, sbBottom: r ? r.bottom : 0, ih: innerHeight};
    }""")
    assert m["sw"] <= m["iw"] + 1, (label, "doc overflow", m)
    assert m["screenSw"] <= m["screenCw"] + 1, (label, "screen overflow", m)
    assert m["cmsSw"] <= m["cmsCw"] + 1, (label, "cms overflow", m)
    assert m["sbLeft"] >= -1 and m["sbRight"] <= m["iw"] + 1, (label, "savebar horizontal", m)
    assert m["sbBottom"] <= m["ih"] + 1, (label, "savebar vertical", m)


def main():
    stops = load_rnet95()
    srv, base = start_server()
    company = {"name": "和豐工業中心 · 打磚坪街68號", "la": stops[3]["la"] + 0.0005, "lo": stops[3]["lo"] + 0.0005, "src": "other"}
    home = {"name": "新村街40號", "la": stops[5]["la"] + 0.0012, "lo": stops[5]["lo"] + 0.0009, "src": "other"}
    base_cfg = {
        "v": 1, "routeKey": "KMB.95", "bound": "O",
        "boardStop": "KMB|" + stops[0]["id"], "alightStop": "KMB|" + stops[2]["id"],
        "deadline": "07:30", "offWork": "17:30",
        "ret": {"routeKey": "KMB.95", "bound": "O", "boardStop": "KMB|" + stops[2]["id"],
                "alightStop": "KMB|" + stops[3]["id"], "walkMin": 3, "home": home},
        "days": [1, 2, 3, 4, 5, 6], "walkMode": "auto", "walkMin": None,
        "bufferMin": 0, "dest": company, "savedAt": 1,
    }
    failures = []
    with sync_playwright() as p:
        args = {"headless": True, "args": ["--no-sandbox"]}
        if CHROMIUM:
            args["executable_path"] = CHROMIUM
        browser = p.chromium.launch(**args)

        # ---------- A. 完整編輯流程：上班 → 下班 → 儲存保存 ----------
        ctx, page, errors, console = run_context(browser, base, stops, base_cfg, "#/commute?edit=1&part=am")
        try:
            page.wait_for_selector("#cmBoard", timeout=10000)
            page.wait_for_function("document.getElementById('cmsAmMetaWalk') && document.getElementById('cmsAmMetaWalk').textContent.indexOf('自動步行') > -1", timeout=10000)
            assert "我的通勤" in page.inner_text(".cms-top .t-title")
            assert "設定一次，每日自動計好" in page.inner_text(".cms-top .t-title")
            assert "內測免費" in page.inner_text(".cms-top")
            assert page.locator(".cm-mode-tab.am.on").count() == 1
            assert page.locator(".cm-mode-tab.pm.on").count() == 0
            assert page.locator(".cm-mode-banner").count() == 0
            assert "已幫你填好大部分設定" in page.inner_text(".cms-reassure")
            body = page.inner_text(".cms .journey")
            for t in ("PRO 出門教練 · 每日自動計算", "一至六", "95", "07:30", "前到", company["name"],
                      stops[0]["name"], stops[2]["name"], "和豐工業中心", "自動步行 4 分鐘", "預留 0 分鐘", "定位已開啟"):
                assert t in body, ("AM journey missing", t, body)
            assert page.locator(".cms .acc").count() == 3
            opened = page.locator(".cms .acc.open")
            assert opened.count() == 1 and "站點與目的地" in opened.inner_text(), opened.inner_text()
            assert page.locator(".acc-head[data-acc='time']").get_attribute("aria-expanded") == "false"
            assert page.locator(".acc-head[data-acc='walk']").get_attribute("aria-expanded") == "false"
            assert page.locator(".savebar .save").inner_text() == "儲存上班設定"
            assert page.locator(".savebar .cancel").inner_text() == "取消"
            assert_no_overflow(page, "AM seeded")

            # 返工時間：即時反映到摘要，不重載整頁
            page.click(".acc-head[data-acc='time']")
            page.wait_for_selector("#cmDeadline", timeout=5000)
            assert page.locator(".cms .acc.open").count() == 1
            page.fill("#cmDeadline", "08:15")
            assert page.inner_text("#cmsAmTime") == "08:15"
            assert "08:15" in page.inner_text("#cmsAmTimeAccVal")
            page.click("[data-act='commuteDay'][data-d='0']")
            page.wait_for_function("document.querySelector('.jc-days').textContent.indexOf('每日') > -1")
            assert page.input_value("#cmDeadline") == "08:15"
            page.click("[data-act='commuteDay'][data-d='0']")
            page.wait_for_function("document.querySelector('.jc-days').textContent.indexOf('一至六') > -1")

            # 站點：跨折疊卡切換、更改上落車站後摘要即時更新
            page.click(".acc-head[data-acc='places']")
            page.wait_for_selector("#cmBoard", timeout=5000)
            assert page.locator(".cms .acc.open").count() == 1
            new_board, new_alight = "KMB|" + stops[1]["id"], "KMB|" + stops[3]["id"]
            page.select_option("#cmBoard", new_board)
            page.wait_for_selector("#cmAlight", timeout=5000)
            page.select_option("#cmAlight", new_alight)
            page.wait_for_function("document.querySelector('.cms .journey .timeline').textContent.indexOf(decodeURIComponent('%E5%BA%B7%E7%9B%9B%E8%8A%B1%E5%9C%92')) > -1")
            jb = page.inner_text(".cms .journey")
            assert stops[1]["name"] in jb and stops[3]["name"] in jb, jb
            assert stops[1]["seq"].zfill(2) + " 站" in jb and stops[3]["seq"].zfill(2) + " 站" in jb, jb

            # 步行與預留：手動填寫 + stepper，摘要即時更新
            page.click(".acc-head[data-acc='walk']")
            page.wait_for_selector(".cm-seg [data-mode='manual']", timeout=5000)
            page.click(".cm-seg [data-mode='manual']")
            page.wait_for_selector("#cmWalkMin", timeout=5000)
            page.fill("#cmWalkMin", "7")
            assert page.inner_text("#cmsAmMetaWalk") == "手動步行 7 分鐘"
            assert "手動步行 7 分鐘 · 預留 0 分鐘" in page.inner_text("#cmsAmWalkAccVal")
            page.click("[data-act='commuteBufferStep'][data-dir='1']")
            page.wait_for_function("document.getElementById('cmBuffer') && document.getElementById('cmBuffer').value === '1'")
            assert page.inner_text("#cmsAmMetaBuf") == "預留 1 分鐘"
            assert "手動步行 7 分鐘 · 預留 1 分鐘" in page.inner_text("#cmsAmWalkAccVal")
            assert page.locator(".cms .acc.open").count() == 1
            page.click("[data-act='commuteSave']")
            page.wait_for_selector(".cmv-cover", timeout=10000)
            saved = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
            assert saved["deadline"] == "08:15", saved
            assert saved["boardStop"] == new_board and saved["alightStop"] == new_alight, saved
            assert saved["days"] == [1, 2, 3, 4, 5, 6], saved
            assert saved["walkMode"] == "manual" and saved["walkMin"] == 7 and saved["bufferMin"] == 1, saved
            assert saved["ret"]["walkMin"] == 3 and saved["ret"]["home"]["name"] == home["name"], saved
            assert saved["dest"]["name"] == company["name"], saved

            # 下班設定：摘要、預設展開返程、改時間/返程站/步行，全部與上班獨立保存
            page.evaluate("location.hash = '#/commute?edit=1&part=pm'")
            page.wait_for_selector(".cms .journey", timeout=10000)
            page.wait_for_selector("#cmRetBoard", timeout=10000)
            assert page.locator(".cm-mode-tab.pm.on").count() == 1 and page.locator(".cm-mode-tab.am.on").count() == 0
            assert page.locator(".cm-mode-banner").count() == 0
            pbody = page.inner_text(".cms .journey")
            for t in ("17:30", "收工", company["name"], stops[2]["name"], "新村街40號", "放工步行 3 分鐘", "落車 " + stops[3]["name"], "一至六"):
                assert t in pbody, ("PM journey missing", t, pbody)
            assert page.locator(".cms .acc").count() == 3
            opened = page.locator(".cms .acc.open")
            assert opened.count() == 1 and "返程路線與站點" in opened.inner_text(), opened.inner_text()
            assert page.locator(".acc-head[data-acc='time']").get_attribute("aria-expanded") == "false"
            assert page.locator(".acc-head[data-acc='walk']").get_attribute("aria-expanded") == "false"
            assert page.locator(".cms .quick-card").count() == 1 and company["name"] in page.inner_text(".cms .quick-card")
            assert page.locator(".savebar .save").inner_text() == "儲存下班設定"
            assert_no_overflow(page, "PM seeded")

            page.click(".acc-head[data-acc='time']")
            page.wait_for_selector("#cmOffWork", timeout=5000)
            page.fill("#cmOffWork", "18:10")
            assert page.inner_text("#cmsPmTime") == "18:10"
            assert "18:10" in page.inner_text("#cmsPmTimeAccVal")

            page.click(".acc-head[data-acc='ret']")
            page.wait_for_selector("#cmRetBoard", timeout=5000)
            page.select_option("#cmRetBoard", "KMB|" + stops[2]["id"])
            page.wait_for_selector("#cmRetAlight", timeout=5000)
            page.select_option("#cmRetAlight", "KMB|" + stops[4]["id"])
            page.wait_for_function("document.querySelector('#cmsPmMetaAlight') && document.querySelector('#cmsPmMetaAlight').textContent === '落車 %s'" % stops[4]['name'])
            assert "落車 " + stops[4]["name"] in page.inner_text(".cms .journey")

            page.click(".acc-head[data-acc='walk']")
            page.wait_for_selector("#cmRetWalk", timeout=5000)
            page.click("[data-act='commuteRetWalkStep'][data-dir='1']")
            page.wait_for_function("document.getElementById('cmRetWalk') && document.getElementById('cmRetWalk').value === '4'")
            page.fill("#cmRetWalk", "6")
            assert page.inner_text("#cmsPmMetaWalk") == "放工步行 6 分鐘"
            assert "放工步行 6 分鐘 · 新村街40號" in page.inner_text("#cmsPmWalkAccVal")
            assert page.locator(".cm-field [data-act='commutePlaceOpen'][data-home='1']").count() == 1
            assert page.locator(".cms .acc.open").count() == 1
            page.click("[data-act='commuteSave']")
            page.wait_for_selector(".cmv-cover", timeout=10000)
            saved2 = page.evaluate("JSON.parse(localStorage.getItem('bt.commute'))")
            assert saved2["offWork"] == "18:10", saved2
            assert saved2["deadline"] == "08:15", saved2
            assert saved2["ret"]["boardStop"] == "KMB|" + stops[2]["id"], saved2
            assert saved2["ret"]["alightStop"] == "KMB|" + stops[4]["id"], saved2
            assert saved2["ret"]["walkMin"] == 6, saved2
            assert saved2["ret"]["home"]["name"] == home["name"], saved2
            assert saved2["boardStop"] == new_board and saved2["alightStop"] == new_alight, saved2
            assert saved2["walkMode"] == "manual" and saved2["walkMin"] == 7 and saved2["bufferMin"] == 1, saved2
            assert not errors, errors
            assert not console, console[:5]
            print("A. full AM/PM edit flow OK")
        except Exception as e:
            failures.append(("A", str(e)))
            print("A FAILED:", e)
        finally:
            ctx.close()

        # ---------- B. 未設定返程：返程摺疊卡預設展開，提供 CTA；步行卡提示先揀路線 ----------
        cfg_b = json.loads(json.dumps(base_cfg))
        cfg_b["ret"] = None
        ctx, page, errors, console = run_context(browser, base, stops, cfg_b, "#/commute?edit=1&part=pm")
        try:
            page.wait_for_selector("[data-act='commuteRetPickStart']", timeout=10000)
            assert "未設定返程路線" in page.inner_text(".cms .journey")
            opened = page.locator(".cms .acc.open")
            assert opened.count() == 1 and "返程路線與站點" in opened.inner_text(), opened.inner_text()
            assert page.locator(".cms .acc.open [data-act='commuteRetPickStart']").count() == 1
            assert page.locator("#cmRetWalk").count() == 0
            assert "先揀返程路線" in page.inner_text(".acc-head[data-acc='walk']")
            assert_no_overflow(page, "PM no ret")
            page.click("[data-act='commuteRetPickStart']")
            page.wait_for_function("location.hash === '#/search'", timeout=5000)
            assert not errors, errors
            print("B. PM no-return state OK")
        except Exception as e:
            failures.append(("B", str(e)))
            print("B FAILED:", e)
        finally:
            ctx.close()

        # ---------- C. 下班未設定時間 → 時間摺疊卡預設展開 ----------
        cfg_c = json.loads(json.dumps(base_cfg))
        cfg_c["offWork"] = ""
        ctx, page, errors, console = run_context(browser, base, stops, cfg_c, "#/commute?edit=1&part=pm")
        try:
            page.wait_for_selector("#cmOffWork", timeout=10000)
            assert page.locator(".acc-head[data-acc='time']").get_attribute("aria-expanded") == "true"
            assert page.locator(".acc-head[data-acc='ret']").get_attribute("aria-expanded") == "false"
            assert page.locator(".cms .acc.open").count() == 1
            assert_no_overflow(page, "PM no offWork")
            assert not errors, errors
            print("C. PM default open time OK")
        except Exception as e:
            failures.append(("C", str(e)))
            print("C FAILED:", e)
        finally:
            ctx.close()

        # ---------- D. 上班未設定時間 → 時間摺疊卡預設展開 ----------
        ctx, page, errors, console = run_context(browser, base, stops, None, "#/commute?r=KMB.95&b=O")
        try:
            page.wait_for_selector("#cmDeadline", timeout=10000)
            assert page.locator(".acc-head[data-acc='time']").get_attribute("aria-expanded") == "true"
            assert page.locator(".acc-head[data-acc='places']").get_attribute("aria-expanded") == "false"
            assert page.inner_text("#cmsAmTime") == "--:--"
            assert_no_overflow(page, "AM no deadline")
            assert not errors, errors
            print("D. AM default open time OK")
        except Exception as e:
            failures.append(("D", str(e)))
            print("D FAILED:", e)
        finally:
            ctx.close()

        browser.close()
    srv.shutdown()
    print("\nFAILURES:", len(failures))
    for f in failures:
        print(" -", f)
    if failures:
        raise SystemExit(1)
    print("COMMUTE SETTINGS v2.12.17 CHECK OK")


if __name__ == "__main__":
    main()