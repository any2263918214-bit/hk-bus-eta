# 下一班 — Android 桌面小組件（v2.12.67）

「下一班」原生 Android 外殼 + 深色煙熏毛玻璃桌面小組件，原生直連運輸署／九巴／城巴／嶼巴／綠色專線小巴／港鐵巴士官方 ETA（官方到站與班次時間不作估算、不造假班次；出門教練的步行及非九巴車程估算會明確標示）。

## 最新版本（v2.12.67，versionCode 94）

- **全量走線包與實際道路走線判站**：新增 `route-geo.js` 本地走線包（2,871 個頁面方向、3,126 個索引鍵、3,366 條走線），覆蓋九巴／龍運／城巴／新大嶼山／專線小巴／港鐵巴士；官方未提供線形的 255 個方向按官方站序沿實際道路推算並標示
- **範圍**：路線圖、行程規劃地圖與下車提醒統一讀本地走線；Android 原生服務沿用同步 `path`，網頁／原生判站一致；`index.html`／`sw.js`／`route-geo.js` 資產同步（`shell-v42`）
- **驗證**：全量方向匹配測試、瀏覽器路線圖與下車提醒流程、JVM 單元測試與五項靜態校驗全過

## 舊版本（v2.12.64，versionCode 91）

- **修復小工具下班返程卡在「讀取下班班次…」**：`CommuteLogic.returnWindowOpen()` 統一「下班後 4 小時」返程抓取窗，Worker 與 `decide()` 共用同一規則；窗口關閉後（如 18:00 下班、22:00 後）若沒有可確認的返程班次，改為顯示「休息中／已過今日下班趕車時間」，不再永久停留在讀取中或承諾稍後自動重試
- **保留有效班次**：窗口關閉前已抓到或已鎖定的下班返程班次照常顯示；已過班次維持「下班返程已過 · 今日通勤結束」
- **驗證**：JVM 單元測試 114 個全過（新增窗口邊界、失敗狀態過窗與已抓到班次保留測試）；五項靜態校驗全過

## 舊版本（v2.12.62，versionCode 89）

- **下車提醒實時定位與小地圖（WebView 更新，原生程式碼不變）**：開啟下車提醒設定面板即主動請求高精度實時定位，修復誤顯示「未能定位」；預設上車站按地政總署 3D 行人路網官方步行距離排序，選最近且正確方向的上車站；面板內嵌小地圖顯示用戶位置、最近車站及官方步行路線，支援手動改站、恢復自動定位與定位失敗原因提示
- **WebView 定位權限橋接沿用**：Android 原生 `onGeolocationPermissionsShowPrompt` 只對白名單來源及已授權個案放行；由系統設定返回並剛授予定位權限時，網頁自動重試面板實時定位
- **文字**：新文案全部使用規範書面中文，簡體／繁體即時切換；Service Worker 快取升至 `shell-v38`
- **驗證**：JVM 單元測試 110 個全過；五項靜態校驗、`browser_smoke.py` 及下車提醒定位／小地圖／手動改站／權限失敗瀏覽器流程測試全過

## 舊版本（v2.12.61，versionCode 88）

- **下車提醒流程**：選下車站後按定位自動選最近、正確方向的上車站（可手動更改），預設上車站最快到站的官方實時班次為候選，亦可按「更改候選」改選；按「開始等待班車」後進入等待上車狀態，班車到達上車站（候選到達時間前 15 秒，或到達前 45 秒內定位距上車站 80 米內）自動視為已上車並開始下車提醒
- **站序與走廊**：原生 `RideLogic` 加入上車站下限與動態走廊（依定位精度與車速擴闊至 45–160 米），循環線不再跳回上一圈；上車站與下車站相鄰時不提前發「準備下車」；港鐵巴士以官方 `busId` 作車輛級 ETA 兜底，其餘營辦商只按官方路線／方向實時 ETA 輔助，不偽造車輛 ID
- **前後台同步與通知**：WebView 同步 `phase`、`candEta`、`candScheduled`、`boardedAt`、`boardIdx`、`destStopId`、`busId`、`idx`、`lastFix`、`nFired`；App 在前台由網頁發提醒、背景由原生前景服務負責，等待階段常駐通知顯示「等候上車 · 下車提醒」，回到前台合併進度與到站快照並清理；新增可見的定位／通知權限提示、原生測試通知、通知點擊返回路線及持久權限失敗通知
- **文字**：新文案全部使用規範書面中文，簡體／繁體即時切換；Service Worker 快取升至 `shell-v37`
- **驗證**：JVM 單元測試 110 個全過；五項靜態校驗、`browser_smoke.py` 及下車提醒瀏覽器流程測試全過

