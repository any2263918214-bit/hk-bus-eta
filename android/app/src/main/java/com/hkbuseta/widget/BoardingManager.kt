package com.hkbuseta.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * v2.12.19 上到車未？狀態機（Android 編排層）。
 *
 *  - 到站：WidgetUpdateWorker 收到官方 ETA 後呼叫 maybeTrigger()，建立 60 秒 PROMPT；
 *  - 「是」：確認趕上；
 *  - 60 秒無回覆：AlarmManager 精確 alarm + Worker/time tick 雙重保險 → 推定趕上；
 *  - 「不是」：立即轉 SEARCHING，交 BoardingSearchWorker 用官方 ETA 搵同線下一班／附近站替代；
 *  - 追蹤：每分鐘用官方 ETA 更新，到站再問一次「上到車未？」。
 */
internal object BoardingManager {
    private const val TAG = "NextBusWidget"
    const val ACTION_YES = "com.hkbuseta.widget.action.BOARDING_YES"
    const val ACTION_NO = "com.hkbuseta.widget.action.BOARDING_NO"
    const val ACTION_TIMEOUT = "com.hkbuseta.widget.action.BOARDING_TIMEOUT"
    const val ACTION_DISMISS = "com.hkbuseta.widget.action.BOARDING_DISMISS"
    const val ACTION_TRACK = "com.hkbuseta.widget.action.BOARDING_TRACK"
    const val EXTRA_EVENT_ID = "event_id"
    private const val REQ_EXPIRY = 9320
    const val WORK_EXPIRY = "nextbus_boarding_expiry"
    private const val EXPIRY_LISTENER_TAG = "nextbus_boarding_expiry"

    // v2.12.59：進程存活時用 Handler + AlarmManager.OnAlarmListener（唔需要精確 alarm 權限）
    // 準時喺 60 秒到期流轉；PendingIntent alarm 同 WorkManager 就負責進程被殺後嘅重啟兜底。
    private val expiryHandler = Handler(Looper.getMainLooper())
    private var expiryRunnable: Runnable? = null
    private var expiryListener: AlarmManager.OnAlarmListener? = null

    fun sigOf(snap: CommuteSnapshot): String = listOf(
        snap.savedAt.toString(), snap.routeKey, snap.co, snap.routeNo, snap.bound,
        snap.boardStop, snap.boardStopId, snap.deadline, snap.offWork, snap.retRouteKey,
        snap.retBoardStopId, snap.retWalkMin?.toString() ?: "", snap.days.joinToString(","),
        snap.bufferMin.toString(), snap.firstKind, snap.firstLine, snap.firstStation,
        snap.destName, snap.boardLa.toString(), snap.boardLo.toString(),
        snap.alightStop, snap.alightName, snap.alightLa.toString(), snap.alightLo.toString(),
        snap.destLa.toString(), snap.destLo.toString()
    ).joinToString("|")

    fun routeLabel(co: String, routeNo: String): String =
        if (co.isBlank() || co == "MTR") routeNo else "$co $routeNo"

    /** 而家係咪仲喺出門時段（通勤日、未到返工時間、未到放工返回時段）——只有呢段時間先顯示上車事件。 */
    fun isOutboundWindow(snap: CommuteSnapshot?, nowMs: Long): Boolean {
        if (snap == null) return false
        val (wd, nowMin) = CommuteLogic.hkNow(nowMs)
        if (snap.days.isEmpty() || snap.days.indexOf(wd) == -1) return false
        val dead0 = CommuteLogic.deadlineMin(snap.deadline) ?: return false
        val deadlineAbs = BoardingLogic.deadlineAbs(snap.deadline, nowMin) ?: return false
        if (nowMin >= deadlineAbs) return false
        val off0 = CommuteLogic.deadlineMin(snap.offWork)
        if (off0 != null && off0 > dead0) {
            var offAbs = off0
            if (offAbs <= deadlineAbs) offAbs += 1440
            if (nowMin >= offAbs) return false
        }
        return true
    }

    /** 顯示用事件：自動檢查簽名／日期；PROMPT 過期而 alarm 未處理時直接以「推定趕上」示人。 */
    fun visibleEvent(context: Context, snap: CommuteSnapshot?, nowMs: Long): BoardingEvent? {
        val ev = WidgetStore.getBoardingEvent(context) ?: return null
        if (snap == null || ev.sig != sigOf(snap)) return null
        if (ev.dayKey != CommuteLogic.hkDateKey(nowMs)) return null
        val tracked = WidgetStore.getTracking(context)?.let { it.id == ev.id } == true
        val donePhase = ev.phase == BoardingLogic.PHASE_BOARDED_CONFIRMED ||
            ev.phase == BoardingLogic.PHASE_BOARDED_PRESUMED
        if (!BoardingLogic.isEntryPhase(ev.phase) && !(tracked && donePhase)) return null
        if ((ev.phase == BoardingLogic.PHASE_PROMPT || ev.phase == BoardingLogic.PHASE_MISS_PROMPT) &&
            nowMs >= ev.expiresAt
        ) {
            return ev.copy(phase = BoardingLogic.phaseAfterExpiry(ev.phase))
        }
        return ev
    }

