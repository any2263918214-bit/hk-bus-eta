# 下一班 — Android 桌面小組件（v2.3.1）

「下一班」原生 Android 外殼 + 桌面小組件。現階段免費與 Pro 共用同一版本，全部功能開放，未接入付款、未做功能鎖。

- 原生 App 以 WebView 載入 `https://any2263918214-bit.github.io/hk-bus-eta/`，網頁更新會即時反映喺 App。
- 桌面小組件顯示：**收藏班次到站時間（右邊大字）、趕得上／偏緊／趕唔切**；步行距離／時間唔再顯示，但背景仍用步行時間判斷趕唔趕得上。
- 頂欄改為單行，主體班次字級加大；自動行數模式只要有 2 個收藏就至少顯示 2 行。
- 第一班趕唔切時，同步顯示下一班 ETA 及下一班判斷。
- 每個桌面小工具可獨立揀選要顯示嘅收藏班次及最多顯示行數（1–5 行或跟高度自動）。
- 支援多個桌面小工具實例，尺寸 4×3 起可橫向／縱向調整。
- 原生直接取 ETA：九巴 KMB／龍運 LWB、城巴 CTB、新大嶼山巴士 NLB、綠色專線小巴 GMB、港鐵巴士 MTR Bus；其他情況用 App 前台同步嘅 ETA 作後備。
- **唔申請背景定位、唔用精確鬧鐘、唔開常駐前台服務**；步行距離／時間由 App 前台定位計好同步，Widget 背景更新只取 ETA。

## 一、功能與實作

### 1. 原生外殼 `MainActivity.kt`

- WebView 載入線上 PWA，支援 localStorage、DOM Storage、JavaScript 與定位權限。
- 返回鍵：WebView 有歷史就回上一個頁面，冇歷史就退出 App。
- 解析桌面小工具 deep link，直接打開對應路線／站點詳情。
- 開屏：品牌藍背景、白色巴士標誌、「下一班」品牌名、實時綠點與進度條；Android 12+ 系統啟動畫面使用同一品牌藍與 App 圖標；由桌面小工具深鏈開啟時跳過開屏。
- JS Bridge `window.HKWidgetBridge`：
  - `sync(json)`：接收網頁同步嘅收藏、步行分鐘、步行距離、網頁版 ETA 後備（payload `version: 3`）。
  - `requestWidgetRefresh()`：要求即時刷新。
  - `isPro()`：現階段固定 `true`（全部免費）。
  - `appVersion()`：回傳 `2.3.1`。

### 2. 原生桌面小組件

- 核心檔案：`BusWidgetProvider.kt`、`WidgetRenderer.kt`、`WidgetUpdateWorker.kt`、`EtaClient.kt`、`WidgetStore.kt`、`WidgetConfigActivity.kt`、`WidgetBridge.kt`、`WidgetRefreshScheduler.kt`、`BootReceiver.kt`。
- 每行：左邊路線公司色牌（小巴綠、九巴紅、城巴黃、龍運橙、嶼巴青、港鐵巴士酒紅）＋大號粗體「往 目的地」＋灰色站名＋「趕得上／偏緊／趕唔切」彩色膠囊；右邊藍色大字「即將／X 分」＋「到站」，下方顯示下一班判斷。
- 當第一班趕唔切或偏緊，而下一班資料存在，會顯示「下班 X 分 · 趕得上／偏緊／趕唔切」，用綠／橙／紅區分。
- 頂欄單行顯示即時紅點、標題、更新時間與圓形刷新掣；小工具用白卡、細邊框、細分隔線，預設 4×3，最小高度 180dp。
- 自動行數模式：只要有 2 個收藏就至少顯示 2 行；高度足夠時最多顯示 5 行。
- 每一行可點擊打開 App 並跳到該路線／站點詳情；右上角「↻」即時更新；右上角設定可重新揀選顯示嘅收藏與行數。
- 冇收藏時提示打開 App 收藏；所選收藏已刪除時提示重新收藏。
- 更新機制：
  - `updatePeriodMillis = 30 分鐘`（Android 系統下限）。
  - WorkManager 週期性更新 15 分鐘（Android 背景排程下限）。
  - 網頁同步收藏／定位後觸發即時更新。
  - 手動點「↻」即時更新。
  - 開機／App 更新後重新排程。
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
5. 等幾秒或點「↻」，應見到所有收藏（自動模式至少顯示 2 行）、路線色牌、方向、藍色到站時間與趕車判斷。
6. 點某一行打開 App 跳到該路線詳情。

## 三、目前限制

1. **背景更新頻率受 Android 限制**：WorkManager 最短約 15 分鐘、AppWidget `updatePeriodMillis` 最短 30 分鐘；即時更新靠打開 App、收藏／定位變化同步、手動「↻」。
2. **步行判斷會滯後**：只在 App 前台定位時更新；長期唔開 App 或移動位置後，Widget 仍用上次同步嘅步行時間判斷，但不顯示步行數字。未定位時會顯示「先開 App 定位」。
3. **Pro 未接入付款**：`WidgetBridge.isPro()` 固定 true；Pro 頁只係入口原型，冇假鎖。
4. **廠商 ROM 限制**：部分品牌限制自啟動／背景執行，需要引導用戶開電池白名單，否則週期更新可能延遲。
5. **RemoteViews 限制**：Widget 用 RemoteViews，樣式控制有限；點擊區以整行為主。

## 四、更新與後續

- **網頁／路線資料／文案**：改 `index.html` push 到 GitHub Pages 即可，App WebView 自動載入新版本。
- **原生 Widget UI、同步協議、ETA 來源、App 圖標**：改 Android 工程 → 提升 `versionCode/versionName` → build APK／AAB → 派發更新。
- **Pro 真付費預留**：`WidgetBridge.isPro()` 為唯一開關；接入 Google Play Billing 後讀訂閱狀態。可考慮收費位：多於 5 個小工具／進階尺寸、收藏分組、智能出門提醒等；現階段全部免費開放。