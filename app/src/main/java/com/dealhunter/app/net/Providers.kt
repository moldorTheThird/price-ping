package com.dealhunter.app.net

import android.util.Base64
import com.dealhunter.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.TimeUnit
import kotlin.math.sin
import kotlin.random.Random

open class ProviderException(message: String) : Exception(message)

interface Provider {
    suspend fun search(q: SearchQuery): List<RawListing>
}

/** A provider that can say its last result is incomplete (shown to the user; the result is still used). */
interface Noted { val note: String? }

/** A searchable source with the metadata the scorer needs. */
/** provider == null means "no direct access, rely on the Google lookup for [domain]". */
data class Source(val id: String, val name: String, val reliability: Double, val provider: Provider?, val domain: String? = null,
                  val cats: Set<String> = emptySet(), val membership: Boolean = false)

data class HttpResp(val code: Int, val body: String, val retryAfter: String? = null)

object Http {
    // One shared client => connection pooling + keep-alive (fewer radio wakeups, less power).
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
    /** The browser name sent to stores, with the version of the browser engine on this phone (see [com.dealhunter.app.engine.Politeness]). */
    val UA: String by lazy {
        com.dealhunter.app.engine.Politeness.userAgent(runCatching { android.webkit.WebSettings.getDefaultUserAgent(Ctx.app) }.getOrNull())
    }

    /**
     * Store pages only: cookies a store sets are kept, as any browser keeps them, in the same jar the hidden browser uses. A visitor
     * who arrives without them every single time looks like a stream of strangers. A signed-in Amazon session is left untouched.
     */
    private val pageClient: OkHttpClient by lazy {
        client.newBuilder().addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            val set = response.headers("Set-Cookie")
            if (set.isNotEmpty()) runCatching {
                val url = chain.request().url
                if (!(url.host.endsWith("amazon.com") && AmazonAccount.signedIn())) {
                    val jar = android.webkit.CookieManager.getInstance()
                    set.forEach { jar.setCookie(url.toString(), it) }
                }
            }
            response
        }.build()
    }

    suspend fun fetch(req: Request, extraPaceMs: Long = 0): HttpResp {
        HostPacer.await(req.url.toString(), extraPaceMs)          // store pages only: a burst of alerts and checks never looks like a flood
        return withContext(Dispatchers.IO) { pageClient.newCall(req).execute().use { r -> HttpResp(r.code, r.body?.string().orEmpty(), r.header("Retry-After")) } }
    }

    suspend fun get(req: Request): String = withContext(Dispatchers.IO) {
        client.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ProviderException("HTTP ${r.code}")
            body
        }
    }
}

object Providers {
    /** Build a source for a built-in retailer. Falls back to Google-lookup-only when keys are missing but that is set up. */
    fun forRetailer(def: RetailerDef, s: AppSettings): Source? {
        val useApi = def.kind == Kind.API && def.id in s.apiEnabled
        val provider: Provider? = when {
            def.id == "demo" -> DemoProvider()
            def.id == "feeds" -> DealFeedProvider()
            useApi -> when (def.id) {
                "ebay" -> {
                    val id = s.cred("ebay", "app_id"); val secret = s.cred("ebay", "cert_id")
                    if (id.isBlank() || secret.isBlank()) null else EbayProvider(id, secret)
                }
                "bestbuy" -> s.cred("bestbuy", "api_key").takeIf { it.isNotBlank() }?.let { BestBuyProvider(it) }
                "walmart" -> {
                    val c = s.cred("walmart", "consumer_id"); val k = s.cred("walmart", "key_version"); val pk = s.cred("walmart", "private_key")
                    if (c.isBlank() || k.isBlank() || pk.isBlank()) null else WalmartProvider(c, k, pk)
                }
                else -> null
            }
            def.id == "ebay" -> def.searchUrl?.let { EbayWebProvider(it, s.allowBrowserFallback) }
            else -> def.searchUrl?.let { WebProvider(it, null, useBrowser = def.id == "bestbuy" || def.browser, allowBrowserFallback = s.allowBrowserFallback) }
        }
        if (provider == null && cseFor(def.domain, s) == null) return null
        return Source(def.id, def.name, def.reliability, provider, def.domain, def.cats, def.membership)
    }