    /** 60 秒詢問過期未答 → 推定趕上（持久化 + 收 alarm + 重畫）。 */
    fun expireIfDue(context: Context, nowMs: Long): Boolean {
        val ev = WidgetStore.getBoardingEvent(context) ?: return false
        if (ev.phase != BoardingLogic.PHASE_PROMPT && ev.phase != BoardingLogic.PHASE_MISS_PROMPT) return false
        if (nowMs < ev.expiresAt) return false
        Log.i(TAG, "expireIfDue event=${ev.id} phase=${ev.phase} lateMs=${nowMs - ev.expiresAt}")
        markTrackingStage(context, ev.id, TrackingSession.STAGE_ON_BOARD, nowMs)
        saveAndRender(context, ev.copy(phase = BoardingLogic.PHASE_BOARDED_PRESUMED), cancelAlarm = true)
        return true
    }

    /** 官方 ETA 更新後呼叫：判斷係咪有班次剛到站，要唔要開 60 秒詢問。 */
    fun maybeTrigger(context: Context, snap: CommuteSnapshot?, eta: CommuteEta?, nowMs: Long): Boolean {
        expireIfDue(context, nowMs)
        if (snap == null || eta == null || eta.failed || eta.etasAt.isEmpty()) return false
        // 只信 2 分鐘內嘅官方 ETA 更新；網絡故障時保留嘅舊 ETA 唔可以用嚟開 60 秒詢問
        if (eta.updatedAt <= 0L || nowMs - eta.updatedAt > 2 * 60_000L) return false
        if (!WidgetStore.anyWidgetShowsCommute(context)) return false
        // 只有返工／返學（出門）時段先問；時鐘狀態（上班中／下班／休息）唔打擾
        if (!isOutboundWindow(snap, nowMs)) return false
        val (_, nowMin) = CommuteLogic.hkNow(nowMs)
        val deadlineAbs = BoardingLogic.deadlineAbs(snap.deadline, nowMin) ?: return false
        val ride = snap.rideMin ?: return false
        if (ride <= 0) return false
        val post = snap.postWalkMin ?: if (snap.hasDest) null else 0
        if (post == null || post < 0) return false
        val sig = sigOf(snap)
        val day = CommuteLogic.hkDateKey(nowMs)
        val stored = WidgetStore.getBoardingEvent(context)
        val prev = if (stored != null && stored.sig == sig && stored.dayKey == day) stored else null
        val deadlineAt = BoardingLogic.deadlineAtMs(deadlineAbs, nowMs)
        val tripAt = BoardingLogic.shouldPrompt(prev, day, sig, eta.etasAt, nowMs, deadlineAbs, nowMin, ride, post, deadlineAt)
            ?: return false

        val isMtr = snap.firstKind == "mtr"
        val co = if (isMtr) "MTR" else snap.co.trim().uppercase()
        val routeNo = if (isMtr) snap.firstLine else snap.routeNo
        var routeDest = snap.routeDest.trim()
        if (isMtr && routeDest.isBlank()) {
            routeDest = snap.firstDests.firstOrNull().orEmpty().let { if (it.isBlank()) "" else "往 $it" }
        }
        if (routeNo.isBlank() || snap.boardName.isBlank() && snap.firstStation.isBlank()) return false
        val boardName = snap.boardName.ifBlank { snap.firstStation }
        val ev = BoardingEvent(
            id = nowMs,
            sig = sig,
            dayKey = day,
            phase = BoardingLogic.PHASE_PROMPT,
            tripAt = tripAt,
            scheduled = eta.isScheduled(tripAt),
            promptedAt = nowMs,
            expiresAt = nowMs + BoardingLogic.PROMPT_WINDOW_MS,
            deadlineAbs = deadlineAbs,
            deadlineAt = deadlineAt,
            co = co,
            routeNo = routeNo,
            bound = snap.bound,
            routeDest = routeDest,
            boardStopName = boardName,
            boardStopId = snap.boardStopId,
            alightStopName = snap.alightName,
            alightStopId = snap.alightStop,
            alightLat = snap.alightLa,
            alightLon = snap.alightLo,
            firstKind = snap.firstKind,
            firstLine = snap.firstLine,
            firstStation = snap.firstStation,
            firstDests = snap.firstDests,
            routeId = snap.routeId,
            routeSeq = snap.routeSeq,
            destEn = snap.destEn,
            destName = snap.destName,
            walkMin = snap.walkMin ?: 0,
            bufferMin = snap.bufferMin,
            rideMin = ride,
            postWalkMin = post,
            originLat = snap.boardLa,
            originLon = snap.boardLo,
            destLat = snap.destLa,
            destLon = snap.destLo
        )
        WidgetStore.saveBoardingEvent(context, ev)
        scheduleExpiry(context, ev.expiresAt, ev.id)
        BoardingNotifier.cancel(context)
        WidgetRenderer.renderAll(context)
        return true
    }

