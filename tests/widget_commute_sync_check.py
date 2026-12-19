#!/usr/bin/env python3
"""Android widget ⇄ web commute snapshot sync check (v2.12).

The Android home-screen widget gets its optional top "出門教練" row from the
same commute config the web app uses.  The web side must attach a `commute`
snapshot to every HKWidgetBridge.sync(...) payload:
  * config with manual walk  -> walkMin from config, rideMin from the official
    KMB journey-time API fixture (not the RNET distance estimate), postWalkMin 0 when no destination
  * destination set          -> hasDest true + destName + postWalkMin resolved
    (state result, cached result, or straight-line fallback — never invented 0)
  * commute removed          -> payload.commute must be explicit null so Android
    clears the stored snapshot
"""
import json
import math
import os
import sys
from datetime import datetime, timedelta, timezone

from playwright.sync_api import sync_playwright

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import map_live_check as M  # noqa: E402

HK_TZ = timezone(timedelta(hours=8))


def kmb_handler(base, stops, eta_mins=(9, 21)):
    def iso_in(mins):
        return (datetime.now(HK_TZ) + timedelta(minutes=mins, seconds=30)).isoformat(timespec="seconds")

    def handler(route):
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
            if seq == "1":
                for k, m in enumerate(eta_mins):
                    data.append({"co": "KMB", "route": "95", "dir": "O", "service_type": 1,
                                 "seq": 1, "eta_seq": k + 1, "eta": iso_in(m),
                                 "dest_tc": "海貴路公共運輸交匯處", "rmk_tc": ""})
            route.fulfill(status=200, content_type="application/json", body=json.dumps({"data": data}, ensure_ascii=False))
        elif "search.kmb.hk" in url and "action=getjtbyfromtostop" in url:
            # Official KMB journey time fixture: 780s = 13 min (RNET distance estimate is 4 min).
            assert "route=95" in url and "bound=1" in url and "serviceType=1" in url, url
            assert "seq1=1" in url and "seq2=3" in url, url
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
    return handler


def expected_ride_min(rnet, ri):
    """Mirror commuteRideLookup: round(tt[cls][0][alight] - tt[cls][0][board]) for today's HK day class."""
    now_hk = datetime.now(HK_TZ)
    wd = (now_hk.weekday() + 1) % 7          # JS getDay: 0 = Sunday
    cls = 6 if wd == 0 else wd - 1
    tt = rnet["T"][ri]
    sc = tt[cls] if len(tt) > cls and tt[cls] else tt[0]
    offs = sc[0]
    diff = float(offs[2]) - float(offs[0])
    return int(math.floor(diff + 0.5))


