package com.dealhunter.app.net

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.dealhunter.app.data.AppSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.min

/** Hidden developer mode (tap the version line 7 times in Settings): saves page snapshots and enables the price lab. */
object Dev {
    private fun p() = Ctx.app.getSharedPreferences("dev", Context.MODE_PRIVATE)
    var enabled: Boolean
        get() = p().getBoolean("on", false)
        set(v) { p().edit().putBoolean("on", v).apply() }
    fun dir(name: String): java.io.File = java.io.File(Ctx.app.getExternalFilesDir(null), name).apply { mkdirs() }
    fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)
    /** Pages that name people (reviewers on review and product pages, sellers on eBay) are never saved to disk. */
    fun holdsPeople(host: String, kind: String) = kind == "reviews" || kind == "product" || host.lowercase().contains("ebay.")
    /** Captures made before that rule. */
    fun removePeopleCaptures() {
        java.io.File(Ctx.app.getExternalFilesDir(null), "snapshots").listFiles()
            ?.filter { f -> val p = f.name.removeSuffix(".html").split("__"); holdsPeople(p.first(), p.last()) || p.last() == "reviews" }
            ?.forEach { it.delete() }
    }
    fun snapshot(host: String, query: String, kind: String, html: String) {
        if (!enabled || holdsPeople(host, kind)) return
        runCatching { java.io.File(dir("snapshots"), "${host}__${slug(query)}__$kind.html").writeText(html) }
    }
}

/** Application context holder for helpers that need prefs/WebView outside a Composable. */
object Ctx { lateinit var app: Context }

/** Thrown when a site answers with a captcha / bot check instead of results. We never try to defeat it. */
class BotBlockException(message: String) : ProviderException(message)

/** The store answered "too many requests" and nothing else: wait as long as it asks. Not a bot check, so there is nothing to verify. */
class SlowDownException(val waitMs: Long) : ProviderException("the store asked the app to slow down")

/** The store answered, but its page can't be read by an automated client and there is nothing a person can solve (e.g. Target's "page unavailable"). */
class SiteUnreadableException(message: String) : ProviderException(message)

private val blockMarkers = listOf(
    "captcha", "are you a robot", "not a robot", "robot check", "unusual traffic", "verify you are human", "verify you're human", "press & hold", "access denied",
    "enter the characters you see below", "confirm you are a human", "confirm you're a human",
)
private val scriptsAndStyles = Regex("(?is)<(script|style|noscript)\\b.*?</\\1>")
private val tags = Regex("(?s)<[^>]+>")
private val challengeElements = Regex("(?i)<(?:div|iframe|form)[^>]+(?:id|class|src|action)=[\"'][^\"']*(?:px-captcha(?!-modal)|g-recaptcha|h-captcha|hcaptcha|recaptcha/api|/captcha|validatecaptcha|cf-challenge|challenge-form)")

/** What a person would actually read on the page (no scripts or styles), lower-cased. */
fun visibleText(html: String): String =
    tags.replace(scriptsAndStyles.replace(html.take(400_000), " "), " ").replace(Regex("\\s+"), " ").lowercase()

/**
 * A real challenge page shows challenge words in its *visible* text or contains a challenge widget. Mentions of "captcha" inside
 * a store's own scripts (every PerimeterX/Akamai-protected store has them) are NOT a challenge.
 */
fun looksBlocked(body: String): Boolean {
    if (challengeElements.containsMatchIn(body.take(400_000))) return true
    val t = visibleText(body)
    return t.length < 6000 && blockMarkers.any { t.contains(it) }      // challenge pages are short; real result pages are long
}

/** Amazon's "Sorry! Something went wrong!" page: a short-lived error (often when asked too often), not a refusal. Retried next check, no pause. */
fun looksTemporaryError(body: String): Boolean { val t = visibleText(body); return t.length < 4000 && t.contains("sorry! something went wrong") }