    /**
     * v2.12.20：出門教練首次顯示「趕不上」時，開 60 秒詢問「需唔需要幫你尋找下一班嗎？」。
     * 只讀新鮮官方 ETA（≤2 分鐘）＋對齊 CommuteLogic.decide 嘅 miss 判斷；任何進行中事件都唔打斷。
     */
    fun maybeTriggerMiss(context: Context, snap: CommuteSnapshot?, eta: CommuteEta?, nowMs: Long): Boolean {
        expireIfDue(context, nowMs)
        if (snap == null || eta == null || eta.failed || eta.etasAt.isEmpty()) return false
        if (eta.updatedAt <= 0L || nowMs - eta.updatedAt > 2 * 60_000L) return false
        if (!WidgetStore.anyWidgetShowsCommute(context)) return false
        if (!isOutboundWindow(snap, nowMs)) return false
        val (_, nowMin) = CommuteLogic.hkNow(nowMs)
        val deadlineAbs = BoardingLogic.deadlineAbs(snap.deadline, nowMin) ?: return false
        val ride = snap.rideMin ?: return false
        if (ride <= 0) return false
        val post = snap.postWalkMin ?: if (snap.hasDest) null else 0
        if (post == null || post < 0) return false
        val walk = snap.walkMin ?: return false
        if (walk < 0) return false
        val deadlineAt = BoardingLogic.deadlineAtMs(deadlineAbs, nowMs)
        val miss = BoardingLogic.detectMiss(
            eta.etasAt, nowMs, walk, snap.bufferMin, ride, post, deadlineAt
        ) ?: return false
        val sig = sigOf(snap)
        val day = CommuteLogic.hkDateKey(nowMs)
        val stored = WidgetStore.getBoardingEvent(context)
        val prev = if (stored != null && stored.sig == sig && stored.dayKey == day) stored else null
        if (!BoardingLogic.shouldPromptMiss(prev, day, sig, miss.anchorAt)) return false

        val isMtr = snap.firstKind == "mtr"
        val co = if (isMtr) "MTR" else snap.co.trim().uppercase()
        val routeNo = if (isMtr) snap.firstLine else snap.routeNo
        var routeDest = snap.routeDest.trim()
        if (isMtr && routeDest.isBlank()) {
            routeDest = snap.firstDests.firstOrNull().orEmpty().let { if (it.isBlank()) "" else "往 $it" }
        }
        if (routeNo.isBlank() || snap.boardName.isBlank() && snap.firstStation.isBlank()) return false
        val boardName = snap.boardName.ifBlank { snap.firstStation }
        val ev = BoardingEvent(
            id = nowMs,
            sig = sig,
            dayKey = day,
            phase = BoardingLogic.PHASE_MISS_PROMPT,
            flow = BoardingLogic.FLOW_MISS,
            tripAt = miss.anchorAt,
            scheduled = eta.isScheduled(miss.anchorAt),
            promptedAt = nowMs,
            expiresAt = nowMs + BoardingLogic.PROMPT_WINDOW_MS,
            deadlineAbs = deadlineAbs,
            deadlineAt = deadlineAt,
            co = co,
            routeNo = routeNo,
            bound = snap.bound,
            routeDest = routeDest,
            boardStopName = boardName,
            boardStopId = snap.boardStopId,
            alightStopName = snap.alightName,
            alightStopId = snap.alightStop,
            alightLat = snap.alightLa,
            alightLon = snap.alightLo,
            firstKind = snap.firstKind,
            firstLine = snap.firstLine,
            firstStation = snap.firstStation,
            firstDests = snap.firstDests,
            routeId = snap.routeId,
            routeSeq = snap.routeSeq,
            destEn = snap.destEn,
            destName = snap.destName,
            walkMin = walk,
            bufferMin = snap.bufferMin,
            rideMin = ride,
            postWalkMin = post,
            originLat = snap.boardLa,
            originLon = snap.boardLo,
            destLat = snap.destLa,
            destLon = snap.destLo,
            reason = miss.reason
        )
        WidgetStore.saveBoardingEvent(context, ev)
        scheduleExpiry(context, ev.expiresAt, ev.id)
        BoardingNotifier.cancel(context)
        WidgetRenderer.renderAll(context)
        return true
    }

