# 下一班 — Android 桌面小組件（v2.12.43）

「下一班」原生 Android 外殼 + 深色煙熏毛玻璃桌面小組件，原生直連運輸署／九巴／城巴／嶼巴／綠色專線小巴／港鐵巴士官方 ETA（唔估算、唔造假班次）。

## 最新版本（v2.12.43，versionCode 70）

- **P0 補救卡佈局唔再裁切**：真機 4×3 小工具喺 235 結果卡見到第二條收藏被裁半行。`BoardingLogic.eventFixedHeightDp()` 改為按最壞情況事件內容（約 205dp）＋8dp 安全距離預算；`rowsForEventHeight()` 喺 launcher 回報 296dp 時只放 1 行收藏、320dp 先放 2 行；`eventContentHeightDp()`／`fillEventRowExtraPaddingDp()` 同步改用實際內容高度。
- **P1 同站 ETA 共用**：`WidgetUpdateWorker` 對同一 `(營辦商, 站, 路線, 方向)` 只打一次官方 ETA，出門教練同收藏共用結果（`EtaClient.fetchDetailed()` 支援 limit、`EtaClient.shareKey()`）；唔會再出現教練有班次、收藏卻「暫無班次」。
- **P1 長文字動態字級**：`boarding_primary_line2`、`boarding_secondary_text`、`boarding_stop`、`boarding_dir` 全部接入 `WidgetLogic.fitTextSp()`；次卡唔再重複目的地，站名太長時只顯示上車站（落車站由主卡目的地表達）。
- **P2 重複提示同殘留通知**：同一日同一設定嘅 `FLOW_MISS` 流程當日只提示一次；`BoardingManager.cancelStale()` 喺非通勤日／上班中／休息／改設定／關閉出門教練／換日時收起 alarm、追蹤狀態同 id 9419 通知；`MISS_PROMPT` 文案按 `arrive_late`／`too_soon` 區分。
- **P2 通知權限同文案**：儲存通勤設定或開啟出門教練時要求一次通知權限；修正「休息中」「下班第一班」重複副標題同 App「設定返程」→「調整返程」。
- **P3 斷網返程誠實態**：返程 ETA 失敗但保留上次確認首班時，顯示「上次確認 HH:mm 到站 · 未能更新」＋「—／截至 HH:mm」，唔再繼續倒數扮實時。
- **驗證**：JVM 單元測試 8 個測試類／**80 個全部通過**；`python3 tools/verify_widget_layout.py` **PASS（142 個 View）**；`python3 tools/verify_nearby_index.py` **PASS（stops=11278 routes=3250 mtr=41）**。未做新一輪真機回歸（v2.12.42 已完成真機實測）。

## 功能總覽

- 原生 App 以 WebView 載入 APK 內嵌的 `assets/www/index.html`（離線可開，版面隨 APK 版本更新）；對外分享按鈕開啟線上 GitHub Pages。
- 桌面小組件：深色煙熏毛玻璃卡片、路線公司色牌、放大的目的地／上車站名、右邊藍色大字到站時間；**唔再顯示「趕得上／偏緊／趕唔切」彩色膠囊**，步行時間只作背景判斷。
  - 每行：左邊公司色牌＋大號粗體目的地＋灰色上車站名；右邊「即將／X 分」（第一班過站後自動把仍然有效嘅第二班提升做主 ETA）；下方顯示「次班 N 分」，官方預定班次亦唔會喺呢個位顯示「預定班次」四字。
  - 官方預定班次用柔藍色數字，標題列按情況標示「預定班次」；行車受阻／暫停／停止等實質營運備註照保留。
  - 特殊狀態如實顯示：暫無班次／未能更新／未支援／官方停止服務／先開 App 定位；唔會用舊資料扮實時。
  - 頂欄單行顯示即時紅點、標題、更新時間與圓形刷新掣；「更新於」與紅點只按呢個小工具實際顯示嘅收藏計算；有 error／unsupported 或出門教練失敗時唔顯示假「實時」。
  - 每個桌面小工具可獨立揀選要顯示嘅收藏班次及最多顯示行數（1–5 行或跟高度自動；實際行數再按高度限制）；支援多個實例，預設 4×3，可橫向／縱向調整到最小 4×2。
  - 自動行數模式按 `AppWidgetManager` 回報高度換算；空選收藏會阻止儲存並提示至少揀一個（想全部顯示就全部剔返）。
  - 動態字級覆蓋上車卡標題、副標題、搜尋標題、完成標題、底部提示、「搵唔到」副標題，以及主卡目的地、次卡、上車站名（v2.12.43）。