    fun forSite(site: CustomSiteEntity, s: AppSettings? = null): Source = Source(
        "site:${site.id}", site.name, 0.6,
        WebProvider(
            site.searchUrl,
            if (site.mode == "SELECTORS" && site.itemSelector.isNotBlank())
                Selectors(site.itemSelector, site.titleSelector, site.priceSelector, site.linkSelector, site.imageSelector)
            else null,
            site.useBrowser, s?.allowBrowserFallback ?: true,
        ),
        runCatching { java.net.URI(site.searchUrl.replace("{query}", "x")).host?.removePrefix("www.") }.getOrNull(),
    )
}

// ───────────────────────────── Demo ─────────────────────────────

/** Deterministic simulated marketplace: prices wobble over time and occasionally dip into a real "deal". */
class DemoProvider : Provider {
    override suspend fun search(q: SearchQuery): List<RawListing> {
        val seed = q.text.lowercase().hashCode()
        val base = 25 + Random(seed).nextInt(475) + Random(seed + 1).nextDouble()
        val bucket = System.currentTimeMillis() / (30 * 60_000L) // changes every 30 min
        val shops = listOf("Demo Mart", "BargainBarn", "TechTown", "MegaStore", "ValueHub", "PrimeSeller", "OutletOne")
        val conds = listOf("NEW", "NEW", "NEW", "REFURB", "USED", "NEW", "NEW")
        return shops.mapIndexed { i, shop ->
            val r = Random(seed * 31 + i)
            val bias = 0.93 + r.nextDouble() * 0.2
            val wobble = sin((bucket + i * 3) / 6.0) * 0.05
            val deal = Random(seed.toLong() * 17 + bucket * 7 + i).nextInt(100) < 14
            val factor = if (deal) 0.62 + Random(bucket + i).nextDouble() * 0.12 else 1.0
            val cond = conds[i]
            val condF = when (cond) { "REFURB" -> 0.82; "USED" -> 0.68; else -> 1.0 }
            val price = (base * bias * (1 + wobble) * factor * condF * 100).toLong() / 100.0
            val freeShip = i % 3 != 1
            RawListing(
                itemId = "demo-$seed-$i",
                title = "${q.text} (${if (cond == "NEW") "New" else cond.lowercase().replaceFirstChar { it.uppercase() }}) - $shop",
                price = price,
                shipping = if (freeShip) 0.0 else 5.99 + i,
                listPrice = if (cond == "NEW") (base * 1.15 * 100).toLong() / 100.0 else null,
                inStock = Random(seed + bucket + i).nextInt(100) > 8,
                condition = cond,
                url = "https://example.com/demo/${enc(q.text)}/$i",
                sellerRating = 0.75 + r.nextDouble() * 0.25,
                freeShipping = freeShip,
            )
        }
    }
}

/** Whether a store's API has accepted the saved keys since the app started (null = not tried yet). */
object ApiKeys {
    val accepted = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Boolean>>(emptyMap())
    fun set(store: String, ok: Boolean) { accepted.value = accepted.value + (store to ok) }
    fun forget(store: String) { accepted.value = accepted.value - store }
}

// ───────────────────────────── eBay ─────────────────────────────

class EbayProvider(private val appId: String, private val certId: String) : Provider {
    companion object {
        @Volatile private var token: String? = null
        @Volatile private var tokenExp = 0L
        @Volatile private var tokenFor = ""      // a token belongs to the keys it was issued for
    }

    /** Signs in with these keys now, ignoring any earlier token. Throws with the reason when eBay won't accept them. */
    suspend fun verify() { tokenExp = 0L; accessToken() }

