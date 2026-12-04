package com.dealhunter.app.net

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Readers for each store's real search-result layout. They return null when the page isn't that store's layout
 * (so the caller falls back to generic strategies), and an empty list when it is but holds no products yet.
 */
object StoreParsers {
    fun parse(host: String, doc: Document, pageUrl: String): List<RawListing>? = runCatching {
        when {
            host.endsWith("ebay.com") -> ebay(doc)
            host.contains("amazon.") -> amazon(doc)
            host.endsWith("newegg.com") -> newegg(doc)
            host.endsWith("walmart.com") -> walmart(doc, pageUrl)
            host.endsWith("bestbuy.com") -> bestbuy(doc)
            host.endsWith("microcenter.com") -> microcenter(doc)
            host.endsWith("bhphotovideo.com") -> bhphoto(doc)
            host.endsWith("dell.com") -> dell(doc)
            host.endsWith("gamestop.com") -> gamestop(doc)
            host.endsWith("lowes.com") -> lowes(doc)
            host.endsWith("officedepot.com") -> officedepot(doc)
            else -> null
        }
    }.getOrNull()

    /**
     * How many product boxes the page holds, filled in or not, for the stores that fill them as you scroll (Best Buy). Compared with
     * the number of listings read, it tells a full result from a half-loaded one. null: not a store this is counted for.
     */
    fun productBoxes(host: String, doc: Document): Int? {
        if (!host.endsWith("bestbuy.com")) return null
        return doc.select("li.product-list-item-sv, li[data-product-id], div.product-list-item-sv[data-product-id]")
            .mapNotNull { li -> li.attr("data-product-id").ifBlank { li.attr("data-testid").takeIf { it.all(Char::isDigit) }.orEmpty() }.takeIf { it.isNotBlank() } }
            .distinct().size
    }

    private val junkTitles = Regex(
        "^(shop on ebay|quick view|rating.*|same day|scheduled parcel.*|black friday deal|sponsored|more options.*|add to cart|free shipping|pickup|delivery|sold out|see details|new listing|opens in a new window.*|delivery method|shipping method|add .* to (?:wish ?list|cart)|\\$\\d+ maintenance|shop now.*|view details|compare)$",
        RegexOption.IGNORE_CASE,
    )
    fun isJunkTitle(t: String): Boolean {
        val s = t.trim()
        return s.length < 8 || junkTitles.matches(s) || !s.any { it.isLetter() } || Regex("^[\\d$.,\\s]+$").matches(s)
    }

    private fun intOf(s: String?): Int? {
        if (s.isNullOrBlank()) return null
        val t = s.replace(",", "").trim().uppercase()
        val m = Regex("""^(\d+(?:\.\d+)?)([KM]?)\+?$""").find(t) ?: return t.toIntOrNull()
        val v = m.groupValues[1].toDoubleOrNull() ?: return null
        return (v * when (m.groupValues[2]) { "K" -> 1_000; "M" -> 1_000_000; else -> 1 }).toInt()
    }

    private fun conditionOf(text: String): String {
        val t = text.lowercase()
        return when {
            Regex("refurbished|renewed|open[- ]box|open box|recertified|certified pre-owned|seller refurbished|restored").containsMatchIn(t) -> "REFURB"
            Regex("pre-owned|preowned|\\bused\\b|for parts|parts only|not working").containsMatchIn(t) -> "USED"
            Regex("brand new|\\bnew\\b").containsMatchIn(t) -> "NEW"
            else -> "UNKNOWN"
        }
    }