/** "We're sorry! This page is currently unavailable" and friends: the store refuses this client, but there is no check to complete. */
fun looksUnavailable(body: String): Boolean {
    val t = visibleText(body)
    return t.length < 8000 && listOf("page is currently unavailable", "page is temporarily unavailable", "service unavailable", "something went wrong on our end", "we're having technical difficulties").any { t.contains(it) }
}

/**
 * Per-source back-off after a bot check: 30 min, doubling to a 12 h cap. While paused the source is skipped
 * entirely (no requests, no battery), and other sources / the Google fallback carry on.
 */
object Cooldown {
    private fun p() = Ctx.app.getSharedPreferences("cooldown", Context.MODE_PRIVATE)
    fun until(id: String): Long = maxOf(p().getLong("u_$id", 0), p().getLong("n_$id", 0), p().getLong("r_$id", 0))
    /** The store is asking for a break (its "something went wrong" page even after a fresh session): rest 45 min, then 90. Not a bot check. */
    fun rest(id: String) {
        val n = p().getInt("rn_$id", 0) + 1
        p().edit().putInt("rn_$id", n).putLong("r_$id", System.currentTimeMillis() + (if (n <= 1) 45L else 90L) * 60_000).apply()
    }
    fun resting(id: String): Boolean = p().getLong("r_$id", 0) > System.currentTimeMillis()
    /** A rest of the length the store itself asked for. */
    fun restFor(id: String, ms: Long) { p().edit().putLong("r_$id", System.currentTimeMillis() + ms).apply() }
    fun blocked(id: String) = until(id) > System.currentTimeMillis()
    /** The store can't be read right now and no human check will help: pause quietly for a few hours (no "Verify" button, no strikes). */
    fun softTrip(id: String, hours: Long = 6) {
        p().edit().remove("s_$id").remove("u_$id").putLong("n_$id", System.currentTimeMillis() + hours * 3_600_000L).apply()
    }
    fun unreadable(id: String): Boolean = p().getLong("n_$id", 0) > System.currentTimeMillis()
    fun trip(id: String) {
        val strikes = p().getInt("s_$id", 0) + 1
        val minutes = min(30L shl (strikes - 1).coerceAtMost(10), 720L)
        p().edit().putInt("s_$id", strikes).putLong("u_$id", System.currentTimeMillis() + minutes * 60_000).apply()
    }
    fun clearAll() { p().edit().clear().apply() }
    fun clear(id: String) { p().edit().remove("s_$id").remove("u_$id").remove("n_$id").remove("r_$id").remove("rn_$id").apply() }
    /** True from the first bot check until a request to that store succeeds again. */
    fun needsVerify(id: String): Boolean = p().getInt("s_$id", 0) > 0
    fun untilText(id: String): String = SimpleDateFormat("h:mm a", Locale.US).format(Date(until(id)))
}

/** Daily budget for the free Google lookup (API allows 100/day; we stop at 95). */
object Quota {
    private fun p() = Ctx.app.getSharedPreferences("quota", Context.MODE_PRIVATE)
    private fun today() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
    fun used(): Int = if (p().getString("day", "") == today()) p().getInt("n", 0) else 0
    fun record() { p().edit().putString("day", today()).putInt("n", used() + 1).apply() }
}

/**
 * Politeness: at least 2.5-4.5 seconds between two requests to the same site, however many alerts, checks and deal pages ask at once.
 * A burst of requests is what makes a store's protection step in, and a pause costs nothing in a background check.
 */
object HostPacer {
    private val lock = kotlinx.coroutines.sync.Mutex()
    private val last = HashMap<String, Long>()

    /** [extraMs]: more room still, for a background product-page read at a store that is quick to show a bot check. */
    suspend fun await(url: String, extraMs: Long = 0) {
        val host = runCatching { java.net.URI(url).host.orEmpty().removePrefix("www.") }.getOrDefault("")
        if (host.isEmpty()) return
        val wait = lock.withLock {
            val now = System.currentTimeMillis()
            val at = maxOf(now, (last[host] ?: 0L) + 2_500L + extraMs + (Math.random() * 2_000).toLong())
            last[host] = at
            at - now
        }
        if (wait > 0) kotlinx.coroutines.delay(wait)
    }
}

