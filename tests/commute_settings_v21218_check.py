#!/usr/bin/env python3
"""v2.12.18 通勤設定：港鐵直達／一次轉乘／港鐵返程，表單→儲存→出門教練完整流程檢查。"""
import functools
import http.server
import json
import os
import threading
from datetime import datetime, timedelta, timezone
from urllib.parse import parse_qs, urlparse

from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
CHROMIUM = os.environ.get("CHROMIUM_PATH") or ("/usr/local/bin/chromium" if os.path.exists("/usr/local/bin/chromium") else None)
HK_TZ = timezone(timedelta(hours=8))


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass


def start_server():
    handler = functools.partial(QuietHandler, directory=ROOT)
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, "http://127.0.0.1:%d" % srv.server_address[1]


MTR_TT = {"TSW": (3, 8, 13), "CEN": (5, 11, 17), "TST": (4, 9, 14), "ADM": (2, 7, 12), "CHW": (6, 12, 18)}
MTR_DEST = {"TSW": "CEN", "CEN": "TSW", "TST": "CEN", "ADM": "CHW", "CHW": "ADM"}
MTR_CALLS = []


def mtr_payload(url):
    q = parse_qs(urlparse(url).query)
    line = q.get("line", [""])[0]
    sta = q.get("sta", [""])[0]
    MTR_CALLS.append((line, sta))
    tt = MTR_TT.get(sta, (3, 8, 13))
    dest = MTR_DEST.get(sta, "CEN")
    return {"status": 1, "message": "successful", "data": {line + "-" + sta: {
        "UP": [{"valid": "Y", "ttnt": str(x), "dest": dest, "plat": "1", "time": ""} for x in tt],
        "DOWN": [],
    }}}


def run_context(browser, base, cfg, start_hash, hh=7, mm=50):
    now = datetime(2026, 12, 21, hh, mm, tzinfo=HK_TZ)  # 星期一（工作日）
    now_ms = int(now.timestamp() * 1000)
    errors, console = [], []
    ctx = browser.new_context(viewport={"width": 390, "height": 844}, locale="zh-HK", has_touch=True, service_workers="block")
    page = ctx.new_page()
    page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))
    page.on("console", lambda m: console.append(m.text) if m.type == "error" and "ERR_FAILED" not in m.text else None)
    page.on("dialog", lambda d: d.accept())

    def route_handler(route):
        url = route.request.url
        if url.startswith(base):
            route.continue_()
        elif "rt.data.gov.hk" in url and "getSchedule" in url:
            route.fulfill(status=200, content_type="application/json", headers={"Access-Control-Allow-Origin": "*"},
                          body=json.dumps(mtr_payload(url), ensure_ascii=False))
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
    page.wait_for_timeout(400)
    return ctx, page, errors, console


def assert_no_overflow(page, label):
    m = page.evaluate("""() => {
      const screen = document.querySelector('.screen');
      const cms = document.querySelector('.cms');
      return {iw: innerWidth, sw: document.documentElement.scrollWidth,
              screenSw: screen ? screen.scrollWidth : 0, screenCw: screen ? screen.clientWidth : 0,
              cmsSw: cms ? cms.scrollWidth : 0, cmsCw: cms ? cms.clientWidth : 0};
    }""")
    assert m["sw"] <= m["iw"] + 1, (label, "doc overflow", m)
    assert m["screenSw"] <= m["screenCw"] + 1, (label, "screen overflow", m)
    assert m["cmsSw"] <= m["cmsCw"] + 1, (label, "cms overflow", m)


def parse_cfg(page, legs, deadline="09:00", off="", ret=None, walk=6):
    raw = {"v": 2, "legs": legs, "deadline": deadline, "offWork": off, "days": [1, 2, 3, 4, 5],
           "walkMode": "manual", "walkMin": walk, "bufferMin": 0, "savedAt": 1}
    if ret:
        raw["ret"] = ret
    return page.evaluate("raw => window.NextBusCommute.parse(raw)", raw)