    private suspend fun accessToken(): String {
        val keys = "$appId:$certId"
        val t = token
        if (t != null && tokenFor == keys && System.currentTimeMillis() < tokenExp) return t
        val basic = Base64.encodeToString("$appId:$certId".toByteArray(), Base64.NO_WRAP)
        val body = FormBody.Builder()
            .add("grant_type", "client_credentials")
            .add("scope", "https://api.ebay.com/oauth/api_scope").build()
        val req = Request.Builder().url("https://api.ebay.com/identity/v1/oauth2/token")
            .header("Authorization", "Basic $basic").post(body).build()
        val json = try { JSONObject(Http.get(req)) } catch (e: ProviderException) {
            // only eBay saying no counts against the keys: a busy or broken server says nothing about them
            if (e.message in listOf("HTTP 400", "HTTP 401", "HTTP 403")) ApiKeys.set("ebay", false)
            throw ProviderException("eBay auth failed (${e.message}) - check App ID / Cert ID")
        }
        val tok = json.getString("access_token")
        ApiKeys.set("ebay", true)
        token = tok
        tokenFor = keys
        tokenExp = System.currentTimeMillis() + (json.optLong("expires_in", 7200) - 120) * 1000
        return tok
    }

    /** Best Match first, then the cheapest listings above a price floor (see [com.dealhunter.app.engine.EbayRecall]): the bargains are not on page one of Best Match. */
    override suspend fun search(q: SearchQuery): List<RawListing> {
        val recall = com.dealhunter.app.engine.EbayRecall
        val best = call(q, null, 0)
        val typical = q.marketHint ?: recall.typicalOf(best.map { it.price })
        val floor = recall.priceFloor(typical) ?: return best
        // from the floor up to about 80% of the typical price, cheapest first (2 pages of 100 at most)
        var cheapest = emptyList<RawListing>()
        for (page in 0..(if (q.quick) 0 else 1)) {
            val list = try { call(q.copy(limit = 100), floor, page * 100) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { break }
            cheapest = recall.merge(cheapest, list)
            if (list.size < 100 || (list.maxOfOrNull { it.price } ?: 0.0) >= typical!! * 0.8) break
        }
        return recall.mergeCheap(best, cheapest)
    }

    /** [floor] != null: sorted by price (lowest first), price at least [floor]; [offset] pages through the results. */
    private suspend fun call(q: SearchQuery, floor: Double?, offset: Int): List<RawListing> {
        val filters = mutableListOf("buyingOptions:{FIXED_PRICE}")
        val lo = listOfNotNull(q.minPrice, floor).maxOrNull()
        // eBay only accepts a currency next to a price range (and warns otherwise); the marketplace header already means US dollars
        if (lo != null || q.maxPrice != null) {
            filters += "price:[${lo?.toInt() ?: ""}..${q.maxPrice?.toInt() ?: ""}]"
            filters += "priceCurrency:USD"
        }
        when (q.condition) { "NEW" -> filters += "conditions:{NEW}"; "USED" -> filters += "conditions:{USED}" }
        val url = "https://api.ebay.com/buy/browse/v1/item_summary/search?q=${enc(q.text)}&limit=${q.limit}" +
            (if (floor != null) "&sort=price" else "") + (if (offset > 0) "&offset=$offset" else "") + "&filter=${enc(filters.joinToString(","))}"
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer ${accessToken()}")
            .header("X-EBAY-C-MARKETPLACE-ID", "EBAY_US").build()
        val arr = JSONObject(Http.get(req)).optJSONArray("itemSummaries") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val price = o.optJSONObject("price")?.optString("value")?.toDoubleOrNull() ?: return@mapNotNull null
            val ship = o.optJSONArray("shippingOptions")?.optJSONObject(0)
                ?.optJSONObject("shippingCost")?.optString("value")?.toDoubleOrNull()
            val cond = o.optString("condition").lowercase()
            RawListing(
                itemId = o.optString("itemId"),
                title = o.optString("title"),
                price = price,
                shipping = ship,
                listPrice = o.optJSONObject("marketingPrice")?.optJSONObject("originalPrice")?.optString("value")?.toDoubleOrNull(),
                condition = when {
                    cond.contains("refurb") || cond.contains("certified") -> "REFURB"
                    cond.contains("new") -> "NEW"
                    cond.isBlank() -> "UNKNOWN"
                    else -> "USED"
                },
                url = o.optString("itemWebUrl"),
                imageUrl = o.optJSONObject("image")?.optString("imageUrl"),
                sellerRating = o.optJSONObject("seller")?.optString("feedbackPercentage")?.toDoubleOrNull()?.div(100.0),
                freeShipping = ship?.let { it == 0.0 },
            )
        }
    }
}