/**
 * Stores that refuse the plain request but answer the on-device browser: for a few days the app goes straight to the browser, so
 * each search is one request, not a refused one followed by another.
 */
object BrowserFirst {
    private fun p() = Ctx.app.getSharedPreferences("browser_first", Context.MODE_PRIVATE)
    fun use(host: String): Boolean = p().getLong(host, 0) > System.currentTimeMillis()
    fun learn(host: String) { p().edit().putLong(host, System.currentTimeMillis() + com.dealhunter.app.engine.Politeness.BROWSER_FIRST_MS).apply() }
    fun forget(host: String) { p().edit().remove(host).apply() }
    fun clear() { p().edit().clear().apply() }
}

/** Search results kept for a few minutes: two alerts (or an alert and a search) asking one store the same thing share one request. */
object SearchCache {
    private class Hit(val at: Long, val list: List<RawListing>)
    private val map = HashMap<String, Hit>()
    fun key(storeId: String, q: SearchQuery) = "$storeId|${q.text.trim().lowercase()}|${q.condition}|${q.minPrice}|${q.maxPrice}|${q.limit}|${q.quick}"
    @Synchronized fun get(key: String, maxAgeMs: Long): List<RawListing>? = map[key]?.takeIf { System.currentTimeMillis() - it.at <= maxAgeMs }?.list
    @Synchronized fun put(key: String, list: List<RawListing>) {
        if (list.isEmpty()) return
        if (map.size > 60) map.entries.sortedBy { it.value.at }.take(20).forEach { map.remove(it.key) }
        map[key] = Hit(System.currentTimeMillis(), list)
    }
}

/** Renders a page in an on-device browser engine so JavaScript-built results are visible. Slower and heavier: used sparingly. */
object WebFetcher {
    private val lock = Mutex()
    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val lastReset = HashMap<String, Long>()

    /**
     * After a store's "Sorry! Something went wrong" page (Amazon shows it when one browser session asked too often): start the
     * hidden browser fresh - its cache and the site's stored data are cleared, and for Amazon, when the user is NOT signed in, its
     * cookies too (a signed-in session is never touched). At most once every 10 minutes per site. Returns false when it was not
     * reset (too soon). Never used for a bot check or captcha page: those pause the store instead.
     */
    suspend fun resetSession(url: String): Boolean {
        val host = hostOf(url)
        val now = System.currentTimeMillis()
        synchronized(lastReset) {
            if (now - (lastReset[host] ?: 0L) < 10 * 60_000L) return false
            lastReset[host] = now
        }
        withContext(Dispatchers.Main) {
            runCatching { WebView(Ctx.app).apply { clearCache(true); destroy() } }
            runCatching { android.webkit.WebStorage.getInstance().deleteOrigin("https://$host") }
            if (host.endsWith("amazon.com") && !AmazonAccount.signedIn()) runCatching { AmazonAccount.signOut() }
        }
        android.util.Log.i("WebFetcher", "session reset for $host (temporary error page)")
        return true
    }

    /** One screen down; answers true once the bottom of the page is reached. */
    private const val SCROLL_JS = "(function(){var h=window.innerHeight||800;window.scrollBy(0,Math.round(h*0.85));" +
        "var d=document.scrollingElement||document.documentElement;return (window.scrollY+h)>=(d.scrollHeight-4);})()"

    /** How many placeholder ("skeleton") boxes the page still shows: product cards that have not been filled in yet. */
    private const val SKELETON_JS = "(function(){return document.querySelectorAll('[class*=skeleton i],[class*=Skeleton]').length;})()"

    /** Stores whose result cards fetch their own data as they come into view. */
    fun lazyCards(url: String) = runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("").endsWith("bestbuy.com")