def main():
    srv, base = start_server()
    failures = []
    with sync_playwright() as p:
        args = {"headless": True, "args": ["--no-sandbox"]}
        if CHROMIUM:
            args["executable_path"] = CHROMIUM
        browser = p.chromium.launch(**args)

        # ---------- A. 港鐵直達：儲存 → 出門教練即時狀態 ----------
        ctx, page, errors, console = run_context(browser, base, None, "#/commute")
        try:
            cfg = parse_cfg(page, [{"k": "mtr", "line": "TWL", "from": "TSW", "to": "CEN"}])
            assert cfg and cfg["mode"] == "mtr" and cfg["legs"][0]["rideMin"] == 32, cfg
            page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
            page.reload(wait_until="domcontentloaded")
            page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
            page.wait_for_selector(".cms.cmj .cmj-live", timeout=10000)
            page.wait_for_function("document.querySelector('.cmj-live-headline') && document.querySelector('.cmj-live-headline').textContent.indexOf('而家走') > -1", timeout=10000)
            live = page.inner_text(".cmj-live")
            assert "下一班約 8 分鐘後" in live, live
            assert "到公司仲有約 30 分鐘走盞" in live, live
            assert "港鐵按官方站序、首末班同班距估算" in live, live
            assert page.locator(".cmj-eta-chip.on").count() == 1, live
            assert "8 分" in page.inner_text(".cmj-eta-chip.on"), live
            assert page.locator(".cmj-eta-chip.off").count() == 1, live
            assert_no_overflow(page, "A dashboard")
            assert not errors, errors
            print("A. MTR direct live dashboard OK")
        except Exception as e:
            failures.append(("A", str(e)))
            print("A FAILED:", e)
        finally:
            ctx.close()

        # ---------- B. 港鐵設定表單：選站 → 摘要更新 → 儲存 ----------
        ctx, page, errors, console = run_context(browser, base, None, "#/commute?edit=1&part=am")
        try:
            cfg = parse_cfg(page, [{"k": "mtr", "line": "TWL", "from": "TSW", "to": "CEN"}])
            page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
            page.reload(wait_until="domcontentloaded")
            page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
            page.evaluate("location.hash = '#/commute?edit=1&part=am'")
            page.wait_for_selector("#cmMtrBoard", timeout=10000)
            assert page.input_value("#cmMtrBoard") == "TSW"
            assert page.input_value("#cmMtrAlight") == "CEN"
            j = page.inner_text(".cms .journey")
            assert "港鐵" in j and "荃灣綫" in j and "往中環" in j and "車程約 32 分" in j, j
            assert page.locator(".cms-seg3 button.on").inner_text() == "港鐵"
            page.select_option("#cmMtrAlight", "TST")
            page.wait_for_function("document.querySelector('.cms .journey').textContent.indexOf('尖沙咀') > -1", timeout=5000)
            assert "約 26 分" in page.inner_text(".cms .journey"), page.inner_text(".cms .journey")
            assert_no_overflow(page, "B form")
            page.click("[data-act='commuteSave']")
            page.wait_for_timeout(900)
            saved = page.evaluate("JSON.parse(localStorage.getItem('bt.commute') || 'null')")
            assert saved and saved["mode"] == "mtr", saved
            assert saved["legs"][0]["from"] == "TSW" and saved["legs"][0]["to"] == "TST", saved["legs"]
            assert saved["boardStop"] == "MTR|TSW" and saved["alightStop"] == "MTR|TST", saved
            page.wait_for_selector(".cms.cmj", timeout=8000)
            assert not errors, errors
            print("B. MTR edit form + save OK")
        except Exception as e:
            failures.append(("B", str(e)))
            print("B FAILED:", e)
        finally:
            ctx.close()

        # ---------- C. 一次轉乘（港鐵→港鐵）：決策、摘要卡、legs 卡 ----------
        ctx, page, errors, console = run_context(browser, base, None, "#/commute")
        try:
            cfg = parse_cfg(page, [
                {"k": "mtr", "line": "TWL", "from": "TSW", "to": "ADM"},
                {"k": "mtr", "line": "ISL", "from": "ADM", "to": "CHW", "xferMin": 4},
            ], walk=5)
            assert cfg and cfg["mode"] == "transfer" and len(cfg["legs"]) == 2, cfg
            assert cfg["legs"][1]["xferMin"] == 4 and "金鐘站" in cfg["legs"][1]["xferName"], cfg["legs"]
            page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
            page.reload(wait_until="domcontentloaded")
            page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
            page.wait_for_function("document.querySelector('.cmj-live-headline') && document.querySelector('.cmj-live-headline').textContent.indexOf('等 1 分鐘') > -1", timeout=10000)
            live = page.inner_text(".cmj-live")
            assert "下一班約 8 分鐘後" in live and "到公司仲有約 3 分鐘走盞" in live, live
            assert "轉乘" in live and "等 1 分" in live and "第二程" in live and "班距估算" in live, live
            dash = page.inner_text(".cms.cmj")
            assert "轉乘 1 次" in dash and "荃灣綫" in dash and "港島綫" in dash, dash[:400]
            assert "荃灣站 → 柴灣站（轉乘 1 次）" in dash, dash[:400]
            assert_no_overflow(page, "C dashboard")
            page.evaluate("location.hash = '#/commute?edit=1&part=am'")
            page.wait_for_selector(".legs-card", timeout=10000)
            legs_txt = page.inner_text(".legs-card")
            for want in ["荃灣綫", "荃灣站 → 金鐘站", "約 30 分", "14 站 · 往中環方向", "金鐘站轉乘", "站內步行約 4 分",
                         "港島綫", "金鐘站 → 柴灣站", "約 24 分", "11 站 · 往柴灣方向", "更換行程"]:
                assert want in legs_txt, (want, legs_txt)
            j = page.inner_text(".cms .journey")
            assert "轉乘 1 次" in j and "往柴灣" in j and "於 金鐘站 轉乘" in j and "全程約 60 分" in j, j
            assert page.locator(".cms-seg3 button.on").inner_text() == "轉乘"
            assert_no_overflow(page, "C form")
            assert not errors, errors
            print("C. MTR transfer live + summary + legs card OK")
        except Exception as e:
            failures.append(("C", str(e)))
            print("C FAILED:", e)
        finally:
            ctx.close()

        # ---------- D. 港鐵返程（下班設定）：表單 → 儲存 → 下班第一班 ----------
        ctx, page, errors, console = run_context(browser, base, None, "#/commute")
        try:
            cfg = parse_cfg(page, [{"k": "mtr", "line": "TWL", "from": "TSW", "to": "CEN"}], deadline="09:00", off="18:00",
                            ret={"v": 2, "legs": [{"k": "mtr", "line": "TWL", "from": "CEN", "to": "TSW"}], "walkMin": 5, "home": None})
            assert cfg and cfg["ret"] and cfg["ret"]["mode"] == "mtr", cfg
            page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
            page.reload(wait_until="domcontentloaded")
            page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
            page.evaluate("location.hash = '#/commute?edit=1&part=pm'")
            page.wait_for_selector("#cmRetMtrBoard", timeout=10000)
            assert page.input_value("#cmRetMtrBoard") == "CEN", page.input_value("#cmRetMtrBoard")
            assert page.input_value("#cmRetMtrAlight") == "TSW", page.input_value("#cmRetMtrAlight")
            ret_sum = page.inner_text(".cms .journey")
            assert "下班時間" in ret_sum and "中環站" in ret_sum and "往荃灣" in ret_sum and "收工" in ret_sum, ret_sum
            page.click("[data-act='commuteSave']")
            page.wait_for_timeout(900)
            saved = page.evaluate("JSON.parse(localStorage.getItem('bt.commute') || 'null')")
            assert saved and saved["ret"] and saved["ret"]["mode"] == "mtr", saved and saved.get("ret")
            assert saved["ret"]["legs"][0]["from"] == "CEN" and saved["ret"]["legs"][0]["to"] == "TSW", saved["ret"]["legs"]
            assert not errors, errors
            print("D. MTR return form + save OK")
        except Exception as e:
            failures.append(("D", str(e)))
            print("D FAILED:", e)
        finally:
            ctx.close()

        # ---------- E. 18:05 港鐵下班第一班狀態 ----------
        ctx, page, errors, console = run_context(browser, base, None, "#/commute", hh=18, mm=5)
        try:
            cfg = parse_cfg(page, [{"k": "mtr", "line": "TWL", "from": "TSW", "to": "CEN"}], deadline="09:00", off="18:00",
                            ret={"v": 2, "legs": [{"k": "mtr", "line": "TWL", "from": "CEN", "to": "TSW"}], "walkMin": 5, "home": None})
            page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
            page.reload(wait_until="domcontentloaded")
            page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)
            page.wait_for_function("document.querySelector('.cmj-live-headline') && document.querySelector('.cmj-live-headline').textContent.indexOf('下班第一班') > -1", timeout=10000)
            live = page.inner_text(".cmj-live")
            assert "放工第一班" in live and "第一班" in live and "18:10" in live and "仲有" in live and "5 分" in live, live
            assert_no_overflow(page, "E return dashboard")
            assert not errors, errors
            print("E. MTR return live dashboard OK")
        except Exception as e:
            failures.append(("E", str(e)))
            print("E FAILED:", e)
        finally:
            ctx.close()

        browser.close()
    srv.shutdown()
    print("\nFAILURES:", len(failures))
    for f in failures:
        print(" -", f)
    if failures:
        raise SystemExit(1)
    print("COMMUTE SETTINGS v2.12.18 CHECK OK")


if __name__ == "__main__":
    main()