package com.dealhunter.app.net

import com.dealhunter.app.engine.Aspect
import com.dealhunter.app.engine.Review
import com.dealhunter.app.engine.ReviewAnalysis
import com.dealhunter.app.engine.ReviewData
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.Locale

/**
 * Reads the customer reviews a product page publishes: schema.org reviews (what stores give search engines), the review
 * data Walmart / Newegg / Amazon put in the page, and the store's public "all reviews" page where one exists without
 * signing in. Also reads review text the user copied from any site. Pure: no Android, so the lab tests it on saved pages.
 */
object ReviewPages {
    private val dateFormats = listOf("M/d/yyyy", "yyyy-MM-dd", "MMMM d, yyyy", "MMM d, yyyy", "d MMMM yyyy", "MM/dd/yy")

    fun host(url: String) = runCatching { java.net.URI(url).host.orEmpty().lowercase().removePrefix("www.") }.getOrDefault("")

    fun storeName(url: String): String {
        val h = host(url)
        return when {
            "amazon." in h -> "Amazon"; "walmart." in h -> "Walmart"; "bestbuy." in h -> "Best Buy"; "bhphotovideo." in h -> "B&H"
            "microcenter." in h -> "Micro Center"; "newegg." in h -> "Newegg"; "target." in h -> "Target"; "ebay." in h -> "eBay"
            "homedepot." in h -> "Home Depot"; "lowes." in h -> "Lowe's"; "costco." in h -> "Costco"; "gamestop." in h -> "GameStop"
            "staples." in h -> "Staples"; "officedepot." in h -> "Office Depot"; "adorama." in h -> "Adorama"; "dell." in h -> "Dell"
            h.isBlank() -> "Pasted reviews"
            else -> h.substringBeforeLast('.').substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
    }

    /** Midnight UTC of a date in any of the formats stores print, or null. */
    fun parseDate(s0: String?): Long? {
        val s = s0?.trim()?.substringBefore('T')?.replace(Regex("^.*?\\bon\\s+"), "")?.trim() ?: return null
        if (s.isBlank()) return null
        for (f in dateFormats) {
            val fmt = java.text.SimpleDateFormat(f, Locale.US).apply { isLenient = false; timeZone = java.util.TimeZone.getTimeZone("UTC") }
            val d = runCatching { fmt.parse(s) }.getOrNull() ?: continue
            return d.time
        }
        return null
    }

    private fun num(v: Any?): Double? = when (v) {
        is Number -> v.toDouble()
        is String -> v.replace(",", "").trim().toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }

    /** Everything readable on one page. [url] is the page's own address. */
    fun parse(html: String, url: String): ReviewData = parse(Jsoup.parse(html.take(4_000_000), url), html, url)

    /** [html] is the page source [doc] was parsed from (Amazon's review themes are read from it directly). */
    fun parse(doc: Document, html: String, url: String): ReviewData {
        val h = host(url)
        val parts = ArrayList<ReviewData>()
        if ("walmart." in h) walmart(doc, url)?.let { parts += it }
        if ("amazon." in h) parts += amazon(doc, html, url)
        if ("newegg." in h) newegg(doc, url)?.let { parts += it }
        parts += jsonLd(doc, url)
        parts += microdata(doc, url)
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.takeIf { it.isNotBlank() } ?: doc.title()
        return mergeAll(url, parts, title.takeIf { it.isNotBlank() }?.take(200))
    }

    fun mergeAll(url: String, parts: List<ReviewData>, title: String?): ReviewData {
        val withReviews = parts.filter { it.reviews.isNotEmpty() }
        val best = withReviews.maxByOrNull { it.reviews.size }
        return ReviewData(
            url = url, store = storeName(url),
            productTitle = parts.firstNotNullOfOrNull { it.productTitle } ?: title,
            average = parts.firstNotNullOfOrNull { it.average },
            count = parts.mapNotNull { it.count }.maxOrNull(),
            stars = parts.firstNotNullOfOrNull { it.stars },
            reviews = best?.reviews ?: emptyList(),
            sample = best?.sample ?: "the product page",
            recentSample = best?.recentSample ?: false,
            aspects = parts.flatMap { it.aspects }.distinctBy { it.label }.take(12),
            notes = parts.flatMap { it.notes }.distinct(),
        )
    }

    /** Combines the product page with extra review pages (e.g. Walmart's newest-first pages). */
    fun combine(main: ReviewData, extra: List<ReviewData>): ReviewData {
        val more = extra.filter { it.reviews.isNotEmpty() }
        if (more.isEmpty()) return main.copy(average = main.average ?: extra.firstNotNullOfOrNull { it.average }, count = main.count ?: extra.firstNotNullOfOrNull { it.count }, stars = main.stars ?: extra.firstNotNullOfOrNull { it.stars })
        val reviews = more.flatMap { it.reviews }
        return main.copy(
            average = main.average ?: more.firstNotNullOfOrNull { it.average },
            count = listOfNotNull(main.count, *more.map { it.count }.toTypedArray()).maxOrNull(),
            stars = more.firstNotNullOfOrNull { it.stars } ?: main.stars,
            reviews = reviews,
            sample = if (more.all { it.recentSample }) "the ${reviews.size} newest reviews" else "${reviews.size} reviews",
            recentSample = more.all { it.recentSample },
            notes = (main.notes + more.flatMap { it.notes }).distinct(),
        )
    }

    /** Amazon's product id in a link (/dp/, /gp/product/, /product-reviews/, /gp/aw/d/). */
    fun asin(url: String): String? = Regex("/(?:dp|gp/product|product-reviews|gp/aw/d)/([A-Z0-9]{10})(?:[/?#]|$)").find(url)?.groupValues?.get(1)

    /** Amazon's newest-first review pages: shown only to signed-in shoppers, so used only with the user's own sign-in. */
    fun amazonReviewPages(url: String, pages: Int = 3): List<String> {
        val a = asin(url) ?: return emptyList()
        return (1..pages).map { p -> "https://www.amazon.com/product-reviews/$a/?sortBy=recent&reviewerType=all_reviews&pageNumber=$p" }
    }

    /** Public review pages worth one more request each (newest first, so time patterns can be read). Empty when there are none. */
    fun extraPages(url: String, html: String?, pages: Int = 3): List<String> {
        val h = host(url)
        if ("walmart." in h) {
            val id = Regex("/(?:ip|reviews/product)/(?:[^/?#]+/)?(\\d{5,})").find(url)?.groupValues?.get(1) ?: return emptyList()
            return (1..pages).map { p -> "https://www.walmart.com/reviews/product/$id?sort=submission-desc" + if (p > 1) "&page=$p" else "" }
        }
        if ("bestbuy." in h && html != null) {
            // schema.org aggregateRating carries the store's own reviews page
            val u = Regex("\"url\"\\s*:\\s*\"(https://www\\.bestbuy\\.com/[^\"]+/reviews)\"").find(html)?.groupValues?.get(1)
            return listOfNotNull(u?.let { "$it?sort=MOST_RECENT" })
        }
        return emptyList()
    }

    // --- schema.org JSON-LD (Best Buy, B&H, Micro Center, Newegg rating, most smaller shops)
    private fun jsonLd(doc: Document, url: String): List<ReviewData> {
        val out = ArrayList<ReviewData>()
        for (sc in doc.select("script[type=application/ld+json]")) {
            val root = runCatching { JSONTokener(sc.data().trim()).nextValue() }.getOrNull() ?: continue
            for (p in objects(root)) {
                val type = p.opt("@type")?.toString().orEmpty()
                if (!type.contains("Product", true) && !p.has("review") && !p.has("aggregateRating")) continue
                val agg = p.optJSONObject("aggregateRating")
                val reviews = ArrayList<Review>()
                val rv = p.opt("review") ?: p.opt("reviews")
                val arr = when (rv) { is JSONArray -> (0 until rv.length()).mapNotNull { rv.optJSONObject(it) }; is JSONObject -> listOf(rv); else -> emptyList() }
                for (r in arr) {
                    val body = (r.optString("reviewBody").ifBlank { r.optString("description") }).trim()
                    val title = r.optString("name").trim().takeIf { it.isNotBlank() && it != "null" }
                    if (body.isBlank() && title == null) continue
                    val best = num(r.optJSONObject("reviewRating")?.opt("bestRating")) ?: 5.0
                    val rating = num(r.optJSONObject("reviewRating")?.opt("ratingValue"))?.let { (it * 5.0 / best).let { x -> Math.round(x).toInt() } }?.coerceIn(1, 5)
                    val author = when (val a = r.opt("author")) { is JSONObject -> a.optString("name"); is String -> a; else -> null }?.takeIf { it.isNotBlank() && it != "null" }
                    reviews += Review(body.ifBlank { title ?: "" }, rating, title?.takeIf { body.isNotBlank() }, author, parseDate(r.optString("datePublished")),
                        incentivized = ReviewAnalysis.isIncentiveText(body))
                }
                if (agg == null && reviews.isEmpty()) continue
                out += ReviewData(url, storeName(url), p.optString("name").takeIf { it.isNotBlank() },
                    average = num(agg?.opt("ratingValue"))?.let { v -> v * 5.0 / (num(agg?.opt("bestRating")) ?: 5.0) }?.takeIf { it in 0.5..5.0 },
                    count = num(agg?.opt("reviewCount") ?: agg?.opt("ratingCount"))?.toInt(),
                    reviews = reviews, sample = "the ${reviews.size} reviews the product page publishes")
            }
        }
        return out
    }

    private fun objects(v: Any?): List<JSONObject> = when (v) {
        is JSONArray -> (0 until v.length()).flatMap { objects(v.opt(it)) }
        is JSONObject -> listOf(v) + objects(v.opt("@graph"))
        else -> emptyList()
    }

    // --- microdata (itemprop=review)
    private fun microdata(doc: Document, url: String): List<ReviewData> {
        val els = doc.select("[itemprop=review]")
        if (els.isEmpty()) return emptyList()
        val reviews = els.mapNotNull { e ->
            val body = e.selectFirst("[itemprop=reviewBody], [itemprop=description]")?.text()?.trim().orEmpty()
            if (body.isBlank()) return@mapNotNull null
            val rating = e.selectFirst("[itemprop=ratingValue]")?.let { it.attr("content").ifBlank { it.text() } }?.toDoubleOrNull()?.let { Math.round(it).toInt() }?.coerceIn(1, 5)
            Review(body, rating, e.selectFirst("[itemprop=name]")?.text(), e.selectFirst("[itemprop=author]")?.text(),
                parseDate(e.selectFirst("[itemprop=datePublished]")?.let { it.attr("content").ifBlank { it.text() } }), incentivized = ReviewAnalysis.isIncentiveText(body))
        }
        val agg = doc.selectFirst("[itemprop=aggregateRating]")
        return listOf(ReviewData(url, storeName(url),
            average = agg?.selectFirst("[itemprop=ratingValue]")?.let { it.attr("content").ifBlank { it.text() } }?.toDoubleOrNull(),
            count = agg?.selectFirst("[itemprop=reviewCount], [itemprop=ratingCount]")?.let { it.attr("content").ifBlank { it.text() } }?.replace(",", "")?.toIntOrNull(),
            reviews = reviews, sample = "the ${reviews.size} reviews on the page"))
    }

    // --- Walmart: product page and /reviews/product pages carry the review data in __NEXT_DATA__
    private fun walmart(doc: Document, url: String): ReviewData? {
        val data = doc.selectFirst("script#__NEXT_DATA__")?.data() ?: return null
        val root = runCatching { JSONObject(data) }.getOrNull() ?: return null
        val r = findWith(root, "customerReviews", 0) ?: return null
        val arr = r.optJSONArray("customerReviews") ?: JSONArray()
        val reviews = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { c ->
            val badges = c.optJSONArray("badges")?.let { b -> (0 until b.length()).map { i -> b.optJSONObject(i)?.let { o -> o.optString("id") + " " + (o.optJSONObject("glassBadge")?.optString("id") ?: "") } ?: "" } }.orEmpty().joinToString(" ")
            val text = c.optString("reviewText").takeIf { it != "null" }.orEmpty()
            Review(
                text = text, rating = c.optInt("rating").takeIf { it in 1..5 }, title = c.optString("reviewTitle").takeIf { it.isNotBlank() && it != "null" },
                author = c.optString("userNickname").takeIf { it.isNotBlank() && it != "null" }, date = parseDate(c.optString("reviewSubmissionTime")),
                verified = badges.contains("VerifiedPurchaser"),
                incentivized = badges.contains("Incentiv", true) || badges.contains("PrizeIncentive") || badges.contains("Sampling", true) || ReviewAnalysis.isIncentiveText(text),
                syndicated = !c.isNull("syndicationSource") && c.opt("syndicationSource") != null,
                helpful = c.optInt("positiveFeedback"),
            )
        }
        val counts = listOf("One", "Two", "Three", "Four", "Five").map { r.optInt("ratingValue${it}Count", -1) }
        val sort = r.optString("activeSort")
        val recent = sort.contains("submission", true) || sort.contains("recent", true)
        return ReviewData(url, "Walmart",
            average = num(r.opt("averageOverallRating")) ?: num(r.opt("roundedAverageOverallRating")),
            count = r.optInt("totalReviewCount", -1).takeIf { it >= 0 } ?: counts.takeIf { c -> c.all { it >= 0 } }?.sum(),
            stars = counts.takeIf { c -> c.all { it >= 0 } },
            reviews = reviews, sample = if (recent) "the ${reviews.size} newest reviews" else "the ${reviews.size} reviews on the page", recentSample = recent)
    }

    private fun findWith(o: Any?, key: String, depth: Int): JSONObject? {
        if (depth > 14) return null
        when (o) {
            is JSONObject -> {
                if (o.optJSONArray(key) != null) return o
                for (k in o.keys()) findWith(o.opt(k), key, depth + 1)?.let { return it }
            }
            is JSONArray -> for (i in 0 until minOf(o.length(), 60)) findWith(o.opt(i), key, depth + 1)?.let { return it }
        }
        return null
    }

    // --- Newegg (mobile page): review cards with title, eggs, author, date
    private fun newegg(doc: Document, url: String): ReviewData? {
        val cards = doc.select(".item-content.review")
        if (cards.isEmpty()) return null
        val reviews = cards.mapNotNull { c ->
            val rating = c.selectFirst(".rating-eggs")?.className()?.let { Regex("rating-(\\d)").find(it)?.groupValues?.get(1)?.toIntOrNull() }
            val title = c.selectFirst(".review-title")?.text()?.trim().orEmpty()
            val body = c.selectFirst(".review-body")?.text()?.trim().orEmpty()
            if (title.isBlank() && body.isBlank()) null
            else Review(body.ifBlank { title }, rating, title.takeIf { body.isNotBlank() }, c.selectFirst(".review-by span")?.text(), parseDate(c.selectFirst(".item-after")?.text()))
        }
        return ReviewData(url, "Newegg", reviews = reviews, sample = "the ${reviews.size} review titles on the product page")
    }

    // --- Amazon: rating, count, star breakdown and review cards when the page has them; else the "Customers say" summary
    private fun amazon(doc: Document, html: String, url: String): ReviewData {
        val avg = Regex("([0-9.]+) out of 5").find(doc.selectFirst("[data-hook=average-stars-rating-text], [data-hook=rating-out-of-text], #acrPopover")?.let { it.attr("title").ifBlank { it.text() } }.orEmpty())?.groupValues?.get(1)?.toDoubleOrNull()
        val count = Regex("([0-9,]+)").find(doc.selectFirst("[data-hook=total-rating-count], #acrCustomerReviewText")?.text().orEmpty())?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
        // desktop histogram: "77 percent of reviews have 5 stars"
        val pct = IntArray(5) { -1 }
        doc.select("#histogramTable [aria-label], #histogramTable a[title], ul#histogramTable li a").forEach { e ->
            val s = e.attr("aria-label").ifBlank { e.attr("title") }
            Regex("(\\d+) percent of reviews have (\\d) stars?").find(s)?.let { m -> pct[m.groupValues[2].toInt() - 1] = m.groupValues[1].toInt() }
        }
        val stars = if (count != null && pct.all { it >= 0 } && pct.sum() in 95..105) pct.map { Math.round(it / 100.0 * count).toInt() } else null
        val reviews = doc.select("[data-hook=review], [id^=customer_review]").distinctBy { it.id().ifBlank { it.text().take(80) } }.mapNotNull { e ->
            val body = e.selectFirst("[data-hook=review-body], [data-hook=reviewText]")?.text()?.trim().orEmpty()
            if (body.isBlank()) return@mapNotNull null
            val rating = Regex("([0-9.]+) out of 5").find(e.selectFirst("[data-hook=review-star-rating], [data-hook=cmps-review-star-rating], .review-rating")?.text().orEmpty())?.groupValues?.get(1)?.toDoubleOrNull()?.let { Math.round(it).toInt() }
            val all = e.text()
            Review(body, rating, e.selectFirst("[data-hook=review-title]")?.text()?.replace(Regex("^[0-9.]+ out of 5 stars\\s*"), ""),
                e.selectFirst(".a-profile-name")?.text(), parseDate(e.selectFirst("[data-hook=review-date]")?.text()),
                verified = all.contains("Verified Purchase"), incentivized = all.contains("Vine Customer Review", true) || all.contains("Free Product", true) || ReviewAnalysis.isIncentiveText(body),
                helpful = Regex("(\\d+|One) (?:person|people) found").find(all)?.groupValues?.get(1)?.let { if (it == "One") 1 else it.toIntOrNull() })
        }
        // "Customers say" themes (Amazon's own summary of all reviews), shipped as base64 component data
        val aspects = ArrayList<Aspect>()
        for (m in Regex("k\\+b64 ([A-Za-z0-9+/=]{40,})").findAll(html)) {
            val s = runCatching { String(java.util.Base64.getDecoder().decode(m.groupValues[1].let { it + "=".repeat((4 - it.length % 4) % 4) })) }.getOrNull() ?: continue
            if (!s.contains("\"mentions\"")) continue
            val v = runCatching { JSONObject(s).optJSONObject("k-data")?.optJSONArray("value") }.getOrNull() ?: continue
            for (i in 0 until v.length()) v.optJSONObject(i)?.let { a ->
                if (a.has("label") && a.has("mentions")) aspects += Aspect(a.optString("label"), a.optString("sentiment") != "negative", a.optInt("mentions"))
            }
        }
        val notes = if (reviews.isEmpty() && (count ?: 0) > 0) listOf("Amazon shows full reviews only to signed-in shoppers. Sign in to your Amazon account under Settings > Reviews, or copy the reviews from the Amazon app or site and paste them in the Reviews tab.") else emptyList()
        val recent = url.contains("sortBy=recent")
        return ReviewData(url, "Amazon", average = avg, count = count, stars = stars, reviews = reviews,
            sample = if (recent) "the ${reviews.size} newest reviews" else "the ${reviews.size} reviews on the product page", recentSample = recent,
            aspects = aspects.distinctBy { it.label }, notes = notes)
    }

    // --- text the user copied from any review page
    private val starRx = Regex("""(?i)(?:^|\b)(?:rated\s+)?([1-5](?:\.0)?)\s*(?:out of 5(?: stars?)?|/\s*5|stars?\b)|^\s*([★☆]{5})""")
    private val dateLineRx = Regex("""(?i)^(?:reviewed in .*? on |posted |written |date:?\s*)?((?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.? \d{1,2},? \d{4}|\d{1,2}/\d{1,2}/\d{2,4}|\d{4}-\d{2}-\d{2})\s*$""")
    private val noiseRx = Regex("""(?i)^(helpful|report|report abuse|read more|see more|show more|translate review.*|\d+ (?:people|person) found this helpful|one person found this helpful|was this review helpful.*|yes|no|\(\d+\)|share|like|reply|top reviews.*|customer reviews.*|see all reviews.*|sort by.*|filter by.*)$""")
    private val metaRx = Regex("""(?i)^(?:size|color|colour|style|capacity|pattern|configuration|model|edition|platform|format|item package quantity)\s*(?:name)?\s*:""")

    /**
     * Splits pasted text into reviews. Understands what review pages look like when copied: a star line ("5.0 out of 5 stars",
     * "Rated 4 out of 5", "★★★★☆") starts a review and the short line just before it is the reviewer; date, "Verified Purchase"
     * and "Vine" lines are read; buttons and variant lines are dropped. Without star lines, blank lines separate reviews.
     */
    fun parsePasted(text: String, url: String = ""): ReviewData {
        val lines = text.replace("\r", "").lines().map { it.trim() }
        val reviews = ArrayList<Review>()
        var cur: MutableMap<String, Any?>? = null
        val body = StringBuilder()
        fun flush() {
            val c = cur ?: return
            val t = body.toString().trim()
            if (t.isNotBlank() || c["title"] != null) {
                reviews += Review(t.ifBlank { c["title"] as String }, c["rating"] as Int?, (c["title"] as String?)?.takeIf { t.isNotBlank() }, c["author"] as String?, c["date"] as Long?,
                    verified = c["verified"] as Boolean?, incentivized = (c["inc"] == true) || ReviewAnalysis.isIncentiveText(t))
            }
            cur = null; body.clear()
        }
        fun isStar(line: String) = starRx.find(line)?.let { m -> line.length < 160 && m.range.first < 12 } == true
        val useStars = lines.count { isStar(it) } >= 2
        fun isAuthor(p: String) = p.length in 2..40 && p.split(' ').size <= 4 && dateLineRx.find(p) == null && !isStar(p) && !noiseRx.matches(p) && !metaRx.containsMatchIn(p) && (!p.endsWith('.') || Regex("""(?:^|\s)[A-Z]\.$""").containsMatchIn(p))
        /** Reads one line into the current review. */
        fun take(line: String) {
            val c = cur ?: return
            when {
                dateLineRx.find(line) != null -> c["date"] = parseDate(dateLineRx.find(line)!!.groupValues[1])
                line.contains("Verified Purchase", true) || line.equals("Verified Buyer", true) -> c["verified"] = true
                line.contains("Vine Customer Review", true) || line.contains("Free Product", true) || line.contains("Incentivized Review", true) -> c["inc"] = true
                noiseRx.matches(line) || metaRx.containsMatchIn(line) -> {}
                line.length <= 60 && c["title"] == null && body.isEmpty() && useStars && !line.endsWith('.') -> c["title"] = line
                else -> { if (body.isNotEmpty()) body.append(' '); body.append(line) }
            }
        }
        if (!useStars) {
            for (line in lines) {
                if (line.isBlank()) { flush(); continue }
                if (cur == null) cur = mutableMapOf()
                take(line)
            }
            flush()
        } else {
            // lines after a blank are held: if a star line follows, the last of them is the next reviewer's name
            val held = ArrayList<String>()
            var gap = false
            for (line in lines) {
                if (line.isBlank()) { gap = true; continue }
                if (isStar(line)) {
                    val author = held.lastOrNull()?.takeIf { isAuthor(it) }
                    (if (author != null) held.dropLast(1) else held).forEach { take(it) }
                    held.clear(); gap = false
                    flush()
                    val sm = starRx.find(line)!!
                    val r = sm.groupValues[1].takeIf { it.isNotBlank() }?.toDouble()?.toInt() ?: sm.groupValues[2].count { it == '★' }
                    val rest = line.substring(sm.range.last + 1).trim().trimStart('.', '-', ':', '|').trim()
                    cur = mutableMapOf("rating" to r, "title" to rest.takeIf { it.length in 2..150 }, "author" to author)
                    continue
                }
                if (gap || cur == null) held += line else take(line)
            }
            held.forEach { take(it) }
            flush()
        }
        return ReviewData(url, if (url.isBlank()) "Pasted reviews" else storeName(url), reviews = reviews, sample = "the ${reviews.size} reviews you pasted")
    }

    /** Drops a store's name from the end of a page title ("... - Walmart.com", "... | Best Buy"). */
    fun cleanTitle(t: String?): String? = t?.replace(Regex("\\s*[-|:–]\\s*(?:walmart\\.com|best buy|amazon\\.com|b&h photo.*|newegg\\.com|micro center|newegg|bestbuy\\.com|target)\\s*$", RegexOption.IGNORE_CASE), "")?.trim()?.ifBlank { null }

    /** Normalises a link someone pasted or shared: finds the first URL in the text and drops tracking parameters. */
    fun cleanUrl(text: String): String? {
        val u = Regex("https?://[^\\s<>\"']+").find(text)?.value?.trimEnd('.', ',', ')', ']') ?: return null
        return runCatching {
            val uri = java.net.URI(u)
            val keep = uri.rawQuery?.split('&')?.filter { p ->
                val k = p.substringBefore('=').lowercase()
                !(k.startsWith("utm_") || k in setOf("ref", "ref_", "tag", "psc", "th", "pd_rd_w", "pd_rd_r", "pd_rd_wg", "pf_rd_p", "pf_rd_r", "content-id", "linkcode", "creative", "creativeasin", "ascsubtag", "athcpid", "athpgid", "athznid", "irgwc", "sourceid", "veh", "gclid", "fbclid", "clickid", "affid", "classid", "wmlspartner", "selectedsellerid", "from", "sr", "qid", "keywords", "crid", "sprefix", "dib", "dib_tag"))
            }?.joinToString("&")
            "${uri.scheme}://${uri.rawAuthority}${uri.rawPath ?: ""}" + (if (keep.isNullOrBlank()) "" else "?$keep")
        }.getOrDefault(u)
    }
}
