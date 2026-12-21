package com.hkbuseta.widget

/**
 * Pure selection rules for the fallback destination ETA of a locked ride.
 * Only real-time official arrivals are used; scheduled/estimated rows are ignored.
 */
internal object RideEtaLogic {
    data class Hint(val etaAt: Long?, val source: String = "")

    fun pickEta(
        rows: List<EtaClient.OfficialEtaRow>?,
        route: String,
        bound: String,
        co: String,
        now: Long
    ): Hint {
        if (rows.isNullOrEmpty()) return Hint(null)
        val c = co.trim().uppercase()
        if (c == "GMB") return Hint(null) // GMB batch rows only carry numeric direction; do not guess
        val rn = route.trim()
        val b = bound.trim().uppercase()
        var best: Long? = null
        for (row in rows) {
            if (!row.route.trim().equals(rn, ignoreCase = true)) continue
            if (c != "NLB" && c != "MTR" && row.dir.isNotBlank() && b.isNotBlank() && row.dir.trim().uppercase() != b) continue
            for (t in row.etas) {
                if (t in row.nonRealtime) continue
                if (t < now - 30_000L) continue
                if (best == null || t < best) best = t
            }
        }
        return Hint(best, if (best != null) "eta" else "")
    }
}
