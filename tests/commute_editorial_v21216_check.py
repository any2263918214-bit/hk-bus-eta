#!/usr/bin/env python3
import json, os, sys, traceback
from datetime import datetime, timedelta, timezone
from playwright.sync_api import sync_playwright

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, 'tests'))
import map_live_check as M

HK_TZ = timezone(timedelta(hours=8))

def make_stops():
    rnet, ri, stops = M.load_rnet95()
    return stops

def scenario_defs():
    return [
        dict(name='working_seed', time=(2026,12,19,16,37,20), snapshot=True, geo='dest', retEta=[62,78], expect=['收工倒數','17:39','17:35','4分','早上出門方案','全程','22'], forbid=['36分','早上步行未記錄']),
        dict(name='working_noseed_home', time=(2026,12,19,16,37,20), snapshot=False, geo='dest', retEta=[62,78], wait_snap=True, expect=['收工倒數','4分','屋企','22'], forbid=['36分']),
        dict(name='working_noseed_nohome', time=(2026,12,19,16,37,20), snapshot=False, geo='dest', retEta=[62,78], cfg_patch={'ret': {'no_home': True}}, expect=['收工倒數','早上步行未記錄','早上步行路線未記錄','17:39'], forbid=['36分']),
        dict(name='working_no_ret', time=(2026,12,19,16,37,20), snapshot=True, geo='dest', retEta=[], cfg_patch={'offWork':'','ret':None}, expect=['上班中','已到返工時間','尚未設定下班時間','設定下班'], forbid=['後收工','17:39']),
        dict(name='working_off_no_ret', time=(2026,12,19,16,37,20), snapshot=True, geo='dest', retEta=[], cfg_patch={'ret':None}, expect=['收工倒數','尚未設定返程','設定返程'], forbid=['17:39']),
        dict(name='working_far', time=(2026,12,19,16,37,20), snapshot=True, geo='dest', retEta=[5,20,35], expect=['下班班次未到預報範圍'], forbid=['下班後暫無班次']),
        dict(name='return', time=(2026,12,19,17,42,0), snapshot=True, geo='dest', retEta=[1,17], expect=['下班第一班','17:43','放工行去站','4 分鐘'], forbid=['收工倒數']),
        dict(name='rest_late', time=(2026,12,19,18,45,0), snapshot=True, geo='dest', retEta=[2,18], expect=['休息中','今日班次已過'], forbid=['分鐘\n到站']),
        dict(name='morning_go', time=(2026,12,19,7,0,0), snapshot=False, geo='home', retEta=[62,78], morningEta=[8,20], expect=['而家走','早上出門方案','4分','22'], forbid=['早上步行未記錄']),
        dict(name='morning_miss', time=(2026,12,19,7,10,0), snapshot=False, geo='home', retEta=[62,78], expect=['趕唔上'], forbid=[]),
        dict(name='off_day', time=(2026,12,20,7,0,0), snapshot=False, geo='home', retEta=[], expect=['今日唔係通勤日'], forbid=[]),
        dict(name='noeta', time=(2026,12,19,7,0,0), snapshot=False, geo='home', retEta=[], morningEta=[], expect=['暫時未有到站時間'], forbid=[]),
        dict(name='nowalk', time=(2026,12,19,7,0,0), snapshot=False, geo=None, retEta=[], expect=['未能計算步行時間'], forbid=[]),
    ]

