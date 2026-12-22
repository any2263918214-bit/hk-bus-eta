/* Service Worker：① 讓 Chrome 判定這個站台「可安裝」（installability 要求 SW 有 fetch 處理）；
   ② 斷網時仍能打開 app 外殼（站序、站名、車資都內嵌在頁面，離線仍有價值）；
   ③ 快取同源地圖庫與運輸署官方線形/地圖底圖，重複開圖唔使再等網絡。
   ETA 接口一律直連網絡、絕不快取，避免把舊班次當成實時。 */
const SHELL = 'shell-v42';
const MAPCACHE = 'map-v1';
const GEOCACHE = 'geo-v2';
const SHELL_KEY = '/__offline_shell__';
const KEEP = [SHELL, MAPCACHE, GEOCACHE];

self.addEventListener('install', function(){
  self.skipWaiting();
});

self.addEventListener('activate', function(e){
  e.waitUntil(
    caches.keys().then(function(keys){
      return Promise.all(keys.filter(function(k){ return KEEP.indexOf(k) < 0; }).map(function(k){ return caches.delete(k); }));
    }).then(function(){ return self.clients.claim(); })
  );
});

async function swCacheFirst(req, name, ignoreSearch){
  const cache = await caches.open(name);
  const hit = ignoreSearch ? await cache.match(req, {ignoreSearch: true}) : await cache.match(req);
  if(hit) return hit;
  const res = await fetch(req);
  if(res && res.ok) cache.put(req, res.clone());
  return res;
}

async function swStaleWhileRevalidate(req, name){
  const cache = await caches.open(name);
  const hit = await cache.match(req);
  const net = fetch(req).then(function(res){
    if(res && res.ok) cache.put(req, res.clone());
    return res;
  });
  if(hit){
    net.catch(function(){});
    return hit;
  }
  try{
    return await net;
  }catch(err){
    return new Response('', {status: 503, statusText: 'Offline'});
  }
}

self.addEventListener('fetch', function(e){
  const req = e.request;
  if(req.method !== 'GET') return;
  const url = new URL(req.url);
  /* 官方 ETA / 靜態資料接口交給瀏覽器直接連網，不進快取 */
  if(/data\.etabus\.gov\.hk|rt\.data\.gov\.hk|data\.etagmb\.gov\.hk|map\.gov\.hk/.test(url.hostname)) return;
  /* 運輸署 CSDI 官方線形：幾乎不變，先用快取並背景更新（重開路線圖即時） */
  if(url.hostname === 'portal.csdi.gov.hk' && url.pathname.indexOf('/FeatureServer/') > -1){
    e.respondWith(swStaleWhileRevalidate(req, GEOCACHE));
    return;
  }
  /* OpenFreeMap 圖層／樣式／字型：同樣用快取優先策略，加快重複開圖 */
  if(url.hostname === 'tiles.openfreemap.org'){
    e.respondWith(swStaleWhileRevalidate(req, MAPCACHE));
    return;
  }
  if(url.origin !== self.location.origin) return;

  /* 同源自托管地圖庫：Cache First（URL 帶 ?v= 版本，換版號即重新下載） */
  if(/\/maplibre-gl\.(js|css)$/.test(url.pathname)){
    e.respondWith(swCacheFirst(req, SHELL, false).catch(function(){ return fetch(req); }));
    return;
  }

  /* 全量走線包（所有巴士／港鐵巴士方向）：同源靜態資產，Cache First，離線可用 */
  if(/\/route-geo\.js$/.test(url.pathname)){
    e.respondWith(swCacheFirst(req, GEOCACHE, false).catch(function(){ return fetch(req); }));
    return;
  }

  /* 政府 3D 行人路網圖塊：每 1km 圖塊近乎不變，Cache First，第二次開圖唔使再下載 */
  if(/\/ped-tiles\//.test(url.pathname)){
    e.respondWith(swCacheFirst(req, GEOCACHE, false).catch(function(){ return fetch(req); }));
    return;
  }

  if(req.mode === 'navigate'){
    e.respondWith((async function(){
      try{
        const res = await fetch(req, {cache: 'no-store'});
        if(res && res.ok){
          const cache = await caches.open(SHELL);
          cache.put(SHELL_KEY, res.clone()); /* 固定鍵：入口是 /app/x 還是 /app/x/index.html 都能回落 */
        }
        return res;
      }catch(err){
        const cache = await caches.open(SHELL);
        const hit = await cache.match(SHELL_KEY);
        if(hit) return hit;
        return new Response('<!doctype html><meta charset="utf-8"><body style="font:16px -apple-system,sans-serif;padding:32px">'
          + '<h2>離線</h2><p>這個頁面還沒成功載入過，暫時無法離線打開。請連網後重新整理一次。</p>',
          {headers: {'content-type': 'text/html; charset=utf-8'}});
      }
    })());
  }
});