## 舊版本（v2.12.59，versionCode 86）

- **修正 60 秒詢問負數倒數**：Android `Chronometer` 到 0 後不會自停，會繼續走到 `-00:17`；詢問卡改為不會出現負數的正向「已等 00:17」計時，並顯式關閉倒計時模式，進度條仍按剩餘時間收縮
- **四重到期流轉保障**：進程內 `Handler`＋`AlarmManager.OnAlarmListener`（無需精確鬧鐘權限、按單調時鐘觸發）＋精確 `PendingIntent` alarm＋`WorkManager` 延遲兜底；到期統一轉為「已確認趕上」並收起詢問按鈕
- **早退與前台補漏**：`WidgetUpdateWorker` 滅屏早退前先處理到期事件；`onProcessStart`／`onAppForeground` 重畫前先持久化到期狀態
- **驗證**：JVM 單元測試 101 個全過（新增正向計時、時鐘回撥／跳變與進度夾取測試）；五項靜態校驗、`browser_smoke.py` 全過；Service Worker 快取升至 `shell-v35`

## 舊版本（v2.12.58，versionCode 85）

- **返程狀態文案優化**：出門教練與桌面小工具狀態提示由「下班第一班」統一改為「下班返程」，簡繁模式同形顯示；相關「下班返程已過」等說明同步更新
- **流程不變**：沿用下班返程 ETA 計算、返程設定與 60 秒詢問流轉；「下班返程」為 4 字，大標題套用最大字級
- **驗證**：JVM 單元測試 99 個全過（含 `LangTest` 簡繁資源一致性）；五項靜態校驗、`browser_smoke.py` 及返程狀態瀏覽器渲染檢查全過；Service Worker 快取升至 `shell-v34`

## 舊版本（v2.12.57，versionCode 84）

- **狀態文案優化**：小工具自動確認狀態由「已當作趕上」改為「已確認趕上」，簡體模式顯示「已确认赶上」
- **說明文案統一**：詢問頁腳、補救說明及完成狀態副標題由「視為趕上」改為「按趕上處理」
- **流程不變**：60 秒內未選擇仍自動轉為「已確認趕上」，且該狀態下方不顯示任何選擇按鈕；沿用 v2.12.55 的「趕不上」詢問三分支及 60 秒到期流轉
- **驗證**：JVM 單元測試 99 個全過（`LangTest` 核對「已確認趕上」→「已确认赶上」）；五項靜態校驗、`browser_smoke.py` 及語言切換端到端測試全過；Service Worker 快取升至 `shell-v33`

## 舊版本（v2.12.56，versionCode 83）

- **全介面規範書面中文**：去除所有粵語口語，統一使用規範書面中文；涵蓋網頁版、Android WebView 鏡像、原生設定頁、通知、常駐通知、Toast 及桌面小工具
- **簡體／繁體即時切換**：網頁設定頁新增「語言與文字」卡片；切換後即時更新網頁介面，並透過 JS Bridge 同步 Android 原生偏好、通知頻道及桌面小工具（`getLanguage`／`setLanguage`）；原生新增 `Lang.kt` 及 `values-zh-rCN/strings.xml`
- **動態文字全覆蓋**：小工具 RemoteViews 62 處文字全部經 `Lang.t`／`setLocalizedTextViewText` 輸出；通知、頻道名稱與說明、常駐通知、設定頁及 Toast 同步轉換；placeholder、title、aria-label、確認對話框及動態插入內容亦由 `NextBusLang` 即時轉換
- **沿用 v2.12.55 流程**：「趕不上」→「需要幫你尋找下一班嗎？」；按「需要，幫我找」即時搜尋同線下一班＋附近站最快班次；按「暫時不需要」保留「趕不上」；60 秒無選擇視為趕上並轉「已當作趕上」
- **驗證**：JVM 單元測試 99 個全過（新增 `LangTest` 核對資源與轉換一致性）；五項靜態校驗全過；`browser_smoke.py` 及語言切換端到端測試通過；Service Worker 快取升至 `shell-v32`

## 舊版本（v2.12.55，versionCode 82）

