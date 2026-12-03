package com.dealhunter.app.engine

import com.dealhunter.app.data.AppDb
import com.dealhunter.app.data.ReviewEntity
import com.dealhunter.app.data.SettingsRepo
import com.dealhunter.app.net.Dev
import com.dealhunter.app.net.Http
import com.dealhunter.app.net.LiveProduct
import com.dealhunter.app.net.ReviewPages
import com.dealhunter.app.net.cookiesFor
import com.dealhunter.app.net.looksBlocked
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Runs review checks on the phone: reads the product page (the same single download the deal page uses), plus up to three
 * of the store's public newest-first review pages where the store has them (Walmart, Best Buy), analyses them, stores the
 * report and re-scores the deals for that product. A store page that shows a bot check stops the check - it is never
 * worked around - and the user can paste the reviews instead.
 */
object ReviewEngine {
    data class Outcome(val entity: ReviewEntity?, val report: ReviewReport?, val error: String?)

    /** Pages being checked right now (for spinners). */
    val running = MutableStateFlow<Set<String>>(emptySet())

    /** Stores whose product pages a background check can read without a browser and that publish review texts. */
    // (Best Buy is not here: it answers only the in-app browser, which background checks don't use)
    private val autoHosts = listOf("walmart.", "bhphotovideo.", "microcenter.", "newegg.")
    fun autoReadable(url: String) = ReviewPages.host(url).let { h -> autoHosts.any { it in h } }

    fun keyOf(url: String) = ReviewPages.cleanUrl(url) ?: url