    fun onYes(context: Context, eventId: Long) {
        val ev = current(context, eventId) ?: return
        val now = System.currentTimeMillis()
        if (ev.phase == BoardingLogic.PHASE_MISS_PROMPT) {
            // 用家明確按「需要」：就算過咗 60 秒都係手動開始搜尋，唔算自動超時。
            startMissSearch(context, ev)
            return
        }
        if (ev.phase != BoardingLogic.PHASE_PROMPT) return
        // 用家明確按「是」永遠當確認上車；只有 onTimeout() 先會寫入 BOARDED_PRESUMED。
        val next = ev.copy(phase = BoardingLogic.PHASE_BOARDED_CONFIRMED)
        markTrackingStage(context, ev.id, TrackingSession.STAGE_ON_BOARD, now)
        saveAndRender(context, next, cancelAlarm = true)
    }

    fun onNo(context: Context, eventId: Long) {
        val ev = current(context, eventId) ?: return
        val now = System.currentTimeMillis()
        if (ev.phase == BoardingLogic.PHASE_MISS_PROMPT) {
            // 用家明確按「不用」：即使已過 60 秒都照佢意願婉拒，唔好偷偷自動搜尋。
            BoardingNotifier.cancel(context)
            saveAndRender(
                context,
                ev.copy(phase = BoardingLogic.PHASE_DISMISSED, result = null, secondary = null, reason = "miss_declined"),
                cancelAlarm = true
            )
            return
        }
        if (ev.phase != BoardingLogic.PHASE_PROMPT) return
        if (WidgetStore.getTracking(context)?.id == ev.id) {
            WidgetStore.saveTracking(context, null)
        }
        val searching = ev.copy(phase = BoardingLogic.PHASE_SEARCHING, reason = "")
        saveAndRender(context, searching, cancelAlarm = true)
        BoardingSearchWorker.enqueue(context, ev.id)
    }

    fun onTimeout(context: Context, eventId: Long) {
        val ev = current(context, eventId) ?: return
        if (ev.phase != BoardingLogic.PHASE_PROMPT && ev.phase != BoardingLogic.PHASE_MISS_PROMPT) return
        val now = System.currentTimeMillis()
        Log.i(TAG, "onTimeout event=${ev.id} phase=${ev.phase} lateMs=${now - ev.expiresAt}")
        markTrackingStage(context, ev.id, TrackingSession.STAGE_ON_BOARD, now)
        saveAndRender(context, ev.copy(phase = BoardingLogic.PHASE_BOARDED_PRESUMED), cancelAlarm = true)
    }

    fun onDismiss(context: Context, eventId: Long) {
        val ev = current(context, eventId) ?: return
        val now = System.currentTimeMillis()
        if (ev.phase == BoardingLogic.PHASE_MISS_PROMPT) {
            // 關閉／略過：過咗時都係用家明確婉拒，唔好當成自動搜尋。
            BoardingNotifier.cancel(context)
            saveAndRender(
                context,
                ev.copy(phase = BoardingLogic.PHASE_DISMISSED, result = null, secondary = null, reason = "miss_declined"),
                cancelAlarm = true
            )
            return
        }
        // 過期提示嘅「關閉」只代表略過，唔可以變成「已確認趕上」。
        BoardingNotifier.cancel(context)
        if (WidgetStore.getTracking(context)?.id == ev.id) WidgetStore.saveTracking(context, null)
        saveAndRender(context, ev.copy(phase = BoardingLogic.PHASE_DISMISSED, result = ev.result, secondary = null, reason = ""), cancelAlarm = true)
    }

    /** 用戶按「需要」後轉入並行搜尋：保留 event id，交 BoardingSearchWorker 處理（60 秒 timeout 唔再自動搜尋）。 */
    private fun startMissSearch(context: Context, ev: BoardingEvent) {
        val latest = WidgetStore.getBoardingEvent(context) ?: return
        if (latest.id != ev.id || latest.phase != BoardingLogic.PHASE_MISS_PROMPT) return
        val searching = latest.copy(
            phase = BoardingLogic.PHASE_MISS_SEARCHING,
            secondary = null,
            reason = ""
        )
        saveAndRender(context, searching, cancelAlarm = true)
        BoardingSearchWorker.enqueue(context, ev.id)
    }

