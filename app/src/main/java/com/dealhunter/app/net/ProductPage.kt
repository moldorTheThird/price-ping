package com.dealhunter.app.net

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Reads ONE product page (the page a deal links to) for what the store shows right now: price, "was" price, stock and photos.
 * Uses what stores publish for search engines and link previews (schema.org JSON-LD, Open Graph, microdata), plus a few
 * store layouts. Pure: no Android, so the desktop lab tests it on saved pages.
 */
object ProductPage {
    data class Snapshot(
        val title: String?,
        val price: Double?,
        val listPrice: Double?,
        val inStock: Boolean?,
        val images: List<String>,
        val currency: String?,
        /** Where the price came from, for the UI ("structured data", "page layout"...). */
        val source: String,
        /** The page publishes several prices for the product (other sellers, a "from" price): [price] is one of them, not necessarily the one shown. */
        val ambiguous: Boolean = false,
        /** "NEW", "REFURB" or "USED" when the page says which condition the price is for. */
        val condition: String? = null,
    ) {
        val hasPrice get() = price != null

        /**
         * The price to compare a search card with, or null when this page cannot settle it: several sellers' prices, or a price for a
         * different condition (a refurbished offer on the page of a new item). A guess here would "correct" a right price into a wrong one.
         */
        fun priceFor(cardCondition: String): Double? {
            if (price == null || ambiguous) return null
            fun grp(c: String?) = when (c?.uppercase()) { null, "", "UNKNOWN", "ANY" -> null; "NEW" -> "NEW"; "REFURB", "REFURBISHED", "RENEWED", "OPEN_BOX" -> "REFURB"; else -> "USED" }
            val pg = grp(condition); val cd = grp(cardCondition)
            return if (pg != null && cd != null && pg != cd) null else price
        }
    }

    fun parse(html: String, url: String): Snapshot = parse(Jsoup.parse(html.take(3_000_000), url), url)

