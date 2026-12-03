package com.dealhunter.app.net

import java.text.Normalizer

/**
 * A listing's identity must survive from one check to the next. Store links carry tracking parameters that change on
 * every request, so the identity is the store's own product id (ASIN, eBay item number, SKU...) - never the raw URL.
 * This is what makes "dismissed" and "already notified" stick.
 */
object ItemKey {
    private val idPatterns: List<Pair<String, Regex>> = listOf(
        "ebay.com" to Regex("""/itm/(?:[^/?#]*/)?(\d{9,})"""),
        "amazon." to Regex("""/(?:dp|gp/product|gp/aw/d|product)/([A-Z0-9]{10})"""),
        "newegg.com" to Regex("""/p/([A-Za-z0-9][A-Za-z0-9-]{5,})"""),
        "walmart.com" to Regex("""/ip/(?:[^/?#]+/)?(\d{6,})"""),
        "bestbuy.com" to Regex("""[?&]skuId=(\d+)|/(\d{6,8})\.p\b"""),
        "target.com" to Regex("""/A-(\d+)"""),
    )
    private val simpleId = Regex("""^[A-Za-z0-9][A-Za-z0-9_.-]{4,60}$""")

    private fun host(url: String): String = runCatching { java.net.URI(url).host.orEmpty().lowercase() }.getOrDefault("")

    fun canonical(retailerId: String, raw: RawListing): String = canonical(retailerId, raw.url, raw.itemId, raw.title)

    fun canonical(retailerId: String, url: String, itemId: String, title: String): String {
        // 1) the id the parser already extracted, when it looks like a real id (not a URL / title)
        if (simpleId.matches(itemId) && !itemId.startsWith("http")) return "$retailerId:${itemId.lowercase()}"
        // 2) the id inside the URL
        val h = host(url)
        for ((marker, rx) in idPatterns) {
            if (h.contains(marker)) {
                val m = rx.find(url)
                val id = m?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
                if (id != null) return "$retailerId:${id.lowercase()}"
            }
        }
        // 3) host + path, query and fragment stripped
        val path = runCatching { java.net.URI(url).path.orEmpty() }.getOrDefault("")
        if (h.isNotEmpty() && path.length > 1) return "$retailerId:$h${path.trimEnd('/').lowercase()}"
        // 4) last resort: the title
        return "$retailerId:t:${fingerprint(retailerId, title)}"
    }

    /** Store + normalised title: still recognises the same product if the store changes its link format. */
    fun fingerprint(retailerId: String, title: String): String {
        val t = Normalizer.normalize(title, Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "").lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().replace(Regex("\\s+"), " ")
        return "$retailerId|" + t.take(90)
    }
}