    fun onTrack(context: Context, eventId: Long) {
        val ev = current(context, eventId) ?: return
        if (ev.phase != BoardingLogic.PHASE_SAME_NEXT && ev.phase != BoardingLogic.PHASE_ALT_FOUND &&
            ev.phase != BoardingLogic.PHASE_MISS_RESULT
        ) return
        val trip = ev.result ?: return
        if (trip.etaAt <= 0L) return
        BoardingNotifier.cancel(context)
        val now = System.currentTimeMillis()
        val tracking = ev.copy(
            phase = BoardingLogic.PHASE_TRACKING,
            tripAt = trip.etaAt,
            promptedAt = now,
            result = trip,
            secondary = null,
            reason = ""
        )
        saveTrackingSession(context, tracking, trip, now)
        saveAndRender(context, tracking, cancelAlarm = true)
    }

    // ================= v2.12.21 追蹤詳情工作階段 =================

    private fun saveTrackingSession(context: Context, ev: BoardingEvent, trip: BoardingTrip, now: Long) {
        val session = TrackingSession(
            id = ev.id,
            stage = TrackingSession.STAGE_PRE_BOARD,
            trip = trip,
            destName = ev.destName,
            destLat = ev.destLat,
            destLon = ev.destLon,
            deadlineAt = ev.deadlineAt,
            startedAt = now,
            updatedAt = now,
            stageAt = now
        )
        WidgetStore.saveTracking(context, session)
    }

    private fun markTrackingStage(context: Context, eventId: Long, stage: String, now: Long) {
        val ts = WidgetStore.getTracking(context) ?: return
        if (ts.id != eventId) return
        if (ts.stage == stage) return
        WidgetStore.saveTracking(context, ts.copy(stage = stage, stageAt = now, updatedAt = now))
    }

    /** 詳情頁確認上車／下車／到達；只改工作階段，唔會改動任何官方 ETA 時間。 */
    fun setTrackingStage(context: Context, stage: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val ts = WidgetStore.getTracking(context) ?: return false
        val next = TrackingSession.normalizeStage(stage)
        WidgetStore.saveTracking(context, ts.copy(stage = next, stageAt = nowMs, updatedAt = nowMs))
        WidgetRenderer.renderAll(context)
        return true
    }

    /**
     * 詳情頁回報 GPS 定位（用定位自身 fix 時間，唔係收到 callback 嘅現在時間）。
     * 超過 15 分鐘或嚟自未來嘅 fix 直接拒絕；accuracy 一齊保存，俾小工具判斷「地圖已定位」可唔可信。
     */
    fun updateTrackingLocation(
        context: Context,
        lat: Double,
        lon: Double,
        fixAtMs: Long = System.currentTimeMillis(),
        accMeters: Double = 0.0
    ): Boolean {
        if (lat.isNaN() || lon.isNaN() || lat !in 22.12..22.58 || lon !in 113.80..114.45) return false
        val now = System.currentTimeMillis()
        if (fixAtMs <= 0L || fixAtMs > now + 5 * 60_000L || now - fixAtMs > 15 * 60_000L) return false
        val acc = if (accMeters.isFinite() && accMeters >= 0.0) accMeters else 0.0
        val ts = WidgetStore.getTracking(context) ?: return false
        val oldFresh = ts.locatedAt > 0L && now - ts.locatedAt in 0..180_000L &&
            (ts.locatedAcc <= 0.0 || ts.locatedAcc <= 200.0)
        val newFresh = now - fixAtMs in 0..180_000L && (acc <= 0.0 || acc <= 200.0)
        val statusChanged = oldFresh != newFresh
        val movedEnough = ts.locatedAt <= 0L || kotlin.math.abs(fixAtMs - ts.locatedAt) >= 45_000L ||
            kotlin.math.abs(acc - ts.locatedAcc) >= 50.0
        WidgetStore.saveTracking(context, ts.copy(
            locatedAt = fixAtMs, locatedLat = lat, locatedLon = lon,
            locatedAcc = acc, updatedAt = ts.updatedAt
        ))
        if (statusChanged || movedEnough) WidgetRenderer.renderAll(context)
        return true
    }

    /** 詳情頁「完成／結束追蹤」：清走追蹤工作階段，並將仍然對應嘅小工具事件收尾。 */
    fun finishTracking(context: Context): Boolean {
        val ts = WidgetStore.getTracking(context)
        if (ts != null) WidgetStore.saveTracking(context, null)
        val ev = WidgetStore.getBoardingEvent(context)
        val sameEvent = ts != null && ev != null && ev.id == ts.id
        val donePhase = ev != null && (ev.phase == BoardingLogic.PHASE_BOARDED_CONFIRMED ||
            ev.phase == BoardingLogic.PHASE_BOARDED_PRESUMED)
        if (sameEvent && ev != null && (BoardingLogic.isEntryPhase(ev.phase) || donePhase)) {
            BoardingNotifier.cancel(context)
            saveAndRender(context, ev.copy(phase = BoardingLogic.PHASE_DISMISSED, result = ev.result, secondary = null, reason = ""), cancelAlarm = true)
        } else {
            WidgetRenderer.renderAll(context)
        }
        return true
    }

