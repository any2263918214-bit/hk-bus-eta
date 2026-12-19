# 下一班 — Android 桌面小組件（v2.10.0）

「下一班」原生 Android 外殼 + 桌面小組件。

## v2.12.20 — 趕不上即時支援：60 秒詢問＋兩路並行官方 ETA 比較

- 出門教練首次顯示「趕不上」（官方 ETA 對齊網頁 `too_soon`／`arrive_late`）時，小工具彈出 60 秒倒數詢問「需唔需要幫你搵下一班？」：副標顯示錯過班次同最遲到達時間，按鈕「需要，幫我搵／唔使住」；按需要或 60 秒無回覆自動開始搜尋；按「唔使住」關閉，同一班次不再重複問；按鈕上方空白沿用 v2.12.19 收窄版式，下面保留兩行收藏。
- 搜尋用兩條執行緒**並行**、只查官方實時 ETA：① 同線下一班（依上車步行＋預留判斷仲追唔追到）；② 目前位置 650 米內附近站最快到目的地的另一條路線（沿用 NearbySearch，排除原路線）。失敗原因如實顯示，不造班次。
- 結果同屏比較：最早到達做主卡（「最早到達」badge、走盞、追蹤），另一班放第二行（路線／ETA／預計到達；趕唔切標「趕唔切」、較慢標「慢 N 分」、同時標「同樣時間」）；附近替代較快時仍保留同線下一班作比較；按鈕「追蹤 X／睇同線 X」或「睇替代 X」；結果版面隱藏 pills／journey，4×3 下維持兩行收藏。
- 修正追蹤附近站替代後再遇到到站詢問時，官方 ETA 查詢沿用實際追蹤路線；完成頁預計到達改用追蹤班次車程／落車步行。
- 測試：Android 單元測試 68 個全過（新增 detectMiss／pickSameLineNext／chooseMissCandidates／shouldPromptMiss／MISS 高度與兩行收藏 6 個測試）；官方 KMB 31 戴麟趾夫人診所 ETA 實測正常。

## v2.12.19 — 到站確認「上到車未？」＋自動補救

- 出門時段（返工／返學日、未過最遲到達時間、官方 ETA 更新在 2 分鐘內），當出門教練路線嘅官方實時 ETA 剛到站（-75 秒至 +30 秒窗口），小工具原本出門教練位置會變成 60 秒到站確認：標題「上到車未？」、「是／不是」、藍色倒數同進度條；下面仍保留原本兩條收藏路線。
- 按「是」→ 事件完成顯示「已上車」；60 秒無回覆 → 系統 alarm 到期自動關閉並顯示「已當作趕上」，兩者當日同一設定簽名不再重複詢問。按「不是」→ 即時轉「幫你搵緊下一班…」。
- 按「不是」後（WorkManager 背景查詢，全部只接受官方實時 ETA）：
  1. 先用**同一路線官方 ETA** 搵嚴格遲過已錯過班次 30 秒嘅下一班；用戶已在車站所以步行時間以 0 計；官方 ETA 確認趕得切最遲到達時間先顯示「同線下一班」。
  2. 同線下一班趕唔切／冇班次 → 用 `LocationHelper` 最新有效位置（30 分鐘內網頁同步 `location` 或原生 last-known；否則 fallback 上車站座標；兩者皆無如實顯示「未取得目前位置」），再查離線 `nearby_index.json.gz`（650 米內上車站＋650 米內落車站、官方班次表分站行車時間上限、最多 10 個站節點×3 個候選官方站 ID）並行查官方實時 ETA（KMB/LWB、CTB、NLB、GMB）；只接受官方 ETA 確認趕得切嘅候選，按最早預計到達排序，顯示「附近站替代」／最早到達 badge／步行分鐘／預計到達時間／走盞；完成後可推送通知（`boarding_alert`）。
  - 搜尋失敗原因如實分 `no_location`／`no_dest`／`no_nearby_stop`／`network`／`network_partial`／`no_candidate`，絕不自行估算班次時間。
- 可選「追蹤呢班」：每分鐘用官方 ETA 更新，班次到站再問一次「上到車未？」；追蹤期間取消／查看路線按鈕照可用。
- 數據誠信：附近站索引只由運輸署 PT-GTFS／九巴官方站點清單等靜態官方資料建立（10,607 站節點、3,209 條路線 pattern，只含站名／座標／官方站 ID／官方班次表分站行車時間，完全冇實時 ETA）；分站行車時間同網頁一致，係按官方首末班總時長與站距比例估算，介面以「預計」標示。
- 限制：附近替代只覆蓋 KMB/LWB/CTB/NLB/GMB，聯營路線、港鐵巴士、港鐵鐵路唔入附近替代索引（港鐵路線本身仍支援到站確認／同線下一班）；滅屏時 Worker 不執行 ETA 請求，到站確認只會在亮屏更新時觸發；真機未經 emulator 截圖驗證前只以單元測試＋官方 API 實測核對。
現階段免費與 Pro 共用同一版本，全部功能開放，未接入付款、未做功能鎖。

