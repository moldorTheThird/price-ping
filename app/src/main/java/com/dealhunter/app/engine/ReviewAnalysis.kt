package com.dealhunter.app.engine

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One customer review as a store page (or text the user pasted) shows it. */
data class Review(
    val text: String,
    val rating: Int? = null,
    val title: String? = null,
    val author: String? = null,
    /** Epoch millis of the day it was posted, if shown. */
    val date: Long? = null,
    /** True / false when the store marks verified purchases; null when it doesn't say. */
    val verified: Boolean? = null,
    /** The store labels it (or the text says) it was written for a free product, discount, prize or promotion. */
    val incentivized: Boolean = false,
    /** Collected on the brand's own site and copied to the store. */
    val syndicated: Boolean = false,
    val helpful: Int? = null,
)

/** A theme the store's own review summary reports (Amazon "Customers say": performance, value...). */
data class Aspect(val label: String, val positive: Boolean, val mentions: Int)

/** Everything the app could read about a product's reviews. */
data class ReviewData(
    val url: String,
    val store: String,
    val productTitle: String? = null,
    val average: Double? = null,
    val count: Int? = null,
    /** Number of 1..5-star ratings (index 0 = one star), when the store shows the breakdown. */
    val stars: List<Int>? = null,
    val reviews: List<Review> = emptyList(),
    /** Which reviews were read, in words ("the 30 newest reviews"). */
    val sample: String = "the reviews on the product page",
    /** The reviews are the newest ones, so time patterns and "recent vs overall" are meaningful. */
    val recentSample: Boolean = false,
    val aspects: List<Aspect> = emptyList(),
    val notes: List<String> = emptyList(),
)

/** One finding. [impact] is what it did to the trust score (negative = warning, positive = reassurance). */
data class Signal(val id: String, val title: String, val detail: String, val impact: Int, val short: String = "", val examples: List<String> = emptyList())

data class Flagged(val excerpt: String, val rating: Int?, val reasons: List<String>)

data class ReviewReport(
    /** 0..100, or null when there was too little to judge. */
    val trust: Int?,
    val grade: String,
    /** 0 none, 1 low, 2 medium, 3 high. */
    val confidence: Int,
    val verdict: String,
    val summary: String,
    val storeRating: Double?,
    val adjustedRating: Double?,
    val ratingCount: Int?,
    val analysed: Int,
    val stars: List<Int>?,
    val signals: List<Signal>,
    val passed: List<String>,
    val flagged: List<Flagged>,
    val aspects: List<Aspect>,
    val sample: String,
    val store: String,
    val title: String?,
    val url: String,
    val notes: List<String>,
    val at: Long,
) {
    val confidenceLabel get() = when (confidence) { 3 -> "High confidence"; 2 -> "Medium confidence"; 1 -> "Low confidence"; else -> "Not enough data" }

    fun encode(): String = JSONObject().apply {
        put("v", 1); trust?.let { put("trust", it) }; put("grade", grade); put("conf", confidence); put("verdict", verdict); put("summary", summary)
        storeRating?.let { put("rating", it) }; adjustedRating?.let { put("adj", it) }; ratingCount?.let { put("count", it) }
        put("n", analysed); stars?.let { put("stars", JSONArray(it)) }
        put("signals", JSONArray(signals.map { s -> JSONObject().put("id", s.id).put("t", s.title).put("d", s.detail).put("i", s.impact).put("s", s.short).put("ex", JSONArray(s.examples)) }))
        put("passed", JSONArray(passed))
        put("flagged", JSONArray(flagged.map { f -> JSONObject().put("x", f.excerpt).apply { f.rating?.let { put("r", it) } }.put("why", JSONArray(f.reasons)) }))
        put("aspects", JSONArray(aspects.map { a -> JSONObject().put("l", a.label).put("p", a.positive).put("m", a.mentions) }))
        put("sample", sample); put("store", store); title?.let { put("title", it) }; put("url", url); put("notes", JSONArray(notes)); put("at", at)
    }.toString()

    companion object {
        private fun strs(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }
        fun decode(s: String): ReviewReport? = runCatching {
            val o = JSONObject(s)
            ReviewReport(
                trust = if (o.has("trust")) o.getInt("trust") else null, grade = o.optString("grade", "?"), confidence = o.optInt("conf"),
                verdict = o.optString("verdict"), summary = o.optString("summary"),
                storeRating = if (o.has("rating")) o.getDouble("rating") else null, adjustedRating = if (o.has("adj")) o.getDouble("adj") else null,
                ratingCount = if (o.has("count")) o.getInt("count") else null, analysed = o.optInt("n"),
                stars = o.optJSONArray("stars")?.let { a -> (0 until a.length()).map { a.optInt(it) } },
                signals = o.optJSONArray("signals")?.let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { j -> Signal(j.optString("id"), j.optString("t"), j.optString("d"), j.optInt("i"), j.optString("s"), strs(j.optJSONArray("ex"))) } } } ?: emptyList(),
                passed = strs(o.optJSONArray("passed")),
                flagged = o.optJSONArray("flagged")?.let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { j -> Flagged(j.optString("x"), if (j.has("r")) j.getInt("r") else null, strs(j.optJSONArray("why"))) } } } ?: emptyList(),
                aspects = o.optJSONArray("aspects")?.let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { j -> Aspect(j.optString("l"), j.optBoolean("p"), j.optInt("m")) } } } ?: emptyList(),
                sample = o.optString("sample"), store = o.optString("store"), title = o.optString("title").ifBlank { null }, url = o.optString("url"),
                notes = strs(o.optJSONArray("notes")), at = o.optLong("at"),
            )
        }.getOrNull()
    }
}