    /**
     * 追蹤中嘅班次每分鐘用官方 ETA 更新；一到站就轉 PROMPT 再問「上到車未？」。
     * 官方失敗／冇班次就保留上次官方結果，唔會自製時間。
     */
    fun refreshTracking(context: Context, nowMs: Long): Boolean {
        // v2.12.41（P3-4）：所有小工具都關咗「顯示出門教練」就唔好再每分鐘抓追蹤 ETA
        if (!WidgetStore.anyWidgetShowsCommute(context)) return false
        val ev = WidgetStore.getBoardingEvent(context) ?: return false
        if (ev.phase != BoardingLogic.PHASE_TRACKING) return false
        val snap = WidgetStore.getCommute(context)
        if (snap == null || ev.sig != sigOf(snap) || ev.dayKey != CommuteLogic.hkDateKey(nowMs)) return false
        val trip = ev.result ?: return false
        /* 已經喺詳情頁確認上車（ON_BOARD 或之後）：之後再查上車站 ETA 只會攞到下一班車，
           唔係用戶坐緊嗰班；所以凍結上車前最後一次官方 ETA，亦唔再彈「上到車未？」。 */
        val tsNow = WidgetStore.getTracking(context)?.takeIf { it.id == ev.id }
        if (tsNow != null && tsNow.stage != TrackingSession.STAGE_PRE_BOARD) return false
        val result = fetchTrackedResult(ev, trip) ?: return false
        val upcoming = result.arrivals.filter { it.at >= nowMs - 20_000L }.sortedBy { it.at }
        if (upcoming.isEmpty()) return false
        // 只追蹤用戶揀咗嗰班：官方清單可能仲留住啱啱到站／已過嘅上一班（同線下一班搜尋後尤其常見），
        // 一定要跳過早過追蹤班次超過 2 分鐘嘅 ETA，否則會將「上一班」當成追蹤班次再彈「上到車未？」。
        val pick = upcoming.firstOrNull { it.at >= trip.etaAt - 120_000L } ?: return false
        val t = pick.at
        val arrivalAt = t + trip.rideMin * 60_000L + trip.postWalkMin * 60_000L
        val slack = Math.floorDiv(ev.deadlineAt - arrivalAt, 60_000L).toInt()
        val updatedTrip = trip.copy(etaAt = t, arrivalAt = arrivalAt, slackMin = slack, scheduled = pick.scheduled)
        if (nowMs >= t - 10_000L && nowMs <= t + 75_000L) {
            val prompt = ev.copy(
                phase = BoardingLogic.PHASE_PROMPT,
                flow = BoardingLogic.FLOW_ARRIVAL,
                tripAt = t,
                scheduled = pick.scheduled,
                promptedAt = nowMs,
                expiresAt = nowMs + BoardingLogic.PROMPT_WINDOW_MS,
                result = updatedTrip,
                secondary = null,
                reason = ""
            )
            WidgetStore.saveBoardingEvent(context, prompt)
            scheduleExpiry(context, prompt.expiresAt, prompt.id)
            WidgetRenderer.renderAll(context)
            return true
        }
        WidgetStore.saveBoardingEvent(context, ev.copy(tripAt = t, result = updatedTrip, scheduled = pick.scheduled))
        return true
    }

    fun onBoot(context: Context) {
        val ev = WidgetStore.getBoardingEvent(context) ?: return
        val now = System.currentTimeMillis()
        if (ev.phase == BoardingLogic.PHASE_PROMPT || ev.phase == BoardingLogic.PHASE_MISS_PROMPT) {
            if (now >= ev.expiresAt) expireIfDue(context, now)
            else scheduleExpiry(context, ev.expiresAt, ev.id)
        }
    }

    fun cancelAll(context: Context) {
        cancelAlarm(context)
        BoardingNotifier.cancel(context)
    }

    /**
     * v2.12.43：設定改動／換日／非出門時段／關閉出門教練時，收起舊事件 alarm、追蹤狀態同通知欄殘留提示。
     * 只喺真正唔應該再有事件嗰陣先清；出門時段內同一設定嘅進行中事件唔受影響。
     */
    fun cancelStale(context: Context, snap: CommuteSnapshot?, nowMs: Long) {
        val ev = WidgetStore.getBoardingEvent(context)
        val activeWindow = WidgetStore.anyWidgetShowsCommute(context) && isOutboundWindow(snap, nowMs)
        if (ev == null) {
            if (!activeWindow) BoardingNotifier.cancel(context)
            return
        }
        val sigStale = snap == null || ev.sig != sigOf(snap)
        val dayStale = ev.dayKey != CommuteLogic.hkDateKey(nowMs)
        if (!activeWindow || sigStale || dayStale) {
            cancelAlarm(context)
            BoardingNotifier.cancel(context)
            WidgetStore.saveBoardingEvent(context, null)
            WidgetStore.saveTracking(context, null)
        }
    }