/**
 * eBay's search pages, read the way a browser shows them. Best Match hides the cheapest listings, so after the first page the cheapest
 * listings above a price floor are read too (once the alert knows its usual price, only that one page). Official, keyed access is
 * the better route (Settings > Stores > eBay): eBay's robots.txt asks automated clients not to read its search pages.
 */
class EbayWebProvider(private val base: String, private val allowBrowserFallback: Boolean) : Provider {
    private fun web(extra: String) = WebProvider(base + extra, null, useBrowser = false, allowBrowserFallback = allowBrowserFallback)

    override suspend fun search(q: SearchQuery): List<RawListing> {
        val recall = com.dealhunter.app.engine.EbayRecall
        var typical = q.marketHint
        var best: List<RawListing> = emptyList()
        // a first run does not know the usual price yet: Best Match (what eBay shows first) tells us
        if (recall.priceFloor(typical) == null) {
            best = web("").search(q)
            typical = recall.typicalOf(best.map { it.price })
            if (recall.priceFloor(typical) == null) return best
            // (requests to one site are already spaced 2.5-4.5 s apart by HostPacer)
        }
        val floor = recall.priceFloor(typical)!!
        // the deal band is from the floor up to about 80% of the typical price: read cheapest-first pages until the prices reach it (3 pages at most)
        val reach = typical!! * 0.8
        var cheapest = emptyList<RawListing>()
        // (eBay shows about 60 listings per page whatever is asked for, so up to 3 pages)
        for (page in 1..(if (q.quick) 1 else 3)) {
            val extra = recall.sortedParams(floor, q.condition) + (if (page > 1) "&_pgn=$page" else "")
            val list = try { web(extra).search(q.copy(limit = 120)) }
                catch (e: BotBlockException) { if (cheapest.isEmpty() && best.isEmpty()) throw e else break }
                catch (e: SlowDownException) { if (cheapest.isEmpty() && best.isEmpty()) throw e else return recall.mergeCheap(best, cheapest) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { break }
            cheapest = recall.merge(cheapest, list)
            if (list.size < 30 || (list.maxOfOrNull { it.price } ?: 0.0) >= reach) break
            // (requests to one site are already spaced 2.5-4.5 s apart by HostPacer)
        }
        // nothing came back from the sorted pages (an alert that knew its price): fall back to Best Match
        if (cheapest.size < 5 && best.isEmpty()) best = web("").search(q)
        return recall.mergeCheap(best, cheapest)
    }
}

// ───────────────────────────── Best Buy ─────────────────────────────

class BestBuyProvider(private val key: String) : Provider {
    override suspend fun search(q: SearchQuery): List<RawListing> {
        val words = q.text.split(Regex("\\s+")).filter { it.isNotBlank() }.take(6)
        if (words.isEmpty()) return emptyList()
        val clause = words.joinToString("&") { "search=${enc(it)}" }
        val show = "sku,name,salePrice,regularPrice,onlineAvailability,url,image,freeShipping,shippingCost,condition,customerReviewAverage"
        val url = "https://api.bestbuy.com/v1/products($clause)?apiKey=${enc(key)}&format=json&show=$show&pageSize=${q.limit}&sort=salePrice.asc"
        val arr = JSONObject(Http.get(Request.Builder().url(url).build())).optJSONArray("products") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val price = o.optDouble("salePrice", Double.NaN).takeIf { !it.isNaN() && it > 0 } ?: return@mapNotNull null
            val reg = o.optDouble("regularPrice", Double.NaN).takeIf { !it.isNaN() && it > price }
            val cond = o.optString("condition").lowercase()
            val rating = o.optDouble("customerReviewAverage", Double.NaN).takeIf { !it.isNaN() }
            RawListing(
                itemId = o.optString("sku"),
                title = o.optString("name"),
                price = price,
                shipping = if (o.optBoolean("freeShipping")) 0.0 else o.optDouble("shippingCost", Double.NaN).takeIf { !it.isNaN() },
                listPrice = reg,
                inStock = o.optBoolean("onlineAvailability", true),
                condition = when { cond.contains("refurb") -> "REFURB"; cond.contains("new") -> "NEW"; cond.isBlank() -> "NEW"; else -> "USED" },
                url = o.optString("url"),
                imageUrl = o.optString("image").ifBlank { null },
                sellerRating = rating?.div(5.0),
                freeShipping = o.optBoolean("freeShipping"),
            )
        }
    }
}