object ReviewAnalysis {
    private const val DAY = 86_400_000L
    private val incentiveRx = Regex("""collected as part of a promotion|received (?:this|the) (?:product|item) (?:for )?free|free (?:product|sample) in exchange|in exchange for (?:an? |my )?(?:honest|unbiased|fair)?\s*review|discount(?:ed)? in exchange|vine customer review|vine voice|sent (?:me )?(?:this|it) (?:to (?:me )?)?(?:for )?(?:free|to review)|provided (?:to me )?(?:for free|at no cost|free of charge)|gifted|#ad\b|sponsored review|incentivi[sz]ed review|for my honest (?:review|opinion)""", RegexOption.IGNORE_CASE)
    /**
     * Wording that says the review was bought or steered: a refund or gift card for it, the seller reaching out, being asked to change it,
     * moving the conversation to a messaging app. (The FTC's 2024 rule bans paying for sentiment; review farms work through exactly these.)
     */
    private val solicitRx = Regex("""refund(?:ed)? (?:after|for|if|in exchange|once|when)|full refund for|(?:gift ?card|amazon card|paypal|venmo|cash ?app) (?:for|after|in exchange)|(?:seller|company|brand|vendor|they) (?:contacted|emailed|messaged|reached out|offered|asked me|sent me a (?:card|note|message))|asked me to (?:leave|write|post|change|update|edit|remove|revise)|in return for (?:a |my |this )?(?:review|5|five|positive)|for (?:a )?(?:5|five)[- ]?star|(?:whatsapp|telegram|wechat|signal)\b|review (?:for|and|in exchange for) (?:a )?(?:refund|reimbursement|payment|money)|(?:paid|payment) (?:for|to leave|to write) (?:this|a|my) review|reimburse(?:d|ment)? (?:for|after|in exchange)|free (?:replacement|product) (?:for|if|after) (?:a )?(?:review|5)""", RegexOption.IGNORE_CASE)
    /** Names stores give reviewers who didn't pick one: many different people share them. */
    private val anonymous = setOf("", "anonymous", "a customer", "customer", "amazon customer", "verified buyer", "verified purchaser", "guest", "null", "user", "kindle customer",
        "walmartcustomer", "walmart customer", "a walmart customer", "bestbuy customer", "best buy customer", "shopper", "verified customer", "reviewer", "buyer",
        "valued customer", "online customer", "newegg customer", "anon", "n/a", "none")
    /** A username rather than a plain first name: digits, underscores, or long. Two "Justin"s are probably two people. */
    private fun handleLike(a: String) = a.any { it.isDigit() || it == '_' } || a.replace(" ", "").length >= 10
    private val genericTypeWords = setOf("product", "item", "thing", "one", "unit", "set", "pack", "kit")
    /**
     * Product nouns, grouped so that words for the same kind of thing count as one ("ssd" and "drive"). Used to notice reviews
     * that describe a different product (a listing merged with another one, "review hijacking").
     */
    private val productGroups: Map<String, Int> = listOf(
        "ssd drive drives hdd nvme storage harddrive", "laptop notebook chromebook computer pc", "tablet ipad", "phone smartphone iphone",
        "headphones earbuds headset earphones airpods", "speaker soundbar", "tv television", "monitor display screen", "keyboard", "mouse",
        "charger cable cord adapter", "router modem wifi", "camera webcam", "printer ink toner", "watch smartwatch",
        "shoes shoe boots sneakers sandals slippers", "shirt tee blouse top", "dress skirt", "jacket coat hoodie sweater", "pants jeans shorts leggings",
        "socks", "hat cap beanie", "bag backpack purse tote luggage suitcase", "wallet", "case cover sleeve", "pillow cushion",
        "blanket throw comforter quilt", "sheets bedding", "towel towels", "mattress topper", "chair stool", "desk table", "lamp light bulb bulbs",
        "vacuum mop", "blender mixer", "toaster oven airfryer fryer", "kettle", "coffee espresso grinder", "pan pot skillet cookware", "knife knives",
        "mug cup tumbler bottle", "toy doll puzzle lego figure", "book novel story author", "game console controller", "drill driver saw tool tools",
        "battery batteries", "tent sleeping", "bike bicycle helmet", "shampoo conditioner lotion cream serum", "vitamins supplement capsules pills",
        "dog puppy", "cat kitten litter", "leash collar harness", "food snack treats", "candle", "perfume cologne fragrance", "glasses sunglasses",
        "ring necklace earrings bracelet jewelry", "filter", "brush comb", "razor shaver trimmer", "fan", "heater",
    ).flatMapIndexed { g, words -> words.split(' ').map { it to g } }.toMap()

    fun gradeOf(trust: Int?): String = when {
        trust == null -> "?"
        trust >= 85 -> "A"; trust >= 70 -> "B"; trust >= 55 -> "C"; trust >= 40 -> "D"; else -> "F"
    }
    fun verdictOf(grade: String): String = when (grade) {
        "A" -> "Reviews look genuine"; "B" -> "Reviews look mostly trustworthy"; "C" -> "Some warning signs in the reviews"
        "D" -> "Many warning signs in the reviews"; "F" -> "Reviews look unreliable"; else -> "Not enough reviews to judge"
    }

