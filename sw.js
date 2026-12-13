/* 最小 service worker：让浏览器把它当作可安装的 Web App；不做缓存，避免班次数据过期 */
self.addEventListener('install', function(){ self.skipWaiting(); });
self.addEventListener('activate', function(e){ e.waitUntil(self.clients.claim()); });
self.addEventListener('fetch', function(){ /* 全部走网络 */ });