def main():
    rnet, ri, stops = M.load_rnet95()
    srv, base = M.start_server()
    errors = []
    board, alight = stops[0], stops[2]
    estimate_ride = expected_ride_min(rnet, ri)
    exp_ride = round(780 / 60)
    assert exp_ride > 0 and exp_ride != estimate_ride, (exp_ride, estimate_ride)

    init_js = """
    (function(){
      try{
        window.HKWidgetBridge = {
          sync: function(json){
            try{ (window.__syncs = window.__syncs || []).push(JSON.parse(json)); }catch(e){}
            return true;
          },
          isPro: function(){ return true; }
        };
        var seed = localStorage.getItem('__test_commute_seed');
        if(seed){ localStorage.setItem('bt.commute', seed); localStorage.removeItem('__test_commute_seed'); }
      }catch(e){}
    })();
    """

    with sync_playwright() as p:
        launch_args = {"headless": True, "args": ["--no-sandbox"]}
        if M.CHROMIUM:
            launch_args["executable_path"] = M.CHROMIUM
        browser = p.chromium.launch(**launch_args)
        ctx = browser.new_context(viewport={"width": 390, "height": 844}, locale="zh-HK",
                                  geolocation={"latitude": board["la"] + 0.0015, "longitude": board["lo"] + 0.0012},
                                  permissions=["geolocation"], service_workers="block")
        page = ctx.new_page()
        page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))
        page.add_init_script(init_js)
        page.route("**/*", kmb_handler(base, stops))

        def open_with(cfg):
            page.goto(base + "/index.html")
            page.wait_for_selector(".head", timeout=20000)
            if cfg is not None:
                page.evaluate("c => localStorage.setItem('bt.commute', JSON.stringify(c))", cfg)
            else:
                page.evaluate("localStorage.removeItem('bt.commute')")
            page.evaluate("window.__syncs = []")
            page.goto(base + "/index.html#/commute")
            page.reload()
            page.wait_for_function("window.NextBusCommute && window.__nextBusData", timeout=15000)

        def wait_commute(pred, timeout=25000):
            deadline = datetime.now().timestamp() + timeout / 1000.0
            while datetime.now().timestamp() < deadline:
                snaps = page.evaluate("(window.__syncs || []).filter(s => s.commute !== undefined).map(s => s.commute)")
                for c in snaps:
                    if pred(c):
                        return c
                page.wait_for_timeout(250)
            raise AssertionError("no matching commute snapshot; got: %s" % page.evaluate("(window.__syncs || []).map(s => s.commute)"))

        # ---------- 1. manual walk, no destination ----------
        cfg1 = {"v": 1, "routeKey": "KMB.95", "bound": "O",
                "boardStop": "KMB|" + board["id"], "alightStop": "KMB|" + alight["id"],
                "deadline": "09:00", "days": [0, 1, 2, 3, 4, 5, 6],
                "offWork": "18:00",
                "ret": {"routeKey": "KMB.95", "bound": "O", "boardStop": "KMB|" + alight["id"], "walkMin": 4},
                "walkMode": "manual", "walkMin": 5, "bufferMin": 2, "dest": None, "savedAt": 1700000000000}
        open_with(cfg1)
        c1 = wait_commute(lambda c: c.get("rideMin") is not None)
        assert c1["routeKey"] == "KMB.95" and c1["co"] == "KMB" and c1["routeNo"] == "95" and c1["bound"] == "O", c1
        assert c1["boardStop"] == "KMB|" + board["id"] and c1["boardStopId"] == board["id"], c1
        assert c1["boardName"] == board["name"], (c1.get("boardName"), board["name"])
        assert c1["alightName"] == alight["name"], (c1.get("alightName"), alight["name"])
        assert c1["routeDest"] == "海貴路公共運輸交匯處", c1.get("routeDest")
        assert c1["walkMin"] == 5 and c1["walkEst"] is False, c1
        assert c1["rideMin"] == exp_ride, (c1["rideMin"], exp_ride)
        assert c1["postWalkMin"] == 0 and c1["hasDest"] is False and c1["destName"] == "", c1
        assert c1["deadline"] == "09:00" and c1["bufferMin"] == 2 and len(c1["days"]) == 7, c1
        assert c1["savedAt"] == 1700000000000 and c1["syncedAt"] > 0, c1
        assert abs((c1.get("boardLa") or 0) - board["la"]) < 0.0005 and abs((c1.get("boardLo") or 0) - board["lo"]) < 0.0005, c1
        assert c1.get("destLa") is None and c1.get("destLo") is None, (c1.get("destLa"), c1.get("destLo"))
        assert c1["offWork"] == "18:00" and c1["retRouteKey"] == "KMB.95" and c1["retBound"] == "O", c1
        assert c1["retBoardStop"] == "KMB|" + alight["id"] and c1["retBoardStopId"] == alight["id"], c1
        assert c1["retBoardName"] == alight["name"] and c1["retWalkMin"] == 4, c1
        assert c1["retCo"] == "KMB" and c1["retRouteNo"] == "95" and c1["retRouteDest"] == "海貴路公共運輸交匯處", c1
        print("  ok 1  manual walk + ride from official KMB journey time:", c1["rideMin"], "min")

        # ---------- 2. auto walk + destination -> walk/postWalk never null ----------
        dest = {"name": "和豐工業中心", "la": stops[5]["la"] + 0.0012, "lo": stops[5]["lo"] + 0.0009, "src": "other"}
        cfg2 = dict(cfg1, walkMode="auto", walkMin=None, bufferMin=0, dest=dest, savedAt=1700000001000)
        open_with(cfg2)
        c2 = wait_commute(lambda c: c.get("rideMin") is not None and c.get("walkMin") is not None
                          and c.get("postWalkMin") is not None)
        assert c2["hasDest"] is True and c2["destName"] == "和豐工業中心", c2
        assert isinstance(c2["walkMin"], int) and c2["walkMin"] >= 1, c2
        assert isinstance(c2["postWalkMin"], int) and c2["postWalkMin"] >= 0, c2
        assert c2["walkEst"] in (True, False), c2
        assert abs((c2.get("boardLa") or 0) - board["la"]) < 0.0005 and abs((c2.get("boardLo") or 0) - board["lo"]) < 0.0005, c2
        assert abs((c2.get("destLa") or 0) - dest["la"]) < 1e-9 and abs((c2.get("destLo") or 0) - dest["lo"]) < 1e-9, c2
        print("  ok 2  auto walk + dest:", "walkMin", c2["walkMin"], "walkEst", c2["walkEst"], "postWalkMin", c2["postWalkMin"])

        # ---------- 3. cleared config -> explicit null so Android clears its snapshot ----------
        open_with(None)
        cleared = wait_commute(lambda c: c is None, timeout=15000)
        assert cleared is None
        print("  ok 3  removed commute sends explicit null")

        browser.close()
    srv.shutdown()
    assert not errors, errors
    print("WIDGET COMMUTE SYNC CHECK: ALL PASS")


if __name__ == "__main__":
    main()