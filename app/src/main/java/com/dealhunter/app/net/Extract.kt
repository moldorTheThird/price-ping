package com.dealhunter.app.net

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Pulls products out of a page. Order: the user's own selectors, then a reader for that store's known layout,
 * then generic strategies (schema.org data, embedded JSON, microdata, product-card detection).
 * Prices are always classified by context (see [PriceText]) so coupons, delivery fees and list prices are never mistaken for the price.
 */
object Extract {
    fun parse(doc: Document, pageUrl: String, sel: Selectors?): List<RawListing> {
        val host = runCatching { java.net.URI(pageUrl).host.orEmpty() }.getOrDefault("")
        if (sel != null) {
            val r = clean(runCatching { bySelectors(doc, sel) }.getOrDefault(emptyList()))
            if (r.isNotEmpty()) return r
        }
        // A known store layout is authoritative: even "no products yet" must not fall through to guessing.
        StoreParsers.parse(host, doc, pageUrl)?.let { return clean(it) }
        val strategies = listOf<() -> List<RawListing>>(
            { jsonLd(doc, pageUrl) }, { embeddedJson(doc, pageUrl) }, { microdata(doc, pageUrl) }, { cards(doc, pageUrl) },
        )
        for (s in strategies) {
            val r = clean(runCatching { s() }.getOrDefault(emptyList()))
            if (r.isNotEmpty()) return r
        }
        return emptyList()
    }

    fun clean(list: List<RawListing>): List<RawListing> =
        list.filter { it.price > 0 && it.price.isFinite() && it.price < 1_000_000 && !StoreParsers.isJunkTitle(it.title) }
            .distinctBy { it.itemId }.take(60)
            .map { if (it.imageUrl != null && !realImage(it.imageUrl)) it.copy(imageUrl = null) else it }

    /** Placeholders that lazy-loading pages put where the photo will go (grey pixels, spacers, inline data, icons). */
    fun realImage(u: String): Boolean {
        val l = u.lowercase()
        return l.startsWith("http") && listOf("grey-pixel", "transparent-pixel", "spacer", "blank.gif", "placeholder", "loading", "1x1", "pixel.gif").none { it in l } && !l.endsWith(".svg")
    }

    fun bySelectors(doc: Document, s: Selectors): List<RawListing> =
        doc.select(s.item).mapNotNull { el ->
            val title = (if (s.title.isBlank()) el.text() else el.selectFirst(s.title)?.text()).orEmpty().trim()
            val reading = PriceText.read(el.selectFirst(s.price.ifBlank { "*" })?.text())
            val price = reading.price ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            val link = (if (s.link.isBlank()) el.selectFirst("a[href]") else el.selectFirst(s.link) ?: el.selectFirst("a[href]"))?.absUrl("href").orEmpty()
            val img = (if (s.image.isBlank()) el.selectFirst("img") else el.selectFirst(s.image))?.let { it.absUrl("src").ifBlank { it.absUrl("data-src") } }
            RawListing(
                itemId = link.ifBlank { title }, title = title, price = price, priceMax = reading.priceMax, listPrice = reading.listPrice,
                url = link.ifBlank { doc.location() }, imageUrl = img?.ifBlank { null }, blurb = PriceText.normalize(el.text()).take(320),
            )
        }

    private fun jsonLd(doc: Document, pageUrl: String): List<RawListing> {
        val out = mutableListOf<RawListing>()
        for (s in doc.select("script[type=application/ld+json]")) {
            val parsed = try { JSONTokener(s.data()).nextValue() } catch (_: Exception) { continue }
            walk(parsed) { o -> productFromLd(o, pageUrl)?.let { out += it } }
        }
        return out
    }

    private fun productFromLd(o: JSONObject, pageUrl: String): RawListing? {
        val type = o.opt("@type")?.toString().orEmpty()
        if (!type.contains("Product")) return null
        val name = o.optString("name").ifBlank { return null }
        val offers = o.opt("offers")
        val offer = when (offers) { is JSONArray -> offers.optJSONObject(0); is JSONObject -> offers; else -> null } ?: return null
        val low = parsePrice(offer.opt("lowPrice")?.toString())
        val high = parsePrice(offer.opt("highPrice")?.toString())
        val price = parsePrice(offer.opt("price")?.toString()) ?: low ?: return null
        val avail = offer.optString("availability")
        val img = o.opt("image")?.let { if (it is JSONArray) it.optString(0) else if (it is JSONObject) it.optString("url") else it.toString() }
        val cond = offer.optString("itemCondition").lowercase()
        val rating = o.optJSONObject("aggregateRating")
        return RawListing(
            itemId = o.optString("sku").ifBlank { o.optString("url").ifBlank { name } },
            title = name, price = price, priceMax = high?.takeIf { it > price * 1.02 },
            inStock = avail.isBlank() || avail.contains("InStock", true) || avail.contains("LimitedAvailability", true),
            condition = when { cond.contains("refurb") -> "REFURB"; cond.contains("used") -> "USED"; cond.contains("new") -> "NEW"; else -> "UNKNOWN" },
            url = o.optString("url").ifBlank { offer.optString("url") }.ifBlank { pageUrl },
            imageUrl = img?.ifBlank { null },
            itemRating = rating?.optDouble("ratingValue", Double.NaN)?.takeIf { !it.isNaN() },
            ratingCount = rating?.optInt("reviewCount", 0)?.takeIf { it > 0 } ?: rating?.optInt("ratingCount", 0)?.takeIf { it > 0 },
            seller = offer.optJSONObject("seller")?.optString("name")?.ifBlank { null },
        )
    }

