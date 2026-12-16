#!/usr/bin/env python3
"""One-time, idempotent source migration for index.html (2026-12-16 P0 fixes).

This script exists only to bootstrap the "repo is the single source of truth"
change: the previous publish pipeline lived outside the repo, so the first
fixed index.html has to be produced inside GitHub Actions. Once it has run
(the workflow commits index.html), this file is deleted.

Usage: python3 scripts/apply_pending_fixes.py [index.html]
"""
import re
import sys

NEW_HEAD = '''<!DOCTYPE html>
<html lang="zh-HK" data-theme="light">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="description" content="香港巴士、專線小巴、港鐵巴士及港鐵重鐵實時到站、路線規劃與下車提醒">
<meta property="og:title" content="到站 · 實時公交">
<meta property="og:description" content="香港巴士、專線小巴、港鐵巴士及港鐵重鐵實時到站、路線規劃與下車提醒">
<meta property="og:type" content="website">
<meta property="og:image" content="icon-512.png">
<meta name="theme-color" content="#F4F5F1">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-title" content="到站">
<meta name="apple-mobile-web-app-status-bar-style" content="default">
<link rel="manifest" href="manifest.json">
<link rel="serviceworker" href="sw.js">
<link rel="apple-touch-icon" sizes="192x192" href="icon-192.png">
<link rel="icon" type="image/png" sizes="192x192" href="icon-192.png">

<title>到站 · 實時公交</title>
'''

NEW_CSS = ('<link rel="stylesheet" href="https://fastly.jsdelivr.net/npm/maplibre-gl@5.6.0/dist/maplibre-gl.css" '
           'integrity="sha384-Nq6PQ+9vJPvw7U/VfDELyrWoGQMsy0gi6QShhaSrGzkpF5KkM40csg2leky+YMTd" crossorigin="anonymous" '
           'onerror="this.onerror=null;this.href=\'https://cdnjs.cloudflare.com/ajax/libs/maplibre-gl/5.6.0/maplibre-gl.min.css\';'
           'this.integrity=\'sha384-GriUtmHM/C5kppqM+je9BCInk5YLY4k8/MEXQNSB9gE0BLi6af+iFZlypsIX+LE6\'">')

OLD_MAIN = '<main class="screen anim" id="screen"></main>'
NEW_MAIN = '<main class="screen anim" id="screen"><div style="padding:48px 24px;font-size:14px;color:#6B7974">載入中…</div></main>'

NEW_DECODE = '''(async function(){
async function __decodePack(){
  const bin=atob(__PACK);
  const u8=new Uint8Array(bin.length);
  for(let i=0;i<bin.length;i++) u8[i]=bin.charCodeAt(i);
  if(typeof DecompressionStream==='function'){
    try{
      const stream=new Blob([u8]).stream().pipeThrough(new DecompressionStream('gzip'));
      const buf=await new Response(stream).arrayBuffer();
      return JSON.parse(new TextDecoder('utf-8').decode(buf));
    }catch(e){}
  }
  return JSON.parse(pako.inflate(u8,{to:'string'}));
}
let __DATA;
try{
  __DATA=await __decodePack();
}catch(err){
  const sc=document.getElementById('screen');
  if(sc) sc.innerHTML='<div style="padding:48px 24px;font:15px/1.8 -apple-system,BlinkMacSystemFont,sans-serif;color:#3F4B47"><b>資料載入失敗</b><br>請重新整理頁面再試。</div>';
  return;
}
const CODATA=__DATA.CODATA;;
;
const GMB_DATA=__DATA.GMB_DATA;;
;
const MTR_DATA=__DATA.MTR_DATA;;
const FAREFULL=__DATA.FAREFULL;;
;
'''

