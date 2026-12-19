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
        // v2.12：任何一個小工具開咗「顯示出門教練」而且有通勤設定，就順手抓通勤路線 ETA（最多 6 班）。
        val commute = WidgetStore.getCommute(ctx)
        val needCommute = commute != null && WidgetStore.anyWidgetShowsCommute(ctx)
        val needRet = needCommute && commute != null && commute.returnConfigured()
        if (favorites.isEmpty() && !needCommute) {
            WidgetRenderer.renderAll(ctx)
            return Result.success()
        }

        val now = System.currentTimeMillis()
        val previous = WidgetStore.getSnapshots(ctx)
        val prevCommuteEta = WidgetStore.getCommuteEta(ctx)
        val prevRetEta = WidgetStore.getCommuteRetEta(ctx)
        // 只開同今次收藏數相稱嘅執行緒；最多 5 行時用 5 條並行，比固定 4 條更快完成亮屏即時刷新。
        val pool = favorites.size + (if (needCommute) 1 else 0) + (if (needRet) 1 else 0)
        val executor = Executors.newFixedThreadPool(pool.coerceIn(1, 5))
        val out = ArrayList<WidgetDisplay>()
        try {
            val commuteFuture = if (needCommute && commute != null) {
                executor.submit<CommuteEta> { fetchCommuteEta(commute, prevCommuteEta, now) }
            } else {
                null
            }
            val retFuture = if (needRet && commute != null) {
                executor.submit<CommuteEta> { fetchReturnEta(commute, prevRetEta, now) }
            } else {
                null
            }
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
            if (commuteFuture != null) {
                try {
                    val eta = commuteFuture.get()
                    if (eta != null) WidgetStore.saveCommuteEta(ctx, eta)
                } catch (e: Exception) {
                    Log.w("NextBusWidget", "commute eta future failed", e)
                }
            }
            if (retFuture != null) {
                try {
                    val eta = retFuture.get()
                    if (eta != null) WidgetStore.saveCommuteRetEta(ctx, eta)
                } catch (e: Exception) {
                    Log.w("NextBusWidget", "commute return eta future failed", e)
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
        // v2.12.19：到站確認＋補救狀態機（全部用啱啱取得嘅官方 ETA）
        try {
            val now2 = System.currentTimeMillis()
            BoardingManager.expireIfDue(ctx, now2)
            if (commute != null) {
                val etaNow = WidgetStore.getCommuteEta(ctx)
                val arrivalTriggered = BoardingManager.maybeTrigger(ctx, commute, etaNow, now2)
                if (!arrivalTriggered) {
                    BoardingManager.maybeTriggerMiss(ctx, commute, etaNow, now2)
                }
            }
            BoardingManager.refreshTracking(ctx, now2)
        } catch (e: Exception) {
            Log.w("NextBusWidget", "boarding state update failed", e)
        }
        WidgetRenderer.renderAll(ctx)
        // 失敗會寫入 verdict=error 快照並顯示「未能更新」；下一分鐘 tick／再次亮屏自然會再試，
        // 唔用 WorkManager retry 避免斷網時 15 秒一輪重試造成耗電同重複 API 請求。
        return Result.success()
    }

    /** 用通勤設定砌一個臨時 WidgetFavorite，交給 EtaClient 抓官方實時 ETA（最多 6 班）。 */
    private fun fetchCommuteEta(snap: CommuteSnapshot, prev: CommuteEta?, now: Long): CommuteEta {
        if (snap.firstKind == "mtr") {
            val supported = snap.firstLine.isNotBlank() && snap.firstStation.isNotBlank()
            val res = if (supported) {
                try {
                    EtaClient.fetchMtrList(snap.firstLine, snap.firstStation, snap.firstDests, 6)
                } catch (e: Exception) {
                    Log.w("NextBusWidget", "commute MTR ETA failed", e)
                    null
                }
            } else null
            if (res != null) return CommuteEta(etasAt = res, updatedAt = now, failed = false)
            if (!supported) return CommuteEta(emptyList(), now, failed = true)
            if (prev != null && prev.etasAt.isNotEmpty() && !prev.failed && now - prev.updatedAt <= 10 * 60_000L) return prev
            return CommuteEta(etasAt = emptyList(), updatedAt = prev?.updatedAt ?: now, failed = true)
        }
        val fav = WidgetFavorite(
            key = "commute",
            routeKey = snap.routeKey,
            co = snap.co,
            routeNo = snap.routeNo,
            bound = snap.bound,
            stopKey = snap.boardStop,
            stopId = snap.boardStopId,
            stopName = snap.boardName,
            dest = snap.routeDest,
            destEn = snap.destEn,
            routeId = snap.routeId,
            routeSeq = snap.routeSeq,
            href = "",
            walkMin = null,
            walkDist = null,
            webEta = null,
            webEtaAt = 0L
        )
        val supported = EtaClient.supports(snap.co) && snap.boardStopId.isNotBlank()
        val res = if (supported) {
            try {
                EtaClient.fetchList(fav, 6)
            } catch (e: Exception) {
                Log.w("NextBusWidget", "commute ETA failed", e)
                null
            }
        } else {
            null
        }
        if (res != null) {
            // 官方成功回覆（包括空 list＝而家冇班次）都當一次有效更新
            return CommuteEta(etasAt = res, updatedAt = now, failed = false)
        }
        if (!supported) return CommuteEta(emptyList(), now, failed = true)
        // 網絡失敗：10 分鐘內嘅舊結果照用，否則清空 ETA 並標明更新失敗（唔好攞過期班次亂判斷）
        if (prev != null && prev.etasAt.isNotEmpty() && !prev.failed && now - prev.updatedAt <= 10 * 60_000L) return prev
        return CommuteEta(etasAt = emptyList(), updatedAt = prev?.updatedAt ?: now, failed = true)
    }

    /** 用獨立返程設定抓下班／放學上車站嘅官方實時 ETA（最多 6 班）。 */
    private fun fetchReturnEta(snap: CommuteSnapshot, prev: CommuteEta?, now: Long): CommuteEta {
        if (snap.retFirstKind == "mtr") {
            val supported = snap.retMtrLine.isNotBlank() && snap.retMtrStation.isNotBlank()
            val res = if (supported) {
                try {
                    EtaClient.fetchMtrList(snap.retMtrLine, snap.retMtrStation, snap.retMtrDests, 6)
                } catch (e: Exception) {
                    Log.w("NextBusWidget", "commute return MTR ETA failed", e)
                    null
                }
            } else null
            if (res != null) return CommuteEta(etasAt = res, updatedAt = now, failed = false)
            if (!supported) return CommuteEta(emptyList(), now, failed = true)
            if (prev != null && prev.etasAt.isNotEmpty() && !prev.failed && now - prev.updatedAt <= 10 * 60_000L) return prev
            return CommuteEta(etasAt = emptyList(), updatedAt = prev?.updatedAt ?: now, failed = true)
        }
        val fav = WidgetFavorite(
            key = "commuteRet",
            routeKey = snap.retRouteKey,
            co = snap.retCo,
            routeNo = snap.retRouteNo,
            bound = snap.retBound,
            stopKey = snap.retBoardStop,
            stopId = snap.retBoardStopId,
            stopName = snap.retBoardName,
            dest = snap.retRouteDest,
            destEn = snap.retDestEn,
            routeId = snap.retRouteId,
            routeSeq = snap.retRouteSeq,
            href = "",
            walkMin = null,
            walkDist = null,
            webEta = null,
            webEtaAt = 0L
        )
        val supported = EtaClient.supports(snap.retCo) && snap.retBoardStopId.isNotBlank()
        val res = if (supported) {
            try {
                EtaClient.fetchList(fav, 6)
            } catch (e: Exception) {
                Log.w("NextBusWidget", "commute return ETA failed", e)
                null
            }
        } else {
            null
        }
        if (res != null) return CommuteEta(etasAt = res, updatedAt = now, failed = false)
        if (!supported) return CommuteEta(emptyList(), now, failed = true)
        if (prev != null && prev.etasAt.isNotEmpty() && !prev.failed && now - prev.updatedAt <= 10 * 60_000L) return prev
        return CommuteEta(etasAt = emptyList(), updatedAt = prev?.updatedAt ?: now, failed = true)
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
