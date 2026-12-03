package com.dealhunter.app.engine

import android.content.Context
import com.dealhunter.app.DealHunterApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Keeps Price Ping small. Watches how much the database, caches and files take, and cleans up by the rules in [StoragePolicy]:
 * runs once a day after a background check, straight away when the database grows past 80% of the user's storage limit,
 * and on demand from Settings > Storage. Nothing the user chose to keep (alerts, settings, saved picks, dismissals within
 * the cap) is removed; old price readings are thinned rather than dropped.
 */
object DataManager {
    data class Usage(
        val dbBytes: Long, val cacheBytes: Long, val filesBytes: Long, val devBytes: Long, val prefsBytes: Long,
        val webBytes: Long, val imageMemBytes: Long, val rows: Map<String, Int>, val limitMb: Int,
    ) {
        /** What counts against the storage limit (browser cookies / sign-ins are not trimmed and are shown separately). */
        val managed get() = dbBytes + cacheBytes + filesBytes + devBytes + prefsBytes
        val fraction get() = managed / (limitMb * 1_048_576.0)
    }

    data class Report(val at: Long, val rows: Int, val bytes: Long, val dbBefore: Long, val dbAfter: Long, val notes: List<String>)

    val running = MutableStateFlow(false)
    private val lock = Mutex()
    private const val DAY = 86_400_000L

    private fun sp(ctx: Context) = ctx.getSharedPreferences("data_manager", Context.MODE_PRIVATE)

    fun last(ctx: Context): Report? {
        val p = sp(ctx); val at = p.getLong("at", 0L)
        if (at == 0L) return null
        return Report(at, p.getInt("rows", 0), p.getLong("bytes", 0), p.getLong("before", 0), p.getLong("after", 0),
            p.getString("notes", "").orEmpty().split('\n').filter { it.isNotBlank() })
    }

    private fun dbFiles(ctx: Context): List<File> { val f = ctx.getDatabasePath("dealhunter.db"); return listOf(f, File(f.path + "-wal"), File(f.path + "-shm")) }
    fun dbBytes(ctx: Context) = dbFiles(ctx).sumOf { if (it.exists()) it.length() else 0L }
    private fun du(f: File?): Long = if (f == null || !f.exists()) 0 else if (f.isFile) f.length() else f.listFiles()?.sumOf { du(it) } ?: 0
    private fun walk(f: File?): List<File> = if (f == null || !f.exists()) emptyList() else if (f.isFile) listOf(f) else f.listFiles()?.flatMap { walk(it) } ?: emptyList()
    /**
     * Cache files that may be deleted while the app runs. The browser engine's cache bookkeeping (index, lock, log and
     * database files) is never touched - deleting it under a running browser breaks page loads; cached pages themselves are safe.
     */
    private val keepNames = setOf("index", "the-real-index", "LOCK", "LOG", "LOG.old", "CURRENT", "lockfile")
    private fun trimmable(f: File): Boolean = f.name !in keepNames && !f.name.startsWith("MANIFEST") && !f.name.endsWith(".db") &&
        !f.name.endsWith("-journal") && !f.name.endsWith("-wal") && !f.name.endsWith("-shm") && "/index-dir/" !in f.path.replace(File.separatorChar, '/')
    private fun devDirs(ctx: Context) = listOfNotNull(ctx.getExternalFilesDir(null)?.let { File(it, "snapshots") }, ctx.getExternalFilesDir(null)?.let { File(it, "lab") })

    suspend fun usage(app: DealHunterApp): Usage = withContext(Dispatchers.IO) {
        val db = app.db
        val data = app.filesDir.parentFile
        Usage(
            dbBytes = dbBytes(app),
            cacheBytes = du(app.cacheDir) + du(app.codeCacheDir),
            filesBytes = du(app.filesDir),
            devBytes = devDirs(app).sumOf { du(it) },
            prefsBytes = du(data?.let { File(it, "shared_prefs") }),
            webBytes = du(data?.let { File(it, "app_webview") }),
            imageMemBytes = com.dealhunter.app.ui.Images.memoryBytes(),
            rows = mapOf(
                "Price readings" to db.prices().count(), "Deals" to db.listings().count(), "Dismissed" to db.dismissals().count(),
                "Discover picks" to db.discover().count(), "Review checks" to db.reviews().count(), "Alerts" to db.alerts().getAll().size,
            ),
            limitMb = limitMb(app),
        )
    }

