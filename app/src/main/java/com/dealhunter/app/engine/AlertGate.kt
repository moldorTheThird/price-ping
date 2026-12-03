package com.dealhunter.app.engine

/**
 * Whether a deal deserves a push notification. The score decides how good a deal looks; this decides whether it really is one and
 * whether the user already heard about it:
 *  - evidence: it must be clearly below what the same product costs elsewhere (or a real new low / a real store discount), not just score well;
 *  - repeats: the same listing speaks again only after a real further drop, and the same product at another store is not announced twice.
 * Pure (no Android) so the desktop lab tests it.
 */
object AlertGate {
    /** How far below the typical price a deal must be: Strict 20%, Balanced 14%, Eager 8%. */
    fun minDiscount(sensitivity: Int): Double = 0.20 - 0.12 * sensitivity.coerceIn(0, 100) / 100.0

    /**
     * The reasons this deal is a real one (empty = nothing justifies a notification). [history] is this listing's own earlier landed prices,
     * oldest first. Evidence comes from price comparisons, never from the score alone.
     */
    fun evidence(e: Evaluated, history: List<Double>, sensitivity: Int): List<String> {
        val reasons = ArrayList<String>()
        val need = minDiscount(sensitivity)
        val ref = e.reference
        val disc = if (ref != null && ref > 0) (ref - e.eff) / ref else null
        if (disc != null && e.refConfidence >= 0.5 && e.refN >= 3 && disc >= need)
            reasons += "%.0f%% below the typical price".format(disc * 100)
        // the store's own struck-through price counts only from a first-party store, only when large, and never when the app judged it inflated
        val claimed = e.raw.listPrice?.takeIf { it > e.raw.price }?.let { (it - e.raw.price) / it }
        val inflated = e.flags.any { it.startsWith("List price looks inflated") }
        if (claimed != null && !inflated && e.cand.reliability >= 0.8 && e.raw.marketplace != true && claimed >= maxOf(0.25, need * 1.8) && (disc == null || disc >= 0))
            reasons += "%.0f%% off the store's list price".format(claimed * 100)
        if (history.size >= 5) {
            val med = Comparables.median(history)
            if (e.landed <= history.min() * 1.005 && e.landed <= med * 0.95) reasons += "lowest price seen for this listing"
        }
        if (history.isNotEmpty()) {
            val last = history.last()
            if (last > 0 && (last - e.landed) / last >= 0.10 && last - e.landed >= 3.0 && (disc == null || disc >= 0)) reasons += "dropped %.0f%% since the last check".format((last - e.landed) / last * 100)
        }
        if ("lowest-30d" in e.raw.badges && (disc == null || disc >= 0)) reasons += "the store shows its lowest price in 30 days"
        return reasons
    }

    /** The same listing may speak again only after a further drop of 10% (and $3), and not within 24 hours of the last notification. */
    fun repeatOk(lastNotifiedPrice: Double?, lastNotifiedAt: Long, landed: Double, now: Long): Boolean =
        lastNotifiedPrice == null || (landed <= lastNotifiedPrice * 0.90 && lastNotifiedPrice - landed >= 3.0 && now - lastNotifiedAt >= 24L * 3_600_000L)

    data class Recent(val title: String, val landed: Double, val at: Long)

    /** The same product at another listing or store was announced in the last 3 days at the same price or better: it is not news. */
    fun covered(title: String, landed: Double, recent: List<Recent>, now: Long): Boolean =
        recent.any { now - it.at <= 3L * 86_400_000L && it.landed <= landed * 1.03 && Comparables.sameProduct(title, it.title) }
}
