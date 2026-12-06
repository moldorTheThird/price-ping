package com.dealhunter.app.engine

import org.json.JSONArray
import org.json.JSONObject

/**
 * The file "Export alerts and settings" writes, and reads back. It holds what the user set up: alerts, own sites, saved picks,
 * purchases, dismissed deals and preferences. It never holds store keys or sign-ins. A file being read is untrusted: anything
 * that does not fit is skipped. Pure (no Android) so the desktop lab tests it.
 */
object Backup {
    const val APP = "price-ping"
    const val VERSION = 1
    const val MAX_CHARS = 4_000_000
    private const val MAX_ROWS = 1000

    data class Alert(
        val ref: Long, val name: String, val query: String, val exclude: String, val minPrice: Double?, val maxPrice: Double?,
        val condition: String, val retailers: String, val sensitivity: Int, val minScore: Int, val enabled: Boolean,
        val createdAt: Long, val sound: String?, val targetPrice: Double?,
    )
    data class Site(val name: String, val searchUrl: String, val mode: String, val item: String, val title: String, val price: String,
                    val link: String, val image: String, val enabled: Boolean, val useBrowser: Boolean)
    data class Purchase(val alertRef: Long?, val itemKey: String, val retailerId: String, val retailerName: String, val title: String, val url: String,
                        val imageUrl: String?, val paid: Double, val boughtAt: Long, val windowDays: Int, val kind: String, val status: String)
    data class Pick(val itemKey: String, val title: String, val price: Double, val wasPrice: Double?, val store: String?, val url: String,
                    val imageUrl: String?, val interest: String?, val score: Int, val reasons: String, val source: String, val postedAt: Long, val summary: String)
    data class Dismissed(val alertRef: Long, val itemKey: String, val fingerprint: String, val title: String, val retailerName: String, val ts: Long)

    /** [settings]: plain values by name (Boolean, Int, String or a list of strings). */
    data class Data(
        val alerts: List<Alert> = emptyList(), val sites: List<Site> = emptyList(), val purchases: List<Purchase> = emptyList(),
        val picks: List<Pick> = emptyList(), val dismissed: List<Dismissed> = emptyList(), val settings: Map<String, Any> = emptyMap(),
    )

