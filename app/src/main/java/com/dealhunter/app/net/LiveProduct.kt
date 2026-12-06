package com.dealhunter.app.net

import kotlinx.coroutines.CancellationException
import okhttp3.Request
import org.jsoup.Jsoup

/**
 * Opens the deal's own product page when you look at a deal, to show the store's current price, stock and photos.
 * One page load, only on request, cached for 10 minutes. A page that shows a bot check is reported as such (open it in the
 * browser instead) - it is never worked around.
 */
object LiveProduct {
    data class Result(
        val snap: ProductPage.Snapshot?, val error: String?, val at: Long, val via: String,
        /** The customer reviews the same page carried (read from the same download), and the store's extra review pages. */
        val reviews: com.dealhunter.app.engine.ReviewData? = null, val reviewPages: List<String> = emptyList(), val blocked: Boolean = false,
    )
    private val cache = HashMap<String, Result>()
    private const val TTL = 10 * 60_000L

    fun cached(url: String): Result? = synchronized(cache) { cache[url]?.takeIf { System.currentTimeMillis() - it.at < TTL } }

    /**
     * Background price checks leave a store's product pages alone for a while after one of them showed a bot check: asking again
     * straight away only prolongs the block. A page you open yourself is always read.
     */
    private fun rests() = Ctx.app.getSharedPreferences("host_rest", android.content.Context.MODE_PRIVATE)
    private fun pageHost(url: String): String = runCatching { java.net.URI(url).host }.getOrNull()?.removePrefix("www.") ?: "?"
    // kept on disk: background checks run in a process that is often started afresh
    fun resting(url: String): Boolean = rests().getLong("u_" + pageHost(url), 0) > System.currentTimeMillis()

    /** [wait] > 0: as long as the store asked. Otherwise a bot check: 25 minutes, longer each time it happens again within a day. */
    internal fun restHost(url: String, now: Long = System.currentTimeMillis(), wait: Long = 0) {
        val h = pageHost(url); val p = rests()
        if (p.getLong("u_$h", 0) > now && wait == 0L) return      // already resting: one block, not several
        val recent = now - p.getLong("t_$h", 0) < com.dealhunter.app.engine.Politeness.STRIKE_MEMORY
        val strikes = if (wait > 0) 0 else (if (recent) p.getInt("s_$h", 0) else 0) + 1
        val ms = if (wait > 0) wait else com.dealhunter.app.engine.Politeness.pageRestMs(strikes)
        p.edit().putLong("u_$h", now + ms).putLong("t_$h", now).putInt("s_$h", strikes).apply()
    }
    /** The user completed the store's check: ask again. */
    fun allow(url: String) { val h = pageHost(url); rests().edit().remove("u_$h").remove("t_$h").remove("s_$h").apply() }
    internal fun clearRest() { rests().edit().clear().apply() }