    /** 抓指定路線官方 ETA（保留備註／預定班次標記）；失敗回 null（唔用舊／假資料）。 */
    fun fetchTrackedResult(ev: BoardingEvent, trip: BoardingTrip): EtaClient.EtaResult? {
        return try {
            if (BoardingLogic.usesRailEta(ev.firstKind, trip.kind)) {
                EtaClient.fetchMtrResult(ev.firstLine, ev.firstStation, ev.firstDests, 6)
            } else {
                val fav = WidgetFavorite(
                    key = "boardingTrack",
                    routeKey = "${coKey(trip.co)}.${trip.routeNo}",
                    co = trip.co,
                    routeNo = trip.routeNo,
                    bound = trip.bound,
                    stopKey = "",
                    stopId = trip.boardStopId,
                    stopName = trip.boardStopName,
                    dest = trip.routeDest,
                    destEn = trip.destEn.ifBlank { ev.destEn },
                    routeId = trip.gmbRouteId.ifBlank { ev.routeId },
                    routeSeq = if (trip.gmbRouteSeq > 0) trip.gmbRouteSeq else ev.routeSeq,
                    href = "",
                    walkMin = null,
                    walkDist = null
                )
                EtaClient.fetchDetailed(fav, 6)
            }
        } catch (e: Exception) {
            Log.w(TAG, "tracked ETA fetch failed", e)
            null
        }
    }

    fun fetchTrackedEtas(ev: BoardingEvent, trip: BoardingTrip): List<Long>? =
        fetchTrackedResult(ev, trip)?.arrivals?.map { it.at }

    fun fetchEventResult(ev: BoardingEvent): EtaClient.EtaResult? {
        // 如果事件由「追蹤附近站替代」返到詢問／再按「不是」，ev.result 才係用戶實際追蹤嗰班嘅路線；
        // 必須照 ev.result 抓官方 ETA，唔可以退返原本出門教練路線（否則會搵錯線）。
        val trip = ev.result
        val co = trip?.co?.trim()?.uppercase()?.takeIf { it.isNotBlank() } ?: ev.co.trim().uppercase()
        val routeNo = trip?.routeNo?.takeIf { it.isNotBlank() } ?: ev.routeNo
        return try {
            // MTR Bus also has co == "MTR"; only a heavy-rail event may use fetchMtrList.
            if (BoardingLogic.usesRailEta(ev.firstKind, trip?.kind)) {
                EtaClient.fetchMtrResult(ev.firstLine, ev.firstStation, ev.firstDests, 6)
            } else {
                val fav = WidgetFavorite(
                    key = "boardingOriginal",
                    routeKey = "${coKey(co)}.$routeNo",
                    co = co,
                    routeNo = routeNo,
                    bound = trip?.bound ?: ev.bound,
                    stopKey = "",
                    stopId = trip?.boardStopId?.takeIf { it.isNotBlank() } ?: ev.boardStopId,
                    stopName = trip?.boardStopName?.takeIf { it.isNotBlank() } ?: ev.boardStopName,
                    dest = trip?.routeDest?.takeIf { it.isNotBlank() } ?: ev.routeDest,
                    destEn = trip?.destEn?.takeIf { it.isNotBlank() } ?: ev.destEn,
                    routeId = trip?.gmbRouteId?.takeIf { it.isNotBlank() } ?: ev.routeId,
                    routeSeq = if ((trip?.gmbRouteSeq ?: 0) > 0) trip!!.gmbRouteSeq else ev.routeSeq,
                    href = "",
                    walkMin = null,
                    walkDist = null
                )
                EtaClient.fetchDetailed(fav, 6)
            }
        } catch (e: Exception) {
            Log.w(TAG, "original route ETA fetch failed", e)
            null
        }
    }

    fun fetchEventEtas(ev: BoardingEvent): List<Long>? =
        fetchEventResult(ev)?.arrivals?.map { it.at }

    private fun coKey(co: String): String = when (co.trim().uppercase()) {
        "LWB" -> "KMB" // 龍運 routeKey 喺網頁 DB 屬 KMB 系列；EtaClient 用 co 分流，routeKey 只作 cache key
        else -> co.trim().uppercase()
    }

