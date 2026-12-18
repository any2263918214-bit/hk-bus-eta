#!/usr/bin/env python3
"""Automated mobile-size browser smoke test with deterministic API fixtures.

Runs Playwright + Chromium against a local HTTP server.  External requests are
intercepted: KMB static route/stop endpoints use tiny fixtures; other external
requests are aborted (the app must degrade cleanly and record diagnostics).
"""
import functools
import http.server
import json
import os
import sys
import tempfile
import threading

from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
CHROMIUM = os.environ.get("CHROMIUM_PATH") or ("/usr/local/bin/chromium" if os.path.exists("/usr/local/bin/chromium") else None)

KMB_ROUTES = {
    "data": [
        {"route": "95", "bound": "O", "service_type": "1", "orig_tc": "佐敦（渡華路）", "dest_tc": "海貴路公共運輸交匯處"},
        {"route": "49X", "bound": "O", "service_type": "1", "orig_tc": "青衣碼頭", "dest_tc": "楊屋道街市"},
    ]
}
KMB_STOPS = {
    "data": [
        {"stop": "TEST-A1", "name_tc": "測試站 A1", "name_en": "Test Stop A1", "lat": "22.3000", "long": "114.1700"},
        {"stop": "TEST-A2", "name_tc": "測試站 A2", "name_en": "Test Stop A2", "lat": "22.3045", "long": "114.1700"},
        {"stop": "TEST-A3", "name_tc": "測試站 A3", "name_en": "Test Stop A3", "lat": "22.3090", "long": "114.1700"},
    ]
}


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass


def start_server():
    handler = functools.partial(QuietHandler, directory=ROOT)
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    th = threading.Thread(target=srv.serve_forever, daemon=True)
    th.start()
    return srv, "http://127.0.0.1:%d" % srv.server_address[1]