    /**
     * [viewport]: lay the hidden browser out at a phone screen's size (a browser that isn't on screen otherwise has no size, so "one screen
     * down" means nothing to the page). [lazyCards]: scroll slower, for stores that load each card's data as it comes into view.
     */
    suspend fun render(url: String, timeoutMs: Long = 30_000, scroll: Boolean = true, viewport: Boolean = true,
                       lazyCards: Boolean = lazyCards(url)): String? {
        HostPacer.await(url)
        com.dealhunter.app.engine.WorkLog.add(Ctx.app, renders = 1)
        return renderNow(url, timeoutMs, scroll, viewport, lazyCards)
    }

    private suspend fun renderNow(url: String, timeoutMs: Long, scroll: Boolean, viewport: Boolean, lazyCards: Boolean): String? = lock.withLock {
        val t0 = System.currentTimeMillis()
        var stage = "start"
        val limit = if (lazyCards && scroll) maxOf(timeoutMs, 55_000) else timeoutMs
        val html = withContext(Dispatchers.Main) {
            withTimeoutOrNull(limit) {
                suspendCancellableCoroutine<String?> { cont ->
                    val wv = WebView(Ctx.app)
                    wv.settings.javaScriptEnabled = true
                    wv.settings.domStorageEnabled = true
                    wv.settings.blockNetworkImage = true            // save data + power
                    wv.settings.cacheMode = WebSettings.LOAD_DEFAULT
                    wv.settings.userAgentString = Http.UA
                    var done = false
                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageStarted(v: WebView, u: String?, f: android.graphics.Bitmap?) { stage = "started" }
                        override fun onReceivedError(v: WebView, req: android.webkit.WebResourceRequest, err: android.webkit.WebResourceError) {
                            if (req.isForMainFrame) stage = "error ${err.errorCode} ${err.description}"
                        }
                        override fun onPageFinished(v: WebView, u: String?) {
                            if (done) return
                            done = true
                            stage = "finished ${u?.take(60)}"
                            // NB: View.postDelayed never runs for a WebView that isn't attached to a window, so use a plain main-thread Handler.
                            // Cards that load as they come into view show placeholders first: wait (a few seconds at most) until they are filled in.
                            // Until 2.1.0 a slow moment (phone busy, slow network) meant a capture of mostly placeholders: 2 listings instead of 18.
                            fun settle(tries: Int, then: () -> Unit) {
                                // never wait past the point where a capture of what is already there would still fit in the time limit
                                if (!lazyCards || tries <= 0 || System.currentTimeMillis() - t0 > limit - 14_000) { then(); return }
                                v.evaluateJavascript(SKELETON_JS) { n ->
                                    if ((n?.trim('"')?.toIntOrNull() ?: 0) <= 0) then() else mainHandler.postDelayed({ settle(tries - 1, then) }, 700)
                                }
                            }
                            fun capture() {
                                v.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                                    val h = runCatching { if (raw == null || raw == "null") null else JSONTokener(raw).nextValue() as? String }.getOrNull()
                                    stage = "evaluated len=${h?.length}"
                                    v.destroy()
                                    if (cont.isActive) cont.resume(h)
                                }
                            }
                            // Let client-side rendering finish, then scroll down a screen at a time: many stores only build product cards that
                            // come into view. (Until 1.9.0 the scroll script had a syntax error and never ran.) Stops at the bottom of the page.
                            // [lazyCards] stores fetch each card's data when it comes into view, so they get more time per screen.
                            val steps = if (lazyCards) 24 else 6
                            val pause = if (lazyCards) 700L else 500L
                            mainHandler.postDelayed({
                                if (!scroll) { capture(); return@postDelayed }
                                var step = 0
                                var endHits = 0
                                lateinit var tick: Runnable
                                tick = Runnable {
                                    v.evaluateJavascript(SCROLL_JS) { atEnd ->
                                        step++
                                        // a page still being built is short at first: only stop after 3 screens, at the bottom twice in a row
                                        // for lazy-card stores, "the bottom" of a page full of placeholders is not the end: keep going while cards are unfilled
                                        fun go(skeletons: Int) {
                                            if (lazyCards) android.util.Log.i("WebFetcher", "scroll step $step atEnd=$atEnd placeholders=$skeletons at ${System.currentTimeMillis() - t0}ms")
                                            endHits = if (atEnd == "true" && skeletons == 0) endHits + 1 else if (atEnd == "true") endHits else 0
                                            if (step < steps && (step < 3 || endHits < 2) && System.currentTimeMillis() - t0 < limit - 10_000) mainHandler.postDelayed({ settle(2) { tick.run() } }, pause)
                                            else mainHandler.postDelayed({ settle(10) { capture() } }, if (lazyCards) 1500 else 700)
                                        }
                                        if (lazyCards) v.evaluateJavascript(SKELETON_JS) { n -> go(n?.trim('"')?.toIntOrNull() ?: 0) } else go(0)
                                    }
                                }
                                settle(8) { tick.run() }
                            }, 2500)
                        }
                    }
                    cont.invokeOnCancellation { mainHandler.post { runCatching { wv.stopLoading(); wv.destroy() } } }
                    if (viewport) {
                        val w = 412.dpPx(); val h = 915.dpPx()     // a typical phone screen, in this phone's pixels
                        wv.measure(android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY))
                        wv.layout(0, 0, w, h)
                    }
                    wv.loadUrl(url)
                }
            }
        }
        android.util.Log.i("WebFetcher", "render ${hostOf(url)} -> ${html?.length ?: "null"} bytes in ${System.currentTimeMillis() - t0}ms, last stage: $stage")
        html
    }
}

