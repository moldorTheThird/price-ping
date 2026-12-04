package com.dealhunter.app.net

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Reads the public deal feeds that deal sites publish for exactly this purpose (RSS): no key, no login, no bot check.
 * Only feeds whose robots.txt allows automated reading are used (Slickdeals front page, DealNews). Prices come from the
 * post title, so every listing is tagged "community" and is treated as a lead to confirm, never as a measuring stick.
 */
object DealFeeds {
    /** [ttlMin]: how long a fetched copy is reused (DealNews asks for a 2 s crawl delay; we stay far slower than that). [cat]: only fetched for this kind of search. */
    class Feed(val id: String, val name: String, val url: String, val ttlMin: Int = 10, val cat: String? = null)

    /** A post about a sale that has not started yet. */
    data class UpcomingPost(val title: String, val price: Double?, val store: String?, val startsAt: Long, val url: String, val feed: String)

    val general = listOf(
        Feed("slickdeals", "Slickdeals", "https://slickdeals.net/rss/frontpage"),
        Feed("dealnews", "DealNews", "https://www.dealnews.com/?rss=1", ttlMin = 30),
        Feed("bensbargains", "Ben's Bargains", "https://feeds.feedburner.com/bensbargains", ttlMin = 30),
        // large (several hundred posts), so refreshed less often; its robots.txt allows the feed
        Feed("techbargains", "TechBargains", "https://www.techbargains.com/rss.xml", ttlMin = 120),
    )
    /** Only the newest posts of a very large feed are read. */
    private const val MAX_ITEMS = 250
    /** DealNews publishes one feed per category; only the ones matching what the user searches for are read. */
    val byCategory = mapOf(
        "computers" to Feed("dealnews-computers", "DealNews Computers", "https://www.dealnews.com/c39/Computers/?rss=1", 30, "computers"),
        "electronics" to Feed("dealnews-electronics", "DealNews Electronics", "https://www.dealnews.com/c142/Electronics/?rss=1", 30, "electronics"),
        "home" to Feed("dealnews-home", "DealNews Home & Garden", "https://www.dealnews.com/c196/Home-Garden/?rss=1", 30, "home"),
        "gaming" to Feed("dealnews-gaming", "DealNews Gaming", "https://www.dealnews.com/c186/Gaming-Toys/?rss=1", 30, "gaming"),
        "office" to Feed("dealnews-office", "DealNews Office", "https://www.dealnews.com/c182/Office-School-Supplies/?rss=1", 30, "office"),
    )
    val feeds: List<Feed> get() = general + byCategory.values

    /**
     * "Keep scrolling" on Discover: more feeds with different deals, read one or two at a time and only when the user reaches the end of
     * the feed. DealNews ignores "page=" in its RSS (every page is the same 50 posts), so the deeper pages are its category feeds (allowed by
     * its robots.txt, read 2 s apart as it asks) plus Slickdeals' Hot Deals forum feed (its "page=" URLs are not used).
     */
    val more: List<Feed> = listOf(Feed("slickdeals-hot", "Slickdeals", "https://slickdeals.net/forums/external.php?type=RSS2&forumids=9", 15)) +
        listOf("c142/Electronics", "c39/Computers", "c196/Home-Garden", "c202/Clothing-Accessories", "c186/Gaming-Toys", "c211/Sports-Fitness",
            "c756/Health-Beauty", "c238/Automotive", "c182/Office-School-Supplies", "c178/Movies-Music-Books", "c206/Travel-Entertainment", "c40/Store-Events")
            .map { c -> Feed("dealnews-more-" + c.substringBefore('/'), "DealNews", "https://www.dealnews.com/$c/?rss=1", 30) }

    /** Which feeds to read for a search: the general ones plus at most two category feeds that match it. */
    fun feedsFor(categories: Set<String>): List<Feed> {
        val wanted = categories.flatMap { c ->
            when (c) { "audio", "camera" -> listOf("electronics"); "tools", "appliances" -> listOf("home"); else -> listOf(c) }
        }.distinct().mapNotNull { byCategory[it] }.take(2)
        return general + wanted
    }