    // ───────────────────────────── eBay ─────────────────────────────
    private fun ebay(doc: Document): List<RawListing>? {
        val cards = doc.select("li.s-card, li.s-item")
        if (cards.isEmpty()) return null
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        for (li in cards) {
            val a = li.selectFirst("a[href*=/itm/]") ?: continue
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            val id = Regex("""/itm/(?:[^/?#]*/)?(\d{9,})""").find(href)?.groupValues?.get(1)
                ?: li.attr("data-listingid").takeIf { it.length >= 9 && it.all(Char::isDigit) } ?: continue
            if (!seen.add(id)) continue
            val title = (li.selectFirst(".s-card__title, .s-item__title")?.text() ?: a.text())
                .replace(Regex("^(New Listing|Opens in a new window or tab)\\s*", RegexOption.IGNORE_CASE), "").trim()
            if (isJunkTitle(title)) continue
            val text = PriceText.normalize(li.text())
            val primary = PriceText.read(li.selectFirst(".s-card__price, .s-item__price")?.text())
            val rest = PriceText.read(text)
            val price = primary.price ?: rest.price ?: continue
            val priceMax = primary.priceMax
            if (rest.monthlyOnly && primary.price == null) continue
            val lower = text.lowercase()
            val ratingM = Regex("""(\d\.\d) out of 5 stars""").find(text)
            val countM = ratingM?.let { Regex("""\(\s*([\d.,]+[KM]?)\s*\)""").find(text, it.range.last) }
            val badges = buildList {
                if ("sponsored" in lower || "derosnops" in lower) add("sponsored")
                if ("ebay refurbished" in lower) add("ebay-refurbished")
                if ("free returns" in lower) add("free-returns")
                if ("top rated" in lower) add("top-rated")
            }
            val auction = Regex("""\b\d+ bids?\b""").containsMatchIn(lower) && "buy it now" !in lower
            out += RawListing(
                itemId = id, title = title, price = price, priceMax = priceMax,
                shipping = rest.shipping, freeShipping = rest.freeShipping.takeIf { it },
                listPrice = (primary.listPrice ?: rest.listPrice)?.takeIf { it > price },
                couponPrice = rest.couponPrice, condition = conditionOf(text), url = "https://www.ebay.com/itm/$id",
                imageUrl = li.selectFirst("img")?.let { it.absUrl("src").ifBlank { it.attr("src") } }?.ifBlank { null },
                itemRating = ratingM?.groupValues?.get(1)?.toDoubleOrNull(), ratingCount = intOf(countM?.groupValues?.get(1)),
                soldCount = Regex("""([\d,]+)\+?\s+sold""").find(lower)?.groupValues?.get(1)?.let { intOf(it) },
                location = Regex("""located in ([A-Za-z .,'-]{2,40}?)(?:\s*(?:\||$|free|\d|last|get it|\+))""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.trim(),
                marketplace = true, badges = badges, blurb = text.take(320), auction = auction,
            )
        }
        return out
    }

    // ───────────────────────────── Amazon ─────────────────────────────
    private fun amazon(doc: Document): List<RawListing>? {
        val cards = doc.select("div[data-component-type=s-search-result][data-asin]")
        if (cards.isEmpty()) return null
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        for (c in cards) {
            val asin = c.attr("data-asin").trim()
            if (asin.length != 10 || !seen.add(asin)) continue
            var title = (c.selectFirst("h2")?.text() ?: "").trim()
            if (title.length < 25) {
                // newer layout: the <h2> holds only the brand; the product name sits beside it
                val recipe = c.selectFirst("[data-cy=title-recipe]")?.text()?.trim().orEmpty()
                if (recipe.length > title.length) title = recipe.take(150).trim()
                if (title.length < 25) {
                    val slug = c.selectFirst("a[href*=/dp/]")?.attr("href")?.substringBefore("/dp/")?.substringAfterLast('/')?.replace('-', ' ')?.trim().orEmpty()
                    if (slug.length > title.length) title = slug
                }
            }
            if (isJunkTitle(title)) continue
            val priceEl = c.select(".a-price:not(.a-text-price) .a-offscreen").firstOrNull() ?: continue
            val price = parsePrice(priceEl.text()) ?: continue
            val text = PriceText.normalize(c.text())
            val rest = PriceText.read(text)
            val list = c.select(".a-price.a-text-price .a-offscreen").firstOrNull()?.let { parsePrice(it.text()) }
                ?: Regex("""List:\s*\$\s*([\d,]+(?:\.\d{2})?)""").find(text)?.groupValues?.get(1)?.let { parsePrice(it) }
            val typical = Regex("""Typical:\s*\$\s*([\d,]+(?:\.\d{2})?)""").find(text)?.groupValues?.get(1)?.let { parsePrice(it) }
            val stars = c.selectFirst("[aria-label*='out of 5 stars']")?.attr("aria-label")?.let { Regex("""(\d\.\d)""").find(it)?.groupValues?.get(1)?.toDoubleOrNull() }
                ?: Regex("""(\d\.\d) out of 5""").find(text)?.groupValues?.get(1)?.toDoubleOrNull()
            val count = Regex("""out of 5 stars\s*\|?\s*\(([\d.,]+[KM]?)\)""").find(text)?.groupValues?.get(1)?.let { intOf(it) }
                ?: Regex("""\(([\d.,]+[KM]?)\)""").find(text)?.groupValues?.get(1)?.let { intOf(it) }
            val bought = Regex("""([\d.,]+[KM]?)\+?\s+bought in past month""").find(text)?.groupValues?.get(1)?.let { intOf(it) }
            val lower = text.lowercase()
            val badges = buildList {
                if ("sponsored" in lower) add("sponsored")
                if ("amazon's choice" in lower) add("amazons-choice")
                if ("best seller" in lower) add("best-seller")
                if ("deal" in lower) add("deal")
            }
            out += RawListing(
                itemId = asin, title = title, price = price,
                listPrice = list?.takeIf { it > price }, typicalPrice = typical?.takeIf { it > 0 },
                condition = if (Regex("\\((renewed|used|refurbished)", RegexOption.IGNORE_CASE).containsMatchIn(title) || "renewed" in lower.take(200)) "REFURB" else "UNKNOWN",
                shipping = if (Regex("free delivery|free shipping", RegexOption.IGNORE_CASE).containsMatchIn(text)) 0.0 else rest.shipping,
                url = "https://www.amazon.com/dp/$asin",
                imageUrl = c.select("img.s-image").map { it.attr("src").ifBlank { it.attr("data-src") } }.firstOrNull { Extract.realImage(it) },
                itemRating = stars, ratingCount = count, soldCount = bought,
                marketplace = null, badges = badges, blurb = text.take(320),
            )
        }
        return out
    }

    // ───────────────────────────── Newegg ─────────────────────────────
    private fun newegg(doc: Document): List<RawListing>? {
        // desktop grid (.item-cell), app-style grid (.goods-container), mobile list (.item-content: photo box + info column)
        val cards = doc.select(".goods-container").ifEmpty { doc.select(".item-cell") }.ifEmpty { doc.select(".item-content:has(.item-title)") }
        if (cards.isEmpty()) return null
        // Photos further down the page are filled in by script; the page's own data names each item's photo.
        val photoOf = HashMap<String, String>()
        doc.select("script").forEach { sc ->
            val js = sc.data()
            if ("ImageName" !in js) return@forEach
            Regex(""""ImageName":"([^"]+\.(?:jpg|jpeg|png|webp))"((?:(?!"ImageName").){0,400})""").findAll(js).forEach { m ->
                Regex(""""(?:NeweggItemNumber|ItemNumber|ParentItem)":"([^"]+)"""").findAll(m.groupValues[2]).forEach { n -> photoOf.putIfAbsent(n.groupValues[1].uppercase(), m.groupValues[1]) }
            }
        }
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        for (c in cards) {
            val a = c.selectFirst("a.goods-title, a.item-title, .goods-title a") ?: c.selectFirst("a[href*=/p/]") ?: continue
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            val id = Regex("""/p/([A-Za-z0-9][A-Za-z0-9-]{5,})""").find(href)?.groupValues?.get(1) ?: continue
            if (!seen.add(id)) continue
            val title = (c.selectFirst(".goods-title, .item-title")?.text() ?: a.text()).trim()
            if (isJunkTitle(title)) continue
            val text = PriceText.normalize(c.text())
            val primary = PriceText.read(c.selectFirst(".goods-price-current, .price-current")?.text())
            val rest = PriceText.read(text)
            val price = primary.price ?: rest.price ?: continue
            val lower = text.lowercase()
            // A card's price belongs to ONE seller's offer (a marketplace seller's, "Sold by X, more options from $58.99 - $82.84"), but the
            // product page opens on the store's default offer, often at another price. Newegg names the card's offer in its "more options"
            // link (?Item=9SIA...): keep that so the deal opens on the offer the price was read from. (2.1.5: this was the "$99 on the
            // card, $149 on the page" mismatch.)
            val offerItem = c.select("a[href*=Item=]").firstNotNullOfOrNull { l -> Regex("""[?&]Item=([A-Za-z0-9-]+)""").find(l.attr("href"))?.groupValues?.get(1) }
                ?.takeIf { !it.equals(id, ignoreCase = true) && !href.contains("Item=") }
            val pageUrl = href.substringBefore('?').ifBlank { href }.let { u -> if (offerItem != null) "$u?Item=$offerItem" else u }
            val ship = Regex("""\$\s*([\d.]+)\s+shipping""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toDoubleOrNull()
            val reviews = Regex("""^[^(]{0,60}\(\s*([\d,]+)\s*\)""").find(text)?.groupValues?.get(1)?.let { intOf(it) }
                ?: Regex("""\(\s*([\d,]+)\s*\)""").find(text)?.groupValues?.get(1)?.let { intOf(it) }
            val badges = buildList {
                if ("lowest price" in lower) add("lowest-30d")
                if ("deal" in lower) add("deal")
                if ("sponsored" in lower) add("sponsored")
            }
            out += RawListing(
                itemId = id, title = title, price = price, priceMax = primary.priceMax,
                listPrice = (rest.listPrice)?.takeIf { it > price },
                shipping = if (ship != null) ship else if ("free shipping" in lower) 0.0 else rest.shipping,
                condition = conditionOf(title), url = pageUrl,
                imageUrl = (c.selectFirst(".item-img img, .goods-img img, a.item-img img") ?: c.selectFirst("img[src*=productimage]") ?: c.selectFirst("img"))
                    ?.let { it.absUrl("src").ifBlank { it.attr("data-src") } }?.takeIf { Extract.realImage(it) && "Seller_logo" !in it }
                    ?: photoOf[id.uppercase()]?.let { "https://c1.neweggimages.com/productimage/nb300/$it" },
                ratingCount = reviews, seller = Regex("""(?:Direct from|Sold by)\s+([A-Za-z0-9 &.'-]{2,40})""").find(text)?.groupValues?.get(1)?.trim(),
                marketplace = when { id.startsWith("N82E") -> false; id.startsWith("0D9") || "direct from" in lower || "sold by" in lower -> true; else -> null },
                badges = badges, blurb = text.take(320),
            )
        }
        return out
    }

    // ───────────────────────────── Walmart (page data) ─────────────────────────────
    private fun walmart(doc: Document, pageUrl: String): List<RawListing>? {
        val script = doc.selectFirst("script#__NEXT_DATA__")?.data()?.takeIf { it.isNotBlank() } ?: return null
        val root = runCatching { JSONTokener(script).nextValue() }.getOrNull() ?: return null
        val items = ArrayList<JSONObject>()
        fun walk(n: Any?) {
            when (n) {
                is JSONObject -> {
                    n.optJSONArray("itemStacks")?.let { st ->
                        for (i in 0 until st.length()) {
                            val s = st.optJSONObject(i) ?: continue
                            for (k in listOf("items", "itemsV2")) s.optJSONArray(k)?.let { arr -> for (j in 0 until arr.length()) arr.optJSONObject(j)?.let { items += it } }
                        }
                    }
                    n.keys().forEach { k -> if (k != "itemStacks") walk(n.opt(k)) }
                }
                is JSONArray -> for (i in 0 until n.length()) walk(n.opt(i))
            }
        }
        walk(root)
        if (items.isEmpty()) return null
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        for (it in items) {
            val id = it.optString("usItemId"); if (id.isBlank()) continue
            val name = it.optString("name"); if (name.isBlank()) continue
            if (!seen.add(id) || isJunkTitle(name)) continue
            val pi = it.optJSONObject("priceInfo")
            val price = listOfNotNull(
                (it.opt("price") as? Number)?.toDouble(),
                pi?.optJSONObject("currentPrice")?.optDouble("price", Double.NaN)?.takeIf { v -> !v.isNaN() },
                parsePrice(pi?.optString("linePrice")), parsePrice(pi?.optString("itemPrice")),
            ).firstOrNull { v -> v > 0 } ?: continue
            val was = parsePrice(pi?.optString("wasPrice"))?.takeIf { v -> v > price }
            val seller = it.optString("sellerName").ifBlank { null }
            val avail = it.optJSONObject("availabilityStatusV2")?.optString("value").orEmpty()
            val rating = it.optDouble("averageRating", Double.NaN).takeIf { v -> !v.isNaN() && v > 0 }
            val canonical = it.optString("canonicalUrl").ifBlank { "/ip/$id" }
            val cond = it.optJSONObject("conditionV2")?.optString("name").orEmpty() + " " + name
            out += RawListing(
                itemId = id, title = name, price = price, listPrice = was,
                inStock = avail.isBlank() || avail.contains("IN_STOCK", true),
                condition = conditionOf(cond), url = "https://www.walmart.com" + canonical.substringBefore('?'),
                imageUrl = it.optJSONObject("imageInfo")?.optString("thumbnailUrl")?.ifBlank { null },
                seller = seller, marketplace = seller?.let { s -> !s.equals("Walmart.com", true) && !s.equals("Walmart", true) },
                itemRating = rating, ratingCount = it.optInt("numberOfReviews", 0).takeIf { v -> v > 0 },
                badges = if (it.optJSONObject("sponsoredProduct") != null) listOf("sponsored") else emptyList(),
                blurb = (name + " " + (seller ?: "")).take(320),
            )
        }
        return out
    }

    // ───────────────────────────── Best Buy ─────────────────────────────
    private fun bestbuy(doc: Document): List<RawListing>? {
        // Late 2026: <li class="product-list-item-sv" data-testid="SKU"> wrapping <div class="product-list-item-sv" data-product-id="SKU">;
        // earlier: <li data-product-id="SKU">. Whichever comes first per SKU is read (the seen-set drops the inner duplicate).
        val lis = doc.select("li.product-list-item-sv, li[data-product-id], div.product-list-item-sv[data-product-id]")
        if (lis.isEmpty()) return null
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        for (li in lis) {
            val sku = li.attr("data-product-id").ifBlank { li.attr("data-testid").takeIf { it.all(Char::isDigit) }.orEmpty() }; if (sku.isBlank()) continue
            val text = PriceText.normalize(li.text())
            if (text.length < 20) continue                       // still a loading skeleton
            if (!seen.add(sku)) continue
            val titleEl = li.selectFirst("[class*=product-list-item-title] , h2, h3") ?: li.selectFirst("a[href*=/product/], a[href*=.p]")
            val title = PriceText.normalize(titleEl?.text().orEmpty()).replace(Regex("^(Sponsored)\\s*", RegexOption.IGNORE_CASE), "")
            if (isJunkTitle(title)) continue
            // the screen-reader copy of the customer price ("$179.99") is the cleanest; the price block also holds "Save $50" and "Comp. Value"
            val block = li.selectFirst("[data-testid=price-block-customer-price] .sr-only, [data-testid=price-block-customer-price], [data-testid=price-block], [data-testid=customer-price], .priceView-customer-price")
            val primary = PriceText.read(block?.text())
            val rest = PriceText.read(text)
            val price = primary.price ?: rest.price ?: continue
            val lower = text.lowercase()
            val ratingM = Regex("""Rating (\d\.\d) out of 5 stars with ([\d,]+) review""").find(text)
                ?: Regex("""(\d\.\d) out of 5 stars with ([\d,]+) review""").find(text)
            val href = li.selectFirst("a[href*=/product/], a[href*=.p?], a[href*=/site/]")?.absUrl("href").orEmpty()
            val comp = Regex("""Comp\.? Value:?\s*\$\s*([\d,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.let { parsePrice(it) }
            out += RawListing(
                itemId = sku, title = title, price = price, listPrice = (primary.listPrice ?: rest.listPrice)?.takeIf { it > price },
                typicalPrice = comp?.takeIf { it > price },
                inStock = !Regex("sold out|unavailable|coming soon", RegexOption.IGNORE_CASE).containsMatchIn(text),
                condition = conditionOf(title + " " + (if ("open-box" in lower) "open-box" else "")),
                shipping = if (Regex("\\bfree\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) 0.0 else null,
                url = href.ifBlank { "https://www.bestbuy.com/site/searchpage.jsp?st=$sku" },
                imageUrl = li.selectFirst("img")?.let { it.absUrl("src").ifBlank { it.attr("src") } }?.ifBlank { null },
                itemRating = ratingM?.groupValues?.get(1)?.toDoubleOrNull(), ratingCount = ratingM?.groupValues?.get(2)?.let { intOf(it) },
                marketplace = if ("sold by" in lower && "best buy" !in lower.substringAfter("sold by").take(30)) true else false,
                badges = if ("sponsored" in lower) listOf("sponsored") else emptyList(), blurb = text.take(320),
            )
        }
        return out
    }

    // ───────────────────────────── Micro Center ─────────────────────────────
    private fun microcenter(doc: Document): List<RawListing>? {
        val lis = doc.select("li.product_wrapper")
        if (lis.isEmpty()) return null
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        for (li in lis) {
            val a = li.selectFirst("a[data-name][data-price][href*=/product/]") ?: li.selectFirst("a.productClickItemV2[data-name]") ?: continue
            val id = a.attr("data-id").ifBlank { Regex("""/product/(\d+)""").find(a.attr("href"))?.groupValues?.get(1).orEmpty() }
            if (id.isBlank() || !seen.add(id)) continue
            val brand = a.attr("data-brand").trim()
            var title = a.attr("data-name").trim()
            if (brand.isNotEmpty() && !title.startsWith(brand, true)) title = "$brand $title"
            if (isJunkTitle(title)) continue
            val price = a.attr("data-price").toDoubleOrNull()?.takeIf { it > 0 } ?: continue
            val text = PriceText.normalize(li.text()); val lower = text.lowercase()
            val rest = PriceText.read(text)
            val open = "open box" in lower || "open-box" in lower
            // "25+ IN STOCK at <store> - Buy In Store": on a shelf somewhere, not something you can order
            val inStoreOnly = li.select(".stock").text().contains("buy in store", ignoreCase = true)
            out += RawListing(
                itemId = id, title = title, price = price, listPrice = rest.listPrice?.takeIf { it > price },
                inStock = !inStoreOnly && !Regex("sold out|out of stock|not available|coming soon").containsMatchIn(lower),
                condition = if (open || "refurbished" in lower) "REFURB" else "NEW",
                url = "https://www.microcenter.com" + a.attr("href").substringBefore('?').ifBlank { "/product/$id" },
                imageUrl = li.selectFirst("img.SearchResultProductImage, img")?.let { it.absUrl("src").ifBlank { it.attr("src") } }?.ifBlank { null },
                marketplace = false, badges = buildList { if ("in stock at" in lower || "pickup" in lower) add("store-pickup"); if (inStoreOnly) add("in-store-only"); if ("sponsored" in lower) add("sponsored") },
                blurb = text.take(320),
            )
        }
        return out
    }

    // ───────────────────────────── B&H Photo ─────────────────────────────
    private fun bhphoto(doc: Document): List<RawListing>? {
        val names = doc.select("[data-selenium=miniProductPageName]")
        if (names.isEmpty()) return if (doc.selectFirst("[data-selenium=titleNumbering], #listingRootSection") != null) emptyList() else null
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        // Photos below the first few load later; the page's own data names each product's listing photo by its B&H number.
        val photoOf = HashMap<String, String>()
        Regex("""https://static\.bhphoto\.com/images/images150x150/\d+_(\d+)\.jpg""").findAll(doc.html()).forEach { photoOf.putIfAbsent(it.groupValues[1], it.value) }
        for (n in names) {
            val title = n.text().trim()
            var card: Element? = n
            repeat(6) { if (card != null && card!!.className().startsWith("listItem_").not()) card = card!!.parent() }
            val c = card ?: continue
            val href = n.parents().firstOrNull { it.tagName() == "a" }?.attr("href") ?: c.selectFirst("a[href*=/product/]")?.attr("href").orEmpty()
            val id = Regex("""/product/(\d+-[A-Z]+)""").find(href)?.groupValues?.get(1) ?: continue
            if (!seen.add(id) || isJunkTitle(title)) continue
            val text = PriceText.normalize(c.text()).replace(Regex("""Used from \$\s?[\d,.]+"""), " ")
            val amounts = Regex("""\$\s?([\d,]+(?:\.\d{2})?)""").findAll(text).mapNotNull { parsePrice(it.groupValues[1]) }.toList()
            val price = amounts.firstOrNull() ?: continue
            val lower = text.lowercase()
            out += RawListing(
                itemId = id, title = title, price = price,
                listPrice = amounts.drop(1).firstOrNull { it > price && it < price * 3 },
                inStock = !Regex("out of stock|backorder|coming soon|notify me|discontinued").containsMatchIn(lower),
                condition = if ("refurbished" in lower.take(200) || "open box" in lower) "REFURB" else "NEW",
                shipping = if ("free delivery" in lower || "free shipping" in lower) 0.0 else null,
                url = "https://www.bhphotovideo.com" + href.substringBefore('?'),
                imageUrl = c.selectFirst("img")?.let { it.absUrl("src").ifBlank { it.attr("src") } }?.takeIf { Extract.realImage(it) }
                    ?: photoOf[id.substringBefore('-')],
                marketplace = false, blurb = text.take(320),
            )
        }
        return out
    }

    // ───────────────────────────── Dell ─────────────────────────────
    private fun dell(doc: Document): List<RawListing>? {
        val titles = doc.select("h3.ps-title a[href]")
        if (titles.isEmpty()) return null
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        for (a in titles) {
            val title = a.text().trim()
            var card: Element? = a
            while (card != null && card!!.selectFirst(".ps-dell-price-amount") == null) card = card!!.parent()
            val c = card ?: continue
            val priceEl = c.selectFirst(".ps-dell-price-amount") ?: continue
            val price = parsePrice(priceEl.text()) ?: continue
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            val id = Regex("""Offer ID\s+([A-Za-z0-9]+)""").find(c.text())?.groupValues?.get(1) ?: href.substringAfterLast('/')
            if (!seen.add(id) || isJunkTitle(title)) continue
            // Dell's struck-through figure is an "Estimated Value" (its own guess at other stores' prices), not a price it ever charged: never used as a discount.
            val est = c.selectFirst(".ps-original-price-amount")?.let { parsePrice(it.text()) }
            out += RawListing(
                itemId = id, title = title, price = price, listPrice = null,
                condition = if (Regex("refurbished|outlet", RegexOption.IGNORE_CASE).containsMatchIn(title + c.text().take(400))) "REFURB" else "NEW",
                url = href.substringBefore('?'), imageUrl = c.selectFirst("img")?.let { it.absUrl("src").ifBlank { it.attr("src") } }?.ifBlank { null },
                marketplace = false, badges = buildList { if (est != null && est > price) add("estimated-value") },
                blurb = (title + " " + c.text()).take(320),
            )
        }
        return out
    }

    // ───────────────────────────── GameStop ─────────────────────────────
    private fun gamestop(doc: Document): List<RawListing>? {
        val tiles = doc.select("div.product-tile[data-pid]")
        if (tiles.isEmpty()) return null
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        for (t in tiles) {
            val link = t.selectFirst("a.product-tile-link")
            val gtm = runCatching { JSONObject(link?.attr("data-gtmdata").orEmpty()) }.getOrNull()
            val title = (t.attr("data-cnstrc-item-name").ifBlank { t.selectFirst(".render-tile-name")?.text().orEmpty() }).trim()
            if (title.isBlank() || isJunkTitle(title)) continue       // still an unloaded placeholder tile
            val id = gtm?.optString("id").orEmpty().ifBlank { t.attr("data-pid") }
            if (!seen.add(id)) continue
            val pr = gtm?.optJSONObject("price")
            val sale = pr?.optString("sale")?.let { parsePrice(it) }
            val base = pr?.optString("base")?.let { parsePrice(it) }
            val price = sale ?: base ?: parsePrice(t.attr("data-cnstrc-item-price")) ?: parsePrice(t.selectFirst(".render-sale-price")?.text()) ?: continue
            val text = PriceText.normalize(t.text()); val lower = text.lowercase()
            val href = link?.attr("href").orEmpty().ifBlank { gtm?.optString("url").orEmpty() }
            val rating = gtm?.optJSONObject("ratings")
            out += RawListing(
                itemId = id, title = title, price = price, listPrice = if (sale != null && base != null && base > sale) base else null,
                inStock = !Regex("sold out|not available|out of stock|unavailable").containsMatchIn(lower),
                condition = if (Regex("""pre-owned|preowned|\bused\b|refurbished""").containsMatchIn(lower + " " + title.lowercase())) "USED" else "UNKNOWN",
                url = "https://www.gamestop.com" + href.substringBefore('?'),
                imageUrl = t.selectFirst("img")?.let { it.absUrl("src").ifBlank { it.attr("src") } }?.ifBlank { null },
                itemRating = rating?.optString("percentage")?.toDoubleOrNull()?.let { it / 20.0 }, ratingCount = rating?.optString("count")?.toIntOrNull(),
                marketplace = false, badges = buildList { if ("sponsored" in lower && !t.select(".tile-badge-sponsored.d-none").isNotEmpty()) add("sponsored") },
                blurb = text.take(320),
            )
        }
        return out
    }

    // ───────────────────────────── Lowe's ─────────────────────────────
    /** Lowe's stores photos as TIFF (phones can't show those); its image server returns a normal image when asked for a size. */
    private fun lowesImg(u: String?): String? {
        val x = u?.trim()?.takeIf { it.startsWith("http") } ?: return null
        return if ("mobileimages.lowes.com" in x && '?' !in x) "$x?size=md" else x
    }

    private fun lowes(doc: Document): List<RawListing>? {
        val metas = doc.select(".js-save-to-list[data-description]")
        val recs = doc.select(".product-card[data-webvision-id]")
        if (metas.isEmpty() && recs.isEmpty()) return if (doc.selectFirst("a[href*=/pd/]") == null && doc.selectFirst("[data-testid=price-message]") == null) null else emptyList()
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        // Lowe's lays out the main results and "related to your search" carousels with different markup; both are real Lowe's products at real prices.
        for (c in recs) {
            val id = c.attr("data-webvision-id"); if (id.isBlank() || !seen.add(id)) continue
            val brand = c.selectFirst(".brand-name")?.text().orEmpty().trim()
            var title = c.selectFirst(".product-desc")?.text().orEmpty().trim()
            if (brand.isNotEmpty() && !title.startsWith(brand, true)) title = "$brand $title"
            if (isJunkTitle(title)) continue
            val text = PriceText.normalize(c.text()); val lower = text.lowercase()
            val reading = PriceText.read(c.selectFirst(".recs-final-price")?.text()?.let { "$" + it.replace(Regex("""\s+"""), "").removePrefix("$") } ?: text)
            val price = reading.price ?: PriceText.read(text).price ?: continue
            val href = c.selectFirst("a[href*=/pd/]")?.attr("href").orEmpty()
            out += RawListing(
                itemId = id, title = title, price = price, listPrice = PriceText.read(text).listPrice?.takeIf { it > price },
                condition = "NEW", url = "https://www.lowes.com" + href.substringBefore('?'), marketplace = false, blurb = text.take(320),
                imageUrl = lowesImg(c.selectFirst("img")?.attr("src")),
            )
        }
        for (m in metas) {
            val id = m.attr("data-id").ifBlank { m.attr("data-itemnumber") }
            if (id.isBlank() || !seen.add(id)) continue
            val brand = m.attr("data-brand").trim()
            var title = m.attr("data-description").trim()
            if (brand.isNotEmpty() && !title.startsWith(brand, true)) title = "$brand $title"
            if (isJunkTitle(title)) continue
            var found: Element? = null
            var up: Element? = m.parent()
            var hops = 0
            while (up != null && hops < 12 && found == null) {
                // the smallest block that holds this product's price and no other product's marker
                if (up.select(".js-save-to-list[data-description]").size == 1 && up.text().contains("$") && up.selectFirst("a[href*=/pd/]") != null) found = up
                else if (up.select(".js-save-to-list[data-description]").size > 1) break
                up = up.parent(); hops++
            }
            val c = found ?: continue
            val text = PriceText.normalize(c.text()); val lower = text.lowercase()
            val reading = PriceText.read(c.selectFirst("[data-testid=price-message], [data-selector*=price]")?.text()?.let { PriceText.normalize(it) } ?: text)
            val price = reading.price ?: PriceText.read(text).price ?: continue
            val href = c.selectFirst("a[href*=/pd/]")?.attr("href").orEmpty()
            out += RawListing(
                itemId = id, title = title, price = price, priceMax = reading.priceMax, listPrice = (reading.listPrice ?: PriceText.read(text).listPrice)?.takeIf { it > price },
                shipping = if ("free delivery" in lower || "free shipping" in lower) 0.0 else null,
                inStock = !Regex("out of stock|unavailable|sold out").containsMatchIn(lower),
                condition = if (Regex("refurbished|open box").containsMatchIn(lower)) "REFURB" else "NEW",
                url = "https://www.lowes.com" + href.substringBefore('?'),
                imageUrl = lowesImg(m.attr("data-imagepath")) ?: lowesImg(c.selectFirst("img")?.attr("src")),
                marketplace = false, badges = if ("sponsored" in lower) listOf("sponsored") else emptyList(), blurb = text.take(320),
            )
        }
        return out
    }

    // ───────────────────────────── Office Depot ─────────────────────────────
    private fun officedepot(doc: Document): List<RawListing>? {
        val cards = doc.select(".od-product-card[data-product-id]")
        if (cards.isEmpty()) return null
        val seen = HashSet<String>(); val out = ArrayList<RawListing>()
        for (c in cards) {
            val id = c.attr("data-product-id")
            if (id.isBlank() || !seen.add(id)) continue
            val a = c.selectFirst("a.od-product-card-description[title], a[title][href*=/a/products/]")
            val title = (a?.attr("title").orEmpty().ifBlank { c.selectFirst("[name=skuTitleGAData]")?.attr("data-value").orEmpty() }).trim()
            if (isJunkTitle(title)) continue
            val text = PriceText.normalize(c.text()); val lower = text.lowercase()
            val reading = PriceText.read(c.selectFirst("[class*=region-price], [class*=price]")?.text()?.let { PriceText.normalize(it) } ?: text)
            val price = reading.price ?: PriceText.read(text).price ?: continue
            out += RawListing(
                itemId = id, title = title, price = price, priceMax = reading.priceMax, listPrice = (reading.listPrice ?: PriceText.read(text).listPrice)?.takeIf { it > price },
                shipping = if ("free delivery" in lower || "free shipping" in lower) 0.0 else null,
                inStock = !Regex("out of stock|unavailable|sold out").containsMatchIn(lower),
                condition = if (Regex("refurbished|open box|recertified").containsMatchIn(lower + title.lowercase())) "REFURB" else "NEW",
                url = "https://www.officedepot.com" + (a?.attr("href").orEmpty().substringBefore('?').ifBlank { "/a/products/$id/" }),
                imageUrl = c.selectFirst("img")?.let { it.absUrl("src").ifBlank { it.attr("src") } }?.ifBlank { null },
                marketplace = if ("sold by" in lower && "office depot" !in lower.substringAfter("sold by").take(30)) true else false,
                badges = if ("sponsored" in lower) listOf("sponsored") else emptyList(), blurb = text.take(320),
            )
        }
        return out
    }
}