    private fun normText(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]+"), " ").replace(Regex("\\s+"), " ").trim()
    private fun shingles(w: List<String>): Set<String> = if (w.size < 3) emptySet() else (0..w.size - 3).map { w[it] + " " + w[it + 1] + " " + w[it + 2] }.toSet()
    private fun jaccard(a: Set<String>, b: Set<String>): Double = if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size
    fun excerpt(s: String, max: Int = 140): String {
        val t = s.replace(Regex("\\s+"), " ").trim()
        return if (t.length <= max) t else t.take(max).substringBeforeLast(' ') + "…"
    }
    private fun pct(x: Double) = "${(x * 100).roundToInt()}%"
    private fun stars(x: Double) = String.format(java.util.Locale.US, "%.1f★", x)
    private fun day(ms: Long): String = java.text.SimpleDateFormat("MMM d", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
    private fun of(n: Int, total: Int) = if (n == total) "All $total" else "$n of $total"

    private const val SAME_AUTHOR_DETAIL = "One reviewer name appears on more than one review of this one product."

    /** A report saved by an earlier version, with the names taken out (the reviewers' names are not known any more, except where it quoted them). */
    fun anonymized(r: ReviewReport): ReviewReport {
        val quoted = r.signals.filter { it.id == "same-author" }.flatMap { s -> Regex("\"([^\"]+)\"").findAll(s.detail).map { it.groupValues[1] }.toList() }
        val scrub = Anonymize.Scrubber(quoted)
        return r.copy(
            signals = r.signals.map { s -> s.copy(detail = when (s.id) {
                "same-author" -> SAME_AUTHOR_DETAIL
                // these quoted words in lower case with the punctuation gone, where a name can't be told apart: the quote goes
                "template" -> s.detail.replaceFirst(Regex("phrase \"[^\"]*\""), "six-word phrase")
                "openers" -> s.detail.replaceFirst(Regex("open with \"[^\"]*\""), "open with the same words")
                else -> scrub(s.detail)
            }, examples = s.examples.map { scrub(it) }) },
            flagged = r.flagged.map { it.copy(excerpt = scrub(it.excerpt)) },
        )
    }

    /** How many flagged reviews a report keeps (the screen shows the first few and offers the rest). */
    const val MAX_FLAGGED = 25

    fun isIncentiveText(s: String) = incentiveRx.containsMatchIn(s)
    private val labelRx = Regex("""\[?\s*this review was collected as part of a promotion\.?\s*\]?|\[?\s*incentivi[sz]ed review\s*\]?|originally (?:posted|published) (?:on|at) [a-z0-9.\- ]{2,40}\.?|vine customer review of free product""", RegexOption.IGNORE_CASE)

    /** The same wording, whoever posted it and however it was spaced or punctuated. null for reviews too short to be telling. */
    fun fingerprint(text: String): String? {
        val w = TextCues.words(text)
        if (w.size < REUSE_MIN_WORDS) return null
        val md = java.security.MessageDigest.getInstance("SHA-1").digest(w.take(60).joinToString(" ").toByteArray())
        return md.take(10).joinToString("") { "%02x".format(it) }
    }
    const val REUSE_MIN_WORDS = 12

    /** [seenElsewhere]: fingerprints of reviews read earlier on the pages of *different* products. */
    fun analyze(d: ReviewData, now: Long = System.currentTimeMillis(), seenElsewhere: Set<String> = emptySet()): ReviewReport {
        // the same review can appear twice on a page (top review + list); identical author+text+date is one review
        val revs = d.reviews.filter { it.text.isNotBlank() || !it.title.isNullOrBlank() }
            .distinctBy { (it.author ?: "") + "|" + normText(it.text).take(300) + "|" + (it.date ?: 0) + "|" + (it.title ?: "") }
        val n = revs.size
        val shown = revs.map { r ->
            val t = r.title?.trim()?.takeIf { t -> t.isNotBlank() && !normText(r.text).startsWith(normText(t)) }
            if (t == null) r.text else t + (if (t.last() in ".!?") " " else ". ") + r.text
        }
        // the stores' own labels ("[This review was collected as part of a promotion.]") are not the reviewer's words:
        // they are read for the reward check, then removed so they don't look like a shared script
        val texts = shown.map { labelRx.replace(it, " ").replace(Regex("""\s+"""), " ").trim() }
        // what a report quotes: the same reviews with the names taken out (the checks themselves still read the originals)
        val scrub = Anonymize.Scrubber(d.reviews.map { it.author })
        val safe = texts.map { scrub(it) }
        val signals = ArrayList<Signal>()
        val passed = ArrayList<String>()
        val notes = ArrayList(d.notes)
        val weight = DoubleArray(n) { 1.0 }
        var steady = false; var naturalStars = false
        val why = Array(n) { LinkedHashSet<String>() }

        // --- 1. reviews written for a free product, discount, prize or promotion
        val incentive = BooleanArray(n) { revs[it].incentivized || isIncentiveText(shown[it]) }
        val inc = incentive.count { it }
        if (inc > 0 && n > 0) {
            val share = inc.toDouble() / n
            // a share means little in a handful of reviews: 2 of 2 is not "100% of the reviews" in any useful sense
            val impact = if (inc == 1 && share < 0.1) -3 else if (n < 5) -min(8, 4 * inc) else -min(25.0, 6 + 40 * share).roundToInt()
            signals += Signal("incentive", "Reviews written for a reward",
                "${of(inc, n)} reviews checked (${pct(share)}) were written in exchange for a free product, discount, prize or promotion - the store labels them or the review says so. These are allowed, but studies find they rate products higher than ordinary buyers do.",
                impact, "${pct(share)} of the reviews were written for a reward",
                revs.indices.filter { incentive[it] }.take(3).map { "\"${excerpt(safe[it])}\"" })
            revs.indices.filter { incentive[it] }.forEach { weight[it] *= 0.4; why[it] += "written for a reward" }
        } else if (n >= 5) passed += "No reviews say they were written for a free product or promotion"

        // --- 2. verified purchases
        // reviews copied from the brand's site can't carry the store's "verified" mark: they are judged by the syndication check instead
        val known = revs.filter { it.verified != null && !it.syndicated }
        if (known.size >= 5) {
            val unv = known.count { it.verified == false }.toDouble() / known.size
            if (unv >= 0.4) signals += Signal("unverified", "Many reviews aren't from verified buyers",
                "${pct(unv)} of the reviews checked are not marked \"Verified purchase\": the store can't confirm these people bought it here.",
                -min(15.0, 25 * (unv - 0.25)).roundToInt(), "${pct(unv)} aren't verified purchases")
            else if (unv <= 0.10) signals += Signal("verified", "Verified buyers", "${pct(1 - unv)} of the reviews checked come from verified purchases.", 3)
            else if (unv <= 0.20) passed += "${pct(1 - unv)} of the reviews are from verified buyers"
        }

        // --- 3. copy-paste and template reviews
        val wordsOf = texts.map { TextCues.words(it) }
        // a phrase may only be quoted if it is also there once the names are out
        val safeWords by lazy { safe.map { " " + TextCues.words(it).joinToString(" ") + " " } }
        fun quotable(phrase: String, idx: Collection<Int>) = idx.all { safeWords[it].contains(" $phrase ") }
        val sh = wordsOf.map { shingles(it) }
        val parent = IntArray(n) { it }
        fun find(x: Int): Int { var a = x; while (parent[a] != a) a = parent[a]; return a }
        for (i in 0 until n) for (j in i + 1 until n) {
            if (wordsOf[i].size < 6 || wordsOf[j].size < 6) continue
            val same = normText(texts[i]) == normText(texts[j])
            if (same || (wordsOf[i].size >= 8 && wordsOf[j].size >= 8 && jaccard(sh[i], sh[j]) >= 0.5)) parent[find(j)] = find(i)
        }
        val groups = (0 until n).groupBy { find(it) }.values.filter { it.size >= 2 }
        if (groups.isNotEmpty()) {
            val members = groups.sumOf { it.size }
            signals += Signal("duplicates", "Copy-paste reviews",
                "$members reviews repeat each other's wording almost word for word${if (groups.size > 1) " (${groups.size} groups)" else ""}. Real buyers rarely write the same review twice; review farms and bots do.",
                -min(25, 8 * groups.size + 2 * (members - 2 * groups.size)), "$members reviews are near copies of each other",
                groups.take(2).flatMap { g -> g.take(2).map { "\"${excerpt(safe[it], 110)}\"" } })
            groups.flatten().forEach { weight[it] *= 0.25; why[it] += "near copy of another review" }
        }
        // the same unusual 6-word phrase in 3+ otherwise different reviews (a script handed to reviewers)
        val titleWords = TextCues.words(d.productTitle ?: "").toSet()
        val grams = HashMap<String, MutableSet<Int>>()
        val inGroup = groups.flatten().toSet()
        for (i in 0 until n) if (i !in inGroup) {
            val w = wordsOf[i]
            for (k in 0..w.size - 6) {
                val g = w.subList(k, k + 6)
                if (g.count { it in titleWords } >= 3 || g.count { it.length <= 3 } >= 4) continue
                grams.getOrPut(g.joinToString(" ")) { HashSet() } += i
            }
        }
        val shared = grams.filter { it.value.size >= 3 }.entries.sortedByDescending { it.value.size }
        if (shared.isNotEmpty()) {
            val who = shared.flatMap { it.value }.toSet()
            signals += Signal("template", "Scripted wording",
                "The same ${if (quotable(shared.first().key, shared.first().value)) "phrase \"${shared.first().key}\"" else "six-word phrase"} appears in ${shared.first().value.size} different reviews${if (shared.size > 1) " (and ${shared.size - 1} more shared phrases)" else ""}. Shared scripts are a sign of organised reviewing.",
                -min(12, 6 * shared.size.coerceAtMost(2)), "several reviews share a scripted phrase")
            who.forEach { weight[it] *= 0.6; why[it] += "shares a scripted phrase" }
        }

        // --- 4. wording that reads like a bot or template
        val susp = DoubleArray(n) { if (wordsOf[it].size >= 4) TextCues.suspicion(texts[it], revs[it].rating) else 0.0 }
        val scored = (0 until n).count { wordsOf[it].size >= 4 }
        val line = TextCues.thresholdFor(d.productTitle)
        val botIdx = (0 until n).filter { susp[it] >= line }
        // genuine reviews cross the line about 4% (Amazon-style) to 12% (phones, hotels) of the time in the lab: a few flags prove nothing
        val baseline = max(TextCues.BASELINE, 0.08)
        var naturalWording = false
        if (scored >= 5) {
            val share = botIdx.size.toDouble() / scored
            if (botIdx.size >= 3 && share >= 0.15) {
                signals += Signal("bot-text", "Bot-like or template wording",
                    "${of(botIdx.size, scored)} reviews (${pct(share)}) read like template or machine-written text: stock phrases, generic praise, no real detail about using the product, an unusually polished style. Up to ${pct(baseline)} of genuine reviews read like this too, so only a high share counts. (Wording alone is a weak test - today's AI-written reviews fool people about half the time - so it is checked against copies, timing and ratings.)",
                    (-min(35.0, 90 * (share - 2 * baseline)).roundToInt()).coerceAtMost(-2), "${pct(share)} read like template or bot text")
            } else if (share < 0.08 && scored >= 8) { passed += "The wording reads like real customers (details, time used, mixed opinions)"; naturalWording = true }
            botIdx.forEach { i -> weight[i] *= 0.35; TextCues.reasons(texts[i], revs[i].rating).forEach { why[i] += it }; if (why[i].isEmpty()) why[i] += "template-like wording" }
            // reassurance: many reviews describe real use
            val detailed = (0 until n).count { wordsOf[it].size >= 25 && TextCues.features(texts[it], revs[it].rating).let { f -> f[2] > 0.15 || f[3] > 0.2 } }
            if (detailed >= 3 && detailed.toDouble() / scored >= 0.35) signals += Signal("detail", "Detailed first-hand reviews",
                "${of(detailed, scored)} reviews describe real use: how long they've had it, numbers, set-up or comparisons.", 4)
        }

        // --- 5. stars that contradict the words
        val mism = (0 until n).filter { wordsOf[it].size >= 6 && TextCues.features(texts[it], revs[it].rating)[10] > 0.5 }
        if (mism.size >= 2 && mism.size.toDouble() / max(1, n) >= 0.12) {
            signals += Signal("mismatch", "Stars don't match the words",
                "${mism.size} reviews say the opposite of their star rating (for example 5 stars with a complaint). This happens with careless bots and with people paid to leave a star rating.",
                -min(10, 4 * mism.size), "${mism.size} reviews' words contradict their stars",
                mism.take(2).map { "${revs[it].rating}★: \"${excerpt(safe[it], 110)}\"" })
            mism.forEach { why[it] += "words contradict the stars" }
        }

        // --- 6. review bursts
        val dated = revs.mapNotNull { it.date }.sorted()
        if (dated.size >= 8) {
            val span = (dated.last() - dated.first()) / DAY.toDouble()
            var best = 0; var from = 0L
            var j = 0
            for (i in dated.indices) { while (dated[i] - dated[j] > 3 * DAY) j++; if (i - j + 1 > best) { best = i - j + 1; from = dated[j] } }
            val expected = dated.size * 3.0 / max(span, 3.0)
            if (span >= 14 && best >= 5 && best >= 0.35 * dated.size && best >= 3 * expected) {
                val inBurst = revs.filter { it.date != null && it.date >= from && it.date <= from + 3 * DAY }
                val five = inBurst.count { (it.rating ?: 0) >= 5 }.toDouble() / max(1, inBurst.size)
                signals += Signal("burst", "A burst of reviews",
                    "$best of ${dated.size} dated reviews (${pct(best.toDouble() / dated.size)}) were posted within 3 days (${day(from)}-${day(from + 3 * DAY)}), while the rest are spread over ${span.roundToInt()} days${if (five >= 0.8) ", and ${pct(five)} of the burst is 5-star" else ""}. Bursts often follow a paid review campaign or a giveaway.",
                    -min(20.0, 6 + 20.0 * best / dated.size + (if (five >= 0.8) 4 else 0)).roundToInt(), "$best reviews arrived within 3 days")
                revs.indices.filter { revs[it].date?.let { t -> t >= from && t <= from + 3 * DAY } == true && (revs[it].rating ?: 0) >= 5 }.forEach { weight[it] *= 0.7 }
            } else if (span >= 30) { passed += "Reviews are spread out over time (${span.roundToInt()} days), no sudden bursts"; steady = true }
        }

        // --- 7. the star breakdown
        val st = d.stars?.takeIf { it.size == 5 && it.sum() >= 20 }
        if (st != null) {
            val tot = st.sum().toDouble()
            val p5 = st[4] / tot; val p1 = st[0] / tot; val mid = (st[1] + st[2] + st[3]) / tot
            when {
                p5 >= 0.90 && mid <= 0.06 && tot >= 30 -> signals += Signal("too-perfect", "Almost only 5-star ratings",
                    "${pct(p5)} of ${tot.toInt()} ratings are 5 stars with almost no 2-4 star ratings. Even excellent products usually collect some middle ratings; a wall of 5s is typical of boosted listings.",
                    -8, "${pct(p5)} of ratings are 5 stars")
                p1 >= 0.12 && p5 >= 0.55 && mid <= 0.20 -> signals += Signal("polarized", "Love-it-or-hate-it ratings",
                    "${pct(p5)} five-star and ${pct(p1)} one-star ratings with few in between. That pattern appears when genuine complaints sit next to a block of boosted 5-star reviews - or when quality varies a lot between units.",
                    -6, "ratings are polarized (${pct(p5)} 5★, ${pct(p1)} 1★)")
                else -> { passed += "The star ratings have a natural spread"; naturalStars = true }
            }
        }

        // --- 8. newest reviews vs the overall rating
        val rated = revs.mapNotNull { it.rating }
        val avg = d.average ?: st?.let { s -> s.indices.sumOf { (it + 1) * s[it] }.toDouble() / s.sum() }
        if (d.recentSample && rated.size >= 8 && avg != null) {
            val recent = rated.average()
            if (avg - recent >= 0.7) signals += Signal("recent-drop", "Recent reviews are much worse",
                "The ${rated.size} newest reviews average ${stars(recent)}, well below the overall ${stars(avg)}. Quality may have changed, or older reviews were boosted.",
                -min(15.0, 12 * (avg - recent)).roundToInt(), "recent reviews average ${stars(recent)} vs ${stars(avg)} overall")
            else if (avg - recent <= 0.3) passed += "The newest reviews agree with the overall rating"
        }

        // --- 9. the same reviewer name several times
        // a repeated name counts when it is a username, or the reviews were posted within a week of each other or share wording
        val byName = revs.indices.groupBy { revs[it].author?.trim()?.lowercase()?.takeIf { a -> a !in anonymous && a.length >= 3 } }.filterKeys { it != null }
        val repeated = byName.filter { (name, idx) ->
            idx.size >= 2 && (handleLike(name!!) || idx.any { i -> idx.any { j -> i < j && (
                (revs[i].date != null && revs[j].date != null && abs(revs[i].date!! - revs[j].date!!) <= 7 * DAY) || jaccard(sh[i], sh[j]) >= 0.3) } })
        }.mapKeys { it.key!! }
        if (repeated.isNotEmpty()) signals += Signal("same-author", "Same reviewer, several reviews",
            SAME_AUTHOR_DETAIL,
            -min(12, 6 * repeated.size), "a reviewer name repeats")

        // --- 10. reviews about a different product (merged listing / hijacked reviews)
        val titleGroups = titleWords.mapNotNull { productGroups[it] }.toSet()
        if (titleGroups.isNotEmpty() && n >= 6) {
            val foreign = HashMap<String, Int>()
            for (i in 0 until n) {
                val w = wordsOf[i].toSet()
                if (w.any { (it in titleWords && it !in genericTypeWords && it.length > 2) || productGroups[it] in titleGroups }) continue
                (w.filter { productGroups[it] != null }).toSet().forEach { foreign[it] = (foreign[it] ?: 0) + 1 }
            }
            foreign.maxByOrNull { it.value }?.takeIf { it.value >= 3 && it.value >= 0.3 * n }?.let { (word, c) ->
                signals += Signal("off-topic", "Reviews describe a different product",
                    "$c of $n reviews talk about a \"$word\" and never mention what this listing sells. Sellers sometimes merge a new product into an old listing to inherit its reviews.",
                    -15, "$c reviews describe a different product")
            }
        }

        // --- 11. syndicated reviews
        val syn = revs.count { it.syndicated }
        if (n >= 5 && syn.toDouble() / n >= 0.5) signals += Signal("syndicated", "Collected by the brand",
            "${pct(syn.toDouble() / n)} of the reviews were collected on the brand's own website and copied here, so the store didn't confirm the purchases.", -3, "most reviews come from the brand's site")

        // --- 12. one-liners: little to judge
        if (n >= 8 && wordsOf.count { it.size < 6 }.toDouble() / n >= 0.5)
            signals += Signal("thin", "Mostly one-line reviews", "Most reviews are a few words long, which gives little to judge and is easy to fake.", -3, "most reviews are one-liners")

        // --- 13. no review texts, but the rating, how many people gave it and (Amazon) the "Customers say" themes.
        // Not enough to read the reviews themselves, but enough for a cautious, clearly labelled first look - instead of a bare "?".
        val ratingsOnly = n < 3 && avg != null && (d.count ?: st?.sum() ?: 0) >= 20
        if (ratingsOnly) {
            val cnt = d.count ?: st!!.sum()
            when {
                avg!! >= 4.8 && cnt < 300 -> signals += Signal("near-perfect", "A near-perfect rating from few buyers",
                    "${stars(avg)} from $cnt ratings. Real products almost always settle between 4.0 and 4.7 once enough people rate them; a near-perfect score from a few hundred or fewer is common on boosted listings.",
                    -8, "${stars(avg)} from only $cnt ratings")
                avg in 3.9..4.75 && cnt >= 500 -> signals += Signal("established", "Many ratings, a believable average",
                    "${stars(avg)} from $cnt ratings: a large number of buyers and the kind of average real products get.", 3)
                avg < 3.5 -> signals += Signal("low-rating", "Buyers rate it poorly",
                    "${stars(avg)} from $cnt ratings: many buyers were not happy with it.", -4, "rated only ${stars(avg)}")
            }
            if (cnt < 50) signals += Signal("few-ratings", "Few ratings", "Only $cnt ratings so far - easy for a seller to influence.", -4, "only $cnt ratings")
            val neg = d.aspects.count { !it.positive }; val pos = d.aspects.count { it.positive }
            if (neg >= 1 && pos >= 1) signals += Signal("themes-mixed", "Buyers mention pros and cons",
                "The store's summary of what buyers say lists $pos good point${if (pos == 1) "" else "s"} and $neg complaint${if (neg == 1) "" else "s"} - real buyer feedback is usually mixed like this.", 2)
            else if (pos >= 3 && neg == 0 && avg!! >= 4.7) signals += Signal("themes-all-good", "Only praise in the summary",
                "Every theme in the store's summary of the reviews is positive.", -2, "the review summary has no complaints")
        }

        // --- 14. reviews that say they were bought or steered (refund / gift card for it, the seller reached out, asked to change it)
        val solicited = (0 until n).filter { solicitRx.containsMatchIn(shown[it]) && !incentive[it] }
        if (solicited.isNotEmpty()) {
            signals += Signal("solicited", "Reviews mention being paid or asked",
                "${of(solicited.size, n)} review${if (solicited.size == 1) "" else "s"} mention a refund, gift card or payment tied to the review, a seller reaching out, or being asked to write or change it. That is how review farms and rebate schemes work (the FTC bans paying for positive reviews).",
                -min(14, 4 + 3 * solicited.size), "${solicited.size} review${if (solicited.size == 1) "" else "s"} mention being paid or asked",
                solicited.take(2).map { "\"${excerpt(safe[it], 110)}\"" })
            solicited.forEach { weight[it] *= 0.5; why[it] += "mentions a refund, payment or being asked" }
        }

        // --- 15. the same opening in many reviews ("I recently purchased this ..."): batches written from one prompt or script
        if (n >= 10) {
            val openers = (0 until n).filter { wordsOf[it].size >= 8 }.groupBy { wordsOf[it].take(4).joinToString(" ") }
            openers.maxByOrNull { it.value.size }?.takeIf { it.value.size >= 4 && it.value.size >= 0.2 * n }?.let { (op, idx) ->
                signals += Signal("openers", "Reviews start the same way",
                    "${idx.size} of $n reviews open with ${if (quotable(op, idx)) "\"$op...\"" else "the same words"}. Different people rarely start the same way; batches written from one script or prompt do.",
                    -min(10, 3 + idx.size), "${idx.size} reviews open with the same words")
                idx.forEach { weight[it] *= 0.7; why[it] += "same opening as other reviews" }
            }
        }

