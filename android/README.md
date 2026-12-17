# 下一班 — Android 桌面小組件外殼（第一版）

呢個資料夾係「下一班」網站嘅原生 Android 殼 + 桌面小組件第一版。現階段依你要求：

- **免費功能同 Pro 功能合埋一齊做，全部開放**：未接入真實付款、未做訂閱鎖。
- 網頁入面加咗 `PRO` 入口，入面係「Pro 體驗版」頁：列出已開放功能、正式月費／年費預告、Android 小組件使用步驟。
- 原生 App 用 WebView 載入線上網站 `https://any2263918214-bit.github.io/hk-bus-eta/`，所以網頁之後更新，App 入面即時跟住更新。
- 原生桌面小組件顯示：**收藏班次到站時間（右邊大字）＋ 趕得上／偏緊／趕不上**；唔顯示步行距離同步行時間數字，但背景仍然用步行時間判斷趕唔趕得上。

> 注意：建立呢個專案嘅環境無 Android SDK、Gradle、adb，所以**未喺本機真正 build APK**。下面係完整可 build 嘅 Android Studio 專案源碼；用 Android Studio 開啟後 Sync + Build 即可。

## 一、已實現內容

### 1. 原生殼 `MainActivity.kt`

- WebView 載入線上 PWA，支援 localStorage、JavaScript、DOM Storage。
- 自動請求定位權限；網頁呼叫 `navigator.geolocation` 時由 WebView 授權。
- 返回鍵：WebView 有歷史就回上一頁，冇就退出 App。
- 解析桌面小組件點擊傳入嘅 deep link，直接打開對應路線／站點詳情：
  `https://any2263918214-bit.github.io/hk-bus-eta/#/route/...?...`
- 冷啟動開屏：品牌藍漸變背景、透明底白色巴士標誌、光環、「下一班」品牌名、副標「香港實時到站」、標語「下一班幾時到，一眼知趕唔趕得上。」，底部實時綠點連接提示與進度條；巴士、光環、標題依次淡入上移，綠點呼吸閃動，最少展示 1.1 秒、網頁載入完成或 3.5 秒上限後淡出；Android 12+ 系統啟動畫面同步使用品牌藍底與 App 圖標；由桌面小組件深鏈開啟時直接進入路線詳情，不重複播開屏。
- 加咗 JS Bridge：`window.HKWidgetBridge`
  - `sync(json)`：接收網頁同步過嚟嘅收藏、步行分鐘、網頁版 ETA 後備
  - `requestWidgetRefresh()`：要求即時刷新
  - `isPro()`：現階段固定 `true`（全部免費）
  - `appVersion()`

### 2. 原生桌面小組件

- 檔案：`BusWidgetProvider.kt`、`WidgetRenderer.kt`、`WidgetUpdateWorker.kt`、`EtaClient.kt`、`WidgetStore.kt`
- 顯示最多 3 個收藏站點／路線；超過 3 個會顯示「仲有 N 個收藏」。
- 每行：左邊「路線號 · 站名」，右邊大字「X 分 / 即將」，下面 badge「趕得上／偏緊／趕不上」。
- 點右上角「↻」：即時顯示「更新中…」並觸發 WorkManager 立即取數。
- 點某一班次：打開 App 並跳到該路線、該站點詳情。
- 冇收藏時：顯示「打開『下一班』App 收藏班次，返到桌面就會自動顯示」，點擊跳去收藏頁。
- 更新機制：
  - `updatePeriodMillis = 30 分鐘`（Android 系統下限）
  - WorkManager 週期性更新 `15 分鐘`（Android 背景排程下限）
  - 網頁同步收藏／定位後，會觸發一次即時更新
  - 手動點「↻」即時更新（最可靠）
  - 開機／App 更新後自動重新排程
- 原生直接取 ETA：第一版支援 **九巴 KMB／龍運 LWB**（`data.etabus.gov.hk`）同 **城巴 CTB**（`rt.data.gov.hk` batch 接口）。
- 其他公司（小巴、港鐵巴士、NLB 等）暫時用網頁同步過嚟嘅 `webEta`（15 分鐘內有效）做後備；如果網頁未計到，widget 會顯示「打開 App 查看」。
- 判斷規則同網頁一致：
  - `margin = 第一班到站分鐘 - 步行分鐘`
  - `margin >= 2` → 趕得上
  - `margin == 0 或 1` → 偏緊
  - `margin < 0` → 趕不上
  - 冇定位 → 未定位
- 定位只用 App 前台 WebView 攞到嘅位置嚟計步行時間，再同步俾 widget；**唔申請 Android 背景定位**，避免審核同耗電問題。

### 3. 網頁端改動（`hk-bus-eta-repo/index.html`）

- 新增 `#/pro` 頁：
  - Hero：「Pro 功能 而家全部免費開放」
  - 功能列表：Android 桌面小組件、下一班備選、步行時間判斷、收藏分組（已開放）；離線暫存班次、智能出門提醒（規劃中）
  - 正式付費預告：月費 HK$18／年費 HK$128（平均約 HK$10.7/月），註明未開始收費
  - 小組件使用步驟