- **「趕不上」詢問三分支流轉**：「趕不上」→「需唔需要幫你搵下一班？」按「需要，幫我搵」→ 即時轉「幫你同時搵緊…」，搜尋同線下一班＋目前位置附近站最快到目的地嘅官方實時班次（最早到達優先，同時間揀步行較少）；按「唔使住」→ 收起詢問，返回原本「趕唔上」出門教練卡，同一程車唔會再重複問；60 秒無選擇 → 視為趕得上，轉「已當作趕上」
- **到站詢問不變**：「趕上車未？」60 秒無回覆 →「已當作趕上」
- **保留到期修正**：Android 13+ `USE_EXACT_ALARM`（Android 12 保留 `SCHEDULE_EXACT_ALARM`）令 60 秒到期 alarm 準時觸發；亮屏／每分鐘 tick 先真正流轉到期事件再重畫，不會停留負數倒數
- **文案**：詢問底部改為「同時搵同線下一班＋附近最快到公司；60 秒無回覆當作趕上」
- **驗證**：JVM 單元測試 97 個全過；五項靜態校驗全過；`assembleRelease`（R8＋lint vital）成功；正式簽名不變；未做新一輪真機回歸；Service Worker 快取升至 `shell-v31`。

## 舊版本（v2.12.54，versionCode 81）

- **修正 60 秒詢問到期唔流轉／負數倒數**：Android 13+ 新增 `USE_EXACT_ALARM`（保留 `SCHEDULE_EXACT_ALARM` 供 Android 12），令 60 秒到期 alarm 準時觸發；「趕上車未？」無回覆準時轉「已當作趕上」；亮屏／每分鐘 tick 重畫前先真正流轉已到期事件，唔會停留喺負數倒數
- **備註**：「趕不上」詢問到期自動搜尋嘅行為已由 v2.12.55 改為「視為趕上」，只有用戶明確按「需要」先自動搜尋

## 舊版本（v2.12.53，versionCode 80）

- **「已當作趕上」小組件佈局優化**：按實際內容高度 142dp 分配收藏行，4×3 尺寸可完整顯示 2 條收藏（原本因最壞情況預算只顯示 1 條、底部大片空白）；「已上車」狀態同樣受惠；收藏抓取行數同步按狀態計算，確保第二條收藏有 ETA 快照
- **「已當作趕上」下方不出現選擇**：該狀態只保留「60 秒無回覆，當作趕上」及預計到達時間，不顯示任何提問或按鈕
- **到站只問一次**：60 秒到站詢問文案改為「趕上車未？」／「趕上了」／「沒趕上」，並標明「只問一次」；同一班次只問一次，選完或 60 秒無回覆後都唔會再重複問
- **驗證**：JVM 單元測試 96 個全過；五項靜態校驗全過；`assembleRelease`（R8＋lint vital）成功；正式簽名不變；未做新一輪真機回歸；Service Worker 快取升至 `shell-v29`。

## 舊版本（v2.12.52，versionCode 79）

- **逐站車程時間表**：路線詳情站牌面板加入入口（ETA 卡下方、下車提醒按鈕上方），底部抽屜可換上車站／班次，查看由該站至下一站、中途站及總站的預計到站時間、累計與本段分鐘；九巴／龍運使用九巴逐站行車時間接口，其他營辦商按運輸署班次表偏移估算並明示「約」與估算來源
- **文案清理**：站牌面板「官方預報，每 20 秒更新」整行移除；車程時間表入口及抽屜不顯示「官方」徽標
- **其他不變**：下車提醒邏輯本輪未改；Service Worker 快取升至 `shell-v28`。

## 舊版本（v2.12.51，versionCode 78）

- **路線規劃起終點只顯示地名**：已選起點／終點嘅欄位唔再於地名後拼接「城巴 930 · 城巴 930A…」等路線清單，避免路線字串搶走所有寬度、令地名被壓到只剩一兩個字；而家地名可佔滿文字區，過長先單行省略。
- **其他不變**：選站清單仍會喺站名下方顯示途經路線同距離作參考；定位、對調、清除、查詢路線同所有計算邏輯完全不變；Service Worker 快取升至 `shell-v27`。

## 舊版本（v2.12.50，versionCode 77）