def main():
    stops = make_stops()
    board, alight, ret_board, ret_alight = stops[0], stops[2], stops[3], stops[5]
    home = {'name': '屋企', 'la': board['la'] + 0.0012, 'lo': board['lo'] - 0.0015, 'src': 'other'}
    dest = {'name': '和豐工業中心', 'la': alight['la'] + 0.0004, 'lo': alight['lo'] + 0.0001, 'src': 'other'}
    base_cfg = {'v': 1, 'routeKey': 'KMB.95', 'bound': 'O',
           'boardStop': 'KMB|' + board['id'], 'alightStop': 'KMB|' + alight['id'],
           'deadline': '07:30', 'offWork': '17:30',
           'ret': {'routeKey': 'KMB.95', 'bound': 'O', 'boardStop': 'KMB|' + ret_board['id'],
                   'alightStop': 'KMB|' + ret_alight['id'], 'walkMin': 4, 'home': home},
           'days': [1, 2, 3, 4, 5, 6], 'walkMode': 'auto', 'walkMin': None,
           'bufferMin': 2, 'dest': dest}
    sig = '|'.join(['KMB.95', 'O', base_cfg['boardStop'], base_cfg['alightStop'], f"{dest['la']:.5f},{dest['lo']:.5f}"])
    mid = [(home['la'] + board['la']) / 2, (home['lo'] + board['lo']) / 2 + 0.0005]
    morning_rec = {sig: {'path': [[home['la'], home['lo']], mid, [board['la'], board['lo']]],
                     'dist': 297, 'min': 4, 'via': ['屏麗徑', '青山公路'], 'src': 'osrm',
                     'orig': {'la': home['la'], 'lo': home['lo']}, 'origLabel': '屋企', 'at': 0}}

    srv, base = M.start_server()
    failures = []
    with sync_playwright() as p:
        args = {'headless': True, 'args': ['--no-sandbox']}
        if M.CHROMIUM: args['executable_path'] = M.CHROMIUM
        browser = p.chromium.launch(**args)
        for sc in scenario_defs():
            y,mo,d,h,mi,se = sc['time']
            fixed = datetime(y,mo,d,h,mi,se,tzinfo=HK_TZ)
            fixed_ms = int(fixed.timestamp()*1000)
            def iso_rel(mins):
                return (fixed + timedelta(minutes=mins, seconds=30)).isoformat(timespec='seconds')
            cfg = json.loads(json.dumps(base_cfg))
            cfg['savedAt'] = fixed_ms
            patch = sc.get('cfg_patch', {})
            for k,v in patch.items():
                if isinstance(v, dict) and k == 'ret' and v.get('no_home'):
                    cfg['ret']['home'] = None
                else:
                    cfg[k] = v
            morning = {}
            if sc.get('snapshot'):
                rec = json.loads(json.dumps(morning_rec))
                for v in rec.values(): v['at'] = fixed_ms
                morning = rec
            ret_eta = sc.get('retEta', [62,78])
            morn_eta = sc.get('morningEta', [4,19])
            geo = sc.get('geo')
            cgeo = None
            if geo == 'dest': cgeo = {'latitude': dest['la'], 'longitude': dest['lo']}
            elif geo == 'home': cgeo = {'latitude': home['la'], 'longitude': home['lo']}
            errors, console, foot_reqs = [], [], []
            ctx = browser.new_context(viewport={'width': 424, 'height': 1700}, device_scale_factor=1,
                                      locale='zh-HK', service_workers='block', **({'geolocation': cgeo, 'permissions':['geolocation']} if cgeo else {}))
            ctx.add_init_script("window.__fixedNow = %d; Date.now = function(){ return window.__fixedNow; };" % fixed_ms)
            page = ctx.new_page()
            page.on('pageerror', lambda e: errors.append('pageerror: ' + str(e)))
            page.on('console', lambda m: console.append(m.type + ': ' + m.text) if m.type == 'error' and 'ERR_FAILED' not in m.text else None)
            def handler(route, _req=None, *, base=base, stops=stops, board=board, ret_board=ret_board, ret_eta=ret_eta, morn_eta=morn_eta, iso_rel=iso_rel, foot_reqs=foot_reqs):
                url = route.request.url
                if url.startswith(base):
                    if '/ped-tiles/' in url or url.endswith('/index.json'):
                        route.abort(); return
                    route.continue_(); return
                if 'styles/liberty' in url:
                    route.fulfill(status=200, content_type='application/json', body=json.dumps(M.MIN_STYLE)); return
                if '/v1/transport/kmb/route-stop/95/outbound/1' in url:
                    route.fulfill(status=200, content_type='application/json', body=json.dumps({'data': [
                        {'co': 'KMB', 'route': '95', 'bound': 'O', 'service_type': '1', 'seq': s['seq'], 'stop': s['id']}
                        for s in stops]}, ensure_ascii=False)); return
                if '/v1/transport/kmb/stop-eta/' in url:
                    sid = url.rsplit('/', 1)[-1]
                    seq = next((s['seq'] for s in stops if s['id'] == sid), None)
                    data = []
                    if seq == board['seq']:
                        for k, m in enumerate(morn_eta):
                            data.append({'co': 'KMB', 'route': '95', 'dir': 'O', 'service_type': 1, 'seq': 1,
                                         'eta_seq': k + 1, 'eta': iso_rel(m), 'dest_tc': '海貴路公共運輸交匯處', 'rmk_tc': ''})
                    elif seq == ret_board['seq']:
                        for k, m in enumerate(ret_eta):
                            data.append({'co': 'KMB', 'route': '95', 'dir': 'O', 'service_type': 1, 'seq': int(ret_board['seq']),
                                         'eta_seq': k + 1, 'eta': iso_rel(m), 'dest_tc': '海貴路公共運輸交匯處', 'rmk_tc': ''})
                    route.fulfill(status=200, content_type='application/json', body=json.dumps({'data': data}, ensure_ascii=False)); return
                if 'search.kmb.hk' in url and 'action=getjtbyfromtostop' in url:
                    route.fulfill(status=200, content_type='application/json', headers={'Access-Control-Allow-Origin': '*'},
                                  body=json.dumps({'data': {'Journey_time': '720'}, 'result': True})); return
                if '/v1/transport/kmb/route/?' in url:
                    route.fulfill(status=200, content_type='application/json', body=json.dumps({'data': [
                        {'route': '95', 'bound': 'O', 'service_type': '1', 'orig_tc': '佐敦（渡華路）', 'dest_tc': '海貴路公共運輸交匯處'}]}, ensure_ascii=False)); return
                if '/v1/transport/kmb/stop' in url:
                    route.fulfill(status=200, content_type='application/json', body=json.dumps({'data': [
                        {'stop': s['id'], 'name_tc': s['name'], 'name_en': '', 'lat': str(s['la']), 'long': str(s['lo'])}
                        for s in stops]}, ensure_ascii=False)); return
                if 'routing.openstreetmap.de/routed-foot/route/v1/foot/' in url:
                    coords = url.split('/route/v1/foot/', 1)[1].split('?', 1)[0]
                    a, b = coords.split(';')
                    alo, ala = [float(x) for x in a.split(',')]
                    blo, bla = [float(x) for x in b.split(',')]
                    foot_reqs.append((ala, alo, bla, blo))
                    route.fulfill(status=200, content_type='application/json', body=json.dumps({
                        'code': 'Ok', 'routes': [{'distance': 297, 'duration': 240,
                            'geometry': {'type': 'LineString', 'coordinates': [[alo, ala], [(alo+blo)/2, (ala+bla)/2+0.0003], [blo, bla]]},
                            'legs': [{'steps': [{'name': '屏麗徑', 'distance': 120, 'maneuver': {'type': 'turn'}}]}]}]})); return
                if 'valhalla' in url:
                    route.abort(); return
                route.abort()
            page.route('**/*', handler)
            page.goto(base + '/index.html', wait_until='domcontentloaded')
            page.wait_for_function('window.NextBusCommute && window.__nextBusData', timeout=20000)
            page.evaluate('([c,m]) => { localStorage.setItem("bt.commute", JSON.stringify(c)); localStorage.setItem("bt.cmMorningWalk.v1", JSON.stringify(m)); }', [cfg, morning])
            page.reload(wait_until='domcontentloaded')
            page.evaluate('location.hash="#/commute"')
            page.wait_for_selector('.cmv-cover', timeout=8000)
            page.wait_for_timeout(2600 if not sc.get('wait_snap') else 4200)
            body = page.inner_text('.cmv')
            cover = page.inner_text('.cmv-cover')
            snap = page.evaluate('JSON.parse(localStorage.getItem("bt.cmMorningWalk.v1") || "{}")')
            metrics = page.evaluate('''() => { const c=document.querySelector('.cmv'); const s=document.querySelector('#screen')||document.querySelector('.screen')||document.documentElement; return {w: innerWidth, sw: document.documentElement.scrollWidth, cw: Math.round(c.getBoundingClientRect().width), ch: Math.round(c.getBoundingClientRect().height), screenSw: s.scrollWidth, screenCw: s.clientWidth}; }''')
            # check OSRM requests from current work origin -> morning board
            bad_req = [r for r in foot_reqs if abs(r[0]-dest['la'])<1e-4 and abs(r[1]-dest['lo'])<1e-4 and abs(r[2]-board['la'])<0.002 and abs(r[3]-board['lo'])<0.002]
            missing = [t for t in sc['expect'] if t not in body]
            present_forbidden = [t for t in sc['forbid'] if t in body]
            snap_ok = True
            if sc['name'] == 'working_seed':
                vals = list(snap.values())
                snap_ok = bool(vals) and vals[0].get('min') == 4 and vals[0].get('origLabel') == '屋企'
            elif sc['name'] == 'working_noseed_home':
                vals = list(snap.values())
                snap_ok = bool(vals) and vals[0].get('min') == 4 and vals[0].get('origLabel') == '屋企'
            print('\n=== %s ===' % sc['name'])
            print('cover:', cover.replace('\n',' | ')[:230])
            print('metrics:', metrics, 'errs:', errors, 'console:', console[:3])
            if errors or metrics['sw'] > metrics['w'] + 1 or metrics['screenSw'] > metrics['screenCw'] + 1:
                failures.append((sc['name'], 'layout/js error', errors, metrics))
            if missing:
                failures.append((sc['name'], 'missing', missing))
            if present_forbidden:
                failures.append((sc['name'], 'forbidden', present_forbidden))
            if bad_req:
                failures.append((sc['name'], 'gps recompute of morning walk', bad_req))
            if not snap_ok:
                failures.append((sc['name'], 'snapshot not as expected', snap))
            print('foot reqs:', len(foot_reqs), 'bad:', len(bad_req), 'missing:', missing, 'forbid:', present_forbidden)
            ctx.close()
        browser.close()
    srv.shutdown()
    print('\nFAILURES:', len(failures))
    for f in failures: print(' -', f)
    if failures: sys.exit(1)

if __name__ == '__main__':
    main()