OLD_PD = '''function pdLoadLib(){
  if(typeof maplibregl!=='undefined') return Promise.resolve(true);
  if(!pdLibP){
    const urls=[
      'https://fastly.jsdelivr.net/npm/maplibre-gl@5.6.0/dist/maplibre-gl.js',
      'https://cdnjs.cloudflare.com/ajax/libs/maplibre-gl/5.6.0/maplibre-gl.min.js',
      'https://cdn.jsdelivr.net/npm/maplibre-gl@5.6.0/dist/maplibre-gl.js'
    ];
    pdLibP=new Promise(function(res){
      let i=0;
      const next=function(){
        if(typeof maplibregl!=='undefined'){ res(true); return; }
        if(i>=urls.length){ res(false); return; }
        const sc=document.createElement('script');
        sc.src=urls[i++];
        sc.crossOrigin='anonymous';
        sc.onload=function(){ res(typeof maplibregl!=='undefined'); };
        sc.onerror=next;
        document.head.appendChild(sc);
      };
      next();
    });
  }
  return pdLibP;
}'''
NEW_PD = '''function pdLoadLib(){
  if(typeof maplibregl!=='undefined') return Promise.resolve(true);
  if(!pdLibP){
    const urls=[
      ['https://fastly.jsdelivr.net/npm/maplibre-gl@5.6.0/dist/maplibre-gl.js', 'sha384-GfxBM9x46BaAFxtCq39Fxir8fNZ4VDnwgfi6Kzi5/F1tAFsm0amuuV8kd+Pxzuf/'],
      ['https://cdnjs.cloudflare.com/ajax/libs/maplibre-gl/5.6.0/maplibre-gl.min.js', 'sha384-/fkW0eF+JadmqTh/3DP/LoBDPsacir3SNbnZ8aD7sozuTkUVhgCNHPSBfJura3aL'],
      ['https://cdn.jsdelivr.net/npm/maplibre-gl@5.6.0/dist/maplibre-gl.js', 'sha384-GfxBM9x46BaAFxtCq39Fxir8fNZ4VDnwgfi6Kzi5/F1tAFsm0amuuV8kd+Pxzuf/']
    ];
    pdLibP=new Promise(function(res){
      let i=0;
      const next=function(){
        if(typeof maplibregl!=='undefined'){ res(true); return; }
        if(i>=urls.length){ res(false); return; }
        const u=urls[i++];
        const sc=document.createElement('script');
        sc.src=u[0];
        sc.integrity=u[1];
        sc.crossOrigin='anonymous';
        sc.onload=function(){ res(typeof maplibregl!=='undefined'); };
        sc.onerror=next;
        document.head.appendChild(sc);
      };
      next();
    });
  }
  return pdLibP;
}'''

OLD_EN = '''  function ensureLib(){
    if(typeof maplibregl !== 'undefined') return Promise.resolve(true);
    if(libP) return libP;
    libP = new Promise(function(resolve){
      const s = document.createElement('script');
      s.src = 'https://fastly.jsdelivr.net/npm/maplibre-gl@5.6.0/dist/maplibre-gl.js';
      s.crossOrigin = 'anonymous';
      s.onload = function(){ resolve(typeof maplibregl !== 'undefined'); };
      s.onerror = function(){ resolve(false); };
      document.head.appendChild(s);
    });
    return libP;
  }'''
NEW_EN = '''  function ensureLib(){
    if(typeof maplibregl !== 'undefined') return Promise.resolve(true);
    if(typeof pdLoadLib === 'function') return pdLoadLib();
    if(libP) return libP;
    libP = new Promise(function(resolve){
      const s = document.createElement('script');
      s.src = 'https://fastly.jsdelivr.net/npm/maplibre-gl@5.6.0/dist/maplibre-gl.js';
      s.crossOrigin = 'anonymous';
      s.onload = function(){ resolve(typeof maplibregl !== 'undefined'); };
      s.onerror = function(){ resolve(false); };
      document.head.appendChild(s);
    });
    return libP;
  }'''

OLD_MAP = '''    const m = new maplibregl.Map({container: el, style: styleUrl(th),
      center: [114.16, 22.33], zoom: 13, attributionControl: false,
      dragRotate: false, pitchWithRotate: false, touchPitch: false});
    S.map = m;
    m.on('load', function(){
      paint(m, d);
    });'''