        // --- 16. verified buyers rate it far lower than unverified reviewers do (the verified mark is the one thing a seller can't buy cheaply)
        run {
            val v = revs.filter { it.verified == true && !it.syndicated && it.rating != null }.map { it.rating!! }
            val u = revs.filter { it.verified == false && !it.syndicated && it.rating != null }.map { it.rating!! }
            if (v.size >= 4 && u.size >= 4 && u.average() - v.average() >= 0.8)
                signals += Signal("verified-gap", "Unverified reviewers rate it much higher",
                    "Reviewers who didn't verify a purchase average ${stars(u.average())}; verified buyers average ${stars(v.average())}. A gap this wide often means friendly reviews from people who never bought it.",
                    -min(8, (4 * (u.average() - v.average())).roundToInt()), "unverified reviews rate it ${stars(u.average() - v.average())} higher".replace("★", " stars"))
        }

        // --- 17. a near-perfect average from not many reviews, with no complaint anywhere in the sample
        if (!ratingsOnly && avg != null && avg >= 4.8 && (d.count ?: n) < 150 && n >= 10 && rated.count { it <= 3 } == 0)
            signals += Signal("no-complaints", "A near-perfect average and no complaints",
                "${stars(avg)} from ${d.count ?: n} reviews, and none of the $n reviews read gives fewer than 4 stars. Real products collect some bad experiences; boosted ones often don't.",
                -6, "near-perfect rating with no complaints in the sample")

