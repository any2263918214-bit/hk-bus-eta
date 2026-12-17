#!/usr/bin/env python3
"""P1 回归静态检查：请求风暴、错误降级、路线实时总时间、PWA/定位生命周期。
用法：python3 scripts/verify_p1.py [site_dir]
"""
import json
import re
import subprocess
import sys
from pathlib import Path

site = Path(sys.argv[1] if len(sys.argv) > 1 else Path(__file__).resolve().parent.parent)
html = (site / "index.html").read_text(encoding="utf-8")
manifest = json.loads((site / "manifest.json").read_text(encoding="utf-8"))
sw = (site / "sw.js").read_text(encoding="utf-8")

errors = []

def need(cond, msg):
    if not cond:
        errors.append(msg)

# 1) 请求风暴：非九巴路线自动刷新须复用 rData、局部轮转刷新，并有并发上限
need("cur._loading" in html, "ensureRoute 缺少加载中防重入")
need("_coCursor" in html and "const W=12" in html, "fillCoRouteEtas 缺少 12 站轮转刷新窗口")
need("chunk=todo.slice(i, i+4)" in html, "fillCoRouteEtas 并发不是 4")
need("force && gi < 4" in html, "reloadNearby 自动刷新未缩减强制组别")

# 2) 错误降级：GMB/MTR 不可吞错；MTR 路线失败不清空整页；计划 ETA 保留旧数据
need("gmbStopEta(id, force).catch(function(){ return []; })" not in html, "GMB 错误仍被吞掉")
need("mtrStopEta(id, force).catch(function(){ return []; })" not in html, "MTR 错误仍被吞掉")
need("d.etaErr = 1" in html and "d.etaErr || d.partialErr" in html, "MTR/局部 ETA 错误提示缺失")
need("d.stopErr[s.id]" in html and "未能更新" in html, "站點更新失敗標記缺失")
need("stale:1" in html and "未能更新 · 上次" in html, "路線規劃 ETA 失敗降級缺失")

# 3) 路線規劃實時 ETA 計入總時間
need("function pdLiveSummary" in html and "const lv=pdLiveSummary(pl)" in html, "總時間未接入實時 ETA")
need("巴士實時候車已計入" in html, "總時間缺少實時說明")
need("parseHash().view==='plandet'", "plandet 刷新判斷缺失")

# 4) PWA / 定位 / 樣式
for icon in manifest.get("icons", []):
    need("maskable" not in icon.get("purpose", "") or icon.get("purpose") == "maskable",
         f"manifest icon purpose 混合: {icon}")
    need(icon.get("purpose") in ("any", "maskable"), f"manifest icon purpose 不合法: {icon}")
need('property="og:image" content="https://any2263918214-bit.github.io/hk-bus-eta/icon-512.png"' in html,
     "og:image 不是絕對 URL")
need("PingFang HK" in html, "字體棧未優先香港繁體字形")
need("\n}\n}\n@media (min-width:720px)" not in html, "存在多餘 CSS 右括號")
need("function startGeoWatch" in html and "clearWatch(geoWatch)" in html, "watchPosition 生命週期缺失")
m_shell = re.search(r"const SHELL\s*=\s*'shell-v(\d+)'", sw)
need(bool(m_shell) and int(m_shell.group(1)) >= 8, "Service Worker 快取版本未升級")
need("prefers-reduced-motion" in html and ":focus-visible" in html, "缺少全域 reduced-motion 或鍵盤焦點樣式")

# 5) 內聯 JS 語法（有 node 時）
m = re.findall(r"<script(?:\s[^>]*)?>([\s\S]*?)</script>", html)
need(len(m) >= 1, "找不到內聯 script")
if m:
    import shutil, tempfile
    if shutil.which("node"):
        with tempfile.NamedTemporaryFile("w", suffix=".js", delete=False, encoding="utf-8") as f:
            f.write(m[-1]); tmp = f.name
        r = subprocess.run(["node", "--check", tmp], text=True, capture_output=True, timeout=60)
        Path(tmp).unlink(missing_ok=True)
        need(r.returncode == 0, "JS 語法錯誤: " + (r.stderr or "")[:300])

if errors:
    print("P1 VERIFY FAILED:")
    for e in errors:
        print(" -", e)
    sys.exit(1)
print("P1 VERIFY OK:", site)
