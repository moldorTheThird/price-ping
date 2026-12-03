package com.dealhunter.app.engine

/**
 * What Price Ping keeps and what its cleaner throws away. Pure: no Android, tested in the desktop lab.
 *
 * Retention first, size second. The cleaner removes data that has stopped being useful - deals gone from the stores, paused
 * alerts' old deals, price history of listings that no longer exist, old Discover posts and review checks, left-overs of deleted
 * alerts - and thins old price history (recent readings kept as they are, older ones reduced to each day's, then each week's,
 * low and high). Nothing an enabled alert is showing is ever removed to save space: limits are per alert, so 3 alerts and
 * 60 alerts are treated the same way. The size limit (Auto by default: it grows with the number of alerts) only decides how
 * quickly OLD data goes when the phone's space is getting used.
 */
object StoragePolicy {
    /** Auto: the limit grows with the number of alerts. */
    const val AUTO = 0
    val LIMITS_MB = listOf(AUTO, 100, 250, 500)

    /** The limit in MB for a setting. Auto = 60 MB + 10 MB per alert (60-500 MB). Older 25/50 MB settings count as Auto. */
    fun limitMb(setting: Int, alerts: Int): Int = if (setting >= 100) setting else (60 + 10 * alerts.coerceAtLeast(0)).coerceIn(60, 500)

    data class Caps(
        val limitMb: Int,
        val pointsPerItemMax: Int,    // readings for one listing (after thinning this is rarely reached)
        val priceDays: Int,           // readings older than this are deleted
        val listingsPerAlert: Int,    // deals kept per alert (the ones showing are always kept first)
        val inactiveDays: Int,        // deals no store has shown for this long are deleted
        val pausedDays: Int,          // deals of a paused (disabled) alert not seen for this long are deleted
        val orphanHistoryDays: Int,   // price history of listings that no longer exist is kept this long
        val dismissalsPerAlert: Int,  // "dismissed for good" remembered per alert (newest kept)
        val discoverMax: Int,         // Discover picks that are not saved
        val discoverSavedMax: Int,
        val discoverDays: Int,        // unsaved picks not seen in the feeds for this long are deleted
        val hiddenDays: Int,          // "not interested" is remembered this long
        val reviewsMax: Int,          // saved review checks
        val reviewDays: Int,          // older checks are deleted unless their deal is still showing
        val orphanReviewDays: Int,    // checks of deals that are gone are kept this long
        val cacheBytes: Long,         // app cache folder (web view / HTTP caches)
        val devFilesBytes: Long,      // developer captures (snapshots, lab)
    )

    /** [perAlert] = deals each alert shows (Settings > Deals kept per alert). */
    fun caps(limitMb: Int, perAlert: Int = 50): Caps = Caps(
        limitMb = limitMb,
        pointsPerItemMax = 400, priceDays = 400,   // a year and a bit: last year's sale prices are still there when the sale comes round again
        listingsPerAlert = maxOf(300, perAlert * 3), inactiveDays = 30, pausedDays = 30, orphanHistoryDays = 30,
        dismissalsPerAlert = 1_500,
        discoverMax = 400, discoverSavedMax = 200, discoverDays = 4, hiddenDays = 60,
        reviewsMax = 300, reviewDays = 90, orphanReviewDays = 7,
        cacheBytes = (limitMb * 0.12 * 1_048_576).toLong().coerceIn(20L * 1_048_576, 60L * 1_048_576), devFilesBytes = 50L * 1_048_576,
    )

    /**
     * When the database is still near its limit after a normal clean-up: old data goes sooner. Still never touches what an
     * enabled alert shows (deals kept per alert stays above the number shown), the last 30 days of price history, saved picks,
     * alerts or settings.
     */
    fun squeeze(c: Caps, perAlert: Int = 50): Caps = c.copy(
        pointsPerItemMax = 200, priceDays = 180,
        listingsPerAlert = perAlert + 20, inactiveDays = 7, pausedDays = 7, orphanHistoryDays = 7,
        dismissalsPerAlert = 500, discoverMax = c.discoverMax / 2, discoverDays = 2, hiddenDays = 30,
        reviewsMax = c.reviewsMax / 2, reviewDays = 30, orphanReviewDays = 1,
    )

    data class P(val id: Long, val series: String, val ts: Long, val price: Double)

    private const val DAY = 86_400_000L

    /**
     * Price readings to delete so history stays useful but small. For each listing (series):
     *  - the last 30 days are kept as they are;
     *  - 30-90 days old: one day keeps only its lowest and highest reading;
     *  - older: one week keeps only its lowest and highest reading;
     *  - the newest reading of a series is never deleted, and if a series still has more than [perItemMax] readings the oldest go.
     */
    fun thin(points: List<P>, now: Long, perItemMax: Int): List<Long> {
        val drop = ArrayList<Long>()
        for ((_, pts) in points.groupBy { it.series }) {
            val s = pts.sortedBy { it.ts }
            val newest = s.last().id
            val keep = LinkedHashSet<Long>()
            val buckets = LinkedHashMap<Long, MutableList<P>>()
            for (p in s) {
                val age = now - p.ts
                when {
                    age <= 30 * DAY -> keep += p.id
                    age <= 90 * DAY -> buckets.getOrPut(p.ts / DAY) { ArrayList() } += p
                    else -> buckets.getOrPut(-1 - p.ts / (7 * DAY)) { ArrayList() } += p
                }
            }
            for (b in buckets.values) {
                keep += b.minWith(compareBy<P> { it.price }.thenBy { it.ts }).id
                keep += b.maxWith(compareBy<P> { it.price }.thenBy { it.ts }).id
            }
            keep += newest
            // still too many for one listing: oldest first (never the newest)
            val kept = s.filter { it.id in keep }
            if (kept.size > perItemMax) kept.take(kept.size - perItemMax).forEach { if (it.id != newest) keep -= it.id }
            s.forEach { if (it.id !in keep) drop += it.id }
        }
        return drop
    }

    data class FileInfo(val path: String, val bytes: Long, val modified: Long)

    /** Files to delete (oldest first) so a folder fits in [capBytes]. Files touched in the last [graceMs] are left alone (they may be in use). */
    fun trimFiles(files: List<FileInfo>, capBytes: Long, now: Long, graceMs: Long = 10 * 60_000L): List<String> {
        var total = files.sumOf { it.bytes }
        if (total <= capBytes) return emptyList()
        val out = ArrayList<String>()
        for (f in files.sortedBy { it.modified }) {
            if (total <= capBytes) break
            if (now - f.modified < graceMs) continue
            out += f.path; total -= f.bytes
        }
        return out
    }

    /** "3.4 MB" style sizes for the storage screen. */
    fun size(bytes: Long): String = when {
        bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576.0)
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }
}