- 原生 App 以 WebView 載入 APK 內嵌的 `assets/www/index.html`（離線可開，版面隨 APK 版本更新）；對外分享按鈕開啟線上 GitHub Pages。
- 桌面小組件顯示：**收藏班次到站時間（右邊大字）、趕得上／偏緊／趕唔切**；步行距離／時間唔再顯示，但背景仍用步行時間判斷趕唔趕得上。
- 頂欄改為單行，主體班次字級加大；自動行數模式按小工具實際高度顯示，寧願少一行都唔裁切（預設 4×3 顯示 2 行，4×2 顯示 1 行）。
- 第一班趕唔切時，同步顯示下一班 ETA 及下一班判斷。
- 每個桌面小工具可獨立揀選要顯示嘅收藏班次及最多顯示行數（1–5 行或跟高度自動；實際行數會再受高度限制）。
- 支援多個桌面小工具實例，預設 4×3，可橫向／縱向調整到最小 4×2（4×2 只顯示 1 行）。
- 原生直接取 ETA：九巴 KMB／龍運 LWB、城巴 CTB、新大嶼山巴士 NLB、綠色專線小巴 GMB、港鐵巴士 MTR Bus；其他情況用 App 前台同步嘅 ETA 作後備。
- **唔申請背景定位、唔開常駐前台服務**；步行距離／時間由 App 前台定位計好同步，Widget 背景更新只取 ETA。Android 12+ 需要用戶開啟「鬧鐘與提醒」（`SCHEDULE_EXACT_ALARM`）權限以確保每分鐘準時自動刷新，App 同小工具設定頁會提示開啟。
- **亮屏每分鐘自動刷新 ETA（精確 alarm + `ACTION_TIME_TICK` 雙保險）、滅屏停止 ETA 請求、再次亮屏即時刷新**；只刷新目前小工具實際顯示的收藏（每個小工具最多 5 個）。

## 一、功能與實作

### 1. 原生外殼 `MainActivity.kt`

- WebView 載入本地內嵌 web 資產，支援 localStorage、DOM Storage、JavaScript 與定位權限。
- 返回鍵：WebView 有歷史就回上一個頁面，冇歷史就退出 App。
- 解析桌面小工具 deep link，直接打開對應路線／站點詳情。
- 開屏：品牌藍背景、白色巴士標誌、「下一班」品牌名、實時綠點與進度條；Android 12+ 系統啟動畫面使用同一品牌藍與 App 圖標；由桌面小工具深鏈開啟時跳過開屏。
- JS Bridge `window.HKWidgetBridge`：
  - `sync(json)`：接收網頁同步嘅收藏、步行分鐘、步行距離、網頁版 ETA 後備（payload `version: 3`）。
  - `requestWidgetRefresh()`：要求即時刷新。
  - `isPro()`：現階段固定 `true`（全部免費）。
  - `appVersion()`：回傳 `2.10.0`。

### 2. 原生桌面小組件

- 核心檔案：`BusWidgetProvider.kt`、`WidgetRenderer.kt`、`WidgetUpdateWorker.kt`、`EtaClient.kt`、`WidgetStore.kt`、`WidgetConfigActivity.kt`、`WidgetBridge.kt`、`WidgetRefreshScheduler.kt`、`WidgetRefreshPolicy.kt`、`NextBusApplication.kt`、`BootReceiver.kt`。
- 每行：左邊路線公司色牌（小巴綠、九巴紅、城巴黃、龍運橙、嶼巴青、港鐵巴士酒紅）＋大號粗體「往 目的地」＋灰色站名＋「趕得上／偏緊／趕唔切」彩色膠囊；右邊藍色大字「即將／X 分」＋「到站」，下方顯示下一班判斷。
- 當第一班趕唔切或偏緊，而下一班資料存在，會顯示「下班 X 分 · 趕得上／偏緊／趕唔切」，用綠／橙／紅區分。
- 頂欄單行顯示即時紅點、標題、更新時間與圓形刷新掣；「更新於」與紅點只按呢個小工具實際顯示嘅收藏計算。小工具用白卡、細邊框、細分隔線，預設 4×3（180dp），最小可縮到 4×2（110dp，顯示 1 行）。
- 自動行數模式：
  - 按 `AppWidgetManager` 回報高度換算：<160dp 1 行、<240dp 2 行、<305dp 3 行、<370dp 4 行、其餘 5 行；唔再強制至少 2 行，避免 4×2 裁切第二行。
  - 第一班過站超過 1 分鐘會自動將仍然有效嘅第二班提升做主 ETA，唔會顯示「—」但錯過下一班。
  - 官方回傳冇班次時顯示「暫無班次」；全部顯示中嘅收藏都有可用快照先顯示紅點／「實時」；有「未能更新」或「未支援」時隱藏紅點與「實時」。
  - 錯誤快照唔會扮實時；15 分鐘以上顯示「已延遲」及「稍舊」。