    suspend fun fetch(url: String, allowBrowser: Boolean, force: Boolean = false, background: Boolean = false): Result {
        if (!force) cached(url)?.let { return it }
        if (!url.startsWith("http")) return Result(null, "This deal has no store link", System.currentTimeMillis(), "none")
        if (background && resting(url)) return Result(null, "Page checks for this store are paused for a while.", System.currentTimeMillis(), "rest", blocked = true)
        var blocked = false
        var temp = false
        var slow = 0L
        var snap: ProductPage.Snapshot? = null
        var via = "page"
        var reviews: com.dealhunter.app.engine.ReviewData? = null
        var pages: List<String> = emptyList()
        try {
            val req = Request.Builder().url(url).header("User-Agent", Http.UA)
                .header("Accept", "text/html,application/xhtml+xml").header("Accept-Language", "en-US,en;q=0.9")
                .apply { cookiesFor(url)?.let { header("Cookie", it) } }.build()
            val touchy = background && com.dealhunter.app.engine.PriceVerify.touchyHost(pageHost(url))
            val r = Http.fetch(req, if (touchy) 5_000 else 0)
            when {
                (r.code == 429 || r.code == 503 && r.retryAfter != null) && !looksBlocked(r.body) ->
                    slow = com.dealhunter.app.engine.Politeness.retryAfterMs(r.retryAfter, System.currentTimeMillis())
                r.code in listOf(403, 429, 503) -> blocked = true
                r.code in 200..299 -> {
                    Dev.snapshot(runCatching { java.net.URI(url).host }.getOrNull() ?: "?", "product", "plain", r.body)
                    val doc = Jsoup.parse(r.body.take(3_000_000), url)
                    snap = ProductPage.parse(doc, url)
                    reviews = runCatching { ReviewPages.parse(doc, r.body, url) }.getOrNull()
                    pages = ReviewPages.extraPages(url, r.body)
                    if (snap.price == null && looksBlocked(r.body)) blocked = true
                    if (snap.price == null && looksTemporaryError(r.body)) temp = true
                }
            }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { /* fall through to the browser engine */ }
        // Pages built with JavaScript: render once in the on-device browser engine (same as the store readers do).
        if ((snap?.price == null) && !blocked && slow == 0L && allowBrowser) {
            val html = try { WebFetcher.render(url, 25_000, scroll = false) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (html != null) {
                Dev.snapshot(runCatching { java.net.URI(url).host }.getOrNull() ?: "?", "product", "browser", html)
                val doc2 = Jsoup.parse(html.take(3_000_000), url)
                val s2 = ProductPage.parse(doc2, url)
                runCatching { ReviewPages.parse(doc2, html, url) }.getOrNull()?.let { r2 ->
                    if (reviews == null || r2.reviews.size > reviews!!.reviews.size || (reviews!!.average == null && r2.average != null)) reviews = r2
                }
                if (pages.isEmpty()) pages = ReviewPages.extraPages(url, html)
                if (s2.price != null || (snap == null)) { snap = s2; via = "browser" }
                if (s2.price == null && looksBlocked(html)) blocked = true
                if (s2.price == null && looksTemporaryError(html)) temp = true
            }
        }
        // "Sorry! Something went wrong": start the hidden browser fresh (see WebFetcher.resetSession) and read the page once more
        if (snap?.price == null && temp && !blocked && allowBrowser && WebFetcher.resetSession(url)) {
            kotlinx.coroutines.delay(4_000)
            val html = try { WebFetcher.render(url, 25_000, scroll = false) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (html != null) {
                val doc3 = Jsoup.parse(html.take(3_000_000), url)
                val s3 = ProductPage.parse(doc3, url)
                runCatching { ReviewPages.parse(doc3, html, url) }.getOrNull()?.let { r3 -> if (reviews == null || r3.reviews.size > reviews!!.reviews.size) reviews = r3 }
                if (s3.price != null) { snap = s3; via = "browser"; temp = false }
                else if (looksBlocked(html)) blocked = true
            }
        }
        if (slow > 0) {
            restHost(url, wait = slow)
            return Result(snap, "The store asked the app to slow down. Open the page in your browser, or try again later.", System.currentTimeMillis(), via, reviews, pages, false)
        }
        val res = when {
            snap?.price != null -> Result(snap, null, System.currentTimeMillis(), via, reviews, pages, blocked)
            blocked -> Result(snap, "The store showed a bot check to the app. Open the page in your browser to see the live price.", System.currentTimeMillis(), via, reviews, pages, true)
            temp -> Result(snap, "The store's page had a temporary error. Try again in a few minutes.", System.currentTimeMillis(), via, reviews, pages, false)
            else -> Result(snap, "The store page didn't show a price the app can read.", System.currentTimeMillis(), via, reviews, pages, blocked)
        }
        if (res.blocked && res.snap?.price == null) restHost(url)
        synchronized(cache) { cache[url] = res }
        return res
    }
}
