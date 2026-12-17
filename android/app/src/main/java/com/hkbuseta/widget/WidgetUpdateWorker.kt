package com.hkbuseta.widget

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class WidgetUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val ctx = applicationContext
        val favorites = WidgetStore.getFavorites(ctx)
        if (favorites.isEmpty()) {
            WidgetRenderer.renderAll(ctx)
            return Result.success()
        }

        val now = System.currentTimeMillis()
        val previous = WidgetStore.getSnapshots(ctx)
        val nativeAttempts = AtomicInteger(0)
        val nativeFailures = AtomicInteger(0)
        val executor = Executors.newFixedThreadPool(4)
        val out = ArrayList<WidgetDisplay>()
        try {
            val futures = favorites.map { fav ->
                executor.submit<WidgetDisplay> {
                    fetchDisplay(fav, previous[fav.key], now, nativeAttempts, nativeFailures)
                }
            }
            for (future in futures) {
                try {
                    out.add(future.get())
                } catch (e: Exception) {
                    // 單一收藏計算失敗唔影響其他收藏
                }
            }
        } finally {
            executor.shutdownNow()
        }

        if (out.isNotEmpty()) WidgetStore.saveSnapshots(ctx, out)
        WidgetRenderer.renderAll(ctx)

        return if (nativeAttempts.get() > 0 && nativeFailures.get() == nativeAttempts.get()) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    private fun fetchDisplay(
        fav: WidgetFavorite,
        prev: WidgetDisplay?,
        now: Long,
        nativeAttempts: AtomicInteger,
        nativeFailures: AtomicInteger
    ): WidgetDisplay {
        var eta1At: Long? = null
        var eta2At: Long? = null
        var eta1: Int? = null
        var eta2: Int? = null
        var gotNative = false
        var nativeFailed = false
        val supported = EtaClient.supports(fav.co) && fav.stopId.isNotBlank()

        if (supported) {
            nativeAttempts.incrementAndGet()
            val res = try {
                EtaClient.fetch(fav)
            } catch (e: Exception) {
                null
            }
            if (res != null) {
                gotNative = true
                eta1At = res.first
                eta2At = res.second
                eta1 = minsUntil(eta1At, now)
                eta2 = minsUntil(eta2At, now)
            } else {
                nativeFailed = true
                nativeFailures.incrementAndGet()
            }
        }

        val webFresh = fav.webEta != null && now - fav.webEtaAt <= 15 * 60_000L
        if (!gotNative) {
            if (webFresh) {
                // 少數接口暫時失敗時，用網頁同步過來 15 分鐘內嘅 ETA 做後備（轉成絕對時間）
                eta1 = fav.webEta
                eta1At = fav.webEtaAt + (fav.webEta ?: 0).toLong() * 60_000L
                eta2 = prev?.eta2
                eta2At = prev?.eta2At
                eta2 = if (eta2At != null) minsUntil(eta2At, now) else eta2
            } else if (prev != null && now - prev.updatedAt <= 10 * 60_000L &&
                (prev.eta1At != null || prev.eta1 != null)
            ) {
                // 短暫斷網／官方接口逾時：保留上次結果，倒數仍然會由 Renderer 按絕對時間繼續
                return prev
            }
        }

        val verdict = when {
            eta1 == null -> when {
                nativeFailed -> "error"
                !supported -> if (webFresh) "none" else "unsupported"
                else -> "none"
            }
            fav.walkMin == null -> "noloc"
            else -> verdictForMargin(eta1 - fav.walkMin)
        }
        val verdict2 = if (eta2 != null && fav.walkMin != null) {
            verdictForMargin(eta2 - fav.walkMin)
        } else {
            ""
        }

        return WidgetDisplay(
            key = fav.key,
            eta1 = eta1,
            eta2 = eta2,
            verdict = verdict,
            verdict2 = verdict2,
            updatedAt = now,
            eta1At = eta1At,
            eta2At = eta2At
        )
    }

    private fun minsUntil(at: Long?, now: Long): Int? {
        if (at == null) return null
        val m = ((at - now) / 60_000L).toInt()
        return if (m < 0) 0 else m
    }

    /** margin = 第一班到站分鐘 - 步行分鐘；同網頁版規則一致，預留 2 分鐘以上才算穩。 */
    private fun verdictForMargin(margin: Int): String = when {
        margin >= 2 -> "ok"
        margin >= 0 -> "tight"
        else -> "miss"
    }
}