    private fun obj(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (k, v) -> if (v != null) put(k, v) } }
    private fun <T> array(list: List<T>, f: (T) -> JSONObject) = JSONArray().apply { list.forEach { put(f(it)) } }

    fun encode(d: Data): String = obj(
        "app" to APP, "version" to VERSION,
        "alerts" to array(d.alerts) { a ->
            obj("ref" to a.ref, "name" to a.name, "query" to a.query, "exclude" to a.exclude, "minPrice" to a.minPrice, "maxPrice" to a.maxPrice,
                "condition" to a.condition, "retailers" to a.retailers, "sensitivity" to a.sensitivity, "minScore" to a.minScore,
                "enabled" to a.enabled, "createdAt" to a.createdAt, "sound" to a.sound, "targetPrice" to a.targetPrice)
        },
        "sites" to array(d.sites) { s ->
            obj("name" to s.name, "searchUrl" to s.searchUrl, "mode" to s.mode, "item" to s.item, "title" to s.title, "price" to s.price,
                "link" to s.link, "image" to s.image, "enabled" to s.enabled, "useBrowser" to s.useBrowser)
        },
        "purchases" to array(d.purchases) { p ->
            obj("alertRef" to p.alertRef, "itemKey" to p.itemKey, "retailerId" to p.retailerId, "retailerName" to p.retailerName, "title" to p.title,
                "url" to p.url, "imageUrl" to p.imageUrl, "paid" to p.paid, "boughtAt" to p.boughtAt, "windowDays" to p.windowDays, "kind" to p.kind, "status" to p.status)
        },
        "picks" to array(d.picks) { p ->
            obj("itemKey" to p.itemKey, "title" to p.title, "price" to p.price, "wasPrice" to p.wasPrice, "store" to p.store, "url" to p.url,
                "imageUrl" to p.imageUrl, "interest" to p.interest, "score" to p.score, "reasons" to p.reasons, "source" to p.source, "postedAt" to p.postedAt, "summary" to p.summary)
        },
        "dismissed" to array(d.dismissed) { x ->
            obj("alertRef" to x.alertRef, "itemKey" to x.itemKey, "fingerprint" to x.fingerprint, "title" to x.title, "retailerName" to x.retailerName, "ts" to x.ts)
        },
        "settings" to JSONObject().apply { d.settings.forEach { (k, v) -> put(k, if (v is Collection<*>) JSONArray(v.toList()) else v) } },
    ).toString(1)

    // ---- reading: every value is checked; a row that does not fit is dropped ----

    private fun JSONObject.str(k: String, max: Int = 500): String = (opt(k) as? String).orEmpty().take(max)
    private fun JSONObject.strOrNull(k: String, max: Int = 500): String? = str(k, max).ifBlank { null }
    private fun JSONObject.num(k: String): Double? = (opt(k) as? Number)?.toDouble()?.takeIf { !it.isNaN() && !it.isInfinite() }
    private fun JSONObject.price(k: String): Double? = num(k)?.takeIf { it > 0 && it < 10_000_000 }
    private fun JSONObject.long(k: String): Long = (opt(k) as? Number)?.toLong()?.coerceAtLeast(0) ?: 0
    private fun JSONObject.int(k: String, d: Int, range: IntRange): Int = ((opt(k) as? Number)?.toInt() ?: d).coerceIn(range.first, range.last)
    private fun JSONObject.bool(k: String, d: Boolean): Boolean = opt(k) as? Boolean ?: d
    private fun web(url: String) = url.startsWith("https://", true) || url.startsWith("http://", true)

    private fun <T : Any> JSONObject.rows(k: String, f: (JSONObject) -> T?): List<T> {
        val a = optJSONArray(k) ?: return emptyList()
        return (0 until minOf(a.length(), MAX_ROWS)).mapNotNull { i -> a.optJSONObject(i)?.let(f) }
    }

    /** Null when the text is not a Price Ping export (or one from a newer version that cannot be read). */
    fun decode(text: String): Data? {
        if (text.length > MAX_CHARS) return null
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (root.str("app") != APP || root.int("version", 0, 0..1000) !in 1..VERSION) return null
        val alerts = root.rows("alerts") { o ->
            val q = o.str("query", 200).trim()
            if (q.isEmpty()) null else Alert(
                o.long("ref"), o.str("name", 80).ifBlank { q.take(80) }, q, o.str("exclude"), o.price("minPrice"), o.price("maxPrice"),
                o.str("condition").takeIf { it in listOf("ANY", "NEW", "USED") } ?: "ANY", o.str("retailers", 1000),
                o.int("sensitivity", 50, 0..100), o.int("minScore", 70, 0..100), o.bool("enabled", true), o.long("createdAt"),
                // a sound file picked on another phone is not on this one
                o.strOrNull("sound", 40)?.takeIf { it == "silent" }, o.price("targetPrice"),
            )
        }
        val sites = root.rows("sites") { o ->
            val url = o.str("searchUrl", 2000)
            if (!web(url) || "{query}" !in url) null else Site(
                o.str("name", 80).ifBlank { "My site" }, url, if (o.str("mode") == "SELECTORS") "SELECTORS" else "AUTO",
                o.str("item"), o.str("title"), o.str("price"), o.str("link"), o.str("image"), o.bool("enabled", true), o.bool("useBrowser", false),
            )
        }
        val purchases = root.rows("purchases") { o ->
            val url = o.str("url", 2000); val paid = o.price("paid") ?: return@rows null
            if (o.str("title").isBlank() || (url.isNotEmpty() && !web(url))) null else Purchase(
                (o.opt("alertRef") as? Number)?.toLong(), o.str("itemKey"), o.str("retailerId", 100), o.str("retailerName", 100), o.str("title"), url,
                o.strOrNull("imageUrl", 2000)?.takeIf(::web), paid, o.long("boughtAt"), o.int("windowDays", 30, 0..3650),
                if (o.str("kind") == "RETURN") "RETURN" else "ADJUST", o.str("status").takeIf { it in listOf("watching", "claimed", "ended") } ?: "ended",
            )
        }
        val picks = root.rows("picks") { o ->
            val url = o.str("url", 2000); val price = o.price("price") ?: return@rows null
            if (o.str("itemKey").isBlank() || o.str("title").isBlank() || !web(url)) null else Pick(
                o.str("itemKey"), o.str("title"), price, o.price("wasPrice"), o.strOrNull("store", 100), url, o.strOrNull("imageUrl", 2000)?.takeIf(::web),
                o.strOrNull("interest", 50), o.int("score", 0, 0..100), o.str("reasons", 2000), o.str("source", 100), o.long("postedAt"), o.str("summary", 2000),
            )
        }
        val dismissed = root.rows("dismissed") { o ->
            if (o.str("itemKey").isBlank()) null else Dismissed(o.long("alertRef"), o.str("itemKey"), o.str("fingerprint"), o.str("title"), o.str("retailerName", 100), o.long("ts"))
        }
        val settings = LinkedHashMap<String, Any>()
        root.optJSONObject("settings")?.let { o ->
            o.keys().asSequence().take(200).forEach { k ->
                when (val v = o.opt(k)) {
                    is Boolean -> settings[k] = v
                    is Int -> settings[k] = v
                    is String -> settings[k] = v.take(2000)
                    is JSONArray -> settings[k] = (0 until minOf(v.length(), 200)).mapNotNull { v.opt(it) as? String }
                }
            }
        }
        return Data(alerts, sites, purchases, picks, dismissed, settings)
    }

    /** Whether two alerts would search for and keep the same things. */
    fun sameAlert(a: Alert, b: Alert): Boolean =
        a.query.trim().equals(b.query.trim(), true) && a.exclude.trim().equals(b.exclude.trim(), true) && a.minPrice == b.minPrice &&
            a.maxPrice == b.maxPrice && a.condition == b.condition && a.retailers == b.retailers
}
