## 2026-12-17 · 方案 2 Phase 1：政府 3D 行人路網試點（葵青／荃灣）

- 新增 `scripts/build_ped_tiles.py`：由地政總署 CSDI「三維行人道路網」ArcGIS REST 分頁抓取，按 0.01°（約 1km）網格生成 6 個葵青／荃灣試點圖塊，保留 3D 高程、路段類型、室內外、有蓋、輪椅、方向等欄位
- 新增 `ped-router.js`：瀏覽器端合併多圖塊（水平 1.2m／垂直 0.8m 節點去重，避免天橋與地面誤接）、最近路段吸附、方向約束、A* 最短路線，回傳距離、分鐘、途經道路與 GeoJSON
- 新增 `ped-pilot.html`：獨立試點頁，同一地圖對照「政府路網」藍實線與「OSRM」橙虛線，預設由 22.3655,114.136 步行至九巴 31「葵涌屏麗徑」站，重現截圖中經寶星廣場／葵星中心一帶的捷徑
- 實測政府路網 253 米（約 3 分鐘），OSRM 337 米（約 4 分鐘），少走 84 米，途經「行人道 → 青山公路－葵涌段」；另以 22.363,114.136 測試政府路網 552 米較 OSRM 長，確認正式接入時必須與 OSRM／Valhalla 比較後取最短
- GitHub Pages 建置會複製 `ped-pilot.html`、`ped-router.js` 與 `ped-tiles/`，`sw.js` 對 `/ped-tiles/` 使用 Cache First；新增 `scripts/verify_ped_pilot.py` 校驗圖塊完整性與 A* 路線結果