- 每一行可點擊打開 App 並跳到該路線／站點詳情；右上角「↻」即時更新；右上角設定可重新揀選顯示嘅收藏與行數。
- 冇收藏時提示打開 App 收藏；所選收藏已刪除時提示重新收藏。
- 更新機制：
  - **亮屏每分鐘（雙保險）**：① `AlarmManager` 排下一分鐘邊界 tick（Android 12+ 已授權 `SCHEDULE_EXACT_ALARM` 時用 `setExactAndAllowWhileIdle`）；② `NextBusApplication` 動態註冊 `ACTION_TIME_TICK`，系統每分鐘派發一次。兩者 5 秒內去重；每次先按絕對 ETA 重畫 RemoteViews 更新倒數，再用 WorkManager 向官方 API 重新取 ETA（只取小工具實際顯示的收藏，每個小工具最多 5 個）。
  - **精確刷新權限**：Android 12+ 未授權「鬧鐘與提醒」時，`setAndAllowWhileIdle` 會被系統當 inexact alarm 分批延遲，可能導致看似要手動刷新。小工具設定頁有「開啟準時刷新」按鈕，App 回到前台亦會每日最多提示一次引導去系統授權頁；授權後回到 App／設定頁會立即重新排 exact alarm 並刷新一次。
  - **再次亮屏即時**：`NextBusApplication` 動態註冊 `ACTION_SCREEN_ON` 接收器（另加 manifest receiver 作保險）；亮屏時立即按舊快照重算顯示、排下一分鐘 tick，並強制觸發一次實時 ETA 請求。
  - **滅屏停止 ETA 請求**：收到 `ACTION_SCREEN_OFF` 取消待執行的即時 Worker；`WidgetUpdateWorker` 開始前亦檢查 `PowerManager.isInteractive()`，滅屏時連 15 分鐘週期 Worker 都直接跳過，唔上網、唔重畫。
  - **滅屏本地探測**：只保留每 60 秒一次的本機螢幕狀態探測 alarm（唔上網；Doze 會由系統合併），用來在進程被殺後重新拉起進程並恢復亮屏接收器；探測到已亮屏就立即抓 ETA。
  - WorkManager 週期性更新 15 分鐘只作後備（亮屏時才執行）。
  - `updatePeriodMillis = 30 分鐘`（Android 系統下限，備用）。
  - 網頁同步收藏／定位後、App 回到前台、手動點「↻」、開機／App 更新／系統時間或時區改變後重新排程；滅屏時一律不發 ETA 請求。
- 判斷規則（同網頁一致，預留 2 分鐘以上先算穩）：
  - `margin = 到站分鐘 - 步行分鐘`
  - `margin >= 2` → 趕得上；`margin >= 0` → 偏緊；`margin < 0` → 趕唔切；冇定位 → 先開 App 定位。
- 步行時間換算：`max(1, round(距離 / 78))` 分鐘（同網頁一致）。

### 3. 網頁端 Bridge（`index.html`）

- 新增 `#/pro` 頁：Pro 體驗說明、已開放功能、正式付費預告（未開始收費）、小組件使用步驟。
- `widgetSyncNow()`：
  - 將 `state.savedStops` 整理成 widget 用嘅 favorites（全部收藏同步，不再只同步頭 8 個）。
  - 用 `WALK_ROUTE.table()` 由目前位置計去各收藏站點嘅最短步行距離，寫入 `walkDist`，再計 `walkMin`。
  - 步行表失敗時用直線距離 ×1.28 作後備。
  - 同步欄位：路線號、公司、方向、站名、終點、站 ID、deep link、步行分鐘、步行距離、網頁版 ETA 後備及時間戳。
  - 網頁未取得定位時送出的 `walkMin/walkDist=null` 唔會清走 Android 舊有步行時間；網頁 DB 未就緒時亦唔會用空收藏覆寫小工具。
  - 收藏變更、定位更新、頁面重繪時自動觸發（有節流）；普通瀏覽器冇 Bridge 時自動跳過。
