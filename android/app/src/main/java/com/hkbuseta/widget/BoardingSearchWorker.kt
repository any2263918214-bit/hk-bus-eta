package com.hkbuseta.widget

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * 官方 ETA 補救搜尋（兩個入口）：
 *
 * 1. 舊「上到車未？→ 不是」：先同線下一班；趕得切就出結果，否則再搜 650 米附近站。
 * 2. v2.12.20「趕不上 → 用戶按需要幫手」（v2.12.55 起 60 秒 timeout 按趕上處理，唔再自動搜尋）：
 *    兩路並行、同時查官方實時 ETA —
 *      A. 同線下一班（用 walk+buffer 判斷仲追唔追到）；
 *      B. 附近站最快到目的地（NearbySearch，排除原本路線）。
 *    最早到達做主卡；附近最快做主卡時保留同線下一班（即使趕唔切）作同屏比較。
 *    全部時間只嚟自官方 ETA 回覆，失敗／冇班次如實回報，絕不自製班次。
 */
class BoardingSearchWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        val id = inputData.getLong(EXTRA_EVENT_ID, 0L)
        val ev = WidgetStore.getBoardingEvent(ctx) ?: return Result.success()
        if (id != 0L && ev.id != id) return Result.success()
        val now = System.currentTimeMillis()
        when (ev.phase) {
            BoardingLogic.PHASE_SEARCHING -> searchArrivalMiss(ctx, ev, now)
            BoardingLogic.PHASE_MISS_SEARCHING -> searchAfterMissPrompt(ctx, ev, now)
        }
        return Result.success()
    }

    // ================= 舊入口：上車確認按「不是」 =================

    private fun searchArrivalMiss(ctx: Context, ev: BoardingEvent, now: Long) {
        // 用戶可能係追蹤緊「附近站替代」時再遇到到站詢問：active 係 ev.result（實際追蹤嗰班），
        // 冇 result 才用原本出門教練路線。所有欄位照 active 走，保證同畫面 context 一致。
        val active = ev.result
        val activeCo = active?.co?.takeIf { it.isNotBlank() } ?: ev.co
        val activeRouteNo = active?.routeNo?.takeIf { it.isNotBlank() } ?: ev.routeNo
        val activeBound = active?.bound ?: ev.bound
        val activeRouteDest = active?.routeDest?.takeIf { it.isNotBlank() } ?: ev.routeDest
        val activeStopName = active?.boardStopName?.takeIf { it.isNotBlank() } ?: ev.boardStopName
        val activeStopId = active?.boardStopId?.takeIf { it.isNotBlank() } ?: ev.boardStopId
        val activeRouteId = active?.gmbRouteId?.takeIf { it.isNotBlank() } ?: ev.routeId
        val activeRouteSeq = if ((active?.gmbRouteSeq ?: 0) > 0) active!!.gmbRouteSeq else ev.routeSeq
        val activeDestEn = active?.destEn?.takeIf { it.isNotBlank() } ?: ev.destEn
        val activeRide = active?.rideMin?.takeIf { it > 0 } ?: ev.rideMin
        val activePost = active?.postWalkMin ?: ev.postWalkMin
        val activeLat = active?.boardLat?.takeIf { !it.isNaN() && it != 0.0 } ?: ev.originLat
        val activeLon = active?.boardLon?.takeIf { !it.isNaN() && it != 0.0 } ?: ev.originLon

        // 1) 同線（或正在追蹤嗰條替代線）下一班；fresh official ETA，用戶已喺站唔再計步行
        var sameTrip: BoardingTrip? = null
        val etaResult = BoardingManager.fetchEventResult(ev)
        val etas = etaResult?.arrivals?.map { it.at }
        if (etas != null && activeRide > 0) {
            val t = BoardingLogic.nextAfter(etas, ev.tripAt)
            if (t != null) {
                val scheduled = etaResult.arrivals.firstOrNull { it.at == t }?.scheduled == true
                val evl = BoardingLogic.evaluateTrip(
                    etaAt = t, nowMs = now, walkMin = 0, bufferMin = 0,
                    rideMin = activeRide, postWalkMin = activePost, deadlineAt = ev.deadlineAt
                )
                if (evl.catchable && evl.onTime) {
                    sameTrip = BoardingTrip(
                        kind = active?.kind ?: BoardingLogic.KIND_SAME,
                        co = activeCo, routeNo = activeRouteNo, bound = activeBound,
                        routeDest = activeRouteDest, boardStopName = activeStopName,
                        boardStopId = activeStopId, boardLat = activeLat, boardLon = activeLon,
                        boardSeq = active?.boardSeq ?: 0,
                        alightStopName = active?.alightStopName?.takeIf { it.isNotBlank() } ?: ev.alightStopName,
                        alightStopId = active?.alightStopId?.takeIf { it.isNotBlank() } ?: ev.alightStopId,
                        alightLat = active?.alightLat?.takeIf { !it.isNaN() } ?: ev.alightLat,
                        alightLon = active?.alightLon?.takeIf { !it.isNaN() } ?: ev.alightLon,
                        alightSeq = active?.alightSeq ?: ev.alightSeq,
                        gmbRouteId = activeRouteId, gmbRouteSeq = activeRouteSeq, destEn = activeDestEn,
                        href = active?.href ?: "", walkMin = 0, etaAt = t, rideMin = activeRide,
                        postWalkMin = activePost, arrivalAt = evl.arrivalAt, slackMin = evl.slackMin,
                        scheduled = scheduled
                    )
                }
            }
        }
        if (sameTrip != null) {
            finish(ctx, ev.copy(phase = BoardingLogic.PHASE_SAME_NEXT, result = sameTrip, secondary = null, reason = ""), sameTrip, BoardingLogic.PHASE_SEARCHING)
            return
        }

        // 2) 附近站替代（只接受官方實時 ETA；排除實際追蹤嗰班）
        // 只有港鐵重鐵唔喺巴士附近索引入面；MTR Bus 係普通巴士路線，要照排除原路線。
        val excludeRoute = if (BoardingLogic.usesRailEta(ev.firstKind, active?.kind)) "" else activeRouteNo
        val outcome = fetchNearbyOutcome(ctx, ev, now, activeLat, activeLon, activeCo, excludeRoute)
        val trip = outcome.trip
        if (trip != null) {
            finish(ctx, ev.copy(phase = BoardingLogic.PHASE_ALT_FOUND, result = trip, secondary = null, reason = ""), trip, BoardingLogic.PHASE_SEARCHING)
        } else {
            finish(ctx, ev.copy(phase = BoardingLogic.PHASE_NO_ALT, result = null, secondary = null, reason = outcome.reason.ifBlank { "no_candidate" }), null, BoardingLogic.PHASE_SEARCHING)
        }
    }

    // ================= 新入口：趕不上 → 用戶按「需要」後同時搜尋兩路 =================

    private data class SameLineResult(val pick: BoardingLogic.SameLinePick?, val failed: Boolean)

    private fun searchAfterMissPrompt(ctx: Context, ev: BoardingEvent, now: Long) {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val sameFuture = pool.submit(Callable { fetchSameLinePick(ev, now) })
            val altFuture = pool.submit(Callable { fetchNearbyOutcome(ctx, ev, now) })
            val sameResult: SameLineResult = try {
                sameFuture.get()
            } catch (e: Exception) {
                Log.w(TAG, "same-line official ETA failed", e)
                SameLineResult(null, true)
            }
            val altOutcome: NearbySearch.Outcome = try {
                altFuture.get()
            } catch (e: Exception) {
                Log.w(TAG, "nearby official ETA failed", e)
                NearbySearch.Outcome(reason = "error")
            }

            val samePick = sameResult.pick
            val sameReference = samePick?.let { buildSameTrip(ev, it) }
            val sameViable = if (samePick?.viable == true) sameReference else null
            val altTrip = altOutcome.trip
            val (primary, secondary) = BoardingLogic.chooseMissCandidates(sameViable, altTrip, sameReference)

            if (primary != null) {
                finish(
                    ctx,
                    ev.copy(
                        phase = BoardingLogic.PHASE_MISS_RESULT,
                        result = primary,
                        secondary = secondary,
                        reason = ""
                    ),
                    primary,
                    BoardingLogic.PHASE_MISS_SEARCHING
                )
            } else {
                val reason = when {
                    sameResult.failed && (altOutcome.reason == "network" || altOutcome.reason == "error" || altOutcome.reason == "network_partial") -> "network"
                    sameResult.failed -> "network_partial"
                    altOutcome.reason.isNotBlank() && altOutcome.reason != "no_candidate" -> altOutcome.reason
                    sameReference != null -> "same_late"
                    else -> "no_candidate"
                }
                finish(
                    ctx,
                    ev.copy(phase = BoardingLogic.PHASE_NO_ALT, result = null, secondary = null, reason = reason),
                    null,
                    BoardingLogic.PHASE_MISS_SEARCHING
                )
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun fetchSameLinePick(ev: BoardingEvent, now: Long): SameLineResult {
        return try {
            val result = BoardingManager.fetchEventResult(ev)
            if (result == null) {
                SameLineResult(null, true)
            } else {
                val etas = result.arrivals.map { it.at }
                val pick = BoardingLogic.pickSameLineNext(
                    etasAt = etas,
                    nowMs = now,
                    anchorAt = ev.tripAt,
                    walkMin = ev.walkMin,
                    bufferMin = ev.bufferMin,
                    rideMin = ev.rideMin,
                    postWalkMin = ev.postWalkMin,
                    deadlineAt = ev.deadlineAt
                )
                val scheduled = pick != null &&
                    result.arrivals.firstOrNull { it.at == pick.etaAt }?.scheduled == true
                SameLineResult(pick?.copy(scheduled = scheduled), false)
            }
        } catch (e: Exception) {
            Log.w(TAG, "same-line official ETA failed", e)
            SameLineResult(null, true)
        }
    }

    private fun buildSameTrip(ev: BoardingEvent, pick: BoardingLogic.SameLinePick): BoardingTrip {
        return BoardingTrip(
            kind = BoardingLogic.KIND_SAME,
            co = ev.co,
            routeNo = ev.routeNo,
            bound = ev.bound,
            routeDest = ev.routeDest,
            boardStopName = ev.boardStopName,
            boardStopId = ev.boardStopId,
            boardLat = ev.originLat,
            boardLon = ev.originLon,
            boardSeq = 0,
            alightStopName = ev.alightStopName,
            alightStopId = ev.alightStopId,
            alightLat = ev.alightLat,
            alightLon = ev.alightLon,
            alightSeq = ev.alightSeq,
            gmbRouteId = ev.routeId,
            gmbRouteSeq = ev.routeSeq,
            destEn = ev.destEn,
            href = "",
            walkMin = ev.walkMin,
            etaAt = pick.etaAt,
            rideMin = ev.rideMin,
            postWalkMin = ev.postWalkMin,
            arrivalAt = pick.eval.arrivalAt,
            slackMin = pick.eval.slackMin,
            viable = pick.viable,
            scheduled = pick.scheduled
        )
    }

    private fun fetchNearbyOutcome(
        ctx: Context,
        ev: BoardingEvent,
        now: Long,
        fallbackLat: Double = ev.originLat,
        fallbackLon: Double = ev.originLon,
        excludeCo: String = ev.co,
        excludeRouteNoArg: String = if (BoardingLogic.usesRailEta(ev.firstKind, ev.result?.kind)) "" else ev.routeNo
    ): NearbySearch.Outcome {
        if (ev.destLat.isNaN() || ev.destLon.isNaN()) {
            return NearbySearch.Outcome(reason = "no_dest")
        }
        val origin = LocationHelper.bestOrigin(ctx, fallbackLat, fallbackLon, now)
            ?: return NearbySearch.Outcome(reason = "no_location")
        val index = NearbyIndex.load(ctx)
            ?: return NearbySearch.Outcome(reason = "index_error")
        return try {
            NearbySearch.findBest(
                index = index,
                originLat = origin.first,
                originLon = origin.second,
                destLat = ev.destLat,
                destLon = ev.destLon,
                deadlineAt = ev.deadlineAt,
                bufferMin = ev.bufferMin,
                excludeCo = excludeCo,
                excludeRouteNo = excludeRouteNoArg
            )
        } catch (e: Exception) {
            Log.w(TAG, "nearby search failed", e)
            NearbySearch.Outcome(reason = "error")
        }
    }

    private fun finish(ctx: Context, updated: BoardingEvent, trip: BoardingTrip?, expectedPhase: String) {
        // 避免搜尋期間用戶已經按咗 dismiss／追蹤另一個事件：只寫入仍然係同一事件兼預期狀態嘅結果
        val latest = WidgetStore.getBoardingEvent(ctx) ?: return
        if (latest.id != updated.id || latest.phase != expectedPhase) return
        WidgetStore.saveBoardingEvent(ctx, updated)
        if (trip != null) BoardingNotifier.notifyResult(ctx, updated, trip)
        WidgetRenderer.renderAll(ctx)
    }

    companion object {
        private const val TAG = "NextBusWidget"
        private const val EXTRA_EVENT_ID = "event_id"
        fun enqueue(ctx: Context, eventId: Long) {
            // 離線／網絡未恢復時排隊等有網先正式搜尋，唔好即刻寫成 network 失敗
            val req = OneTimeWorkRequestBuilder<BoardingSearchWorker>()
                .setInputData(Data.Builder().putLong(EXTRA_EVENT_ID, eventId).build())
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx.applicationContext).enqueue(req)
        }
    }
}