        // --- 18. word-for-word reviews seen before on a different product (a reviewer or seller reusing text across listings)
        if (seenElsewhere.isNotEmpty()) {
            val again = (0 until n).filter { !revs[it].syndicated && fingerprint(revs[it].text)?.let { f -> f in seenElsewhere } == true }
            if (again.isNotEmpty()) {
                signals += Signal("reused", "Same review on another product",
                    "${again.size} review${if (again.size == 1) "" else "s"} here ${if (again.size == 1) "repeats" else "repeat"}, word for word, a review you checked on a different product. People do not write one review for two things; review sellers and bots reuse text.",
                    -min(20, 5 + 5 * again.size), "${again.size} review${if (again.size == 1) " was" else "s were"} also on another product",
                    again.take(2).map { "\"${excerpt(safe[it], 110)}\"" })
                again.forEach { weight[it] *= 0.3; why[it] += "also posted on another product" }
            }
        }

        // reassurance: the evidence a real crowd leaves
        if (naturalWording) signals += Signal("natural", "Wording reads like real customers", "Few reviews read like templates or machine writing, and many give specifics.", 2)
        if (steady) signals += Signal("steady", "Reviews arrive steadily", "Reviews are spread over time with no burst.", 2)
        if (naturalStars) signals += Signal("spread", "Natural star spread", "Ratings are spread the way real buyers' are, not a wall of 5s.", 1)