NEW_MAP = '''    let m;
    try{
      m = new maplibregl.Map({container: el, style: styleUrl(th),
        center: [114.16, 22.33], zoom: 13, attributionControl: false,
        dragRotate: false, pitchWithRotate: false, touchPitch: false});
    }catch(err){
      if(el.parentNode) el.parentNode.removeChild(el);
      S.el = null; S.map = null;
      setLoad('地圖暫時無法顯示，路線與站序仍可正常使用');
      return;
    }
    S.map = m;
    let mapLoaded = false;
    const loadTimer = setTimeout(function(){
      if(S.map === m && !mapLoaded) setLoad('地圖載入逾時，路線與站序仍可正常使用');
    }, 12000);
    m.on('load', function(){
      mapLoaded = true;
      clearTimeout(loadTimer);
      paint(m, d);
    });'''

OLD_SHEET = '''    const m = new maplibregl.Map({container: el, style: styleUrl(S.theme),
      center: [114.16, 22.33], zoom: 13, attributionControl: false,
      dragRotate: false, pitchWithRotate: false, touchPitch: false});
    S.smap = m;'''
NEW_SHEET = '''    let m;
    try{
      m = new maplibregl.Map({container: el, style: styleUrl(S.theme),
        center: [114.16, 22.33], zoom: 13, attributionControl: false,
        dragRotate: false, pitchWithRotate: false, touchPitch: false});
    }catch(err){
      if(el.parentNode) el.parentNode.removeChild(el);
      S.smapEl = null;
      setLoad('地圖暫時無法顯示，路線與站序仍可正常使用');
      return;
    }
    S.smap = m;'''


def already_done(s):
    return ('lang="zh-HK"' in s and 'data-inspector-id' not in s
            and 'DecompressionStream' in s and '地圖暫時無法顯示' in s)


def replace_once(s, old, new, label):
    n = s.count(old)
    if n != 1:
        raise SystemExit("[apply] %s: expected exactly 1 match, got %d" % (label, n))
    return s.replace(old, new)


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else "index.html"
    s = open(path, encoding="utf-8").read()
    if already_done(s):
        print("[apply] %s: already migrated, nothing to do" % path)
        return

    # 1. head metadata
    i0 = s.index("<!DOCTYPE html>")
    i1 = s.index('<link rel="preconnect"')
    if i0 != 0:
        raise SystemExit("[apply] unexpected prefix before doctype")
    s = NEW_HEAD + s[i1:]

    # 2. strip host-injected inspector attributes
    n_insp = len(re.findall("data-inspector-id", s))
    s = re.sub(r'\s*data-inspector-id="[^"]*"', "", s)
    print("[apply] removed data-inspector-id: %d" % n_insp)

    # 3. maplibre css SRI + fallback
    s = replace_once(
        s,
        '<link rel="stylesheet" href="https://fastly.jsdelivr.net/npm/maplibre-gl@5.6.0/dist/maplibre-gl.css">',
        NEW_CSS,
        "maplibre css",
    )

    # 4. loading placeholder
    s = replace_once(s, OLD_MAIN, NEW_MAIN, "main placeholder")

    # 5. async decode wrapper around the rest of the app script
    pack_start = s.index('const __PACK="')
    pack_line_end = s.index("\n", pack_start) + 1
    far_marker = "const FAREFULL=__DATA.FAREFULL;;\n;\n"
    far_end = s.index(far_marker, pack_line_end) + len(far_marker)
    s = s[:pack_line_end] + NEW_DECODE + s[far_end:]

    tail_old = "})();\n\n;\n</script></body></html>\n\n\n"
    tail_new = "})();\n\n/* 非同步解壓、資料解析與全部初始化完成 */\n})();\n</script></body></html>\n"
    if not s.endswith(tail_old):
        raise SystemExit("[apply] unexpected tail: %r" % s[-80:])
    s = s[: -len(tail_old)] + tail_new

    # 6. MapLibre loader with SRI (all 3 CDN entries)
    s = replace_once(s, OLD_PD, NEW_PD, "pdLoadLib")
    s = replace_once(s, OLD_EN, NEW_EN, "ensureLib")

    # 7. map creation guards + 12s load timeout
    s = replace_once(s, OLD_MAP, NEW_MAP, "main map block")
    s = replace_once(s, OLD_SHEET, NEW_SHEET, "sheet map block")

    open(path, "w", encoding="utf-8").write(s)
    print("[apply] migrated %s (%d bytes)" % (path, len(s)))


if __name__ == "__main__":
    main()