- **路線頁佈局重構（跟已確認高保真原型）**：頂部「路線」加大至 34px，右側加淺薄荷「巴士 ＋ 港鐵」徽章；移除重複嘅「路線規劃」標題列；主規劃卡改用起點綠點／終點橙紅點加連接線、起點「定位」膠囊按鈕、右側圓形對調按鈕，主卡底部放入全寬「查詢路線」主按鈕同提示。
- **主按鈕狀態更清楚**：未選齊起點終點時「查詢路線」以停用態顯示（仍然可見、唔會跳位），下方提示「選好起點與終點就可以查路線」；選齊後自動變深綠可用態並顯示「點擊查詢，比較巴士與港鐵路線」。原有自動查詢邏輯同路線計算完全不變。
- **常用地點摺成三欄白卡**：家／公司／收藏地點由三張粉彩大卡改為一張白色三欄卡，配薄荷／霧藍／蜜桃柔光圖標；未設定顯示「設定 ›」，已設定顯示地址名同重設按鈕，功能同 `data-act` 完全不變。
- **最近查詢空狀態更緊湊**：由置中大字空白卡改為矮身橫向卡（時鐘圖標＋「還沒有查詢記錄」＋「查過的路線會自動保存，下次一鍵再查」）；有歷史記錄時照常顯示列表同「清除」。
- **深色模式同步適配**：新卡片、徽章、按鈕停用態、常用地點圖標同頁腳都用主題變數＋深色覆蓋，暗色下保持清晰。
- **快取同驗證**：Service Worker `SHELL` 升至 `shell-v26`；JVM 單元測試 94 個全過；`verify_site.py`／`verify_ped_pilot.py`／`verify_p1.py`／`verify_widget_layout.py`／`verify_nearby_index.py` 全過；`assembleRelease` 成功；未做新一輪真機回歸。

## 舊版本（v2.12.49，versionCode 76）

- **到站時間下方只保留次班**：收藏行到站時間下方優先只顯示「次班 N 分」；官方「預定班次」唔再佔用呢一行（即使主班係預定班次，有次班就會正常顯示次班分鐘；冇次班就留空）。行車受阻／暫停／停止等實質營運備註只喺冇次班時先保留。
- **預定班次標示不放寬**：標題列仍按實際情況顯示「預定班次」或「含預定班次」，維持如實區分官方預定班次。
- **到站藍色加深**：`widget_eta_blue` 由 `#5DB3FF` 改為 `#2F8CFF`，`widget_eta_blue_soft` 由 `#A8D4FF` 改為 `#6FB2F8`；預定班次到站數字同實時班次一樣用加深藍色，提升深色煙熏玻璃背景上嘅清晰度。
- **驗證**：JVM 單元測試 94 個全過；`verify_site.py`／`verify_ped_pilot.py`／`verify_p1.py`／`verify_widget_layout.py`／`verify_nearby_index.py` 全過；`assembleRelease` 成功；未做新一輪真機回歸。

## 舊版本（v2.12.48，versionCode 75）

- **P2-12 文案與實際行為對齊**：Web 設定、私隱政策、原生字串同 README 統一改為「亮屏每分鐘刷新；關屏停止 ETA 網絡請求，再亮屏即時刷新」，講清楚「鬧鐘與提醒」只用於亮屏每分鐘精準 tick；Pro 頁同設定頁移除「Pro 通勤小組件準備中」矛盾，列明出門教練同 Android 小工具出門教練已推出內測免費。
- **P2-13 Service Worker 子路徑**：`sw.js` 嘅 `/ped-tiles/` Cache First 判定改為 regex，修正 GitHub Pages 子路徑 `/hk-bus-eta/ped-tiles/...` 永遠唔命中嘅問題。
- **P2-14 耗電／網絡**：移除滅屏每 60 秒本地探測 alarm（亮屏由動態 `SCREEN_ON` 即時刷新；進程被回收就由 15 分鐘 WorkManager 補上）；Worker 下班返程 ETA 最多只抓 4 小時；只有在真有活躍上車事件卡先按事件版式多抓一行；收藏同步只比較 ETA 身分欄位，步行分鐘／位置變唔再強制 `REPLACE` 取消進行中 Worker；步行距離矩陣政府路網失敗時同 `tableBest` 一樣並行 OSRM＋Valhalla，外層超時 4.2→6.5 秒。
- **P2-15 安全／WebView**：自訂 `ACTION_TICK` 搬去非匯出 `WidgetActionReceiver`，匯出嘅 `BusWidgetProvider` 唔再處理自訂 action；`WidgetConfigActivity` 驗證 appWidgetId 屬於本 App；JS Bridge 寫入類方法加白名單頁面檢查；定位權限提示只允許 GitHub Pages 專案或本地 assets 來源；`restoreState` 回 null 重新載入入口頁；新增主畫面 HTTP 4xx／5xx 退回本地 www；Release 開啟 R8 minify 同 release lint vital。
- **P2-16 細節修復**：`cleanRemark` 超 10 字加省略號；港鐵巴士附近站停駛保留「暫停服務」note；儲存小工具設定一律強制即時刷新；夜班跨午夜 deadline 判定由 18:00 改為 12:00（消除 17:59–18:00 一分鐘誤判）；小工具字體縮放最高夾 1.6x 並統一版式量度同 `fitTextSp`；附近站同名聚合由 350 米收緊至 120 米，避免把遠處同名站 ETA 當成就近站。
- **驗證**：JVM 單元測試 94 個全過；`verify_site.py`／`verify_ped_pilot.py`／`verify_p1.py`／`verify_widget_layout.py`／`verify_nearby_index.py` 全過；`assembleRelease`（R8＋lint vital）成功；未做新一輪真機回歸。