    private fun current(context: Context, id: Long): BoardingEvent? {
        val ev = WidgetStore.getBoardingEvent(context) ?: return null
        if (id != 0L && ev.id != id) return null
        return ev
    }

    private fun saveAndRender(context: Context, ev: BoardingEvent, cancelAlarm: Boolean) {
        WidgetStore.saveBoardingEvent(context, ev)
        if (cancelAlarm) cancelAlarm(context)
        WidgetRenderer.renderAll(context)
    }

    fun scheduleExpiry(context: Context, atMs: Long, eventId: Long) {
        val app = context.applicationContext
        val delay = BoardingLogic.expiryDelayMs(atMs, System.currentTimeMillis())
        val triggerElapsed = SystemClock.elapsedRealtime() + delay
        var exact = false
        try {
            val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            if (am != null) {
                val pi = expiryIntent(app, eventId)
                val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !canExact) {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pi)
                    exact = true
                }
            }
        } catch (e: SecurityException) {
            try {
                val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                am?.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerElapsed,
                    expiryIntent(app, eventId)
                )
            } catch (_: Exception) { }
        } catch (e: Exception) {
            Log.w(TAG, "schedule boarding expiry failed event=$eventId", e)
        }
        Log.i(TAG, "scheduleExpiry event=$eventId delayMs=$delay exactAlarm=$exact")
        scheduleInProcessExpiry(app, delay, eventId)
        scheduleWorkExpiry(app, delay, eventId)
    }

    fun cancelAlarm(context: Context) {
        cancelInProcessExpiry(context)
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            am.cancel(expiryIntent(context, 0L))
        } catch (e: Exception) { }
    }

    /**
     * 進程內準時到期：Handler 負責螢幕亮住時嘅即時流轉；
     * AlarmManager.OnAlarmListener 由系統 monotonic clock 觸發，唔受 Doze/牆鐘跳變影響，
     * 而且官方文件明確唔需要 SCHEDULE_EXACT_ALARM 權限。
     */
    private fun scheduleInProcessExpiry(context: Context, delayMs: Long, eventId: Long) {
        val app = context.applicationContext
        cancelInProcessExpiry(app)
        val waitMs = delayMs.coerceAtLeast(0L)
        val runnable = Runnable { handleExpiryTimer(app, eventId) }
        expiryRunnable = runnable
        expiryHandler.postDelayed(runnable, waitMs + 40L)
        try {
            val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val listener = AlarmManager.OnAlarmListener { handleExpiryTimer(app, eventId) }
            expiryListener = listener
            am?.setExact(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + waitMs,
                EXPIRY_LISTENER_TAG,
                listener,
                expiryHandler
            )
        } catch (e: Exception) {
            Log.w(TAG, "in-process expiry timer failed event=$eventId", e)
        }
    }

    private fun cancelInProcessExpiry(context: Context) {
        expiryRunnable?.let { expiryHandler.removeCallbacks(it) }
        expiryRunnable = null
        expiryListener?.let { listener ->
            try {
                (context.applicationContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)
                    ?.cancel(listener)
            } catch (_: Exception) { }
        }
        expiryListener = null
    }

    private fun handleExpiryTimer(context: Context, eventId: Long) {
        val ev = WidgetStore.getBoardingEvent(context) ?: return
        if (eventId != 0L && ev.id != eventId) return
        if (ev.phase != BoardingLogic.PHASE_PROMPT && ev.phase != BoardingLogic.PHASE_MISS_PROMPT) return
        val now = System.currentTimeMillis()
        if (now < ev.expiresAt) {
            // 時鐘輕微偏差／提早醒來：按剩餘時間再排，唔可以提早切態。
            scheduleInProcessExpiry(context, ev.expiresAt - now, ev.id)
            return
        }
        expireIfDue(context, now)
    }

    /** WorkManager 低優先兜底：即使 alarm 被 OEM 攔截或進程被殺，都喺稍後嘗試流轉一次。 */
    private fun scheduleWorkExpiry(context: Context, delayMs: Long, eventId: Long) {
        try {
            val data = Data.Builder().putLong(EXTRA_EVENT_ID, eventId).build()
            val req = OneTimeWorkRequestBuilder<BoardingExpiryWorker>()
                .setInputData(data)
                .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(WORK_EXPIRY, ExistingWorkPolicy.REPLACE, req)
        } catch (e: Exception) {
            Log.w(TAG, "schedule work expiry failed event=$eventId", e)
        }
    }

    private fun expiryIntent(context: Context, eventId: Long): PendingIntent {
        val i = Intent(context, BoardingActionReceiver::class.java).apply {
            action = ACTION_TIMEOUT
            putExtra(EXTRA_EVENT_ID, eventId)
        }
        return PendingIntent.getBroadcast(
            context, REQ_EXPIRY, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
