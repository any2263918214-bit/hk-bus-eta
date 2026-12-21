package com.hkbuseta.widget

import android.content.Context
import android.util.Log
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock

class WidgetUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val ctx = applicationContext
        // 單飛序列化：周期／即時／廣播 Worker 唔可以並行，否則舊請求完成後會覆蓋新快照同 updatedAt，
        // 亦可能令上車事件同一時間被重複觸發。用公平鎖令排隊請求按到達次序逐個執行。
        refreshLock.lock()
        try {
            return runRefresh(ctx)
        } finally {
            refreshLock.unlock()
        }
    }

    private fun runRefresh(ctx: Context): Result {
        val now = System.currentTimeMillis()
        // v2.12.59：任何早退（包括滅屏）之前先處理過期上車事件，避免積壓；
        // 之前擺喺 isInteractive 早退之後，滅屏時到期事件永遠唔會流轉。
        try {
            BoardingManager.expireIfDue(ctx, now)
        } catch (e: Exception) {
            Log.w("NextBusWidget", "boarding expire failed", e)
        }
        // 滅屏期間完全唔向官方 API 取 ETA；WorkManager 週期任務都一樣跳過。
        if (!WidgetRefreshScheduler.isInteractive(ctx)) {
            return Result.success()
        }
        val favorites = WidgetStore.getDisplayedFavorites(ctx)
        // v2.12：任何一個小工具開咗「顯示出門教練」而且有通勤設定，就順手抓通勤路線 ETA（最多 6 班）。
        val commute = WidgetStore.getCommute(ctx)
        val needCommute = commute != null && WidgetStore.anyWidgetShowsCommute(ctx)
        // v2.12.43：非通勤日／上班中／休息／改設定／關閉出門教練時，收起殘留 alarm 同通知欄舊提示
        try {
            BoardingManager.cancelStale(ctx, commute, now)
        } catch (e: Exception) {
            Log.w("NextBusWidget", "boarding stale cleanup failed", e)
        }
        // v2.12.41（P2-1）：按通勤日／時段門控——非通勤日、上班中、放工前後唔再無條件抓去程／返程 ETA。
        val (wdNow, nowMinNow) = CommuteLogic.hkNow(now)
        val needs = if (needCommute && commute != null) {
            CommuteLogic.commuteEtaNeeds(
                deadline = commute.deadline, days = commute.days, offWork = commute.offWork,
                returnConfigured = commute.returnConfigured(), wd = wdNow, nowMin = nowMinNow
            )
        } else 0
        val needOutbound = needCommute && (needs and CommuteLogic.NEED_OUTBOUND) != 0
        val needRet = needCommute && (needs and CommuteLogic.NEED_RETURN) != 0
        if (favorites.isEmpty() && !needCommute) {
            WidgetRenderer.renderAll(ctx)
            return Result.success()
        }

        val previous = WidgetStore.getSnapshots(ctx)
        val prevCommuteEta = WidgetStore.getCommuteEta(ctx)
        val prevRetEta = WidgetStore.getCommuteRetEta(ctx)
        // 只開同今次收藏數相稱嘅執行緒；最多 5 行時用 5 條並行，比固定 4 條更快完成亮屏即時刷新。
        val pool = favorites.size + (if (needOutbound) 1 else 0) + (if (needRet) 1 else 0)
        val executor = Executors.newFixedThreadPool(pool.coerceIn(1, 5))
        val out = ArrayList<WidgetDisplay>()
        try {
            // v2.12.43：出門教練同收藏如果係同一個 (營辦商, 站, 路線, 方向)，只打一次官方 ETA，
            // 兩邊共用同一份結果，避免並行兩次請求其中一次回空而一邊顯示班次、一邊「暫無班次」。
            val commuteFav = if (needOutbound && commute != null) commuteFavorite(commute) else null
            val sharedFav = commuteFav?.takeIf { EtaClient.supports(it.co) && it.stopId.isNotBlank() && EtaClient.shareKey(it) != null }
            val sharedKey = sharedFav?.let { EtaClient.shareKey(it) }
            val commuteFuture = if (needOutbound && commute != null && sharedFav == null) {
                executor.submit<CommuteEta> { fetchCommuteEta(commute, prevCommuteEta, now) }
            } else {
                null
            }
            val sharedFuture = if (sharedFav != null) {
                executor.submit<EtaClient.EtaResult?> {
                    try {
                        EtaClient.fetchDetailed(sharedFav, 6)
                    } catch (e: Exception) {
                        Log.w("NextBusWidget", "shared commute/favorite ETA failed", e)
                        null
                    }
                }
            } else {
                null
            }
            val retFuture = if (needRet && commute != null) {
                executor.submit<CommuteEta> { fetchReturnEta(commute, prevRetEta, now) }
            } else {
                null
            }
            val futures = favorites.mapNotNull { fav ->
                if (sharedKey != null && EtaClient.shareKey(fav) == sharedKey) {
                    null
                } else {
                    fav to executor.submit<WidgetDisplay> {
                        fetchDisplay(fav, previous[fav.key], now)
                    }
                }
            }
            for ((fav, future) in futures) {
                try {
                    out.add(future.get())
                } catch (e: Exception) {
                    // 單一收藏計算／網絡異常都要明確標失敗，唔可以靜靜保留舊快照扮「實時」
                    Log.w("NextBusWidget", "fetchDisplay future failed", e)
                    out.add(WidgetDisplay(
                        key = fav.key, eta1 = null, eta2 = null,
                        verdict = "error", updatedAt = previous[fav.key]?.updatedAt ?: 0L
                    ))
                }
            }
            if (sharedFuture != null && sharedFav != null && sharedKey != null) {
                val sharedRes = try {
                    sharedFuture.get()
                } catch (e: Exception) {
                    Log.w("NextBusWidget", "shared ETA future failed", e)
                    null
                }
                if (sharedRes != null) {
                    WidgetStore.saveCommuteEta(ctx, CommuteEta.fromResult(sharedRes, now, 6))
                } else {
                    WidgetStore.saveCommuteEta(
                        ctx,
                        CommuteEta(
                            etasAt = emptyList(),
                            updatedAt = prevCommuteEta?.updatedAt ?: 0L,
                            failed = true
                        )
                    )
                }
                for (fav in favorites) {
                    if (EtaClient.shareKey(fav) == sharedKey) {
                        out.add(displayFromResult(fav, sharedRes, previous[fav.key], now))
                    }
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
                    Log.w("NextBusWidget", "ret future failed", e)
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
            if (needCommute && commute != null) {
                val etaNow = WidgetStore.getCommuteEta(ctx)
                val arrivalTriggered = BoardingManager.maybeTrigger(ctx, commute, etaNow, now2)
                if (!arrivalTriggered) {
                    BoardingManager.maybeTriggerMiss(ctx, commute, etaNow, now2)
                }
            }
            // v2.12.41（P3-4）：refreshTracking 內部會檢查有冇小工具顯示出門教練，關咗就唔再抓追蹤 ETA
            BoardingManager.refreshTracking(ctx, now2)
        } catch (e: Exception) {
            Log.w("NextBusWidget", "boarding state update failed", e)
        }
        WidgetRenderer.renderAll(ctx)
        // 失敗會寫入 verdict=error 快照並顯示「未能更新」；下一分鐘 tick／再次亮屏自然會再試，
        // 唔用 WorkManager retry 避免斷網時 15 秒一輪重試造成耗電同重複 API 請求。
        return Result.success()
    }

    private fun commuteFavorite(snap: CommuteSnapshot): WidgetFavorite = WidgetFavorite(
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
        walkDist = null
    )

    /** 用通勤設定砌一個臨時 WidgetFavorite，交給 EtaClient 抓官方實時 ETA（最多 6 班）。 */
    private fun fetchCommuteEta(snap: CommuteSnapshot, prev: CommuteEta?, now: Long): CommuteEta {
        if (snap.firstKind == "mtr") {
            val supported = snap.firstLine.isNotBlank() && snap.firstStation.isNotBlank()
            val res = if (supported) {
                try {
                    EtaClient.fetchMtrResult(snap.firstLine, snap.firstStation, snap.firstDests, 6)
                } catch (e: Exception) {
                    Log.w("NextBusWidget", "commute MTR ETA failed", e)
                    null
                }
            } else null
            if (res != null) return CommuteEta.fromResult(res, now, 6)
            if (!supported) return CommuteEta(emptyList(), now, failed = true)
            return CommuteEta(etasAt = emptyList(), updatedAt = prev?.updatedAt ?: 0L, failed = true)
        }
        val fav = commuteFavorite(snap)
        val supported = EtaClient.supports(snap.co) && snap.boardStopId.isNotBlank()
        val res = if (supported) {
            try {
                EtaClient.fetchDetailed(fav, 6)
            } catch (e: Exception) {
                Log.w("NextBusWidget", "commute ETA failed", e)
                null
            }
        } else {
            null
        }
        if (res != null) {
            // 官方成功回覆（包括空 list＝而家冇班次）都當一次有效更新
            return CommuteEta.fromResult(res, now, 6)
        }
        if (!supported) return CommuteEta(emptyList(), now, failed = true)
        // 網絡失敗：清空 ETA 並標明更新失敗，保留最後成功時間畀標題顯示「資料截至 HH:mm」
        return CommuteEta(etasAt = emptyList(), updatedAt = prev?.updatedAt ?: 0L, failed = true)
    }

    /** 用獨立返程設定抓下班／放學上車站嘅官方實時 ETA（最多 6 班）。 */
    private fun fetchReturnEta(snap: CommuteSnapshot, prev: CommuteEta?, now: Long): CommuteEta {
        if (snap.retFirstKind == "mtr") {
            val supported = snap.retMtrLine.isNotBlank() && snap.retMtrStation.isNotBlank()
            val res = if (supported) {
                try {
                    EtaClient.fetchMtrResult(snap.retMtrLine, snap.retMtrStation, snap.retMtrDests, 6)
                } catch (e: Exception) {
                    Log.w("NextBusWidget", "commute return MTR ETA failed", e)
                    null
                }
            } else null
            if (res != null) return CommuteEta.fromResult(res, now, 6)
            if (!supported) return CommuteEta(emptyList(), now, failed = true)
            return CommuteEta(etasAt = emptyList(), updatedAt = prev?.updatedAt ?: 0L, failed = true)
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
            walkDist = null
        )
        val supported = EtaClient.supports(snap.retCo) && snap.retBoardStopId.isNotBlank()
        val res = if (supported) {
            try {
                EtaClient.fetchDetailed(fav, 6)
            } catch (e: Exception) {
                Log.w("NextBusWidget", "commute return ETA failed", e)
                null
            }
        } else {
            null
        }
        if (res != null) return CommuteEta.fromResult(res, now, 6)
        if (!supported) return CommuteEta(emptyList(), now, failed = true)
        return CommuteEta(etasAt = emptyList(), updatedAt = prev?.updatedAt ?: 0L, failed = true)
    }

    private fun fetchDisplay(
        fav: WidgetFavorite,
        prev: WidgetDisplay?,
        now: Long
    ): WidgetDisplay {
        val supported = EtaClient.supports(fav.co) && fav.stopId.isNotBlank()
        if (!supported) {
            return WidgetDisplay(
                key = fav.key, eta1 = null, eta2 = null,
                verdict = "unsupported", updatedAt = prev?.updatedAt ?: 0L
            )
        }
        val result = try {
            EtaClient.fetchDetailed(fav)
        } catch (e: Exception) {
            Log.w("NextBusWidget", "native ETA failed for ${fav.key}", e)
            null
        }
        return displayFromResult(fav, result, prev, now)
    }

    /** 將一份官方 EtaClient.EtaResult 轉成收藏行快照；result=null 明確標 error，唔用舊 ETA 扮實時。 */
    private fun displayFromResult(
        fav: WidgetFavorite,
        result: EtaClient.EtaResult?,
        prev: WidgetDisplay?,
        now: Long
    ): WidgetDisplay {
        if (result == null) {
            // 官方接口失敗／離線：保留原本最後成功時間，明確標 error，唔用舊 ETA、唔用網頁舊快照扮實時
            return WidgetDisplay(
                key = fav.key, eta1 = null, eta2 = null,
                verdict = "error", updatedAt = prev?.updatedAt ?: 0L
            )
        }
        val valid = result.arrivals.filter { it.at >= now - 60_000L }.sortedBy { it.at }
        val a1 = valid.getOrNull(0)
        val a2 = valid.getOrNull(1)
        val eta1At = a1?.at
        val eta2At = a2?.at
        val eta1 = WidgetLogic.minsUntil(eta1At, now)
        val eta2 = WidgetLogic.minsUntil(eta2At, now)
        val verdict = when {
            eta1 == null -> "none"
            fav.walkMin == null -> "noloc"
            else -> WidgetLogic.verdictForMargin(eta1 - fav.walkMin)
        }
        return WidgetDisplay(
            key = fav.key,
            eta1 = eta1,
            eta2 = eta2,
            verdict = verdict,
            updatedAt = now,
            eta1At = eta1At,
            eta2At = eta2At,
            remark1 = a1?.remark.orEmpty(),
            remark2 = a2?.remark.orEmpty(),
            scheduled1 = a1?.scheduled == true,
            scheduled2 = a2?.scheduled == true,
            note = result.note
        )
    }

    companion object {
        private val refreshLock = ReentrantLock(true)
    }
}
