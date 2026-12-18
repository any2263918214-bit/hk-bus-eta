# 版本上線記錄（Web + Android）

每次發版都在這裡留一行可核對的指紋，方便日後查「用戶裝的是哪一版」。

| 版本 | 日期 | Web `index.html` sha256 | SW 外殼 | Android versionCode | APK sha256 | Release tag |
|---|---|---|---|---|---|---|
| v2.10.0 | 2026-12-18 | `ef82a972359a3acdee21be301382027ccf7ccf02554ae55f889081f46c170b25` | `shell-v10` | 18 | `973ed243719572c9fff4c6a0a8f6a955c62d5fe021d45ec144dd56e30e17dad9` | `android-v2.10.0` |
| v2.11.0 | 2026-12-18 | `e34bcf341582e15031257c6fadfa063be3947a35bd79e3e15eb561250b8378a2` | `shell-v11` | 19 | `8e2646ee2145cca8f9e7f723bdb50871bca9322135244a6be27de4ab8236e1d8` | `android-v2.11.0` |
| v2.11.1 | 2026-12-18 | `e2a73a2fa59ce9c37a617c81089af8f2486beb13457f64307aa39b5259dadf48` | `shell-v12` | 20 | `7e09d648b3d067aa94c0cccce6ba334ecef1cb07c17fb7a3495f4cf22d3fbd19` | `android-v2.11.1` |
| v2.11.2 | 2026-12-18 | `8aac0647bb537e2cd63b43a0e4dc2dc7314b919cc09abba920e71bc993394691` | `shell-v13` | 21 | `35b386ff9984053f4d0ec93a3761067c3694249510c0a7e33242740fe899c354` | `android-v2.11.2` |
| v2.11.3 | 2026-12-18 | `27cd18b76544fa83c464ebfb427a030af524f10b736c92743d9795565db57b08` | `shell-v14` | 22 | `5d1314015bdb8df20538ab8f96e1837e92b057c8d80fad8069d91c6e9e5c71cd` | `android-v2.11.3` |
| v2.11.4 | 2026-12-18 | `e820364062eeb5f8a7c023175953f60657394c49d4464c3c595e9a6f271efb2f` | `shell-v15` | 23 | `46f2aa10249bce49aa8b024918fc9407f82f68e3771bea32ba9ee3ccedf34dc2` | `android-v2.11.4` |

Android 工程 zip：v2.11.1 `4d8e660daf3f023ed7dddeb866ca1c3a2f40d719722d81c8bf848ade3fb7b383`；v2.11.2 `5ef89bd19a8af23f88ff79437f1225418b13f10db717084ea4ede7de20a61b93`；v2.11.3 `4a146a13d595972728304b3705af7e02f247fd7939a2fd59af587f64015496f0`；v2.11.4 `1d6d35619eeb19c8af2f808fa9dc12266b3bea176fb858562e383ef713e45b07`。

手勢版本差異：v2.11.0 = 協同手勢（單指scroll頁面）；v2.11.1 = 單指平移／雙指縮放；v2.11.2 = 再加鎖定旋轉（北向上）。

v2.11.3 修復：第一段步行路線不再卡「正在比對」（改為位移 45 米才重算 + 重算時沿用上一條好路線 + 9 秒超時如實報錯），地圖路線原地更新，行街時不再清掉跟隨與縮放。

v2.11.4 修復：原地換線後若整條路線跑出視口（用戶已放大到 18 級再走遠），會重新 fit 一次，避免畫面只剩空白底圖。

簽名證書 SHA-256（v2.4.0 起未變）：`e4c980c73e233fb95f57b0cbb3070b57b0f6e0585c864b20bb0230380c5784cd`。
