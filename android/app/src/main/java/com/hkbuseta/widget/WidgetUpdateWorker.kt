package com.hkbuseta.widget

import android.content.Context
import android.util.Log
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.Executors

class WidgetUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val ctx = applicationContext
        // 滅屏期間完全唔向官方 API 取 ETA；WorkManager 週期任務都一樣跳過。
        if (!WidgetRefreshScheduler.isInteractive(ctx)) {
            return Result.success()
        }
        val favorites = WidgetStore.getDisplayedFavorites(ctx)
        if (favorites.isEmpty()) {
            WidgetRenderer.renderAll(ctx)
            return Result.success()
        }

        val now = System.currentTimeMillis()
        val previous = WidgetStore.getSnapshots(ctx)
        // 只開同今次收藏數相稱嘅執行緒；最多 5 行時用 5 條並行，比固定 4 條更快完成亮屏即時刷新。
        val executor = Executors.newFixedThreadPool(favorites.size.coerceIn(1, 5))
        val out = ArrayList<WidgetDisplay>()
        try {
            val futures = favorites.map { fav ->
                executor.submit<WidgetDisplay> {
                    fetchDisplay(fav, previous[fav.key], now)
                }
            }
            for (future in futures) {
                try {
                    out.add(future.get())
                } catch (e: Exception) {
                    // 單一收藏計算失敗唔影響其他收藏；記錄 logcat 方便排查
                    Log.w("NextBusWidget", "fetchDisplay future failed", e)
                }
            }
        } finally {
            executor.shutdownNow()
        }

        if (out.isNotEmpty()) {
            // 保留其他現存收藏的舊快照，唔好因今次只刷新畫面顯示的項目而清走。
            val keepKeys = WidgetStore.getFavorites(ctx).map { it.key }.toSet()
            val merged = LinkedHashMap<String, WidgetDisplay>()
            previous.filterKeys { it in keepKeys }.forEach { (k, v) -> merged[k] = v }
            out.forEach { merged[it.key] = it }
            WidgetStore.saveSnapshots(ctx, merged.values.toList())
        }
        WidgetRenderer.renderAll(ctx)
        // 失敗會寫入 verdict=error 快照並顯示「未能更新」；下一分鐘 tick／再次亮屏自然會再試，
        // 唔用 WorkManager retry 避免斷網時 15 秒一輪重試造成耗電同重複 API 請求。
        return Result.success()
    }

    private fun fetchDisplay(
        fav: WidgetFavorite,
        prev: WidgetDisplay?,
        now: Long
    ): WidgetDisplay {
        var eta1At: Long? = null
        var eta2At: Long? = null
        var eta1: Int? = null
        var eta2: Int? = null
        var gotNative = false
        var nativeFailed = false
        var updatedAt = now
        val supported = EtaClient.supports(fav.co) && fav.stopId.isNotBlank()

        if (supported) {
            val res = try {
                EtaClient.fetch(fav)
            } catch (e: Exception) {
                Log.w("NextBusWidget", "native ETA failed for ${fav.key}", e)
                null
            }
            if (res != null) {
                gotNative = true
                eta1At = res.first
                eta2At = res.second
                eta1 = WidgetLogic.minsUntil(eta1At, now)
                eta2 = WidgetLogic.minsUntil(eta2At, now)
            } else {
                nativeFailed = true
            }
        }

        val webFresh = fav.webEta != null && now - fav.webEtaAt <= 15 * 60_000L
        if (!gotNative) {
            // 先保留最近一次原生快照（10 分鐘內，而且唔係錯誤）；佢通常比網頁後備更新，
            // 亦唔會將「官方啱啱話冇班次」嘅結果蓋成舊網頁 ETA。
            val prevUsable = prev != null && prev.updatedAt > 0L &&
                now - prev.updatedAt <= 10 * 60_000L && prev.verdict != "error"
            if (prevUsable && prev != null) return prev
            if (webFresh && prev?.verdict != "none") {
                // 少數接口暫時失敗時，用網頁同步過來 15 分鐘內嘅 ETA 做後備（轉成絕對時間）。
                // 更新時間用網頁 ETA 嘅時間，唔好當成而家啱啱攞到嘅實時資料。
                eta1 = fav.webEta
                eta1At = fav.webEtaAt + (fav.webEta ?: 0).toLong() * 60_000L
                eta2 = prev?.eta2
                eta2At = prev?.eta2At
                eta2 = if (eta2At != null) WidgetLogic.minsUntil(eta2At, now) else eta2
                updatedAt = fav.webEtaAt
            }
        }

        val verdict = when {
            eta1 == null -> when {
                nativeFailed -> "error"
                !supported -> if (webFresh) "none" else "unsupported"
                else -> "none"
            }
            fav.walkMin == null -> "noloc"
            else -> WidgetLogic.verdictForMargin(eta1 - fav.walkMin)
        }
        val verdict2 = if (eta2 != null && fav.walkMin != null) {
            WidgetLogic.verdictForMargin(eta2 - fav.walkMin)
        } else {
            ""
        }

        return WidgetDisplay(
            key = fav.key,
            eta1 = eta1,
            eta2 = eta2,
            verdict = verdict,
            verdict2 = verdict2,
            updatedAt = updatedAt,
            eta1At = eta1At,
            eta2At = eta2At
        )
    }

}