private fun Int.dpPx(): Int = (this * Ctx.app.resources.displayMetrics.density).toInt()

private fun hostOf(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: "?"

fun cookiesFor(url: String): String? = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()?.takeIf { it.isNotBlank() }

/**
 * Remembers, per site, whether loading its page in the hidden browser has been adding anything to what the plain page held
 * (see [com.dealhunter.app.engine.Pacing.renderWorthIt]). Only consulted when the plain page already gave some results.
 */
object RenderMemory {
    private fun p() = Ctx.app.getSharedPreferences("render_memory", Context.MODE_PRIVATE)
    fun worthIt(host: String): Boolean = com.dealhunter.app.engine.Pacing.renderWorthIt(p().getInt("n_$host", 0), p().getLong("t_$host", 0), System.currentTimeMillis())
    fun record(host: String, added: Boolean) {
        p().edit().putInt("n_$host", if (added) 0 else (p().getInt("n_$host", 0) + 1).coerceAtMost(100)).putLong("t_$host", System.currentTimeMillis()).apply()
    }
    fun clear() { p().edit().clear().apply() }
}

/** Reads a store search page. Plain HTTP first; a browser engine only if the page is JS-built (never to get around a bot check). */
class WebProvider(
    private val searchUrl: String,
    private val selectors: Selectors?,
    private val useBrowser: Boolean = false,
    private val allowBrowserFallback: Boolean = true,
) : Provider, Noted {
    /** Set when the last search returned only part of what the page held. */
    override var note: String? = null
        private set

    private fun noteIfPartial(url: String, doc: org.jsoup.nodes.Document, read: Int) {
        val boxes = StoreParsers.productBoxes(hostOf(url), doc) ?: return
        if (com.dealhunter.app.engine.StoreHealth.partial(boxes, read))
            note = "partial results: only $read of $boxes products loaded (a free API key in Settings > Stores gives them all)"
    }

    override suspend fun search(q: SearchQuery): List<RawListing> {
        note = null
        val url = searchUrl.replace("{query}", enc(q.text))
        var blocked = false
        var unreadable = false
        var tempError = false
        var out: List<RawListing> = emptyList()
        // had a session before this search began (a cookie set by a refusal is not one)
        val hadSession = cookiesFor(url) != null
        val skipPlain = !useBrowser && allowBrowserFallback && BrowserFirst.use(hostOf(url))

        if (!useBrowser && !skipPlain) {
            val req = Request.Builder().url(url)
                .header("User-Agent", Http.UA)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-US,en;q=0.9")
                .apply { cookiesFor(url)?.let { header("Cookie", it) } }.build()
            val r = try { Http.fetch(req) } catch (e: java.io.IOException) {
                // HTTP/2 "stream was reset" / refused connections are how many stores drop automated clients:
                // treat it as a block (so a verified browser session can still be tried below), not as a hard error.
                if (e.message?.contains("stream was reset", true) == true || e.message?.contains("INTERNAL_ERROR", true) == true) null
                else throw e
            }
            android.util.Log.i("WebProvider", "plain ${hostOf(url)} -> ${r?.let { "HTTP ${it.code}, ${it.body.length} bytes" } ?: "connection refused"}, session=$hadSession")
            when {
                r == null -> blocked = true
                // "too many requests" (or "unavailable, retry later") without a challenge: stop, and wait as long as asked
                (r.code == 429 || r.code == 503 && r.retryAfter != null) && !looksBlocked(r.body) -> {
                    val wait = com.dealhunter.app.engine.Politeness.retryAfterMs(r.retryAfter, System.currentTimeMillis())
                    LiveProduct.restHost(url, wait = wait)
                    throw SlowDownException(wait)
                }
                r.code in listOf(403, 429, 503) -> blocked = true
                r.code !in 200..299 -> throw ProviderException("HTTP ${r.code}")
                else -> {
                    Dev.snapshot(hostOf(url), q.text, "plain", r.body)
                    out = Extract.parse(Jsoup.parse(r.body.take(3_000_000), url), url, selectors)
                    android.util.Log.i("WebProvider", "parsed ${hostOf(url)} plain -> ${out.size} listings")
                    if (out.isEmpty() && looksBlocked(r.body)) blocked = true
                }
            }
        }
        // Empty / near-empty (<3 items) but not blocked => most likely a JavaScript-rendered page.
        // Skipped when the plain page did answer with something and the browser has repeatedly added nothing for this site.
        if (out.size < 3 && !blocked && (useBrowser || skipPlain || allowBrowserFallback && (out.isEmpty() || RenderMemory.worthIt(hostOf(url))))) {
            val html = WebFetcher.render(url)
            if (html != null) Dev.snapshot(hostOf(url), q.text, "browser", html)
            if (html != null) {
                val doc = Jsoup.parse(html.take(3_000_000), url)
                val rendered = Extract.parse(doc, url, selectors)
                if (skipPlain && rendered.isEmpty()) BrowserFirst.forget(hostOf(url))      // try the plain page again next time
                if (!useBrowser && out.isNotEmpty()) RenderMemory.record(hostOf(url), rendered.size > out.size)
                noteIfPartial(url, doc, rendered.size)
                if (rendered.size >= out.size) out = rendered
                if (out.isEmpty() && looksBlocked(html)) blocked = true
                else if (out.isEmpty() && looksUnavailable(html)) unreadable = true
                else if (out.isEmpty() && looksTemporaryError(html)) tempError = true
            }
        }
        if (out.isEmpty() && blocked && !useBrowser && allowBrowserFallback && hadSession) {
            // The user has a browser session for this store (e.g. they completed "Verify in browser"):
            // load the page in the same engine, with that session, instead of giving up.
            val html = WebFetcher.render(url)
            if (html != null) Dev.snapshot(hostOf(url), q.text, "browser", html)
            val parsed = if (html != null) Extract.parse(Jsoup.parse(html.take(3_000_000), url), url, selectors) else emptyList()
            android.util.Log.i("WebProvider", "browser-with-session ${hostOf(url)} -> ${html?.length ?: -1} bytes, parsed=${parsed.size}, looksBlocked=${html?.let { looksBlocked(it) }}")
            if (parsed.isNotEmpty()) { out = parsed; blocked = false; BrowserFirst.learn(hostOf(url)) }
        }
        if (out.isEmpty() && blocked) {
            LiveProduct.restHost(url)          // product pages of this store are left alone too
            throw BotBlockException("Bot check / captcha")
        }
        if (out.isEmpty() && tempError && WebFetcher.resetSession(url)) {
            // a fresh browser session, a short pause, then one more try
            kotlinx.coroutines.delay(4_000)
            val html = WebFetcher.render(url)
            val again = if (html != null) Extract.parse(Jsoup.parse(html.take(3_000_000), url), url, selectors) else emptyList()
            android.util.Log.i("WebProvider", "after session reset ${hostOf(url)} -> parsed=${again.size}")
            if (again.isNotEmpty()) return again.take(q.limit)
            if (html != null && looksBlocked(html)) throw BotBlockException("Bot check / captcha")
        }
        if (out.isEmpty() && tempError) throw ProviderException("the store had a temporary error - trying again next check")
        if (out.isEmpty() && unreadable) throw SiteUnreadableException("The store's site refused to show results to this app")
        return out.take(q.limit)
    }
}

/** Free Google Programmable Search lookup restricted to one retailer's domain; reads price metadata from results. */
class CseProvider(private val key: String, private val cx: String, private val domain: String) : Provider {
    override suspend fun search(q: SearchQuery): List<RawListing> {
        if (Cooldown.blocked("google")) throw ProviderException("Google lookup paused - key was rejected (fix it in Stores)")
        if (Quota.used() >= 95) throw ProviderException("Google lookup daily limit reached")
        val url = "https://www.googleapis.com/customsearch/v1?key=${enc(key)}&cx=${enc(cx)}&q=${enc(q.text)}" +
            "&siteSearch=${enc(domain)}&siteSearchFilter=i&num=10"
        val body = try { Http.get(Request.Builder().url(url).build()) } catch (e: ProviderException) {
            if (e.message in listOf("HTTP 400", "HTTP 401", "HTTP 403")) {
                Cooldown.trip("google") // stop hammering with a bad key; cleared when the keys are edited
                throw ProviderException("Google lookup: API key or search-engine ID rejected (${e.message}) - check them in Stores")
            }
            throw e
        }
        Quota.record()
        val items = JSONObject(body).optJSONArray("items") ?: return emptyList()
        val rx = Regex("""\$\s?(\d{1,3}(?:,\d{3})*(?:\.\d{2})?)""")
        return (0 until items.length()).mapNotNull { i ->
            val it = items.getJSONObject(i)
            val pm = it.optJSONObject("pagemap")
            val offer = pm?.optJSONArray("offer")?.optJSONObject(0)
            val meta = pm?.optJSONArray("metatags")?.optJSONObject(0)
            val product = pm?.optJSONArray("product")?.optJSONObject(0)
            val price = parsePrice(offer?.optString("price"))
                ?: parsePrice(meta?.optString("product:price:amount")) ?: parsePrice(meta?.optString("og:price:amount"))
                ?: rx.find(it.optString("snippet"))?.let { m -> parsePrice(m.groupValues[1]) }
                ?: return@mapNotNull null
            val title = product?.optString("name")?.takeIf { s -> s.isNotBlank() } ?: it.optString("title")
            val avail = offer?.optString("availability").orEmpty()
            RawListing(
                itemId = it.optString("link"), title = title, price = price, url = it.optString("link"),
                inStock = avail.isBlank() || avail.contains("InStock", true),
                imageUrl = pm?.optJSONArray("cse_image")?.optJSONObject(0)?.optString("src")?.ifBlank { null },
            )
        }
    }
}

fun cseFor(domain: String?, s: AppSettings): CseProvider? {
    val k = s.cred("google", "api_key"); val cx = s.cred("google", "cx")
    return if (domain != null && k.isNotBlank() && cx.isNotBlank()) CseProvider(k, cx, domain) else null
}