// ───────────────────────────── Walmart ─────────────────────────────

class WalmartProvider(private val consumerId: String, private val keyVersion: String, private val pem: String) : Provider {
    private fun sign(ts: String): String {
        val der = Base64.decode(
            pem.replace(Regex("-----[A-Z ]+-----"), "").replace(Regex("\\s"), ""), Base64.DEFAULT,
        )
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(key)
        sig.update("$consumerId\n$ts\n$keyVersion\n".toByteArray())
        return Base64.encodeToString(sig.sign(), Base64.NO_WRAP)
    }

    override suspend fun search(q: SearchQuery): List<RawListing> {
        val ts = System.currentTimeMillis().toString()
        val signature = try { sign(ts) } catch (e: Exception) {
            throw ProviderException("Walmart private key invalid (needs PKCS#8 PEM)")
        }
        val req = Request.Builder()
            .url("https://developer.api.walmart.com/api-proxy/service/affil/product/v2/search?query=${enc(q.text)}&numItems=${q.limit}")
            .header("WM_CONSUMER.ID", consumerId)
            .header("WM_CONSUMER.INTIMESTAMP", ts)
            .header("WM_SEC.KEY_VERSION", keyVersion)
            .header("WM_SEC.AUTH_SIGNATURE", signature)
            .header("Accept", "application/json").build()
        val arr = JSONObject(Http.get(req)).optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val price = o.optDouble("salePrice", Double.NaN).takeIf { !it.isNaN() && it > 0 } ?: return@mapNotNull null
            val msrp = o.optDouble("msrp", Double.NaN).takeIf { !it.isNaN() && it > price }
            val ship = o.optDouble("standardShipRate", Double.NaN).takeIf { !it.isNaN() }
            val free = o.optBoolean("freeShippingOver35Dollars") && price >= 35
            RawListing(
                itemId = o.optString("itemId"),
                title = o.optString("name"),
                price = price,
                shipping = if (free) 0.0 else ship,
                listPrice = msrp,
                inStock = o.optString("stock", "Available").equals("Available", true),
                condition = "NEW",
                url = o.optString("productUrl").ifBlank { o.optString("productTrackingUrl") },
                imageUrl = o.optString("mediumImage").ifBlank { o.optString("thumbnailImage") }.ifBlank { null },
                sellerRating = o.optDouble("customerRating", Double.NaN).takeIf { !it.isNaN() }?.div(5.0),
                freeShipping = free,
            )
        }
    }
}

// ───────────────────────────── Public deal feeds (no key, no bot check) ─────────────────────────────

/** Shared, cheap cache: every alert in a run reads the same small feeds once. Conditional requests make unchanged feeds almost free. */
object FeedCache {
    private class Entry(var etag: String?, var body: String, var at: Long, val modified: String? = null)
    private val entries = HashMap<String, Entry>()
    private val blockedUntil = HashMap<String, Long>()
    /** Sale announcements ("starts 12/3") seen in the feeds during this run, by link. */
    private val upcoming = LinkedHashMap<String, DealFeeds.UpcomingPost>()