def main():
    srv, base = start_server()
    errors = []
    dialogs = []
    with sync_playwright() as p:
        launch_args = {"headless": True, "args": ["--no-sandbox"]}
        if CHROMIUM:
            launch_args["executable_path"] = CHROMIUM
        browser = p.chromium.launch(**launch_args)
        ctx = browser.new_context(
            viewport={"width": 390, "height": 844},
            locale="zh-HK",
            geolocation={"latitude": 22.3020, "longitude": 114.1700},
            permissions=["geolocation"],
            service_workers="block",
        )
        page = ctx.new_page()
        page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))
        page.on("dialog", lambda d: (dialogs.append(d.message), d.accept()))

        def route_handler(route):
            url = route.request.url
            if url.startswith(base):
                route.continue_()
            elif "data.etabus.gov.hk/v1/transport/kmb/route/" in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps(KMB_ROUTES, ensure_ascii=False))
            elif "data.etabus.gov.hk/v1/transport/kmb/stop/" in url:
                route.fulfill(status=200, content_type="application/json", body=json.dumps(KMB_STOPS, ensure_ascii=False))
            else:
                route.abort()

        page.route("**/*", route_handler)
        page.goto(base + "/index.html", wait_until="domcontentloaded")
        page.wait_for_selector(".head", timeout=15000)
        assert "下一班" in page.title(), page.title()
        # Fixture KMB data was indexed; search finds the fixture route.
        page.evaluate("location.hash='#/search'")
        page.wait_for_selector("#q", timeout=8000)
        page.fill("#q", "95")
        page.wait_for_selector(".res-row:has-text('95')", timeout=8000)
        assert page.locator(".res-row:has-text('95')").count() >= 1

        # Bottom tabs: 3 tabs only; 收藏 upgraded to 我的; no per-page PRO buttons.
        tabs = page.locator("#tabbar .tab").all_inner_texts()
        assert [t.strip() for t in tabs] == ["附近", "我的", "路線"], tabs
        assert page.locator(".pro-btn").count() == 0

        # Navigate to Pro: clean offer page with no fake price / unlocked claim / settings entry.
        page.evaluate("location.hash='#/pro'")
        page.wait_for_selector(".pro-hero", timeout=5000)
        body = page.inner_text("body")
        assert "出門教練內測 · 尚未收費" in body
        for text in ("出門教練", "尾班車保障", "Pro 通勤小組件"):
            assert text in body, text
        for old in ("全部功能 · 已解鎖", "HK$18", "HK$128", "開啟設定與私隱"):
            assert old not in body, old
        assert page.locator("#screen [data-act='go'][data-href='#/settings']").count() == 0

        # My hub: commute card + favorites section + settings gear in header.
        page.evaluate("location.hash='#/saved'")
        page.wait_for_selector(".commute-card", timeout=5000)
        my_body = page.inner_text("#screen")
        assert "我的通勤" in my_body and "收藏" in my_body
        assert page.locator("#screen .head [data-act='go'][data-href='#/settings']").count() == 1
        page.click("#screen .head [data-act='go'][data-href='#/settings']")
        page.wait_for_selector("text=設定與私隱", timeout=5000)
        for sel in ("[data-act='exportBackup']", "[data-act='importBackup']", "[data-act='clearLocal']", "[data-act='diagCopy']", "[data-act='diagClear']"):
            assert page.locator(sel).count() == 1, "missing " + sel
        # Widget guide moved out of Pro into Settings (collapsed details).
        assert "Android 桌面小組件使用說明" in page.inner_text("#screen")
        assert page.locator("a[href='privacy.html']").count() == 1
        assert page.evaluate("document.documentElement.scrollWidth <= window.innerWidth + 1")

        # Commute contextual sheet opens from My card, closes cleanly, and leads to Pro.
        page.evaluate("location.hash='#/saved'")
        page.wait_for_selector(".commute-card", timeout=5000)
        page.click(".commute-card")
        page.wait_for_selector(".commute-sheet", timeout=3000)
        sheet_txt = page.inner_text(".commute-sheet")
        for text in ("NEXT BUS PRO", "我的通勤", "內測免費", "而家走", "等幾分鐘", "趕唔上",
                     "出門教練", "尾班車保障", "通勤小組件", "尚未收費", "開始設定", "知道了"):
            assert text in sheet_txt, text
        assert page.evaluate("document.documentElement.scrollWidth <= window.innerWidth + 1")
        page.click(".commute-sheet .cs-later")
        page.wait_for_selector(".sheet-mask", state="detached", timeout=2000)
        page.click(".commute-card")
        page.wait_for_selector(".commute-sheet", timeout=3000)
        page.locator(".sheet-mask").click(position={"x": 8, "y": 8})
        page.wait_for_selector(".sheet-mask", state="detached", timeout=2000)
        page.click(".commute-card")
        page.wait_for_selector(".commute-sheet", timeout=3000)
        # Hardware/browser back closes the sheet and keeps the underlying page.
        page.go_back()
        page.wait_for_selector(".sheet-mask", state="detached", timeout=2000)
        assert page.evaluate("location.hash").startswith("#/saved")
        page.click(".commute-card")
        page.wait_for_selector(".commute-sheet", timeout=3000)
        page.click(".sheet-mask [data-act='commuteStart']")
        page.wait_for_selector(".cm-headline:has-text('出門前，一眼決定幾點走。')", timeout=5000)
        assert page.evaluate("location.hash").startswith("#/commute")

        # Privacy policy page loads.
        r = page.request.get(base + "/privacy.html")
        assert r.status == 200 and "私隱政策" in r.text() and "清除所有本機資料" in r.text()

        # Seed data and verify export payload is whitelisted and valid JSON.
        page.evaluate("""() => {
          localStorage.setItem('bt.qHist', JSON.stringify(['95']));
          localStorage.setItem('bt.hist', JSON.stringify([{r:'KMB.95', b:'O', n:2, t:123}]));
          localStorage.setItem('bt.lastPos', JSON.stringify({la:22.3, lo:114.17, at:1}));
          localStorage.setItem('bt.cache6', JSON.stringify({at:1, stops:[], routes:[]}));
        }""")
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".head, .topbar")
        page.evaluate("location.hash='#/settings'")
        page.wait_for_selector("[data-act='exportBackup']")
        with page.expect_download() as dl:
            page.click("[data-act='exportBackup']")
        download = dl.value
        path = download.path()
        payload = json.loads(open(path, encoding="utf-8").read())
        assert payload["app"] == "next-bus" and payload["kind"] == "backup" and payload["version"] == 1
        assert payload["data"]["bt.qHist"] == ["95"]
        assert payload["data"]["bt.hist"][0]["r"] == "KMB.95"
        assert "bt.lastPos" not in payload["data"] and "bt.cache6" not in payload["data"], payload["data"].keys()

        # Invalid import rejected without navigation.
        ok = page.evaluate("window.__nextBusData.importText('{\"bad\":1}')")
        assert ok is False
        page.wait_for_timeout(150)
        assert "不是「下一班」備份檔" in page.inner_text("body")

        # Valid import overwrites qHist and reloads.
        backup = json.dumps({"app": "next-bus", "kind": "backup", "version": 1,
                             "data": {"bt.qHist": ["49X"], "bt.hist": []}})
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False, encoding="utf-8") as tf:
            tf.write(backup)
            imp_path = tf.name
        page.set_input_files("#importFile", imp_path)
        page.wait_for_load_state("domcontentloaded")
        page.wait_for_function("localStorage.getItem('bt.qHist') === JSON.stringify(['49X'])", timeout=8000)
        os.unlink(imp_path)

        # Diagnostics persist across reload and can be cleared.
        page.wait_for_selector(".head, .topbar")
        page.evaluate("window.NextBusDiag.add('test', 'smoke boom', 'mocked')")
        page.wait_for_timeout(100)
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".head, .topbar")
        page.evaluate("location.hash='#/settings'")
        page.wait_for_selector("#diagBox")
        assert "smoke boom" in page.inner_text("#diagBox")
        page.click("[data-act='diagClear']")
        page.wait_for_timeout(200)
        assert "smoke boom" not in page.inner_text("#diagBox")

        # Clear all local data: keys gone, reload returns to settings with banner.
        page.evaluate("""() => {
          localStorage.setItem('bt.qHist', JSON.stringify(['95']));
          localStorage.setItem('bt.hist', JSON.stringify([{r:'KMB.95', b:'O', n:1, t:1}]));
          localStorage.setItem('bt.lastPos', JSON.stringify({la:22.3, lo:114.17, at:1}));
        }""")
        page.reload(wait_until="domcontentloaded")
        page.wait_for_selector(".head, .topbar")
        page.evaluate("location.hash='#/settings'")
        page.wait_for_selector("[data-act='clearLocal']")
        page.click("[data-act='clearLocal']")
        page.wait_for_function("location.hash === '#/settings'", timeout=10000)
        page.wait_for_selector("text=已清除所有本機資料", timeout=10000)
        for key in ("bt.qHist", "bt.hist", "bt.lastPos", "bt.saved2", "bt.rides2"):
            assert page.evaluate("(k) => localStorage.getItem(k)", key) is None, key

        # Manifest references dedicated maskable artwork.
        man = json.loads(page.request.get(base + "/manifest.json").text())
        any_i = {i["sizes"]: i["src"] for i in man["icons"] if i.get("purpose") == "any"}
        mask_i = {i["sizes"]: i["src"] for i in man["icons"] if i.get("purpose") == "maskable"}
        assert any_i["192x192"] != mask_i["192x192"] and "maskable" in mask_i["192x192"]
        assert any_i["512x512"] != mask_i["512x512"] and "maskable" in mask_i["512x512"]
        for src in list(any_i.values()) + list(mask_i.values()):
            assert page.request.get(base + "/" + src).status == 200, src

        browser.close()
    srv.shutdown()
    if errors:
        print("BROWSER SMOKE FAILED:", errors, file=sys.stderr)
        sys.exit(1)
    print("BROWSER SMOKE OK (dialogs=%d)" % len(dialogs))


if __name__ == "__main__":
    main()