- Service Worker：`SHELL = 'shell-v6'`、`GEOCACHE = 'geo-v2'`。

## 二、建置與安裝

### 環境

- Android Studio Koala Feature Drop（2024.1.2）或更新版本（AGP 8.5.2）
- JDK 17
- Android SDK 35（compileSdk 35）
- 最低 Android 8.0（API 26）

### 步驟

1. Android Studio → **Open** → 揀 `hk-bus-eta-android` 資料夾。
2. 等 Gradle Sync 完成。
3. 確認 `MainActivity.kt` 入面 `HOME_URL` 係線上網址（預設已填）。
4. 用 USB 連手機並開 USB 除錯，執行 `Run ▶`；或命令行：

```bash
cd hk-bus-eta-android
./gradlew assembleDebug
# 產物：app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> 亦可直接用 GitHub Actions 建置：推送 `android-stage/READY` 會觸發 `.github/workflows/android-build.yml`，產物發佈到 Release。

### 安裝與測試

1. 安裝 APK 後打開 App，允許定位。
2. 喺「收藏」或路線詳情收藏站點（收藏記住路線、方向、站點）。
3. 返回桌面 → 長按空白位 → 小工具 → 揀「下一班 · 我的班次」→ 拖到桌面（建議 4×3）。
4. 設定畫面可獨立揀呢個小工具顯示邊幾個收藏、最多顯示幾行。
5. 等幾秒或點「↻」，應見到收藏班次（自動模式按高度顯示 1–5 行）、路線色牌、方向、藍色到站時間與趕車判斷。
6. 點某一行打開 App 跳到該路線詳情。

## 三、目前限制

1. **每分鐘 alarm 精度需要「鬧鐘與提醒」權限**：Android 12+ 已宣告 `SCHEDULE_EXACT_ALARM`，但 Android 14+ 新安裝預設關閉，必須由用戶在系統設定開啟「鬧鐘與提醒」，否則會退回 `setAndAllowWhileIdle()` inexact alarm，系統可能分批延遲到數分鐘甚至更久。小工具設定頁與 App 前台提示會引導開啟；部分廠商 ROM 仍可能額外限制自啟動／背景活動，需要在系統電池設定允許「下一班」背景活動。未開權限時，亮屏且進程存活期間仍會由 `ACTION_TIME_TICK` 每分鐘更新；但進程被殺後就只能靠 inexact alarm 拉起。
2. **亮屏即時的邊界**：進程存活時由動態 `ACTION_SCREEN_ON` 接收器即時觸發；若進程在黑屏期間被系統殺死，靠滅屏本地探測 alarm（有精確權限時可較準時；Doze 或廠商省電可能合併／延遲）或系統廣播重新拉起進程，拉起後 `NextBusApplication.onProcessStart()` 會立即重畫並排刷新。冇常駐前台服務係這個取捨的原因。
3. **滅屏仍有一次本地探測 alarm**：每 60 秒只檢查螢幕狀態，唔發 API、唔重畫；Doze 會自動合併。如要完全零喚醒，可把探測間隔調長，但進程被殺後亮屏即時恢復會更慢。
4. **步行判斷會滯後**：只在 App 前台定位時更新；長期唔開 App 或移動位置後，Widget 仍用上次同步嘅步行時間判斷，但不顯示步行數字。未定位時會顯示「先開 App 定位」。
5. **Pro 未接入付款**：`WidgetBridge.isPro()` 固定 true；Pro 頁只係入口原型，冇假鎖。
6. **廠商 ROM 限制**：部分品牌限制自啟動／背景執行，需要引導用戶開電池白名單，否則分鐘更新可能延遲。
7. **RemoteViews 限制**：Widget 用 RemoteViews，樣式控制有限；點擊區以整行為主。

## 四、更新與後續

- **網頁／路線資料／文案**：改 `index.html` push 到 GitHub Pages 即可，App WebView 自動載入新版本。
- **原生 Widget UI、同步協議、ETA 來源、App 圖標**：改 Android 工程 → 提升 `versionCode/versionName` → build APK／AAB → 派發更新。
- **Pro 真付費預留**：`WidgetBridge.isPro()` 為唯一開關；接入 Google Play Billing 後讀訂閱狀態。可考慮收費位：多於 5 個小工具／進階尺寸、收藏分組、智能出門提醒等；現階段全部免費開放。