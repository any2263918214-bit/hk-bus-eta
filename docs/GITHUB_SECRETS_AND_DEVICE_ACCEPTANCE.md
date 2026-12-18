# GitHub Secrets 設定與真機驗收清單（v2.6.0）

> 這一步需要你嘅 GitHub 帳戶權限；AI 無法代你讀寫 GitHub Secrets（亦唔應該把金鑰再上傳）。以下每個指令/欄位都可直接照做。

## 1. 設定 4 個 Actions Secrets

到 `https://github.com/any2263918214-bit/hk-bus-eta/settings/secrets/actions` → **New repository secret**，逐一新增：

| Secret 名稱 | 值 |
|---|---|
| `RELEASE_KEYSTORE_B64` | `base64 -w0 nextbus-release.p12`（macOS：`base64 -i nextbus-release.p12`） |
| `RELEASE_KEYSTORE_PASSWORD` | `keystore_password.txt` 第一行 |
| `RELEASE_KEY_ALIAS` | `nextbus` |
| `RELEASE_KEY_PASSWORD` | 與 `RELEASE_KEYSTORE_PASSWORD` 相同 |

本機（HK 電腦）可用 `gh` CLI 一次設定：

```bash
cd /path/to/signing
gh secret set RELEASE_KEYSTORE_B64 -R any2263918214-bit/hk-bus-eta < <(base64 -w0 nextbus-release.p12)
gh secret set RELEASE_KEYSTORE_PASSWORD -R any2263918214-bit/hk-bus-eta < <(head -1 keystore_password.txt)
gh secret set RELEASE_KEY_ALIAS -R any2263918214-bit/hk-bus-eta -b nextbus
gh secret set RELEASE_KEY_PASSWORD -R any2263918214-bit/hk-bus-eta < <(head -1 keystore_password.txt)
```

設定後到 **Actions → Build signed Android release → Run workflow（main）**，應成功產出 `app-release.apk` artifact。證書 SHA-256 應沿用：
`e4c980c73e233fb95f57b0cbb3070b57b0f6e0585c864b20bb0230380c5784cd`。

## 2. 自動流程驗收

- **Rebuild official static data**：Actions → Run workflow；本地已用同一腳本產出並通過 `verify_site.py`、`verify_p1.py`。排程為每月 8 日 10:30 HKT，重建後自動 commit 並 dispatch Pages；任何官方下載／欄位異常會直接失敗，不會發布半成品。
- **Automated browser smoke**：push 或手動觸發後應顯示 `BROWSER SMOKE OK`（Playwright + KMB fixture，涵蓋搜尋、設定、備份匯出／匯入、私隱頁、診斷、清除資料、maskable 圖示）。
- **Deploy to Pages**：確認 `https://any2263918214-bit.github.io/hk-bus-eta/privacy.html` 可開，主頁設定頁有「私隱與定位」。

## 3. 真機驗收（Android v2.6.0）

1. 安裝 `nextbus-release-v2.6.0.apk`（或 CI artifact `app-release.apk`），設定頁底部顯示 Android 殼 `2.6.0`。
2. 開 App 時應只要求定位（如未授權）；**通知權限應只在按「測試」或設定下車提醒時才彈出**（Android 13+）。
3. 收藏至少 2 條路線 → 返回桌面 → 桌面小組件顯示班次，等待 1 分鐘確認分鐘倒數會自行遞減。
4. 選一條路線設定下車提醒 → 通知列出現「下車提醒進行中」常駐通知；容許定位後，按 Home 鍵將 App 切到背景（或鎖屏）10–20 秒：
   - App 在前台時：由頁面內提醒＋音效＋震動負責，不應重複彈兩次通知。
   - App 在背景時：抵達下車站或下一站距離 ≤450 米，應收到原生通知（「下一站下車」／「已到達」）；回到 App 後提醒狀態應同步完成／結束。
5. 按「結束」下車提醒 → 常駐通知應消失；重新開啟 App 不應再啟動前景服務。
6. 設定 → 匯出備份 JSON → 確認檔案含收藏／歷史，且**不含** `bt.lastPos`、`bt.cache6`；改資料後匯入備份，應提示覆蓋並重新載入。
7. 設定 → 查看診斷（可複製／清除）；關閉網絡重試一次，應只記服務路徑與錯誤，不記定位或搜尋字詞。
8. 設定 → 清除所有本機資料 → 同意後應回到設定頁並顯示「已清除所有本機資料」；收藏、歷史、下車提醒、通知與小組件資料應全部清空，且不會立即重新定位。
9. 檢查 `chrome://serviceworker-internals` 或清理後不再有舊 `shell-v7` 快取；首頁 `manifest.json` 指向獨立 `icon-maskable-*.png`。
10. 如出現 OEM 省電限制（小米／華為／三星等），在系統設定把「下一班」電池設為無限制；前景服務仍受系統 Doze 與廠商策略影響，此點屬 Android 平台限制。

## 4. 已於本機驗證（非真機）

- `scripts/rebuild_static_pack.py` 在 VM 以官方 TD GTFS/MDB、CTB/NLB API、MTR CSV 全量重建成功，`verify_site.py`、`verify_p1.py` 全過（CTB 688 路線／2594 站、NLB 66／332、GMB 1164／4777、MTR 巴士 41／675、MTR 重鐵 98 站、票價矩陣 9230 對）。
- Android `./gradlew --no-daemon testDebugUnitTest`：16 項 JUnit 全過（WidgetLogic 9 + RideLogic 7）。
- Playwright headless Chromium 390×844：`BROWSER SMOKE OK (dialogs=2)`。

## 5. 版本指紋（v2.11.5）

- `index.html` SHA-256 `916d75e74e16a1d68d56cf1b3b45cfe2f5ebfae969b415d2e7429c6aa75b3099`
- `sw.js` SHA-256 `52c254664b816e34f28899f29aa3cfbfdc9abc4a72f2b5b8773291d188c4cc37`（外殼快取 `shell-v16`）
- APK `c33a1be88dd1e6c034c3b41b8b1f64ee9f1498beacebeb9c2a9cd458b92f095d`，Android `versionCode 24` / `versionName 2.11.5`，證書 SHA-256 仍為 `e4c980c73e233fb95f57b0cbb3070b57b0f6e0585c864b20bb0230380c5784cd`
- 工程 zip `ef8b5d510d9cb036fb69fa828b2bfe375ed4556d66d7cb600cdd7a4fbd833395`
- 新回歸測試 `tests/commute_walk_state_check.py`（6 段，全部通過）