## 舊版本（v2.12.47，versionCode 74）

- **P1-5 下車提醒生命週期**：Web 同步加入 `startsAt`；原生 `RideWatchService` 將 `fired`／`startedAt`／`destIdx` 持久化到 SharedPreferences，服務重啟唔會重複通知；同一路線方向改目的地或重新開始會重置舊等級；無效座標站點跳過時同步校正 `destIdx`，唔會令站序位移。
- **P1-6 定位監聽與進度**：`RideLogic.evaluate()` 拒絕未來 `fixAt`，加入與網頁一致嘅「45 秒無有效定位後全線重新定位」，wide 重定位單次最多跳 8 站；`RideWatchService.startLocationUpdates()` 只有真正成功登記 provider 才設 `listening=true`，未啟動會逐 tick 重試；`startForeground()` 失敗會安全停止而唔會崩潰。
- **P1-7 詢問過期操作**：ARRIVAL／MISS_PROMPT 過期後用家明確按「是／不是／關閉」照其實際意願處理，唔會誤寫 `BOARDED_PRESUMED` 或偷偷自動搜尋；只有真正逾時（`onTimeout`）才當自動趕上／自動搜尋。
- **P1-8 Worker 並發**：`WidgetUpdateWorker` 用公平鎖單飛序列化，周期／即時／廣播更新唔會並行覆蓋新快照、`updatedAt` 或重複觸發上車事件。
- **P1-9 港鐵終點方向**：`EtaClient.fetchMtrDetailed()` 未設定／無法解析方向時回傳空 list，唔再當成雙向全收。
- **P1-10 通勤過期／頂欄／返程首班**：舊快照全部班次已過且超過 3 分鐘顯示「資料過期」而唔係「暫時未有班次」；頂欄有已顯示收藏未有快照時唔會借用其他行時間扮已更新；下班後冷啟動仍有實時返程班次時顯示「下班下一班」而唔再長期誤報「休息中」。
- **P1-11 估算來源標示**：`CommuteSnapshot` 新增 `rideEst`（Web 端按九巴官方逐站行車時間 vs 班次表估算區分），小工具在相關判斷副標題標示「步行估算／車程估算／步行、車程估算」。
- **驗證**：JVM 單元測試全過（新增 future fix、wide 重定位、RideWatchLogic reconcile、MTR 終點方向、冷啟動下班下一班等測試）；`verify_site.py`／`verify_ped_pilot.py`／`verify_p1.py` 全過。未做新一輪真機回歸。

## 舊版本（v2.12.46，versionCode 73）

- **P0-1 下車提醒重複通知**：`RideWatchService` 用完整 key（營辦商＋路線＋方向／站）清理 `fired`／`startedAt`，修正 `substringBefore('|')` 令集合每輪被清空、同一等級提醒重複彈出。
- **P0-2 MTR Bus 唔再誤判作港鐵重鐵**：新增 `BoardingLogic.usesRailEta()`；只有港鐵重鐵本身（冇 trip kind 或 `KIND_SAME`）先可以用重鐵 ETA，港鐵巴士及附近替代一律用巴士官方 ETA／排除規則。
- **P0-3 預定班次同實時班次分開**：九巴／城巴／嶼巴／小巴／港鐵巴士完整保留官方備註（英文 `rmk_en`、`busRemark`、`noGPS`、`isScheduled` 等），判定為預定班次嘅 ETA 以小工具「預定班次／含預定班次／預定 · HH:mm 到站」、通知字幕及網頁柔藍色標示，唔再扮實時；Web／Android 一致。
- **P0-4 位置時間同精度貫通**：網頁同步只傳位置自身 fix 時間（`at`）同誤差（`acc`），Android `saveSync`／`LocationHelper`／`updateTrackingLocation`／`TrackingSession` 全程保留，15 分鐘過期或誤差 >200 米唔再當作目前定位；瀏覽器定位錯誤回調唔再空置、撤銷權限即清舊位置，小工具「地圖已定位」只喺 3 分鐘內且精度可信時顯示。
- **驗證**：JVM 單元測試全過（新增 `RideWatchLogicTest`、MTR Bus、預定班次英文備註／港鐵巴士／同步標記測試）；`verify_site.py`／`verify_ped_pilot.py`／`verify_p1.py` 全過。未做新一輪真機回歸。

