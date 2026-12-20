package com.hkbuseta.widget

/**
 * Pure bookkeeping helpers for RideWatchService's in-memory alert markers.
 * Kept outside Android classes so the key format and pruning rules are JVM-testable.
 */
internal object RideWatchLogic {
    /**
     * Remove alert markers for rides that are no longer active.
     *
     * The synthetic ride key sent by the WebView is "<routeKey>|<bound>" (for example
     * "KMB.31|O"), while fired markers are keyed by that same full key. Compare the
     * whole key; comparing only the part before '|' would never match and would wipe
     * every marker on each 5-second tick, causing repeated alerts in the background.
     */
    fun pruneFired(fired: MutableMap<String, Int>, activeKeys: Set<String>) {
        fired.keys.removeAll { it !in activeKeys }
    }

    fun pruneStartedAt(startedAt: MutableMap<String, Long>, activeKeys: Set<String>) {
        startedAt.keys.removeAll { it !in activeKeys }
    }

    fun pruneDestSeen(destSeen: MutableMap<String, Int>, activeKeys: Set<String>) {
        destSeen.keys.removeAll { it !in activeKeys }
    }

    /**
     * Reconcile a ride received from the WebView with persisted native markers.
     *
     * The ride key is "<routeKey>|<bound>", so re-setting a reminder to a different
     * destination on the same route+direction reuses the same key. In that case
     * the WebView sends a new startsAt / destIdx and old alert levels must be reset;
     * otherwise "下一站下車" / "到達" would never fire again for the new destination.
     * startsAt is also persisted so a service restart does not reset the 3-hour TTL or
     * repeated-level protection.
     */
    fun reconcileRide(
        key: String,
        incomingStartAt: Long,
        incomingDestIdx: Int,
        now: Long,
        fired: MutableMap<String, Int>,
        startedAt: MutableMap<String, Long>,
        destSeen: MutableMap<String, Int>
    ): Long {
        val prevStart = startedAt[key]
        val prevDest = destSeen[key]
        val validIncoming = incomingStartAt in 1..(now + 5 * 60_000L)
        val start = if (validIncoming) incomingStartAt else (prevStart ?: now)
        val startChanged = prevStart != null && start != prevStart
        val destChanged = incomingDestIdx >= 0 && prevDest != null && incomingDestIdx != prevDest
        if (startChanged || destChanged) fired.remove(key)
        startedAt[key] = start
        if (incomingDestIdx >= 0) destSeen[key] = incomingDestIdx
        return start
    }
}