    fun noteUpcoming(posts: List<DealFeeds.UpcomingPost>) = synchronized(upcoming) {
        posts.forEach { upcoming[it.url] = it }
        // bounded: the oldest announcements go first
        val it = upcoming.keys.iterator()
        while (upcoming.size > 200 && it.hasNext()) { it.next(); it.remove() }
    }
    fun upcomingSnapshot(): List<DealFeeds.UpcomingPost> = synchronized(upcoming) { upcoming.values.toList() }

    /** The site's name resolves only to this device or to nowhere. */
    fun refusedByBlocker(url: String): Boolean = runCatching {
        java.net.InetAddress.getAllByName(java.net.URI(url).host).all { it.isLoopbackAddress || it.isAnyLocalAddress }
    }.getOrDefault(false)

    /** [asked]: the user pulled to refresh, so a copy a few minutes old is checked with the site again (a conditional request). */
    suspend fun get(feed: DealFeeds.Feed, asked: Boolean = false): String? {
        val url = feed.url
        val e = synchronized(entries) { entries[url] }
        val now = System.currentTimeMillis()
        val keepMin = if (asked) maxOf(2, feed.ttlMin / 10) else feed.ttlMin
        if (e != null && now - e.at < keepMin * 60_000L) return e.body
        // A site that said "slow down" (HTTP 429/503) is left alone for 30 minutes; the last copy is used meanwhile.
        if ((synchronized(blockedUntil) { blockedUntil[url] } ?: 0L) > now) return e?.body
        // An ad blocker (hosts file or DNS) answers with the phone's own address. That is the user's choice: skip the feed quietly.
        if (withContext(Dispatchers.IO) { refusedByBlocker(url) }) {
            synchronized(blockedUntil) { blockedUntil[url] = now + 6 * 3_600_000L }
            return null
        }
        val b = Request.Builder().url(url).header("User-Agent", Http.UA).header("Accept", "application/rss+xml, application/xml;q=0.9, */*;q=0.5")
        e?.etag?.let { b.header("If-None-Match", it) }
        e?.modified?.let { b.header("If-Modified-Since", it) }
        return withContext(Dispatchers.IO) {
            Http.client.newCall(b.build()).execute().use { r ->
                when {
                    r.code == 304 && e != null -> { e.at = System.currentTimeMillis(); e.body }
                    r.isSuccessful -> {
                        val body = r.body?.string().orEmpty()
                        if (body.contains("<item", true)) synchronized(entries) { entries[url] = Entry(r.header("ETag"), body, System.currentTimeMillis(), r.header("Last-Modified")) }
                        body
                    }
                    else -> {
                        if (r.code == 429 || r.code == 503) synchronized(blockedUntil) { blockedUntil[url] = System.currentTimeMillis() + 30 * 60_000L }
                        e?.body   // serve the stale copy rather than nothing
                    }
                }
            }
        }
    }
}

/** Reads community deal posts (Slickdeals, DealNews, Ben's Bargains, TechBargains). These reach stores we cannot read directly (Target, Costco, Best Buy...). */
class DealFeedProvider : Provider {
    override suspend fun search(q: SearchQuery): List<RawListing> {
        val out = ArrayList<RawListing>()
        var okFeeds = 0
        var last: Exception? = null
        // one feed at a time, newest-needed first: gentle on the sites (DealNews asks for a pause between requests)
        for (f in DealFeeds.feedsFor(com.dealhunter.app.engine.QueryCategory.classify(q.text))) {
            try {
                val xml = FeedCache.get(f) ?: continue
                okFeeds++
                out += DealFeeds.parse(xml, f)
                FeedCache.noteUpcoming(DealFeeds.parseUpcoming(xml, f))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { last = e }
        }
        if (okFeeds == 0 && last != null) throw ProviderException("deal feeds unreachable (${last.message})")
        return out.distinctBy { it.itemId }
    }
}