    suspend fun check(
        db: AppDb, settings: SettingsRepo, url0: String, itemKey: String? = null, title: String? = null, origin: String = "link",
        allowBrowser: Boolean = true, force: Boolean = false, maxAgeMs: Long = 6 * 3_600_000L,
    ): Outcome = withContext(Dispatchers.IO) {
        val url = ReviewPages.cleanUrl(url0) ?: return@withContext Outcome(null, null, "That doesn't look like a link to a product page")
        val now = System.currentTimeMillis()
        if (!force) db.reviews().byUrl(url)?.takeIf { now - it.checkedAt < maxAgeMs }?.let { e ->
            if (itemKey != null && e.itemKey == null) db.reviews().upsert(e.copy(itemKey = itemKey))
            return@withContext Outcome(e, ReviewReport.decode(e.report), null)
        }
        running.value = running.value + url
        try {
            val live = LiveProduct.fetch(url, allowBrowser, force)
            val main = live.reviews
            if (main == null || (main.reviews.isEmpty() && main.average == null && main.count == null)) {
                val why = when {
                    live.blocked -> "The store showed a bot check to the app, so its reviews can't be read automatically. Open the page, copy the reviews and paste them here instead."
                    live.snap == null -> live.error ?: "Couldn't load that page"
                    else -> "This page doesn't show customer reviews the app can read. You can copy the reviews from the page and paste them instead."
                }
                return@withContext Outcome(null, null, why)
            }
            // the store's own newest-first review pages (one request each, stopping at the first refusal)
            val extra = ArrayList<ReviewData>()
            val notes = ArrayList<String>()
            // Amazon: with the user's own sign-in (opt-in), its newest-first review pages, loaded in the app's browser that holds the session
            val amazon = "amazon." in ReviewPages.host(url)
            if (amazon && allowBrowser && settings.current().amazonReviews && origin != "auto") {
                if (!com.dealhunter.app.net.AmazonAccount.signedIn()) notes += "Amazon sign-in has ended: sign in again under Settings > Reviews to read Amazon's full reviews."
                else for (p in ReviewPages.amazonReviewPages(url)) {
                    val html = try { com.dealhunter.app.net.WebFetcher.render(p, 25_000, scroll = false) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: break
                    Dev.snapshot("www.amazon.com", "reviews", "browser", html)
                    if (com.dealhunter.app.net.AmazonAccount.isSignInPage(html)) { notes += "Amazon asked to sign in again (Settings > Reviews > Amazon account)."; break }
                    if (looksBlocked(html)) { notes += "Amazon showed a check instead of reviews, so only the product page was read."; break }
                    val parsed = ReviewPages.parse(html, p)
                    if (parsed.reviews.isEmpty()) break
                    extra += parsed
                    if (parsed.reviews.size < 8) break           // last page
                    delay(1_200)
                }
            }
            for (p in live.reviewPages.take(3)) {
                delay(700)
                val parsed = try {
                    val req = Request.Builder().url(p).header("User-Agent", Http.UA).header("Accept", "text/html,application/xhtml+xml")
                        .header("Accept-Language", "en-US,en;q=0.9").apply { cookiesFor(p)?.let { header("Cookie", it) } }.build()
                    val r = Http.fetch(req)
                    if (r.code !in 200..299 || looksBlocked(r.body)) null
                    else { Dev.snapshot(ReviewPages.host(p), "reviews", "plain", r.body); ReviewPages.parse(r.body, p) }
                } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                if (parsed == null || parsed.reviews.isEmpty()) break
                extra += parsed
            }
            val data = ReviewPages.combine(main, extra).let { d ->
                val n = if (extra.isNotEmpty()) d.notes.filterNot { it.startsWith("Amazon shows full reviews only") } else d.notes
                d.copy(productTitle = ReviewPages.cleanTitle(live.snap?.title ?: d.productTitle ?: title), notes = (n + notes).distinct())
            }
            val rep = ReviewMemory.analyze(com.dealhunter.app.net.Ctx.app, data, now)
            val e = save(db, rep, url, itemKey, title, origin)
            applyToDeals(db, settings, e, url0)
            Outcome(e, rep, null)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { Outcome(null, null, "Couldn't check the reviews: ${e.message ?: e.javaClass.simpleName}")
        } finally { running.value = running.value - url }
    }

    /** Reviews the user copied from any site (Amazon, apps...). [url] is optional: it names the product page they came from. */
    suspend fun checkPasted(db: AppDb, text: String, url: String?): Outcome = withContext(Dispatchers.IO) {
        val link = url?.let { ReviewPages.cleanUrl(it) }
        val d = ReviewPages.parsePasted(text, link ?: "")
        if (d.reviews.size < 2) return@withContext Outcome(null, null, "Couldn't find at least 2 reviews in that text. Copy whole reviews (with their star ratings if the page shows them).")
        val rep = ReviewMemory.analyze(com.dealhunter.app.net.Ctx.app, d.copy(productTitle = d.productTitle ?: link?.let { ReviewPages.storeName(it) + " product" }), System.currentTimeMillis())
        val key = "pasted:" + Integer.toHexString(text.trim().hashCode()) + ":" + text.length
        val e = save(db, rep, key, null, "Pasted reviews (${d.reviews.size})" + (link?.let { " - " + ReviewPages.storeName(it) } ?: ""), "pasted")
        Outcome(e, rep, null)
    }

    private suspend fun save(db: AppDb, rep: ReviewReport, url: String, itemKey: String?, title: String?, origin: String): ReviewEntity {
        val prev = db.reviews().byUrl(url)
        val e = ReviewEntity(
            id = prev?.id ?: 0, url = url, itemKey = itemKey ?: prev?.itemKey,
            title = (rep.title ?: title ?: url).take(200), store = rep.store, trust = rep.trust, grade = rep.grade, confidence = rep.confidence,
            rating = rep.storeRating, adjusted = rep.adjustedRating, count = rep.ratingCount, summary = rep.summary, report = rep.encode(),
            origin = if (prev?.origin == "deal" && origin == "link") "deal" else origin, checkedAt = rep.at,
        )
        val id = db.reviews().upsert(e)
        return if (e.id == 0L) e.copy(id = id) else e
    }

    /** Re-scores the deals for this product with the report (by item key, or by link). */
    suspend fun applyToDeals(db: AppDb, settings: SettingsRepo, e: ReviewEntity, rawUrl: String? = null) {
        val w = settings.current().reviewWeight
        val ls = db.listings().byKeyOrUrl(e.itemKey ?: "\u0000", rawUrl ?: e.url) + (if (rawUrl != null && rawUrl != e.url) db.listings().byKeyOrUrl("\u0000", e.url) else emptyList())
        for (l in ls.distinctBy { it.id }) {
            val base = ReviewScore.baseOf(l.breakdown, l.score)
            val (score, bd) = ReviewScore.apply(base, l.breakdown, e.trust, e.grade, e.confidence, w)
            if (score != l.score || bd != l.breakdown) db.listings().setScore(l.id, score, bd)
        }
    }

    /** After the "Reviews in deal scores" setting changes: re-apply every stored report. */
    suspend fun reapplyAll(db: AppDb, settings: SettingsRepo) = withContext(Dispatchers.IO) {
        db.reviews().since(0).filter { it.origin != "pasted" }.forEach { applyToDeals(db, settings, it) }
    }

    /**
     * Background: check the reviews of the best new deals (score near the alert's bar, store readable without a browser,
     * no report in the last 7 days). At most [max] per run, one page load (plus up to three review pages) each.
     */
    suspend fun autoCheck(db: AppDb, settings: SettingsRepo, candidates: List<Triple<String, String, String>>, max: Int = 2): Int {
        var done = 0
        val week = 7 * 86_400_000L
        val now = System.currentTimeMillis()
        for ((url, key, title) in candidates) {
            if (done >= max) break
            if (!autoReadable(url)) continue
            val prev = db.reviews().byKey(key) ?: db.reviews().byUrl(keyOf(url))
            if (prev != null && now - prev.checkedAt < week) continue
            val o = check(db, settings, url, key, title, "auto", allowBrowser = false, maxAgeMs = week)
            done++
            if (o.error != null) android.util.Log.i("ReviewEngine", "auto check $url: ${o.error}")
        }
        return done
    }
}