- 出門教練（Pro 能力，現階段內測免費、尚未收費）：
  - 顯示「而家走／等 N 分鐘／偏緊·即刻走／趕唔上／上班中／休息中／下班第一班／返程未能更新／今日唔係通勤日／未有到站時間／未設定出門教練」等狀態。
  - 返程 ETA 失敗如實顯示「返程未能更新」，唔會誤報「休息中／冇班次」；非通勤日只顯示標題＋截止時間／目的地，右欄隱藏舊 ETA，頂欄亦唔計出門教練 ETA。
  - 背景 Worker 按通勤日＋時段門控：出門時段（未到 deadline，含跨午夜）先抓去程 ETA；放工後（有設定返程且已過放工時間）先抓返程 ETA；非通勤日／上班中唔抓 ETA。
- 到站確認＋即時補救（v2.12.19 起，v2.12.21／v2.12.40／v2.12.41／v2.12.42／v2.12.43 持續加固）：
  - 出門教練路線官方 ETA 到站時彈 60 秒詢問「上到車未？」；按「不是」或超時自動搜尋同線下一班＋目前位置 650 米內附近站最快到目的地嘅另一條路線，全部只接受官方實時 ETA。
  - 附近站索引 `nearby_index.json.gz`：11,278 個站節點、3,250 條 route pattern，包含 KMB／LWB、CTB、NLB、GMB 及 **MTR Bus（41 條 pattern）**；只含官方站名／座標／官方站 ID／按官方班次表比例估算嘅分站行車時間，冇任何實時 ETA。
  - 搜尋會先排除原本路線，評估時候用實時時鐘（見 v2.12.42）；失敗原因如實分 `no_location`／`no_dest`／`no_nearby_stop`／`network`／`network_partial`／`no_candidate`。
  - 可選「追蹤呢班」：每分鐘用官方 ETA 更新，班次到站再問一次；「睇地圖詳情」可開 `#/track` 路線追蹤。
- 下車提醒／路線追蹤：只有喺有活躍行程提醒時，`RideWatchService`（`foregroundServiceType="location"`）先會以通知列常駐前台服務形式追蹤位置；行程清空即自行停止。**App 唔申請背景定位權限（冇 `ACCESS_BACKGROUND_LOCATION`）**。
- 原生直接取 ETA：九巴 KMB／龍運 LWB、城巴 CTB、新嶼巴 NLB、綠色專線小巴 GMB、港鐵巴士 MTR Bus，以及港鐵重鐵（出門教練）；其他情況如實顯示未支援。
- 更新機制：
  - 亮屏每分鐘自動刷新：`AlarmManager` 精確 tick（需 Android 12+「鬧鐘與提醒」權限）＋動態 `ACTION_TIME_TICK` 雙保險，5 秒內去重。
  - 滅屏停止 ETA 請求；再亮屏即時按舊快照重畫並觸發一次官方 ETA 更新；WorkManager 15 分鐘週期更新只作後備，亦受亮屏檢查同通勤時段門控。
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
./gradlew testDebugUnitTest                  # JVM 單元測試（80 個）
python3 tools/verify_widget_layout.py         # RemoteViews 佈局 View 類別校驗（142 個 View）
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

1. **v2.12.43 未做新一輪真機回歸**：v2.12.42 已完成真機實測，本版修復已用 JVM 單元測試（80 個）、靜態佈局校驗（142 View）、附近索引校驗同 CI 構建／Release 發布鏈路；WorkManager 於各個 Android 廠商 ROM 嘅實際調度、桌面 Launcher 對小組件高度／字體縮放嘅量度、深色煙熏毛玻璃嘅實際對比度，仍需要真機確認。
2. **精確每分鐘刷新需要「鬧鐘與提醒」權限**：Android 12+ 已宣告 `SCHEDULE_EXACT_ALARM`，Android 14+ 新安裝預設關閉；未授權時退回 inexact alarm，系統可能延遲。亮屏且進程存活期間仍由 `ACTION_TIME_TICK` 每分鐘更新。
3. **廠商 ROM 限制**：部分品牌限制自啟動／背景執行，需在系統電池設定允許「下一班」背景活動。
4. **前景服務通知**：下車提醒／路線追蹤進行期間會常駐通知；沒有活躍行程時服務會自動停止。
5. **Pro 未接入付款**：`WidgetBridge.isPro()` 固定 `true`，所有 Pro 能力現階段免費開放，冇假日鎖。
6. **RemoteViews 限制**：小組件用 RemoteViews，樣式控制有限，點擊區以整行為主。
7. **步行時間會滯後**：只在 App 前台定位時更新；長期唔開 App 或移動位置後，背景判斷仍用上次同步嘅步行時間。