        // reassurance: criticism exists
        if (n >= 6) {
            val critical = (0 until n).count { (revs[it].rating ?: 5) <= 3 || TextCues.features(texts[it], revs[it].rating)[8] > 0 }
            if (critical >= 2) signals += Signal("criticism", "Honest criticism present", "$critical reviews mention downsides or give 3 stars or fewer: genuine review sets almost always have some.", 3)
        }

        // --- the score
        val warnings = signals.filter { it.impact < 0 }
        val credits = min(14, signals.filter { it.impact > 0 }.sumOf { it.impact })
        // a title-only or one-line review says little: it counts as half a review towards confidence
        val substance = (0 until n).sumOf { if (wordsOf[it].size >= 8) 1.0 else 0.5 }
        val confidence = when {
            substance >= 20 -> 3
            substance >= 8 -> 2
            substance >= 3 || (st != null && st.sum() >= 50) || ratingsOnly -> 1
            else -> 0
        }
        // 2.1.0: nothing wrong found is not proof of honesty. Start at a plain B; an A has to be earned by evidence (verified buyers, real detail,
        // complaints, steady dates, natural wording) and by enough reviews read. A rating alone never gets above a B, a few reviews never above a high B.
        val trust = when {
            confidence == 0 -> null
            ratingsOnly && substance < 3 -> (76 + credits + warnings.sumOf { it.impact }).coerceIn(0, 79)
            confidence == 1 -> (76 + credits + warnings.sumOf { it.impact }).coerceIn(0, 82)
            confidence == 2 -> (76 + credits + warnings.sumOf { it.impact }).coerceIn(0, 92)
            else -> (76 + credits + warnings.sumOf { it.impact }).coerceIn(0, 100)
        }
        val grade = gradeOf(trust)