    /** The storage limit in MB right now (Auto grows with the number of alerts). */
    suspend fun limitMb(app: DealHunterApp): Int = StoragePolicy.limitMb(app.settings.current().storageLimitMb, app.db.alerts().getAll().size)
    suspend fun caps(app: DealHunterApp): StoragePolicy.Caps = StoragePolicy.caps(limitMb(app), app.settings.current().resultsPerAlert)

    /**
     * Called after checks. The daily cleaner (its own background job, see CleanupWorker) does the real work; this is the
     * safety net: a full clean-up when the cleaner hasn't run for 2 days or the database nears the limit, else a cache trim.
     */
    suspend fun maybeRun(app: DealHunterApp) {
        val limit = limitMb(app) * 1_048_576L
        val lastAt = last(app)?.at ?: 0L
        val over = dbBytes(app) > limit * 0.9
        if (over || System.currentTimeMillis() - lastAt > 2 * DAY) cleanup(app, vacuum = over)
        else trimCache(app)
    }

    /**
     * The hidden browser's web cache (store scripts and pages) can grow by tens of MB in a day of checks, so it is
     * trimmed back to its share of the limit after every check, not only in the daily clean-up. Cheap: one folder walk.
     */
    suspend fun trimCache(app: DealHunterApp): Long = withContext(Dispatchers.IO) {
        val cap = caps(app).cacheBytes
        val files = walk(app.cacheDir).filter { trimmable(it) }.map { StoragePolicy.FileInfo(it.path, it.length(), it.lastModified()) }
        var b = 0L
        StoragePolicy.trimFiles(files, cap, System.currentTimeMillis()).forEach { p -> val f = File(p); val len = f.length(); if (f.delete()) b += len }
        if (b > 0) android.util.Log.i("DataManager", "cache trimmed by ${b / 1024} KB")
        b
    }

    suspend fun cleanup(app: DealHunterApp, vacuum: Boolean = false): Report = lock.withLock {
        running.value = true
        try { withContext(Dispatchers.IO) { doCleanup(app, vacuum) } } finally { running.value = false }
    }