- **所有狀態收藏行統一寬鬆比例**：唔再只限「今日唔係通勤日」——等 N 分鐘／而家走／偏緊／趕唔上／上班中／休息中／下班返程／返程未能更新／載入／錯誤／上車確認與補救卡等所有狀態，下方收藏行都用同一套放大版式：路線牌 56×50dp、站名最多 25sp、方向最多 16sp、到站大字 40sp／「分」17.5sp、「次班 N 分」14.5／16.5／14.5sp；並按實際右欄文字闊度用 `WidgetLogic.fitTextSp()` 動態揀站名／方向字級，長站名唔會被 ellipsize 截字。原本上車卡專用嘅 compact 細字收藏行已移除。
- **出門教練超大標題完全不變**：44sp 超大判斷字、副標題、頂欄同右欄行為保持原樣，唔會縮小或改位；「今日唔係通勤日」維持右欄隱藏。
- **收藏行自動均分卡片剩餘高度**：`widget_home.xml` 的 `row1`–`row5` 改為 `layout_height="0dp"`＋`layout_weight="1"`，路線牌 XML 預設亦改為 56×50dp（Android 12 以下及初始預覽一致），收藏行按實際量度高度自動撐滿、垂直居中；每次更新明確重設字級／路線牌尺寸，避免 AppWidgetHostView 重用 View 時殘留舊尺寸。
- **行高容量同步校準**：收藏行寬鬆後每行預算由 66.18dp 調至 70.7dp，安全距離 6→2dp；冇出門教練：107／178／249／319／390dp → 1／2／3／4／5 行；有出門教練：185／256／327／397／468dp → 1／2／3／4／5 行（4×3 常用 296dp 維持 2 行）；上車事件模式：281／352／423／493dp → 1／2／3／4 行，避免大字收藏行被裁切。
- **回歸保護**：v2.12.43 的補救卡佈局、同站 ETA 共用、重複提示與通知清理等修復全部保留。
- **驗證**：JVM 單元測試（v2.12.48 已增至 **94 個全部通過**）；`python3 tools/verify_widget_layout.py` **PASS（142 個 View，rows 1–5 weighted，chips 1–5 預設 56×50dp）**；`python3 tools/verify_nearby_index.py` **PASS（stops=11278 routes=3250 mtr=41）**；`verify_site.py`／`verify_ped_pilot.py`／`verify_p1.py` 全過。未做新一輪真機回歸。

## 功能總覽

- 原生 App 以 WebView 載入 APK 內嵌的 `assets/www/index.html`（離線可開，版面隨 APK 版本更新）；對外分享按鈕開啟線上 GitHub Pages。
- 桌面小組件：深色煙熏毛玻璃卡片、路線公司色牌、放大的目的地／上車站名、右邊藍色大字到站時間；**唔再顯示「趕得上／偏緊／趕唔切」彩色膠囊**，步行時間只作背景判斷。
  - 每行：左邊公司色牌＋大號粗體目的地＋灰色上車站名；右邊「即將／X 分」（第一班過站後自動把仍然有效嘅第二班提升做主 ETA）；下方顯示「次班 N 分」；官方預定班次會以「預定班次」標示，唔會扮實時。
  - 官方預定班次用柔藍色數字，標題列按情況標示「預定班次」／「含預定班次」，行備註亦會顯示「預定班次」；行車受阻／暫停／停止等實質營運備註照保留（v2.12.46 修正：以前錯誤隱藏預定標記）。
  - 特殊狀態如實顯示：暫無班次／未能更新／未支援／官方停止服務／先開 App 定位；唔會用舊資料扮實時。
  - 頂欄單行顯示即時紅點、標題、更新時間與圓形刷新掣；「更新於」與紅點只按呢個小工具實際顯示嘅收藏計算；有 error／unsupported 或出門教練失敗時唔顯示假「實時」。
  - 每個桌面小工具可獨立揀選要顯示嘅收藏班次及最多顯示行數（1–5 行或跟高度自動；實際行數再按高度限制）；支援多個實例，預設 4×3，可橫向／縱向調整到最小 4×2。
  - 自動行數模式按 `AppWidgetManager` 回報高度換算；空選收藏會阻止儲存並提示至少揀一個（想全部顯示就全部剔返）。
  - 動態字級覆蓋上車卡標題、副標題、搜尋標題、完成標題、底部提示、「搵唔到」副標題，以及主卡目的地、次卡、上車站名（v2.12.43）；所有狀態收藏行站名／方向按右欄 ETA 實際闊度動態揀字級（v2.12.45）。