        // the rating without the suspect reviews
        val ratedIdx = (0 until n).filter { revs[it].rating != null }
        val adjusted = if (ratedIdx.size >= 3 && avg != null) {
            val plain = ratedIdx.map { revs[it].rating!! }.average()
            val wsum = ratedIdx.sumOf { weight[it] }
            val weighted = if (wsum > 0) ratedIdx.sumOf { revs[it].rating!! * weight[it] } / wsum else plain
            (avg + (weighted - plain)).coerceIn(1.0, 5.0).let { (it * 10).roundToInt() / 10.0 }
        } else null

        // most telling first (more reasons, lower weight); "written for a reward" alone is shown at most 3 times
        val rewardOnly = (0 until n).filter { why[it].toList() == listOf("written for a reward") }.drop(3).toSet()
        val flagged = (0 until n).filter { why[it].isNotEmpty() && it !in rewardOnly }
            .sortedWith(compareByDescending<Int> { why[it].size }.thenBy { weight[it] })
            .take(MAX_FLAGGED).map { Flagged(excerpt(safe[it], 220), revs[it].rating, why[it].toList()) }

        if (d.count != null && d.count < 10) notes += "Only ${d.count} review${if (d.count == 1) "" else "s"} in total, so any judgement is tentative."
        if (n == 0 && (d.count ?: 0) > 0) notes += "The store page showed the rating but none of the review texts."

