package com.dealhunter.app.engine

import android.content.Context
import androidx.room.Room
import com.dealhunter.app.DealHunterApp
import com.dealhunter.app.data.*
import com.dealhunter.app.net.Dev
import com.dealhunter.app.net.RawListing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Developer tool: runs the real pipeline for one search and writes a plain-text report next to the page snapshots. */
object Lab {
    suspend fun run(ctx: Context, query: String, minPrice: Double? = null, maxPrice: Double? = null): String = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext as DealHunterApp
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
        val sb = StringBuilder()
        sb.appendLine("QUERY: $query   (min=$minPrice max=$maxPrice)")
        // "store:bestbuy 1tb ssd" asks one store only (spares the other stores while testing a reader)
        // "verify:newegg 1tb ssd": like store:, then opens the product page of the cheapest listings and compares the page price with the card price
        val verify = Regex("^verify:(\\S+)\\s+(.*)$").find(query)
        if (verify != null) return@withContext verifyStore(ctx, query, verify.groupValues[1], verify.groupValues[2])
        val only = Regex("^store:(\\S+)\\s+").find(query)
        val words = only?.let { query.removeRange(it.range) } ?: query
        try {
            val id = db.alerts().upsert(AlertEntity(name = "lab", query = words, minScore = 0, sensitivity = 50, minPrice = minPrice, maxPrice = maxPrice,
                retailers = only?.groupValues?.get(1) ?: Catalog.all.filter { it.kind != Kind.DEMO }.joinToString(",") { it.id }))
            val checker = DealChecker(ctx, db, app.settings, null, postNotifications = false, verifyPrices = true, onRaw = { src, list, err ->
                sb.appendLine("\n== RAW ${src.id}: ${list.size} listings" + (err?.let { "   [error: $it]" } ?: ""))
                list.take(60).forEachIndexed { i, r -> sb.appendLine(rawLine(i, r)) }
            })
            checker.run(force = true)
            val ls = db.listings().forAlert(id).sortedByDescending { it.score }
            sb.appendLine("\n== FINAL (${ls.size} listings, best first)")
            ls.forEach { l ->
                val flags = decodeBreakdown(l.breakdown).flags
                val tag = when {
                    flags.any { it.startsWith("i:The search card said") || it.startsWith("i:The store's page shows") } -> " [PRICE CORRECTED]"
                    flags.any { it.startsWith("i:Price confirmed") } -> " [price confirmed]"
                    flags.any { it.startsWith("i:Price not confirmed") } -> " [price not confirmed]"
                    else -> ""
                } + (flags.firstOrNull { it.startsWith("i:Worth a ping: ") }?.let { " [PING: ${it.removePrefix("i:Worth a ping: ")}]" } ?: "")
                sb.appendLine(
                    "%3d trust=%3d %-8s \$%8.2f ship=%-6s %-6s %s | %s%s".format(
                        l.score, l.credibility, l.retailerId, l.price, l.shipping?.let { "%.2f".format(it) } ?: "?", l.condition,
                        if (l.inStock) "in" else "OUT", l.title.take(80), tag,
                    ),
                )
            }
        } catch (e: Throwable) { sb.appendLine("LAB CRASH: ${e.javaClass.simpleName} ${e.message}") }
        finally { db.close() }
        val text = sb.toString()
        runCatching { java.io.File(Dev.dir("lab"), Dev.slug(query) + ".txt").writeText(text) }
        runCatching { java.io.File(Dev.dir("lab"), Dev.slug(query) + ".done").writeText("ok") }
        android.util.Log.i("Lab", "finished: " + Dev.slug(query))
        text
    }

    /**
     * Developer probe (lab query "probe"): for one active deal per store, read its product page exactly as the deal screen does
     * and log what was found. Checks the live-price reader against every store in one go.
     */
    suspend fun probe(ctx: Context): String = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext as DealHunterApp
        val s = app.settings.current()
        val sb = StringBuilder()
        // either a list of "store url listedPrice" lines in lab/probe_urls.txt, or one active deal per store
        val file = java.io.File(Dev.dir("lab"), "probe_urls.txt")
        val picks: List<Pair<String, ListingEntity>> = if (file.exists()) file.readLines().mapNotNull { ln ->
            val p = ln.trim().split(' '); if (p.size < 3) null else p[0] to ListingEntity(alertId = 0, itemKey = p[1], retailerId = p[0], retailerName = p[0], title = p[0],
                price = p[2].toDoubleOrNull() ?: 0.0, shipping = null, listPrice = null, inStock = true, condition = "NEW", url = p[1], imageUrl = null, score = 0, breakdown = "{}", firstSeen = 0, lastSeen = 0)
        } else app.db.listings().all().filter { it.active && !it.dismissed }.groupBy { it.retailerId }.map { it.key to it.value.maxBy { l -> l.score } }
        for ((store, l) in picks) {
            val t0 = System.currentTimeMillis()
            val r = com.dealhunter.app.net.LiveProduct.fetch(l.url, s.allowBrowserFallback, force = true)
            val line = "PROBE %-12s listed=%8.2f page=%-8s was=%-8s stock=%-5s photos=%d via=%s %dms %s | %s".format(
                store, l.price, r.snap?.price?.let { "%.2f".format(it) } ?: "-", r.snap?.listPrice?.let { "%.2f".format(it) } ?: "-",
                r.snap?.inStock?.toString() ?: "?", r.snap?.images?.size ?: 0, r.via, System.currentTimeMillis() - t0, r.error ?: "", l.url.take(80))
            android.util.Log.i("Lab", line); sb.appendLine(line)
        }
        runCatching { java.io.File(Dev.dir("lab"), "probe.txt").writeText(sb.toString()) }
        android.util.Log.i("Lab", "probe finished")
        sb.toString()
    }

    /** For one store: the cheapest [n] cards of a search, each compared with its own product page. Mismatches are the bugs to fix. */
    private suspend fun verifyStore(ctx: Context, query: String, store: String, words: String, n: Int = 10): String {
        val app = ctx.applicationContext as DealHunterApp
        val s = app.settings.current()
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
        val sb = StringBuilder("VERIFY $store | $words\n")
        var raw: List<RawListing> = emptyList()
        try {
            db.alerts().upsert(AlertEntity(name = "lab", query = words, minScore = 0, retailers = store))
            DealChecker(ctx, db, app.settings, null, postNotifications = false, onRaw = { _, list, err ->
                raw = list; sb.appendLine("RAW $store: ${list.size} listings" + (err?.let { " [error: $it]" } ?: ""))
            }).run(force = true)
        } catch (e: Throwable) { sb.appendLine("LAB CRASH: ${e.javaClass.simpleName} ${e.message}") } finally { db.close() }
        var bad = 0; var checked = 0
        for (r in raw.filter { it.inStock }.sortedBy { it.price }.take(n)) {
            val res = com.dealhunter.app.net.LiveProduct.fetch(r.url, s.allowBrowserFallback, force = true)
            val pg = res.snap?.price
            val flag = when { pg == null -> "NOPAGE"; Math.abs(pg - r.price) <= maxOf(0.5, r.price * 0.02) -> "ok"; else -> "MISMATCH" }
            if (pg != null) checked++
            if (flag == "MISMATCH") bad++
            val line = "%-8s card=%8.2f page=%-8s was=%-8s %s | %s | %s".format(flag, r.price, pg?.let { "%.2f".format(it) } ?: "-",
                r.listPrice?.let { "%.2f".format(it) } ?: "-", res.error?.take(40) ?: "", r.title.take(60), r.url.take(80))
            sb.appendLine(line); android.util.Log.i("Lab", line)
            kotlinx.coroutines.delay(1500)
        }
        sb.appendLine("SUMMARY: $bad mismatches of $checked pages read")
        val text = sb.toString()
        runCatching { java.io.File(Dev.dir("lab"), Dev.slug(query) + ".txt").writeText(text) }
        runCatching { java.io.File(Dev.dir("lab"), Dev.slug(query) + ".done").writeText("ok") }
        android.util.Log.i("Lab", "finished: " + Dev.slug(query))
        return text
    }

    private fun rawLine(i: Int, r: RawListing) =
        "%2d \$%8.2f%s ship=%-6s %-7s %s | %s | %s".format(
            i, r.price, if (r.priceMax != null) "-%.2f".format(r.priceMax) else "", r.shipping?.let { "%.2f".format(it) } ?: "?", r.condition,
            if (r.inStock) "in" else "OUT", r.title.take(70), r.url.take(90),
        )
}