- 出門教練（Pro 能力，現階段內測免費、尚未收費）：
  - 顯示「而家走／等 N 分鐘／偏緊·即刻走／趕唔上／上班中／休息中／下班返程／返程未能更新／今日唔係通勤日／未有到站時間／未設定出門教練」等狀態。
  - 返程 ETA 失敗如實顯示「返程未能更新」，唔會誤報「休息中／冇班次」；非通勤日只顯示標題＋截止時間／目的地，右欄隱藏舊 ETA，頂欄亦唔計出門教練 ETA。
  - 背景 Worker 按通勤日＋時段門控：出門時段（未到 deadline，含跨午夜）先抓去程 ETA；放工後（有設定返程且已過放工時間）先抓返程 ETA，最多抓 4 小時；非通勤日／上班中同放工 4 小時後唔抓 ETA。
- 到站確認＋即時補救（v2.12.19 起，v2.12.21／v2.12.40／v2.12.41／v2.12.42／v2.12.43 持續加固）：
  - 出門教練路線官方 ETA 到站時彈一次 60 秒詢問「趕上車未？」；按「沒趕上」或超時自動搜尋同線下一班＋目前位置 650 米內附近站最快到目的地嘅另一條路線，全部只接受官方實時 ETA；同一班次只問一次，確認或推定後唔會重複問。
  - 附近站索引 `nearby_index.json.gz`：11,278 個站節點、3,250 條 route pattern，包含 KMB／LWB、CTB、NLB、GMB 及 **MTR Bus（41 條 pattern）**；只含官方站名／座標／官方站 ID／按官方班次表比例估算嘅分站行車時間，冇任何實時 ETA。
  - 搜尋會先排除原本路線，評估時候用實時時鐘（見 v2.12.42）；失敗原因如實分 `no_location`／`no_dest`／`no_nearby_stop`／`network`／`network_partial`／`no_candidate`。
  - 可選「追蹤呢班」：每分鐘用官方 ETA 更新，班次到站再問一次；「睇地圖詳情」可開 `#/track` 路線追蹤。
- 下車提醒／路線追蹤：只有喺有活躍行程提醒時，`RideWatchService`（`foregroundServiceType="location"`）先會以通知列常駐前台服務形式追蹤位置；行程清空即自行停止。**App 唔申請背景定位權限（冇 `ACCESS_BACKGROUND_LOCATION`）**。
- 原生直接取 ETA：九巴 KMB／龍運 LWB、城巴 CTB、新嶼巴 NLB、綠色專線小巴 GMB、港鐵巴士 MTR Bus，以及港鐵重鐵（出門教練）；其他情況如實顯示未支援。
- 更新機制：
  - 亮屏每分鐘自動刷新：`AlarmManager` 精確 tick（需 Android 12+「鬧鐘與提醒」權限）＋動態 `ACTION_TIME_TICK` 雙保險，5 秒內去重。
  - 滅屏停止 ETA 請求同取消 alarm（唔再每分鐘喚醒探測）；再亮屏即時按舊快照重畫並觸發一次官方 ETA 更新；進程被回收時由 WorkManager 15 分鐘週期更新補上，亦受亮屏檢查同通勤時段門控。
  - 網頁同步收藏／定位後、App 回前台、手動點「↻」、開機／App 更新／系統時間或時區改變後重新排程。
  - 上車事件早退前會先清理過期事件（`expireIfDue`）；進入追蹤前會檢查有冇小工具顯示出門教練，全部關閉就唔再抓追蹤 ETA。
- 判斷規則（同網頁一致，預留 2 分鐘以上先算穩）：`margin = 到站分鐘 − 步行分鐘`；`margin >= 2` 趕得上、`>= 0` 偏緊、`< 0` 趕唔切；冇定位就提示先開 App 定位。步行時間換算：`max(1, round(距離 / 78))` 分鐘。
- 權限：網絡、網絡狀態、前景定位（`ACCESS_FINE_LOCATION`／`ACCESS_COARSE_LOCATION`）、通知、精確鬧鐘、開機廣播、前景服務（定位類型）。App 只喺前台使用定位；追蹤行程時會顯示常駐通知。