        val top = warnings.sortedBy { it.impact }.take(2).map { it.short.ifBlank { it.title.lowercase() } }
        val summary = buildString {
            if (trust == null) {
                append("Not enough review text to judge")
                if (avg != null) append(" (the store shows ${stars(avg)}${d.count?.let { " from $it ratings" } ?: ""})")
                append(".")
                if (top.isNotEmpty()) append(" Noted: ${top.joinToString("; ")}.")
                return@buildString
            }
            if (ratingsOnly && substance < 3) {
                append("Grade $grade ($trust/100), judged from the ${stars(avg!!)} rating from ${d.count ?: st?.sum()} buyers" +
                    (if (n == 0) " only - the store didn't show the review texts. " else " - the store showed only $n review text${if (n == 1) "" else "s"}. "))
                if (top.isEmpty()) append("Nothing unusual in the rating") else append(top.joinToString(", and ").replaceFirstChar { it.uppercase() })
                append(".")
                return@buildString
            }
            append("Grade $grade ($trust/100) from $n review${if (n == 1) "" else "s"}. ")
            if (top.isEmpty()) append("No warning signs found")
            else append(top.joinToString(", and ").replaceFirstChar { it.uppercase() })
            append(".")
            if (adjusted != null && avg != null && abs(adjusted - avg) >= 0.1) append(" Counting suspect reviews less, the rating is about ${stars(adjusted)} instead of ${stars(avg)}.")
        }

        return ReviewReport(
            trust = trust, grade = grade, confidence = confidence, verdict = verdictOf(grade), summary = summary,
            storeRating = avg?.let { (it * 10).roundToInt() / 10.0 }, adjustedRating = adjusted, ratingCount = d.count ?: st?.sum(), analysed = n, stars = d.stars,
            signals = signals.sortedBy { it.impact }.map { it.copy(detail = scrub(it.detail)) }, passed = passed.distinct(), flagged = flagged, aspects = d.aspects, sample = d.sample,
            store = d.store, title = d.productTitle, url = d.url, notes = notes, at = now,
        )
    }

    /**
     * How much a review report changes a deal's score. [weight]: 0 off, 1 light, 2 strong. Trust 80+ never lowers a score;
     * lower trust lowers it in proportion, scaled by how sure the analysis is. Very trustworthy reviews add a little.
     */
    fun dealFactor(trust: Int?, confidence: Int, weight: Int): Double {
        if (trust == null || confidence <= 0 || weight <= 0) return 1.0
        val strength = if (weight >= 2) 0.35 else 0.15
        val sure = when (confidence) { 1 -> 0.5; 2 -> 0.8; else -> 1.0 }
        val penalty = strength * sure * ((80 - trust) / 60.0).coerceIn(0.0, 1.0)
        val bonus = if (trust >= 88) 0.03 * sure * (if (weight >= 2) 1.5 else 1.0) else 0.0
        return 1.0 - penalty + bonus
    }
}

/**
 * Puts a review report into a deal's score. The score before reviews is kept in the breakdown ("base") so the factor can be
 * re-applied when the setting or the report changes, and the breakdown records the grade so the deal page can explain it.
 */
object ReviewScore {
    data class Note(val trust: Int, val grade: String, val confidence: Int, val factor: Double, val base: Int, val weight: Int)

    fun baseOf(breakdown: String, score: Int): Int = runCatching { JSONObject(breakdown).let { if (it.has("base")) it.getInt("base") else score } }.getOrDefault(score)

    fun apply(base: Int, breakdown: String, trust: Int?, grade: String, confidence: Int, weight: Int): Pair<Int, String> {
        val o = runCatching { JSONObject(breakdown) }.getOrElse { JSONObject() }
        o.remove("rev"); o.remove("base")
        if (trust == null || confidence <= 0) return base to o.toString()
        val f = ReviewAnalysis.dealFactor(trust, confidence, weight)
        val score = (base * f).roundToInt().coerceIn(0, 100)
        o.put("base", base)
        o.put("rev", JSONObject().put("t", trust).put("g", grade).put("c", confidence).put("f", f).put("w", weight))
        return score to o.toString()
    }

    fun note(breakdown: String): Note? = runCatching {
        val o = JSONObject(breakdown)
        val r = o.optJSONObject("rev") ?: return null
        Note(r.getInt("t"), r.getString("g"), r.getInt("c"), r.getDouble("f"), o.optInt("base"), r.optInt("w"))
    }.getOrNull()

    /** With "strong" weighting, a deal whose reviews look unreliable (and the analysis is fairly sure) is shown but not pushed. */
    fun blocksNotification(trust: Int?, confidence: Int, weight: Int) = weight >= 2 && trust != null && trust < 35 && confidence >= 2
}