- 附近車站頁、收藏頁右上角加咗 `PRO` 按鈕。
- 新增 JS Bridge 同步函數 `widgetSyncNow()`：
  - 將 `state.savedStops` 整理成 widget 用嘅 favorites
  - 用 `WALK_ROUTE.table()` 一次過由目前位置計去各收藏站點嘅最短步行距離，再換算分鐘（同網頁一致：`dist / 78`）
  - 如果 table 失敗，用直線距離 ×1.28 / 78 做後備
  - 同步欄位包括：路線號、公司、方向、站名、終點、站 ID、deep link、步行分鐘、網頁版 ETA 後備
  - 收藏變更、定位更新、頁面重繪時自動觸發（有節流，避免洗版）
  - 普通瀏覽器冇 `window.HKWidgetBridge` 時會直接跳過，唔影響網站原有功能

## 二、Android Studio 建置步驟

### 環境

- Android Studio Koala Feature Drop（2024.1.2）或更新版本（支援 AGP 8.5.2）
- JDK 17（Android Studio 內嵌 JDK 即可）
- Android SDK 35（Compile SDK 35）
- 最低 Android 8.0（API 26）

### 步驟

1. Android Studio → **Open** → 揀 `hk-bus-eta-android` 資料夾。
2. 等 Gradle Sync 完成（第一次會下載 AGP、Kotlin、AndroidX、WorkManager 依賴）。
3. 確認 `app/src/main/java/com/hkbuseta/widget/MainActivity.kt` 入面 `HOME_URL` 係你嘅線上網址（預設已填）。
4. 用 USB 連 Android 手機，開 USB 除錯；
5. 執行 `Run ▶`，或命令行（需先配置 SDK 路徑）：

```bash
cd hk-bus-eta-android
./gradlew assembleDebug
# 產物：app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> 專案已包含 Gradle wrapper（`gradlew`、`gradlew.bat`、`gradle/wrapper/`），首次執行會自動下載 Gradle 8.7；需要 JDK 17 同 Android SDK 35。如果只係想快啲預覽，直接用 Android Studio 開資料夾撳 Run 就可以。Android Studio 亦可直接 `Build → Build App Bundle(s) / APK(s) → Build APK(s)`。

### 測試流程

1. 安裝 App 後打開，允許定位。
2. 喺「收藏」或路線詳情收藏一個有路線嘅站點（例如喺路線頁按星號收藏車站；收藏時會記住路線同方向）。
3. 返回桌面 → 長按空白位 → 小工具 → 揀「下一班 · 我的班次」→ 拖到桌面（建議 4×3）。
4. 等幾秒或點小工具右上角「↻」，應該見到路線、站名、到站分鐘同「趕得上／偏緊／趕不上」。
5. 點某一行應該打開 App 並跳到該路線詳情。
6. 撳網頁右上角 `PRO` 應該見到 Pro 體驗版頁。

## 三、目前限制（第一版）

1. **未喺本機 build 過 APK**：環境無 Android SDK；源碼已按 Android API 26+ / Kotlin 1.9 寫好，但需要你喺 Android Studio 首次 Sync 時處理任何版本相容提示。
2. **背景更新頻率受 Android 限制**：WorkManager 最短約 15 分鐘、AppWidget `updatePeriodMillis` 最短 30 分鐘；唔可以做到背景每 20 秒輪詢。即時更新靠：打開 App、收藏／定位變化觸發同步、手動點「↻」。
3. **原生 ETA 只支援 KMB/LWB/CTB**：GMB、港鐵巴士、NLB 用網頁同步 ETA 做後備；長遠可逐間接入。
4. **背景定位**：第一版只用 App 前台定位，並將步行分鐘同步到 widget；所以如果用戶長期唔開 App、又移動咗位置，widget 嘅步行判斷可能係舊位置。
5. **Pro 未接入付款**：`WidgetBridge.isPro()` 固定 true；Pro 頁只係入口原型。
6. **Android 12+ 桌面小工具樣式**：RemoteViews 只支援有限控制項；如果廠商 ROM 限制自啟動／背景執行，需要引導用戶開電池白名單，否則週期更新可能延遲。

## 四、後續建議

### 1. 點樣更新？

- **網頁內容／路線資料／Pro 頁文案**：改 `hk-bus-eta-repo/index.html`，push 到 GitHub Pages 就得，App 入面 WebView 會自動載入新版本，唔需要重新上架。
- **原生小組件 UI、同步協議、原生 ETA 支援**：改呢個 Android 專案 → 出新的 `versionCode/versionName` → build APK／AAB → 上架或直接派 APK 更新。Android 桌面小工具係原生 RemoteViews，無法靠網頁熱更新外觀。
- 如果之後想「原生改動唔使成日上架」，可以將小組件外觀逐步改成 Glance／配置驅動，但第一版先保持簡單穩定。

### 2. Pro 真付費預留位

- `WidgetBridge.isPro()` 係唯一開關；接入 Google Play Billing 後，改成讀訂閱狀態。
- 可以收費嘅位（暫未鎖）：多於 3 個收藏顯示、下一班備選、多個 widget 尺寸、通勤時段高頻刷新、智能出門提醒。
- 現階段全部開放，唔好做假鎖或遮罩，避免影響試用。

### 3. 之後可加

- 原生直接支援 GMB / NLB / MTR Bus ETA。
- 桌面小工具點「↻」後用 WorkManager 完成時 notification？唔建議，會煩；保持靜默更新。
- 第二版考慮用 Glance 重寫 widget，換取更靈活樣式同 resize 表現。