## 核心檔案

`MainActivity.kt`、`WidgetBridge.kt`、`WidgetRenderer.kt`、`WidgetUpdateWorker.kt`、`WidgetStore.kt`、`WidgetLogic.kt`、`CommuteLogic.kt`、`NearbyIndex.kt`、`BoardingLogic.kt`、`BoardingManager.kt`、`BoardingSearchWorker.kt`、`BoardingNotifier.kt`、`BoardingActionReceiver.kt`、`TrackingSession.kt`、`RideLogic.kt`、`RideWatchService.kt`、`EtaClient.kt`、`WidgetConfigActivity.kt`、`WidgetRefreshActivity.kt`、`WidgetRefreshScheduler.kt`、`WidgetRefreshPolicy.kt`、`LocationHelper.kt`、`BusWidgetProvider.kt`、`NextBusApplication.kt`。

## 建置、測試與安裝

### 環境

- JDK 17
- Android SDK 35（compileSdk 35、build-tools 35.0.0）
- 最低 Android 8.0（API 26）

### 指令

```bash
cd hk-bus-eta-android
./gradlew testDebugUnitTest                  # JVM 單元測試（97 個）
python3 tools/verify_widget_layout.py         # RemoteViews 佈局 View 類別校驗（142 個 View＋rows 1–5 weighted＋chips 56×50dp）
python3 tools/verify_nearby_index.py          # 附近站索引校驗（stops=11278 routes=3250 mtr=41）
./gradlew assembleRelease                     # 需要 RELEASE_KEYSTORE_* 環境變數做正式簽名
adb install -r app/build/outputs/apk/release/app-release.apk
```

> GitHub Actions 的 `web-sync.yml`、`publish-android-apk.yml`、`android-build.yml` 已加入 `testDebugUnitTest`、`verify_widget_layout.py`、`verify_nearby_index.py` 作發布門禁；使用 runner 預裝 Android SDK（唔再依賴 `android-actions/setup-android@v3`）。

### 真機安裝與使用

1. 打開 App，允許定位同通知；按需要開啟系統「鬧鐘與提醒」權限。
2. 喺 App 收藏站點／路線，或設定出門教練（上班／下班）與目的地。
3. 返回桌面 → 長按空白位 → 小工具 → 揀「下一班 · 我的班次」→ 拖到桌面（建議 4×3）。
4. 設定畫面可獨立揀呢個小工具顯示邊幾個收藏、最多顯示幾行，以及是否顯示出門教練。
5. 點某一行打開 App 跳到該路線詳情；點右上角「↻」即時刷新。

## 目前限制

1. **v2.12.48 未做新一輪真機回歸**：本版已用 JVM 單元測試（94 個）、靜態佈局校驗（142 View＋rows 1–5 weighted＋chips 56×50dp）、附近索引校驗同 CI 構建／Release 發布鏈路驗證；R8 minify、滅屏唔再喚醒、字體 1.6x 上限、WidgetActionReceiver 同 WebView 白名單仍建議真機確認。桌面 Launcher 對所有狀態 56×50dp 路線牌、40sp 到站字、上車事件卡＋寬鬆收藏行組合（4×3 只顯示 1 行）同長站名動態字級亦建議真機確認。
2. **亮屏精確每分鐘刷新需要「鬧鐘與提醒」權限**：Android 12+ 已宣告 `SCHEDULE_EXACT_ALARM`，Android 14+ 新安裝預設關閉；未授權時退回 inexact alarm，系統可能延遲。亮屏且進程存活期間仍由 `ACTION_TIME_TICK` 每分鐘更新；關屏後唔會背景抓 ETA，再亮屏即時刷新。
3. **廠商 ROM 限制**：部分品牌限制自啟動／背景執行，需在系統電池設定允許「下一班」背景活動。
4. **前景服務通知**：下車提醒／路線追蹤進行期間會常駐通知；沒有活躍行程時服務會自動停止。
5. **Pro 未接入付款**：`WidgetBridge.isPro()` 固定 `true`，所有 Pro 能力現階段免費開放，冇假日鎖。
6. **RemoteViews 限制**：小組件用 RemoteViews，樣式控制有限，點擊區以整行為主。
7. **步行時間會滯後**：只在 App 前台定位時更新；長期唔開 App 或移動位置後，背景判斷仍用上次同步嘅步行時間。