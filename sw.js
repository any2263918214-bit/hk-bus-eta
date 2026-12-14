/* Service Worker：只做兩件事 — ① 讓 Chrome 判定這個站台「可安裝」（installability 要求 SW 有 fetch 處理）；
   ② 斷網時仍能打開 app 外殼（站序、站名、車資都內嵌在頁面，離線仍有價值）。
   ETA 接口一律直連網絡、絕不快取，避免把舊班次當成實時。 */
const SHELL = 'shell-v2';
const SHELL_KEY = '/__offline_shell__';

self.addEventListener('install', function(){
  self.skipWaiting();
});

self.addEventListener('activate', function(e){
  e.waitUntil(
    caches.keys().then(function(keys){
      return Promise.all(keys.filter(function(k){ return k !== SHELL; }).map(function(k){ return caches.delete(k); }));
    }).then(function(){ return self.clients.claim(); })
  );
});

self.addEventListener('fetch', function(e){
  const req = e.request;
  if(req.method !== 'GET') return;
  const url = new URL(req.url);
  /* 官方 ETA / 靜態資料接口交給瀏覽器直接連網，不進快取 */
  if(/data\.etabus\.gov\.hk|rt\.data\.gov\.hk|data\.etagmb\.gov\.hk|map\.gov\.hk/.test(url.hostname)) return;
  if(url.origin !== self.location.origin) return;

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