    private val priceKeys = listOf("currentPrice", "salePrice", "price", "priceValue", "offerPrice", "finalPrice", "currentPriceValue")
    private val nameKeys = listOf("name", "title", "productName", "description")

    /** __NEXT_DATA__ / app-state JSON: any object that has both a name-like and a price-like field. */
    private fun embeddedJson(doc: Document, pageUrl: String): List<RawListing> {
        val out = mutableListOf<RawListing>()
        for (s in doc.select("script#__NEXT_DATA__, script[type=application/json], script[id*=state i], script[id*=data i]")) {
            val parsed = try { JSONTokener(s.data()).nextValue() } catch (_: Exception) { continue }
            walk(parsed) { o ->
                val name = nameKeys.firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.length in 8..220 && !it.startsWith("{") } } ?: return@walk
                val price = priceKeys.firstNotNullOfOrNull { k ->
                    when (val v = o.opt(k)) {
                        is Number -> v.toDouble().takeIf { it > 0 }
                        is String -> parsePrice(v)
                        is JSONObject -> parsePrice(v.opt("value")?.toString() ?: v.opt("price")?.toString() ?: v.opt("current")?.toString())
                        else -> null
                    }
                } ?: return@walk
                val url = listOf("url", "link", "productUrl", "canonicalUrl", "href").firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.isNotBlank() } }
                    ?.let { runCatching { java.net.URI(pageUrl).resolve(it).toString() }.getOrDefault(it) } ?: pageUrl
                val img = listOf("image", "imageUrl", "thumbnail", "thumbnailUrl").firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.startsWith("http") } }
                out += RawListing(itemId = url.takeIf { it != pageUrl } ?: name, title = name, price = price, url = url, imageUrl = img)
            }
            if (out.size >= 40) break
        }
        return out
    }

    private fun microdata(doc: Document, pageUrl: String): List<RawListing> =
        doc.select("[itemtype*=Product]").mapNotNull { el ->
            val name = el.selectFirst("[itemprop=name]")?.let { it.attr("content").ifBlank { it.text() } } ?: return@mapNotNull null
            val pEl = el.selectFirst("[itemprop=price]") ?: return@mapNotNull null
            val price = parsePrice(pEl.attr("content").ifBlank { pEl.text() }) ?: return@mapNotNull null
            val link = el.selectFirst("a[href]")?.absUrl("href").orEmpty().ifBlank { pageUrl }
            RawListing(itemId = link.takeIf { it != pageUrl } ?: name, title = name, price = price, url = link, imageUrl = el.selectFirst("img")?.absUrl("src")?.ifBlank { null })
        }

    private val moneyHint = Regex("""\$\s?\d""")

    /** Generic product-card detector: the smallest block containing a link, a real title and a price. */
    private fun cards(doc: Document, pageUrl: String): List<RawListing> {
        val accepted = mutableListOf<Element>()
        val out = mutableListOf<RawListing>()
        val deadline = System.nanoTime() + 1_500_000_000L   // never burn more than ~1.5 s of CPU on one page
        for ((n, el) in doc.select("li, article, div").withIndex()) {
            if (out.size >= 40 || n > 6000 || System.nanoTime() > deadline) break
            val text = el.text()
            if (text.length > 900 || text.length < 12 || !moneyHint.containsMatchIn(text)) continue
            val amounts = PriceText.amounts(text)
            if (amounts.isEmpty() || amounts.size > 8) continue
            val link = el.selectFirst("a[href]") ?: continue
            if (accepted.any { it === el || el.parents().contains(it) || it.parents().contains(el) }) continue
            // prefer the smallest container: skip if a child element alone also qualifies
            if (el.children().any { c -> moneyHint.containsMatchIn(c.text()) && c.selectFirst("a[href]") != null && c.text().length < text.length * 0.9 && c.children().isNotEmpty() && c.text().length > 12 }) continue
            val title = listOf(el.select("h1,h2,h3,h4,[class*=title i],[class*=name i]").map { it.text() }, listOf(link.attr("title"), link.text()))
                .flatten().map { it.trim() }.firstOrNull { it.length >= 12 && !StoreParsers.isJunkTitle(it) } ?: continue
            val reading = PriceText.read(text)
            val price = reading.price ?: continue
            accepted += el
            val href = link.absUrl("href").ifBlank { pageUrl }
            out += RawListing(
                itemId = href, title = title.take(200), price = price, priceMax = reading.priceMax, listPrice = reading.listPrice,
                shipping = reading.shipping, couponPrice = reading.couponPrice, url = href,
                imageUrl = el.selectFirst("img")?.absUrl("src")?.ifBlank { null }, blurb = PriceText.normalize(text).take(320),
            )
        }
        return out
    }

    private fun walk(node: Any?, visit: (JSONObject) -> Unit) {
        when (node) {
            is JSONObject -> { visit(node); node.keys().forEach { walk(node.opt(it), visit) } }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), visit)
        }
    }
}