    fun parse(doc: Document, url: String): Snapshot {
        val images = LinkedHashSet<String>()
        var title: String? = null; var price: Double? = null; var list: Double? = null; var stock: Boolean? = null; var cur: String? = null
        var ambiguous = false; var condition: String? = null
        var source = "none"

        // 1) schema.org Product / Offer (what Google reads)
        val all = doc.select("script[type=application/ld+json]").flatMap { sc ->
            runCatching { JSONTokener(sc.data().trim()).nextValue() }.getOrNull()?.let { products(it) } ?: emptyList()
        }
        // A product family (sizes / colours) lists every variant with its own price: use the one this page is for.
        val path = url.substringBefore('?').substringBefore('#').trimEnd('/').lowercase()
        fun isThisPage(p: JSONObject): Boolean {
            val sku = p.optString("sku").lowercase()
            val offerUrl = (p.optJSONObject("offers")?.optString("url") ?: p.optString("url")).substringBefore('?').trimEnd('/').lowercase()
            return (offerUrl.isNotBlank() && offerUrl == path) || (sku.length >= 4 && path.endsWith("/$sku"))
        }
        val ordered = all.filter { isThisPage(it) } + all.filterNot { isThisPage(it) }
        run {
            for (p in ordered) {
                if (title == null) title = p.optString("name").takeIf { it.isNotBlank() }
                imagesOf(p.opt("image")).forEach { images += abs(it, url) }
                val (offer, amb) = offerChoice(p.opt("offers"))
                if (price == null && offer != null) {
                    ambiguous = amb
                    condition = conditionOf(offer.optString("itemCondition"))
                    price = num(offer.opt("price")) ?: num(offer.opt("lowPrice")) ?: num(offer.optJSONObject("priceSpecification")?.opt("price"))
                    if (price != null) source = "structured data"
                    cur = offer.optString("priceCurrency").ifBlank { null }
                    val av = offer.optString("availability").lowercase()
                    if (av.isNotBlank()) stock = !(av.contains("outofstock") || av.contains("soldout") || av.contains("discontinued"))
                    // a strike-through "list" price some stores publish as a second priceSpecification
                    val specs = offer.optJSONArray("priceSpecification")
                    if (specs != null) for (i in 0 until specs.length()) specs.optJSONObject(i)?.let { sp ->
                        if (sp.optString("priceType").contains("ListPrice", true) || sp.optString("priceType").contains("StrikethroughPrice", true)) list = num(sp.opt("price"))
                        else if (price == null) price = num(sp.opt("price"))
                    }
                }
            }
        }
        // 2) store layouts for the biggest stores whose price is not in structured data
        val host = runCatching { java.net.URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        if (price == null && "amazon." in host) {
            // the price to pay: its accessible label, else the visible whole + fraction, else any non-empty offscreen price in the buy box
            val ptp = doc.selectFirst(".priceToPay, .apex-pricetopay-value")
            price = parsePrice(doc.selectFirst("#apex-pricetopay-accessibility-label")?.text())
                ?: ptp?.let { e -> e.selectFirst(".a-price-whole")?.text()?.let { w -> parsePrice(w.trimEnd('.') + "." + (e.selectFirst(".a-price-fraction")?.text() ?: "00")) } }
                ?: doc.select("#corePrice_feature_div .a-offscreen, #corePriceDisplay_desktop_feature_div .a-offscreen, .priceToPay .a-offscreen, #tp_price_block_total_price_ww .a-offscreen, #priceblock_ourprice, #priceblock_dealprice")
                    .firstNotNullOfOrNull { parsePrice(it.text()) }
            list = list ?: doc.select(".basisPrice .a-offscreen, .apex-basisprice-value .a-offscreen, .a-price[data-a-strike=true] .a-offscreen").firstNotNullOfOrNull { parsePrice(it.text()) }
            if (price != null) source = "page layout"
            // desktop layout (#landingImage) and mobile layout (img#main-image-N, one per photo)
            doc.select("#landingImage, #imgBlkFront, img[id^=main-image]").forEach { im ->
                (im.attr("data-old-hires").ifBlank { im.attr("data-midres-replacement") }.ifBlank { im.attr("src") })
                    .takeIf { it.startsWith("http") && "grey-pixel" !in it }?.let { images += it }
            }
            if (stock == null) doc.selectFirst("#availability")?.text()?.lowercase()?.let { stock = !(it.contains("unavailable") || it.contains("out of stock")) }
        }
        if (price == null && "ebay." in host) {
            price = parsePrice(doc.selectFirst(".x-price-primary .ux-textspans, [itemprop=price]")?.let { it.attr("content").ifBlank { it.text() } })
            if (price != null) source = "page layout"
            doc.select(".ux-image-carousel-item img, .ux-image-magnify__image--original").forEach { im ->
                (im.attr("data-zoom-src").ifBlank { im.attr("src") }).takeIf { it.startsWith("http") }?.let { images += it }
            }
        }
        if (price == null && "walmart." in host) {
            // the product's own price block; the page data also holds sponsored products' prices, so it is not searched blindly
            val wrap = doc.selectFirst("[data-testid=price-wrap]")
            price = wrap?.selectFirst("[itemprop=price]")?.let { parsePrice(it.attr("content").ifBlank { it.text() }) }
            if (price != null) source = "page layout"
            list = list ?: wrap?.select(".strike, [class*=strike], s")?.firstNotNullOfOrNull { parsePrice(it.text()) }?.takeIf { lp -> price == null || lp > price!! }
        }
        // Walmart says whether this product (not the sponsored ones around it) is in stock in its page data
        if (stock == null && "walmart." in host) stock = walmartStock(doc)
        // 3) microdata / Open Graph product tags
        if (price == null) {
            price = num(meta(doc, "product:price:amount") ?: meta(doc, "og:price:amount")
                ?: doc.selectFirst("[itemprop=price]")?.let { it.attr("content").ifBlank { it.text() } })
            if (price != null) source = "page tags"
            cur = cur ?: meta(doc, "product:price:currency") ?: meta(doc, "og:price:currency")
        }
        if (stock == null) meta(doc, "product:availability")?.lowercase()?.let { stock = !it.contains("out") }
        meta(doc, "og:image")?.let { images += abs(it, url) }
        meta(doc, "twitter:image")?.let { images += abs(it, url) }
        title = title ?: meta(doc, "og:title") ?: doc.title().takeIf { it.isNotBlank() }
        val clean = images.filter { it.startsWith("http") && !it.endsWith(".svg") && !it.contains("sprite", true) && !it.contains("logo", true) }.take(8)
        return Snapshot(title?.take(200), price?.takeIf { it > 0 && it.isFinite() }, list?.takeIf { lp -> price == null || lp > price!! }, stock, clean, cur, source,
            ambiguous = ambiguous && source == "structured data", condition = condition)
    }

    private fun walmartStock(doc: Document): Boolean? = runCatching {
        var o: JSONObject? = JSONObject(doc.selectFirst("script#__NEXT_DATA__")?.data().orEmpty())
        for (k in listOf("props", "pageProps", "initialData", "data", "product")) o = o?.optJSONObject(k)
        when (o?.optString("availabilityStatus")) { "IN_STOCK" -> true; "OUT_OF_STOCK" -> false; else -> null }
    }.getOrNull()

    private fun meta(doc: Document, prop: String): String? =
        doc.selectFirst("meta[property=$prop], meta[name=$prop]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }

    private fun abs(u: String, base: String): String = runCatching { java.net.URI(base).resolve(u.trim()).toString() }.getOrDefault(u)

    private fun num(v: Any?): Double? = when (v) {
        null, JSONObject.NULL -> null
        is Number -> v.toDouble()
        is String -> if (v.trim().startsWith("-")) null else parsePrice(v)
        else -> null
    }?.takeIf { it > 0 && it.isFinite() }

    /** All Product objects in a JSON-LD document (arrays, @graph, ProductGroup variants). */
    private fun products(v: Any?): List<JSONObject> = when (v) {
        is JSONArray -> (0 until v.length()).flatMap { products(v.opt(it)) }
        is JSONObject -> {
            val t = v.opt("@type").let { if (it is JSONArray) (0 until it.length()).joinToString(" ") { i -> it.optString(i) } else it?.toString().orEmpty() }
            val here = if (t.contains("Product", true)) listOf(v) else emptyList()
            here + products(v.opt("@graph")) + (if (t.contains("ProductGroup", true)) products(v.opt("hasVariant")) else emptyList())
        }
        else -> emptyList()
    }

    private fun conditionOf(c: String): String? = when {
        c.isBlank() -> null
        c.contains("New", true) -> "NEW"
        c.contains("Refurb", true) -> "REFURB"
        c.contains("Used", true) || c.contains("Damaged", true) -> "USED"
        else -> null
    }

    /**
     * The offer a shopper is looking at, and whether the page leaves doubt about it. Several offers at different prices (other sellers,
     * used and new), or an AggregateOffer whose low and high prices differ, mean the number is a "from" price - the store's page shows
     * something else - so the answer is flagged ambiguous rather than guessing the cheapest.
     */
    private fun offerChoice(v: Any?): Pair<JSONObject?, Boolean> = when (v) {
        is JSONArray -> {
            val offers = (0 until v.length()).mapNotNull { v.optJSONObject(it) }
            val inStockNew = offers.filter { conditionOf(it.optString("itemCondition")).let { c -> c == null || c == "NEW" } }
            val live = inStockNew.filter { !it.optString("availability").lowercase().let { a -> a.contains("outofstock") || a.contains("soldout") } }
            val group = live.ifEmpty { inStockNew }.ifEmpty { offers }
            val prices = group.mapNotNull { num(it.opt("price")) ?: num(it.opt("lowPrice")) }.distinct()
            // other conditions (a used copy at $60) and sold-out offers do not compete with the new, available one; several new ones at different prices do
            val mixed = prices.size >= 2 && (prices.maxOrNull()!! - prices.minOrNull()!!) > prices.minOrNull()!! * 0.02
            group.firstOrNull() to mixed
        }
        is JSONObject -> if (v.has("offers") && !v.has("price") && !v.has("lowPrice")) offerChoice(v.opt("offers")) else {
            val lo = num(v.opt("lowPrice")); val hi = num(v.opt("highPrice"))
            v to (!v.has("price") && lo != null && hi != null && hi > lo * 1.01)
        }
        else -> null to false
    }

    private fun offerOf(v: Any?): JSONObject? = when (v) {
        is JSONArray -> (0 until v.length()).mapNotNull { v.optJSONObject(it) }.minByOrNull { num(it.opt("price")) ?: Double.MAX_VALUE }
        is JSONObject -> if (v.has("offers") && !v.has("price") && !v.has("lowPrice")) offerOf(v.opt("offers")) else v
        else -> null
    }

    private fun imagesOf(v: Any?): List<String> = when (v) {
        is String -> listOf(v)
        is JSONArray -> (0 until v.length()).flatMap { imagesOf(v.opt(it)) }
        is JSONObject -> listOfNotNull(v.optString("url").ifBlank { v.optString("contentUrl") }.ifBlank { null })
        else -> emptyList()
    }
}
