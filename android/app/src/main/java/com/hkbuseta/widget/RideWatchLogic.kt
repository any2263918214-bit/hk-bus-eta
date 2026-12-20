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
}