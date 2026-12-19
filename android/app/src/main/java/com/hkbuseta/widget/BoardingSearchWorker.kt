package com.hkbuseta.widget

import android.content.Context
import android.util.Log
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * 「不是」之後嘅官方 ETA 補救搜尋：
 *  1. 先攞原本路線最新官方 ETA，揀嚴格遲過已錯過班次嘅下一班；趕得切就出「同線下一班」。
 *  2. 同線下一班趕唔切／冇班次，先用 30 分鐘內位置（冇就用原本上車站座標）搜尋 650 米內
 *     附近站；只接受官方實時 ETA 顯示趕得切嘅候選，按最早到達排序出「附近站替代」。
 *  3. 搵唔到／失敗就明講原因，唔會硬推或估一個時間出嚟。
 */
class BoardingSearchWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        val id = inputData.getLong(EXTRA_EVENT_ID, 0L)
        val ev = WidgetStore.getBoardingEvent(ctx) ?: return Result.success()
        if (ev.phase != BoardingLogic.PHASE_SEARCHING) return Result.success()
        if (id != 0L && ev.id != id) return Result.success()
        val now = System.currentTimeMillis()

        // 1) 同線下一班（fresh official ETA；用戶已喺站，唔再計原本步行時間）
        var sameTrip: BoardingTrip? = null
        val etas = BoardingManager.fetchEventEtas(ev)
        if (etas != null && ev.rideMin > 0) {
            val t = BoardingLogic.nextAfter(etas, ev.tripAt)
            if (t != null) {
                val evl = BoardingLogic.evaluateTrip(
                    etaAt = t, nowMs = now, walkMin = 0, bufferMin = 0,
                    rideMin = ev.rideMin, postWalkMin = ev.postWalkMin, deadlineAt = ev.deadlineAt
                )
                if (evl.catchable && evl.onTime) {
                    sameTrip = BoardingTrip(
                        kind = BoardingLogic.KIND_SAME,
                        co = ev.co, routeNo = ev.routeNo, bound = ev.bound,
                        routeDest = ev.routeDest, boardStopName = ev.boardStopName,
                        boardStopId = ev.boardStopId, boardLat = ev.originLat, boardLon = ev.originLon,
                        gmbRouteId = ev.routeId, gmbRouteSeq = ev.routeSeq, destEn = ev.destEn,
                        href = "", walkMin = 0, etaAt = t, rideMin = ev.rideMin,
                        postWalkMin = ev.postWalkMin, arrivalAt = evl.arrivalAt, slackMin = evl.slackMin
                    )
                }
            }
        }
        if (sameTrip != null) {
            finish(ctx, ev.copy(phase = BoardingLogic.PHASE_SAME_NEXT, result = sameTrip, reason = ""), sameTrip)
            return Result.success()
        }

        // 2) 附近站替代（只接受官方實時 ETA）
        if (ev.destLat.isNaN() || ev.destLon.isNaN()) {
            finish(ctx, ev.copy(phase = BoardingLogic.PHASE_NO_ALT, result = null, reason = "no_dest"), null)
            return Result.success()
        }
        val origin = LocationHelper.bestOrigin(ctx, ev.originLat, ev.originLon, now)
        if (origin == null) {
            finish(ctx, ev.copy(phase = BoardingLogic.PHASE_NO_ALT, result = null, reason = "no_location"), null)
            return Result.success()
        }
        val index = NearbyIndex.load(ctx)
        if (index == null) {
            finish(ctx, ev.copy(phase = BoardingLogic.PHASE_NO_ALT, result = null, reason = "index_error"), null)
            return Result.success()
        }
        val excludeRouteNo = if (ev.co == "MTR") "" else ev.routeNo
        val outcome = try {
            NearbySearch.findBest(
                index = index,
                originLat = origin.first,
                originLon = origin.second,
                destLat = ev.destLat,
                destLon = ev.destLon,
                deadlineAt = ev.deadlineAt,
                bufferMin = ev.bufferMin,
                excludeCo = ev.co,
                excludeRouteNo = excludeRouteNo,
                nowMs = now
            )
        } catch (e: Exception) {
            Log.w("NextBusWidget", "nearby search failed", e)
            NearbySearch.Outcome(reason = "error")
        }
        val trip = outcome.trip
        if (trip != null) {
            finish(ctx, ev.copy(phase = BoardingLogic.PHASE_ALT_FOUND, result = trip, reason = ""), trip)
        } else {
            finish(ctx, ev.copy(phase = BoardingLogic.PHASE_NO_ALT, result = null, reason = outcome.reason.ifBlank { "no_candidate" }), null)
        }
        return Result.success()
    }

    private fun finish(ctx: Context, updated: BoardingEvent, trip: BoardingTrip?) {
        // 避免搜尋期間用戶已經按咗 dismiss／追蹤另一個事件：只寫入仍然係同一事件兼 SEARCHING 嘅狀態
        val latest = WidgetStore.getBoardingEvent(ctx) ?: return
        if (latest.id != updated.id || latest.phase != BoardingLogic.PHASE_SEARCHING) return
        WidgetStore.saveBoardingEvent(ctx, updated)
        if (trip != null) BoardingNotifier.notifyResult(ctx, updated, trip)
        WidgetRenderer.renderAll(ctx)
    }

    companion object {
        private const val EXTRA_EVENT_ID = "event_id"
        fun enqueue(ctx: Context, eventId: Long) {
            val req = OneTimeWorkRequestBuilder<BoardingSearchWorker>()
                .setInputData(Data.Builder().putLong(EXTRA_EVENT_ID, eventId).build())
                .build()
            WorkManager.getInstance(ctx.applicationContext).enqueue(req)
        }
    }
}