    private suspend fun doCleanup(app: DealHunterApp, forceVacuum: Boolean): Report {
        val now = System.currentTimeMillis()
        val s = app.settings.current()
        val db = app.db
        val limitMb = limitMb(app)
        val limit = limitMb * 1_048_576L
        val before = dbBytes(app)
        var caps = StoragePolicy.caps(limitMb, s.resultsPerAlert)
        val notes = ArrayList<String>()
        var rows = 0
        fun note(n: Int, what: String) { if (n > 0) { rows += n; notes += "$n $what" } }

        suspend fun pass() {
            // left behind by deleted alerts
            note(db.listings().deleteOrphans() + db.prices().deleteOrphans() + db.dismissals().deleteOrphans(), "rows from deleted alerts")
            // deals: gone from the stores for a while, paused alerts' old deals, then a per-alert cap (deals showing are kept first)
            var n = db.listings().deleteInactive(now - caps.inactiveDays * DAY) + db.listings().deletePaused(now - caps.pausedDays * DAY)
            db.alerts().getAll().forEach { n += db.listings().capAlert(it.id, caps.listingsPerAlert); note(db.dismissals().capAlert(it.id, caps.dismissalsPerAlert), "oldest dismissals") }
            note(n, "old deals")
            // price history: of listings that no longer exist, too old, then thinned and capped per listing
            n = db.prices().deleteOrphanSeries(now - caps.orphanHistoryDays * DAY)
            n += db.prices().prune(now - caps.priceDays * DAY).let { 0 }
            val old = db.prices().olderThan(now - 30 * DAY).map { StoragePolicy.P(it.id, "${it.alertId}|${it.itemKey}", it.ts, it.price) }
            StoragePolicy.thin(old, now, caps.pointsPerItemMax).chunked(500).forEach { n += db.prices().deleteIds(it) }
            for (series in db.prices().crowdedSeries(caps.pointsPerItemMax)) {
                val a = series.substringBefore('|').toLongOrNull() ?: continue
                val pts = db.prices().series(a, series.substringAfter('|')).map { StoragePolicy.P(it.id, series, it.ts, it.price) }
                StoragePolicy.thin(pts, now, caps.pointsPerItemMax).chunked(500).forEach { n += db.prices().deleteIds(it) }
            }
            note(n, "old price readings")
            // discover
            n = db.discover().deleteStale(now - caps.discoverDays * DAY) + db.discover().forgetHidden(now - caps.hiddenDays * DAY) +
                db.discover().capUnsaved(caps.discoverMax) + db.discover().capSaved(caps.discoverSavedMax)
            note(n, "old Discover picks")
            // review checks: old ones go unless their deal is still showing; newest kept up to the cap
            note(db.reviews().deleteOrphans(now - caps.orphanReviewDays * DAY) + db.reviews().deleteOld(now - caps.reviewDays * DAY) + db.reviews().cap(caps.reviewsMax), "old review checks")
            // purchases: watched ones are never touched; finished ones (window closed / claimed) are kept half a year for reference
            db.purchases().deleteFinished(now - 180 * DAY).let { if (it > 0) android.util.Log.i("Purchases", "cleaner removed $it finished purchase(s)"); note(it, "finished purchases") }
        }
        pass()
        // still near the limit after a normal pass: old data goes sooner (what alerts are showing is never touched)
        if (dbBytes(app) > limit * 0.9) { caps = StoragePolicy.squeeze(caps, s.resultsPerAlert); pass(); notes += "storage was near its limit: old data removed sooner" }

        // per-store counters of alerts that no longer exist
        val alive = db.alerts().getAll().map { it.id }.toSet()
        app.getSharedPreferences("store_yield", Context.MODE_PRIVATE).let { p ->
            val dead = p.all.keys.filter { k -> k.split('_').getOrNull(1)?.toLongOrNull()?.let { it !in alive } == true }
            if (dead.isNotEmpty()) { val e = p.edit(); dead.forEach { e.remove(it) }; e.apply() }
        }

        // files: app cache (web pages the hidden browser loaded, HTTP caches) and developer captures, oldest first
        var bytes = 0L
        fun trim(dirs: List<File?>, cap: Long, what: String) {
            val files = dirs.flatMap { walk(it) }.filter { trimmable(it) }.map { StoragePolicy.FileInfo(it.path, it.length(), it.lastModified()) }
            val del = StoragePolicy.trimFiles(files, cap, now)
            var b = 0L
            del.forEach { p -> val f = File(p); val len = f.length(); if (f.delete()) b += len }
            if (b > 0) { bytes += b; notes += "${StoragePolicy.size(b)} of $what" }
        }
        trim(listOf(app.cacheDir), caps.cacheBytes, "cached web data")
        trim(devDirs(app), caps.devFilesBytes, "developer captures")

        // give the freed space back to the phone (SQLite keeps it otherwise); at most weekly unless asked or over the limit
        val p = sp(app)
        val mid = dbBytes(app)
        if (forceVacuum || rows > 2_000 || (mid > limit / 2 && now - p.getLong("vacuum", 0L) > 7 * DAY)) {
            runCatching {
                val w = db.openHelper.writableDatabase
                w.query("PRAGMA wal_checkpoint(TRUNCATE)").close()
                w.execSQL("VACUUM")
                p.edit().putLong("vacuum", now).apply()
            }.onFailure { android.util.Log.w("DataManager", "vacuum skipped: ${it.message}") }
        }
        val after = dbBytes(app)
        if (after < before) bytes += before - after
        val r = Report(now, rows, bytes, before, after, notes)
        p.edit().putLong("at", now).putInt("rows", rows).putLong("bytes", bytes).putLong("before", before).putLong("after", after)
            .putString("notes", notes.joinToString("\n")).apply()
        android.util.Log.i("DataManager", "cleanup: rows=$rows bytes=$bytes db ${before / 1024}KB -> ${after / 1024}KB; ${notes.joinToString("; ")}")
        return r
    }
}