    private val dollars = Regex("""\$\s?(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)""")
    private val afterNotPrice = Regex("""^\s*(?:\+\s*)?(?:off\b|back\b|in (?:store )?credit|(?:[\w']+\s+)?(?:e-?)?gift ?card|egc\b|reward|(?:promo(?:tional)? |store )?credit\b|savings\b|coupon\b|orders?\b)""", RegexOption.IGNORE_CASE)
    private val beforeNotPrice = Regex("""(?:free (?:s&h|shipping|delivery)\s*(?:w/|with|on|over|at|for)\s*(?:orders?\s*)?(?:of\s*|over\s*)?|\borders?\s*(?:of|over)\s*|\bsave\s*(?:up to\s*)?|\bspend\s*)$""", RegexOption.IGNORE_CASE)

    /** A dollar amount in a title is the price unless it is a saving, a gift card, or the minimum for free shipping. */
    private fun isPrice(title: String, m: MatchResult): Boolean =
        !afterNotPrice.containsMatchIn(title.substring(m.range.last + 1)) && !beforeNotPrice.containsMatchIn(title.substring(0, m.range.first))

    private val tailNoise = Regex("""\s*(?:\+|w/|with|&)?\s*(?:free\s+(?:s&h|shipping|s&amp;h)[^$]*|free\s+shipping[^$]*)$""", RegexOption.IGNORE_CASE)
    private val leadNoise = Regex("""^\s*(?:\(starts [^)]*\)|\[[^\]]*]|\([^)]*\bonly\b[^)]*\))\s*""", RegexOption.IGNORE_CASE)
    private val ambiguousPrice = Regex("""\bor less\b|\bstarting (?:at|from)\b|\bfrom \$|\bup to\b|\band up\b|\+ more|& more""", RegexOption.IGNORE_CASE)
    private val rfc = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US)
    private val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)

    /** Parse one feed document. [now] is injected so expiry is testable. */
    fun parse(xml: String, feed: Feed, now: Long = System.currentTimeMillis()): List<RawListing> =
        read(xml, feed, now).filter { it.second == null || it.second!! <= now }.map { it.first }

    /** Posts that announce a sale starting on a later day ("(starts 12/3)"): leads for the future, not deals you can buy now. */
    fun parseUpcoming(xml: String, feed: Feed, now: Long = System.currentTimeMillis()): List<UpcomingPost> =
        read(xml, feed, now).filter { it.second != null && it.second!! > now }.map { (r, at) ->
            UpcomingPost(r.title, r.price, r.seller, at!!, r.url, feed.id)
        }

    private fun read(xml: String, feed: Feed, now: Long): List<Pair<RawListing, Long?>> =
        elements(xml).mapNotNull { item(it, feed, now) }

    private fun elements(xml: String): List<org.jsoup.nodes.Element> =
        try { Jsoup.parse(xml, "", Parser.xmlParser()).select("item").take(MAX_ITEMS) } catch (e: Exception) { emptyList() }

    /**
     * A feed post with everything Discover ranks on: the photo, the "was" price the post mentions, how many thumbs-up the
     * community gave it (Slickdeals), whether editors picked it (DealNews), its category and when it was posted.
     */
    data class Post(
        val listing: RawListing, val rawTitle: String, val wasPrice: Double?, val category: String?, val thumbs: Int?,
        val staffPick: Boolean, val postedAt: Long?, val feed: Feed,
        /** One or two plain sentences from the post about the deal ("" when the post has none). */
        val summary: String = "",
        /** Promo codes the post says to use, in order ("BLACKFRIDAY", "EXTRA10"). */
        val coupons: List<String> = emptyList(),
        /** "Clip the $2.46 coupon on the product page": a coupon to clip, not to type. */
        val clipCoupon: String? = null,
    )

    // ---- what the post says: a short summary, promo codes, coupons to clip, and the store's own product link ----

    private val codeRx = Regex("""(?:promo|coupon|discount|offer)?\s*code\s*[:\-]?\s*["“'*]{0,2}([A-Za-z0-9][A-Za-z0-9_-]{3,23})["”'*]{0,2}""", RegexOption.IGNORE_CASE)
    private val notCodes = setOf("at", "checkout", "applied", "below", "above", "for", "when", "to", "and", "the", "on", "in", "is", "will", "page", "box",
        "field", "required", "needed", "automatically", "auto", "applies", "discount", "savings", "below.", "listed", "shown", "provided", "this", "that", "with")
    /** "enter WOOTPC20 during checkout", "use SAVE15 at checkout": the code is written in capitals, with no word "code". */
    private val atCheckoutRx = Regex("""\b(?i:enter|use|apply|with)\s+["“'*]{0,2}([A-Z][A-Z0-9]{3,23})["”'*]{0,2}\s+(?i:at|during|in)\s+(?i:the\s+)?(?i:checkout|cart)\b""")
    /** "codes SAVE10 and EXTRA5": both. */
    private val secondCodeRx = Regex("""(?i:codes)\s*:?\s*["“'*]{0,2}([A-Z][A-Z0-9_-]{3,23})["”'*]{0,2}\s*(?:and|\+|&|,)\s*["“'*]{0,2}([A-Z][A-Z0-9_-]{3,23})""")
    private val clipRx = Regex("""clip (?:the )?(\$\s?\d+(?:\.\d{2})?|\d{1,2}%)(?: off)? coupon""", RegexOption.IGNORE_CASE)
    private val clipAny = Regex("""\bclip (?:the )?(?:on[- ]page |digital )?coupon\b""", RegexOption.IGNORE_CASE)

    /**
     * Promo codes a post tells you to use: "promo code: BLACKFRIDAY", "Use code CJ9VG5RF", "coupon code \"EEQOHJ0Z\"". A code must look like
     * a code (4-24 letters/digits with at least one digit or written in capitals), not an ordinary word ("code at checkout").
     */
    fun coupons(text: String): List<String> = (codeRx.findAll(text) + atCheckoutRx.findAll(text) + secondCodeRx.findAll(text)).sortedBy { it.range.first }.flatMap { m -> m.groupValues.drop(1).asSequence() }.mapNotNull { g ->
        val c = g.trimEnd('.', ',', ')', '-')
        val lower = c.lowercase()
        when {
            c.length < 4 || lower in notCodes -> null
            c.any(Char::isDigit) || c == c.uppercase() -> c.uppercase()
            else -> null
        }
    }.distinct().take(3).toList()

    /** "Clip the $2.46 coupon" -> "$2.46"; "clip coupon" with no amount -> "" ; no clip coupon -> null. */
    fun clipCoupon(text: String): String? = clipRx.find(text)?.groupValues?.get(1)?.replace(" ", "") ?: if (clipAny.containsMatchIn(text)) "" else null

    private val storeLink = Regex("""https?://(?:www\.)?(amazon\.com/(?:[^\s"<>]*?/)?(?:dp|gp/product)/[A-Z0-9]{10}|walmart\.com/ip/[^\s"<>]+|bestbuy\.com/(?:site|product)/[^\s"<>]+|target\.com/p/[^\s"<>]+|newegg\.com/[^\s"<>]*p/[^\s"<>]+|homedepot\.com/p/[^\s"<>]+|lowes\.com/pd/[^\s"<>]+|bhphotovideo\.com/c/product/[^\s"<>]+|costco\.com/[^\s"<>]+\.product\.[^\s"<>]+|woot\.com/[^\s"<>]+)""", RegexOption.IGNORE_CASE)

    /** The store's own product page a post links to (Slickdeals and DealNews descriptions carry it), with tracking stripped. null when it has none. */
    fun productUrl(html: String): String? {
        val m = storeLink.find(html) ?: return null
        val u = "https://www." + m.groupValues[1].replace("&amp;", "&")
        return u.substringBefore('?').substringBefore('#').trimEnd('.', ',', ')')
    }

    private val boiler = listOf(
        Regex("""Thumb Score:\s*[+-]?\d+\s*""", RegexOption.IGNORE_CASE), Regex("""\[/?(?:LIST|\*|B|I|U|URL[^\]]*)]""", RegexOption.IGNORE_CASE),
        Regex("""https?://\S+"""), Regex("""\[\s*[\w.-]+\.\w+\s*]"""), Regex("""\bBuy Now at [^.]*?(?= Features|$)""", RegexOption.IGNORE_CASE),
        Regex("""\bFeatures\b.*$""", RegexOption.IGNORE_CASE), Regex("""\bNote:.*$""", RegexOption.IGNORE_CASE), Regex("""\*"""),
    )

    /**
     * One or two short sentences about the deal from the post's description, without the vote count, links, feature lists and the
     * repeated copy Slickdeals adds. At most [max] characters, cut at a sentence or word.
     */
    fun summary(text: String, max: Int = 240): String {
        var t = text
        for (r in boiler) t = r.replace(t, " ")
        t = t.replace(Regex("""\s+"""), " ").replace(Regex("""\s+([.,])"""), "$1").trim()
        // Slickdeals repeats the whole description (plain, then formatted): keep the first copy
        val probe = t.take(60)
        if (probe.length >= 30) t.indexOf(probe, 30).takeIf { it > 0 }?.let { t = t.substring(0, it).trim() }
        if (t.length < 25) return ""
        t = t.replaceFirstChar { it.uppercaseChar() }
        val sentences = Regex("""(?<=[.!?])\s+(?=[A-Z0-9"$])""").split(t)
        val out = StringBuilder()
        for (s in sentences) { if (out.isNotEmpty() && out.length + s.length + 1 > max) break; if (out.isNotEmpty()) out.append(' '); out.append(s) }
        var r = out.toString()
        if (r.length > max) r = r.take(max).substringBeforeLast(' ').trimEnd(',', ';', ':', '-') + "..."
        return r
    }

    /** Posts for deals that are live now (upcoming sales and expired posts left out). */
    fun parsePosts(xml: String, feed: Feed, now: Long = System.currentTimeMillis()): List<Post> =
        elements(xml).mapNotNull { el ->
            val (r, at) = item(el, feed, now) ?: return@mapNotNull null
            if (at != null && at > now) return@mapNotNull null
            val raw = titleOf(el)
            val body = htmlText(el)
            val text = raw + " " + body
            Post(
                summary = summary(body), coupons = coupons(text), clipCoupon = clipCoupon(text),
                listing = r, rawTitle = raw, wasPrice = wasPrice(text, r.price),
                category = el.selectFirst(if (feed.id == "techbargains") "category" else "dealnews|category")?.text()?.trim()?.takeIf { it.isNotBlank() },
                thumbs = Regex("""Thumb Score:\s*\+?(-?\d+)""").find(text)?.groupValues?.get(1)?.toIntOrNull(),
                staffPick = el.selectFirst("dealnews|staffPick")?.text()?.trim().equals("true", true),
                postedAt = el.selectFirst("pubDate")?.text()?.let { parseTime(it, rfc) },
                feed = feed,
            )
        }

    /** The post's description as plain text (DealNews and Slickdeals put HTML inside it). */
    private fun htmlText(el: org.jsoup.nodes.Element): String {
        val html = (el.selectFirst("content|encoded")?.text().orEmpty() + " " + el.selectFirst("description")?.text().orEmpty())
        return if ('<' in html) Jsoup.parse(html).text() else html
    }

    /** The post's photo: the feed's media tag, else the first picture in its description. */
    fun imageOf(el: org.jsoup.nodes.Element): String? {
        val page = el.selectFirst("link")?.text()?.trim()
        ImageUrls.fix(el.selectFirst("media|content[url], media|thumbnail[url], enclosure[url]")?.attr("url"), page)?.let { return it }
        ImageUrls.fix(el.selectFirst("imagelink")?.text(), page)?.let { return it }
        val html = el.selectFirst("content|encoded")?.text().orEmpty() + " " + el.selectFirst("description")?.text().orEmpty()
        if ('<' !in html) return null
        return Jsoup.parse(html).select("img[src]").mapNotNull { ImageUrls.fix(it.attr("src"), page) }.firstOrNull { !it.contains("pixel", true) && !it.endsWith(".gif") }
    }

    private val wasWords = Regex("""(?:on sale from|reg(?:ular(?:ly)?)?\.?|was|list(?:\s+price)?|originally|orig\.?|msrp|retails? (?:for)?|normally|compared? (?:at|to))\s*:?\s*\$\s?(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val usualAverage = Regex("""\b(?:\d{2,3}[- ]day|recent|typical|usual|historical) average (?:price )?(?:of |is )?(?:around |about )?\$\s?(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val nextBest = Regex("""\$\s?(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?) (?:less|lower|under|cheaper) than (?:the )?next[- ]best""", RegexOption.IGNORE_CASE)
    private val savings = Regex("""(?:savings? of|save|saves you)\s*\$\s?(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)|\$\s?(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?) off\b(?! (?:orders?|purchases?|when|\$))""", RegexOption.IGNORE_CASE)
    private val pctOff = Regex("""\b(\d{1,2})% off\b""", RegexOption.IGNORE_CASE)

    /**
     * The regular price a post mentions ("was $129", "on sale from $124.97", "a savings of $68", "40% off"), checked for sense:
     * it must be 5%..10x above the deal price. null when the post doesn't say.
     */
    fun wasPrice(text: String, price: Double): Double? {
        fun ok(v: Double?) = v?.takeIf { it >= price * 1.05 && it <= price * 10 }
        // what it usually sells for beats any list price: when a post says so, that is the only comparison (even if it shows no saving)
        usualAverage.find(text)?.let { m -> return ok(m.groupValues[1].replace(",", "").toDoubleOrNull()) }
        nextBest.find(text)?.let { m -> return ok(m.groupValues[1].replace(",", "").toDoubleOrNull()?.let { Math.round((price + it) * 100) / 100.0 }) }
        wasWords.findAll(text).forEach { m -> ok(m.groupValues[1].replace(",", "").toDoubleOrNull())?.let { return it } }
        fun upTo(m: MatchResult) = text.substring(0, m.range.first).trimEnd().endsWith("up to", ignoreCase = true)
        savings.findAll(text).filterNot(::upTo).forEach { m ->
            val v = (m.groupValues[1].ifBlank { m.groupValues[2] }).replace(",", "").toDoubleOrNull()
            ok(v?.let { price + it })?.let { return Math.round(it * 100) / 100.0 }
        }
        pctOff.findAll(text).filterNot(::upTo).forEach { m ->
            val p = m.groupValues[1].toInt()
            if (p in 5..90) ok(price / (1 - p / 100.0))?.let { return Math.round(it * 100) / 100.0 }
        }
        return null
    }

    private val startsOn = Regex("""\b(?:starts?|begins?)\s+(?:on\s+)?(\d{1,2})/(\d{1,2})\b""", RegexOption.IGNORE_CASE)

    /** Local midnight of the announced start day; a date that already passed by a month or more means next year. */
    fun startOf(title: String, now: Long): Long? {
        val m = startsOn.find(title) ?: return null
        val mo = m.groupValues[1].toInt(); val d = m.groupValues[2].toInt()
        if (mo !in 1..12 || d !in 1..31) return null
        val c = java.util.Calendar.getInstance().apply { timeInMillis = now; set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
        val year = c.get(java.util.Calendar.YEAR)
        c.isLenient = false
        return try {
            c.set(year, mo - 1, d)
            var t = c.timeInMillis
            if (t < now - 30L * 86_400_000) { c.set(year + 1, mo - 1, d); t = c.timeInMillis }
            t
        } catch (e: Exception) { null }
    }

    private fun item(el: org.jsoup.nodes.Element, feed: Feed, now: Long): Pair<RawListing, Long?>? {
        val rawTitle = titleOf(el)
        val link = el.selectFirst("link")?.text()?.trim().orEmpty()
        if (rawTitle.isEmpty() || link.isEmpty()) return null
        // expired posts are leads that no longer exist
        el.selectFirst("dealnews|expires, expires")?.text()?.let { e -> parseTime(e, iso)?.let { t -> if (t < now) return null } }
        if (Regex("""\bexpired\b""", RegexOption.IGNORE_CASE).containsMatchIn(rawTitle)) return null

        // TechBargains ends every title with the price ("... $225 eGift Card + $25 Card $225"); others lead with it
        val endPriced = feed.id == "techbargains"
        val amounts = dollars.findAll(rawTitle).filter { isPrice(rawTitle, it) }
        // a sale announced for later may name only its saving; a deal that is live now needs a price of its own
        val m = (if (endPriced) amounts.lastOrNull() else amounts.firstOrNull()) ?: (if (startOf(rawTitle, now) != null) dollars.find(rawTitle) else null) ?: return null
        val price = m.groupValues[1].replace(",", "").toDoubleOrNull()?.takeIf { it >= 1.0 } ?: return null
        val ambiguous = ambiguousPrice.containsMatchIn(rawTitle)

        // title text without the price and the shipping tail
        // DealNews writes "<product> for $42 ..." / "for From $10": the "for" goes with the price
        var t = rawTitle.replace(Regex("""\s+for\s+(?:from\s+)?(?=\$)""", RegexOption.IGNORE_CASE), " ")
        if (endPriced) t = t.removeSuffix(m.value)
        else t = t.replace(dollars, " ").replace(Regex("""\(\s*\)"""), " ")
        t = leadNoise.replace(t, "")
        t = t.replace(Regex("""^\s*[:|\-]\s*"""), "")
        t = tailNoise.replace(t.trim(), "")
        t = t.replace(Regex("""\s*\|\s*"""), " ").replace(Regex("""\s+"""), " ").trim().trimEnd('+', '-', ':', ',', '|', ' ')
        val desc = el.selectFirst("description")?.text().orEmpty()
        val store = el.selectFirst("dealnews|retailer, retailer, vendorname")?.text()?.trim()?.trimEnd('!')?.takeIf { it.isNotBlank() }
            ?: Regex("""^([A-Z][\w'&. -]{1,30}?) \[[\w.-]+\.\w+] has""").find(desc)?.groupValues?.get(1)
            ?: Regex("""\b(?:at|@) ([A-Z][\w'&.]*(?: [A-Z][\w'&.]*){0,2})(?: via [\w .]+)?\s*$""").find(t)?.groupValues?.get(1)
        t = t.replace(Regex("""\s+(?:at|@) ${Regex.escape(store ?: "§")}(?: via [\w .]+)?\s*$"""), "").trim()
        if (t.length < 6) return null

        val low = rawTitle.lowercase()
        val badges = mutableListOf("community", "feed:${feed.id}")
        if (store != null) badges += "store:$store"
        if (Regex("""\bprime\b""").containsMatchIn(low)) badges += "needs-prime"
        if (Regex("""\b(?:costco|sam'?s club|bj'?s) members?\b""").containsMatchIn(low)) badges += "needs-membership"
        if (Regex("""\bcode\b|\bcoupon\b|\bw/ promo""").containsMatchIn(low + " " + desc.lowercase().take(300))) badges += "needs-coupon"
        val refurb = Regex("""\brefurb|\bcertified refurbished\b|\bgrade [abc]\b""").containsMatchIn(low)
        val used = Regex("""\bused\b|\bopen[- ]box\b""").containsMatchIn(low)
        val free = Regex("""free (?:s&h|shipping)""").containsMatchIn(low)
        return Pair(RawListing(
            // TechBargains links go straight to the store, sometimes through a redirect where the query is what tells deals apart
            itemId = if (endPriced) link else link.substringBefore('?'), title = t, price = price,
            priceMax = if (ambiguous) price * 1.5 else null,
            shipping = if (free) 0.0 else null, freeShipping = if (free) true else null,
            condition = when { refurb -> "REFURB"; used -> "USED"; else -> "UNKNOWN" },
            url = link, imageUrl = imageOf(el), seller = store, badges = badges, blurb = rawTitle, marketplace = null,
            productUrl = productUrl((if (endPriced) "$link " else "") + el.selectFirst("content|encoded")?.text().orEmpty() + " " + desc),
        ), startOf(rawTitle, now))
    }

    /** Some feeds put HTML entities inside CDATA, where the XML reader leaves them alone ("8&quot; Frying Pan"). */
    private fun titleOf(el: org.jsoup.nodes.Element): String = Parser.unescapeEntities(el.selectFirst("title")?.text().orEmpty(), false).trim()

    private fun parseTime(s: String, f: SimpleDateFormat): Long? = try { synchronized(f) { f.parse(s.trim())?.time } } catch (e: Exception) { null }
}
