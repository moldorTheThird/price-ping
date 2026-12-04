package com.dealhunter.app.engine

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/** Filters out accessories, parts listings and unrelated results so scoring compares like with like. */
object Relevance {
    private val stop = setOf("the", "a", "an", "for", "and", "with", "of", "new")
    private val splitter = Regex("[^\\p{L}\\p{N}]+")
    private val marks = Regex("\\p{M}+")
    private val junk = listOf(
        "case for", "cover for", "compatible with", "replacement", "for parts", "parts only", "not working",
        "broken", "screen protector", "assembly", "headband", "ear pad", "earpad", "ear cushion", "repair kit",
        "charging cable", "skin for", "sticker", "manual only", "box only", "empty box",
    )

    /** Lower-case, strip accents, fold full-width/compatibility characters (e.g. "Ünï" -> "uni"). */
    fun fold(s: String): String =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKD).replace(marks, "").lowercase()

    private fun allTokens(s: String): List<String> = fold(s).split(splitter).filter { it.isNotEmpty() }

    /** Size units written after a number: "1 TB" in a search means "1TB". */
    private val unitWords = setOf("tb", "gb", "mb", "w", "mah", "hz", "mm", "cm", "ft", "oz", "lb", "lbs", "qt", "v", "wh", "kg", "l", "ml", "gal", "pk", "pack", "ct", "count", "k", "mp")

    /** Glues a number to the unit after it ("1", "tb" -> "1tb") so "1 TB SSD" and "1TB SSD" search for the same thing. */
    private fun glueUnits(t: List<String>): List<String> {
        val out = ArrayList<String>(t.size)
        var i = 0
        while (i < t.size) {
            val a = t[i]; val b = t.getOrNull(i + 1)
            if (b != null && a.all { it.isDigit() } && b in unitWords) { out += a + b; i += 2 } else { out += a; i++ }
        }
        return out
    }

    /** Query tokens: stop-words dropped, unless that would leave nothing (e.g. a search for just "the"). */
    fun tokens(s: String): List<String> {
        val all = glueUnits(allTokens(s))
        val f = all.filter { it !in stop }
        return if (f.isEmpty()) all else f
    }

    private fun editDistance(a: String, b: String): Int {
        if (kotlin.math.abs(a.length - b.length) > 2) return 3
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    /**
     * A likely typo in a search that matched nothing: "1TD SSD" when the stores' titles say "1TB SSD". Looks at the words the search
     * needs that no title has, and swaps in a word the titles use a lot that is one letter away (two for long words; numbers must stay
     * the same, so "1TD" can become "1TB" but never "2TB"). Returns the corrected search only when it then matches at least 2 titles
     * (and more than the search did), else null.
     */
    fun suggest(query: String, titles: List<String>): String? {
        if (titles.size < 2) return null
        val qt = tokens(query).distinct()
        val titleToks = titles.map { t -> glueUnits(allTokens(t)).toSet() + allTokens(t).toSet() }
        val freq = HashMap<String, Int>()
        titleToks.forEach { ts -> ts.forEach { freq[it] = (freq[it] ?: 0) + 1 } }
        var fixed = query
        var changed = false
        for (tok in qt) {
            if ((freq[tok] ?: 0) >= 2 || tok.length < 3) continue
            if (titles.count { fold(it).replace(splitter, "").contains(tok) } >= 2) continue
            val digits = tok.filter { it.isDigit() }
            val maxD = if (tok.length >= 7) 2 else 1
            val best = freq.entries.asSequence()
                .filter { (w, n) -> n >= 2 && w != tok && w.length >= 2 && w.filter { it.isDigit() } == digits && (digits.isNotEmpty() || w.none { it.isDigit() }) }
                .map { (w, n) -> Triple(w, n, editDistance(tok, w)) }
                .filter { it.third in 1..maxD }
                .sortedWith(compareBy<Triple<String, Int, Int>> { it.third }.thenByDescending { it.second })
                .firstOrNull()?.first ?: continue
            // keep how the user wrote it: "1TD" -> "1TB", "samsnug" -> "samsung"
            val rx = Regex("(?i)(?<![\\p{L}\\p{N}])" + Regex.escape(tok) + "(?![\\p{L}\\p{N}])")
            val m = rx.find(fold(fixed)) ?: continue
            val orig = fixed.substring(m.range)
            val rep = if (orig.any { it.isLetter() } && orig.filter { it.isLetter() }.all { it.isUpperCase() }) best.uppercase() else best
            fixed = fixed.replaceRange(m.range, rep)
            changed = true
        }
        if (!changed) return null
        val before = titles.count { matches(it, query, "") }
        val after = titles.count { matches(it, fixed, "") }
        return fixed.takeIf { after >= 2 && after > before }
    }

    /** "No listing mentions '1td' - did you mean '1TB SSD'?" for the alert card. */
    fun hint(query: String, titles: List<String>): String? {
        val s = suggest(query, titles) ?: return null
        val missing = tokens(query).filterNot { it in tokens(s) }
        return "No listing mentions '${missing.joinToString("', '")}' - did you mean '$s'?|$s"
    }

    // Words that are only ever accessories, never the product itself
    private val accessoryNouns = setOf(
        "hook", "hooks", "eartip", "eartips", "skin", "skins", "lanyard", "keychain", "strap", "straps", "protector", "protectors",
        "sleeve", "pouch", "holder", "controller", "controllers", "gamepad", "gamepads", "lens-cap", "tips", "stylus", "grip", "grips", "decal", "decals", "bracket", "carabiner",
    )
    // "...for AirPods", "compatible with Sony XM5": the product named in the query comes AFTER one of these => the listing sells something that fits it
    private val fitsWords = setOf("for", "fits", "compatible", "fit", "replacement", "designed", "protective", "cover", "case")

    /**
     * True when the listing is something made *for* the searched product (case, ear hooks, strap...) rather than the product.
     * Never fires for words the user searched for, so "airpods case" still finds cases.
     */
    fun isAccessory(title: String, query: String): Boolean {
        val tt = allTokens(title); val qt = tokens(query).toSet()
        if (tt.isEmpty() || qt.isEmpty()) return false
        // someone searching for accessories on purpose gets them
        if (qt.any { it in accessoryNouns || it in setOf("case", "cases", "cover", "covers", "charger", "cable", "adapter", "dock", "mount", "accessory", "accessories", "replacement", "compatible", "enclosure", "heatsink") }) return false
        val anchor = tt.indexOfFirst { t -> t in qt && t.length >= 3 }          // first place the product name appears
        if (anchor < 0) return false
        if (tt.any { it in accessoryNouns && it !in qt }) return true
        // "<something> for/compatible-with <product>": a fit word BEFORE the product name, either "for"/"fits"/"compatible" itself
        val firstFit = tt.indexOfFirst { it == "for" || it == "fits" || it == "compatible" }
        if (firstFit in 0 until anchor) return true
        // "<product> case only", "<product> cover" with no "with/includes" before it
        val nouns = setOf("case", "cover", "charger", "cable", "adapter", "dock", "mount")
        val nounIdx = tt.indexOfFirst { it in nouns && it !in qt }
        if (nounIdx >= 0) {
            val before = tt.subList(maxOf(0, nounIdx - 4), nounIdx)
            val bundled = before.any { it in setOf("with", "includes", "including", "w", "plus", "and", "free", "wireless", "charging", "magsafe", "usb", "lightning") }
            val only = tt.getOrNull(nounIdx + 1) == "only"
            if (only || (!bundled && nounIdx < anchor + 1 && tt.size <= 14 && nounIdx > 0 && nounIdx <= 3)) return true
        }
        // Parts and refills sold under the product's name: "Frosty SWIRLi Original Pints 2 Pack", "Shark Vacuum Replacement Filters".
        // Only when the part word comes right after the product name (it is what's being sold), is not bundled ("Maker with 2 Pints"),
        // and is not describing a searched word after it ("Brita Water Filter Pitcher").
        val queryIdx = tt.indices.filter { tt[it] in qt && tt[it].length >= 2 }
        for (i in tt.indices) {
            val t = tt[i]
            if (t !in partNouns || t in qt) continue
            val lastQ = queryIdx.lastOrNull { it < i } ?: continue
            if (i - lastQ > 3) continue
            if (tt.subList(lastQ + 1, i).any { it in bundleWords }) continue
            if (tt.subList(i + 1, minOf(tt.size, i + 3)).any { it in qt }) continue
            return true
        }
        return false
    }
    private val partNouns = setOf("pint", "pints", "lid", "lids", "container", "containers", "refill", "refills", "filter", "filters", "blade", "blades",
        "bag", "bags", "part", "parts", "attachment", "attachments", "cartridge", "cartridges", "accessory", "accessories", "replacement", "spare", "spares")
    private val bundleWords = setOf("with", "includes", "including", "w", "plus", "and", "bundle", "comes")

    fun matches(title: String, query: String, exclude: String): Boolean = why(title, query, exclude) == null

    private val decimalNum = Regex("""(?<![\d.])\d+[.,]\d+(?![\d])""")
    /** Same thing, written differently in store titles (compared with spaces/punctuation removed). */
    private val synonyms = mapOf(
        // many drive titles never say "SSD" ("990 PRO 2TB NVMe M.2") or "NVMe" ("2TB M.2 PCIe 4.0"): either word implies the other
        "ssd" to listOf("solidstate", "nvme"), "hdd" to listOf("harddrive", "harddisk"), "tv" to listOf("television"),
        "nvme" to listOf("nonvolatilememory", "pcie"), "headphones" to listOf("headphone", "headset"), "laptop" to listOf("notebook"),
        // brands written more than one way in titles
        "teamgroup" to listOf("tforce", "teamgrp"), "wd" to listOf("westerndigital"), "gskill" to listOf("gskil"),
        "ps5" to listOf("playstation5"), "ps4" to listOf("playstation4"), "4k" to listOf("uhd", "2160p"), "usbc" to listOf("usbc", "typec"), "typec" to listOf("typec", "usbc"),
    )
    /** Whole-word aliases (a short word must not be searched for inside other words). */
    private val tokenAliases = mapOf("westerndigital" to setOf("wd"), "teamgroup" to setOf("tforce"), "tforce" to setOf("teamgroup"))
    private val capTok = Regex("""^(\d+)(tb|gb)$""")
    /** "2tb" is also written 2000GB / 2048GB; "1000gb" is also 1TB: the other spellings of a capacity token. */
    private fun capacityAliases(tok: String): List<String> {
        val m = capTok.find(tok) ?: return emptyList()
        val n = m.groupValues[1].toIntOrNull() ?: return emptyList()
        return if (m.groupValues[2] == "tb") listOf("${n * 1000}gb", "${n * 1024}gb")
        else if (n >= 1000 && n % 1000 == 0) listOf("${n / 1000}tb") else if (n >= 1000 && n % 1024 == 0) listOf("${n / 1024}tb") else emptyList()
    }

    // Phrases that mean "this is not the product" wherever they appear...
    private val hardJunk = setOf("for parts", "parts only", "not working", "broken", "manual only", "box only", "empty box", "screen protector", "repair kit", "skin for", "sticker")
    // ...and phrases that only mean that when they come BEFORE the product's name ("Replacement battery for X", "Case for X").
    // After the name they describe the product itself ("1TB SSD, compatible with laptops and PCs", "replacement for your old HDD").

    /** Why a listing is not a match for the search (null = it matches). Used by the lab to audit false rejections. */
    fun why(title: String, query: String, exclude: String): String? {
        val ft = fold(title)
        val tt = allTokens(title).toSet()
        val compact = ft.replace(splitter, "")
        // Decimal sizes ("2.5\"", "1.5TB", "6.7 inch") are ONE number: "2.5" must not be satisfied by an unrelated "M.2 ... Gen 5".
        val qf = fold(query)
        val decimals = decimalNum.findAll(qf).map { it.value.replace(',', '.') }.toList()
        val decimalParts = decimals.flatMap { it.split('.') }.toSet()
        // unit words that only qualify a size ("6.7 inch", "2.5 in") are satisfied by the size itself (titles write 6.7")
        val units = setOf("inch", "inches", "in")
        val qt = tokens(query).let { all -> if (decimals.isEmpty()) all else all.filterNot { it in decimalParts || it in units } }
        if (qt.isEmpty() && decimals.isEmpty()) return "empty search"
        val ftNum = ft.replace(',', '.')
        decimals.firstOrNull { d -> !Regex("(?<![\\d.])" + Regex.escape(d) + "(?![\\d])").containsMatchIn(ftNum) }?.let { return "missing $it" }
        if (qt.isEmpty()) return null
        // exact word; or, for model-like tokens (3+ chars with a digit) and long words (5+), inside a run-together title like "WH-1000XM5";
        // or a common way of writing the same thing ("solid state drive" for SSD)
        fun has(tok: String) = tok in tt || (tok.length >= 3 && tok.any { it.isDigit() } && compact.contains(tok)) || (tok.length >= 5 && compact.contains(tok)) ||
            synonyms[tok]?.any { compact.contains(it) } == true || capacityAliases(tok).any { compact.contains(it) } ||
            tokenAliases[tok]?.any { it in tt } == true ||
            // "earbuds" for "earbud" (and back); "pro 2" for "Pro (2nd Generation)"
            (tok.length >= 6 && tok.endsWith("s") && tok.dropLast(1).let { it in tt || compact.contains(it) }) || (tok.length in 4..9 && tok.none(Char::isDigit) && (tok + "s") in tt) ||
            (tok.length == 1 && tok[0].isDigit() && listOf("st", "nd", "rd", "th").any { (tok + it) in tt }) ||
            // "M.2" drives are NVMe unless the title says SATA, and are solid-state drives: many titles say "2TB M.2" and nothing else
            ((tok == "nvme" || tok == "ssd") && compact.contains("m2") && !(tok == "nvme" && compact.contains("sata")))
        val hit = qt.count { has(it) }
        val missingNum = qt.filter { tok -> tok.any { it.isDigit() } }.filterNot { has(it) }
        if (missingNum.isNotEmpty()) return "missing ${missingNum.joinToString()}"
        if (hit.toDouble() / qt.size < 0.8) return "missing words"
        val q = fold(query)
        hardJunk.firstOrNull { ft.contains(it) && !q.contains(it.substringBefore(' ')) }?.let { return "junk: $it" }
        // where the product's name first appears in the title (first matched search word of 3+ letters)
        val words = allTokens(title)
        val anchorWord = words.indexOfFirst { w -> qt.any { it.length >= 3 && (w == it || (it.any { c -> c.isDigit() } && w.contains(it))) } }
        val anchorPos = if (anchorWord < 0) Int.MAX_VALUE else words.take(anchorWord).sumOf { it.length + 1 }
        for (j in junk) {
            if (j in hardJunk || q.contains(j.substringBefore(' '))) continue
            val at = ft.replace(splitter, " ").indexOf(j)
            if (at >= 0 && at < anchorPos) return "junk before product: $j"
        }
        // the wrong kind of drive (SATA for an NVMe search, external for an internal one, 1TB for 2TB, Gen3 for Gen5)
        SpecMatch.conflict(query, title)?.let { return "spec: $it" }
        val ex = fold(exclude).split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        ex.firstOrNull { ft.contains(it) }?.let { return "excluded: $it" }
        return null
    }
}

data class ScoreWeights(val market: Int, val history: Int, val ease: Int, val momentum: Int)

data class ScoreInput(
    val price: Double,
    val shipping: Double?,
    val listPrice: Double?,
    val inStock: Boolean,
    val freeShipping: Boolean?,
    val condition: String,
    val sellerRating: Double?,
    val reliability: Double,
    /** Landed (new-equivalent) prices of the *other* in-stock comparable listings seen right now. */
    val marketPrices: List<Double>,
    /** This listing's own previous landed prices, oldest first. */
    val ownHistory: List<Double>,
    /** Previous market-median landed prices for this alert, oldest first. */
    val marketHistory: List<Double>,
    /** 0..100 - higher means the alert fires more readily. */
    val sensitivity: Int,
    /** When set, the market reference price to use instead of the median of [marketPrices] (peer-matched by the pipeline). */
    val marketRef: Double? = null,
    /** How many listings that reference rests on. */
    val marketN: Int = marketPrices.size,
    /** 0..1 - 1.0 when it rests on 3+ listings of the same product. */
    val marketConfidence: Double = if (marketPrices.size >= 3) 1.0 else 0.5,
    val marketLabel: String = "other listings",
) {
    val landed: Double get() = price + (shipping ?: 0.0)
    /** Landed price expressed as a "new-condition equivalent" so used/refurb aren't compared like-for-like with new. */
    val effLanded: Double get() = landed / conditionFactor(condition)
}

/** Typical resale value of a condition relative to new. */
fun conditionFactor(condition: String): Double = when (condition) { "REFURB" -> 0.82; "USED" -> 0.68; else -> 1.0 }

data class Part(val name: String, val value: Double, val weight: Int, val note: String)

data class ScoreResult(val score: Int, val parts: List<Part>, val flags: List<String>) {
    fun encode(): String = JSONObject().apply {
        put("flags", JSONArray(flags))
        put("parts", JSONArray(parts.map { JSONObject().put("n", it.name).put("v", it.value).put("w", it.weight).put("t", it.note) }))
    }.toString()
}

data class DecodedBreakdown(
    val parts: List<Part>, val flags: List<String>,
    val trustScore: Int? = null, val trustParts: List<Part> = emptyList(), val trustFlags: List<String> = emptyList(), val dealScore: Int? = null,
)

private fun partsOf(a: JSONArray): List<Part> = (0 until a.length()).map { val p = a.getJSONObject(it); Part(p.getString("n"), p.getDouble("v"), p.getInt("w"), p.getString("t")) }
private fun strsOf(a: JSONArray): List<String> = (0 until a.length()).map { a.getString(it) }

fun decodeBreakdown(s: String): DecodedBreakdown = try {
    val o = JSONObject(s)
    val t = o.optJSONObject("trust")
    DecodedBreakdown(
        partsOf(o.getJSONArray("parts")), strsOf(o.getJSONArray("flags")),
        t?.optInt("s"), t?.optJSONArray("parts")?.let { partsOf(it) } ?: emptyList(), t?.optJSONArray("flags")?.let { strsOf(it) } ?: emptyList(),
        if (o.has("deal")) o.optInt("deal") else null,
    )
} catch (_: Exception) { DecodedBreakdown(emptyList(), emptyList()) }

/**
 * Deal score 0..100 built from four independent signals:
 *  - Market:   how far below the going price across retailers right now (landed = price + shipping)
 *  - History:  how low versus this item's (or the market's) own price history, shrunk toward neutral while data is thin
 *  - Ease:     stock, shipping, condition, seller/retailer trust
 *  - Momentum: did the price just drop since the last check
 * Missing signals are dropped and the remaining weights renormalised, so the score never rewards ignorance.
 */
/** Many stores don't publish a condition field; read it from the title instead. */
fun inferCondition(current: String, title: String): String {
    if (current != "UNKNOWN") return current
    val t = title.lowercase()
    return when {
        Regex("refurb|renewed|restored|reconditioned|open[- ]box|recertified|certified pre").containsMatchIn(t) -> "REFURB"
        Regex("\\bused\\b|pre-owned|preowned|second[- ]hand|for parts|parts only").containsMatchIn(t) -> "USED"
        else -> "NEW"
    }
}

object DealScorer {
    private fun clamp(x: Double) = max(0.0, min(1.0, x))

    fun median(v: List<Double>): Double {
        val s = v.sorted(); val n = s.size
        return if (n == 0) 0.0 else if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
    }

    fun score(i: ScoreInput, w0: ScoreWeights): ScoreResult {
        val w = if (w0.market + w0.history + w0.ease + w0.momentum <= 0) ScoreWeights(40, 30, 20, 10) else w0 // all sliders at 0 would score everything 0
        // The discount that earns a full-marks signal: strict (s=0) = 40% off, eager (s=100) = 10% off.
        val full = 0.40 - 0.30 * (i.sensitivity.coerceIn(0, 100) / 100.0)
        val parts = mutableListOf<Part>()
        val flags = mutableListOf<String>()
        val landed = i.landed
        val eff = i.effLanded

        // 1) Market
        val claimed = i.listPrice?.takeIf { it > i.price }?.let { (it - i.price) / it }
        val sClaimed = claimed?.let { clamp(it / (full * 1.5)) }
        val marketScore: Double?
        val marketNote: String
        val ref = i.marketRef ?: i.marketPrices.takeIf { it.isNotEmpty() }?.let { median(it) }
        if (ref != null && ref > 0) {
            val med = ref
            val gap = (med - eff) / med
            var s = clamp(gap / full)
            s *= if (i.marketN < 3) 0.7 else (0.4 + 0.6 * i.marketConfidence)   // thin evidence => shrink the reward
            if (sClaimed != null) s = 0.85 * s + 0.15 * sClaimed
            marketScore = s
            marketNote = "%.0f%% %s the median of %d %s".format(
                kotlin.math.abs(gap * 100), if (gap >= 0) "below" else "above", i.marketN, i.marketLabel,
            )
            if (i.marketN >= 3 && eff < 0.4 * med) flags += "Suspiciously low - verify it's the right item"
        } else if (sClaimed != null) {
            marketScore = 0.5 * sClaimed
            marketNote = "No comparables; only the listed discount (%.0f%%)".format(claimed * 100)
        } else { marketScore = null; marketNote = "" }
        if (marketScore != null) parts += Part("Market price", marketScore, w.market, marketNote)

        // 2) History
        val pool = if (i.ownHistory.size >= 3) i.ownHistory else if (i.marketHistory.size >= 3) i.marketHistory else emptyList()
        var historyGap: Double? = null
        if (pool.isNotEmpty()) {
            val own = i.ownHistory.size >= 3
            val cmp = if (own) landed else eff // own history is the same item/condition; market trend is in new-equivalent terms
            val med = median(pool)
            val sDrop = clamp((med - cmp) / med / full)
            val below = pool.count { it < cmp }
            val rank = 1.0 - below.toDouble() / pool.size
            historyGap = (med - cmp) / med
            // a price that has never moved is the lowest and the highest at once: that says nothing about it being a deal
            val flat = pool.max() <= pool.min() * 1.01 && cmp >= pool.min() * 0.99
            var s = if (flat) 0.5 else 0.6 * sDrop + 0.4 * rank
            if (!flat && cmp <= pool.min() && cmp < med * 0.97) s = max(s, 0.9)
            val n = pool.size
            s = 0.5 + (s - 0.5) * (n / (n + 3.0)) // few samples => stay near neutral
            parts += Part(
                "Price history", s, w.history,
                "%s over %d samples; typical %.2f%s".format(
                    if (flat) "Price hasn't moved" else if (cmp <= pool.min()) "Lowest" else "%.0f%% of prices were lower".format(below * 100.0 / n),
                    n, med, if (i.ownHistory.size >= 3) "" else " (market trend)",
                ),
            )
        }

        // 3) Ease of purchase
        val ship = when {
            i.freeShipping == true || i.shipping == 0.0 -> 1.0
            i.shipping == null -> 0.8
            else -> 1.0 - clamp(i.shipping / i.price / 0.15)
        }
        val cond = when (i.condition) { "NEW" -> 1.0; "REFURB" -> 0.75; "USED" -> 0.55; else -> 0.8 }
        var ease = 0.40 * ship + 0.30 * cond + 0.30 * i.reliability
        if (!i.inStock) ease *= 0.2
        parts += Part(
            "Ease of purchase", ease, w.ease,
            buildString {
                append(if (!i.inStock) "Out of stock" else "In stock")
                append(if (ship >= 1.0) ", free shipping" else if (i.shipping != null) ", +%.2f shipping".format(i.shipping) else "")
                append(", ${i.condition.lowercase()}")
            },
        )

        // 4) Momentum
        i.ownHistory.lastOrNull()?.let { last ->
            val drop = (last - landed) / last
            parts += Part(
                "Recent move", clamp(0.5 + drop / 0.30), w.momentum,
                if (drop > 0.005) "Dropped %.0f%% since last check".format(drop * 100)
                else if (drop < -0.005) "Up %.0f%% since last check".format(-drop * 100) else "Unchanged since last check",
            )
        }

        val active = parts.filter { it.weight > 0 }
        val total = active.sumOf { it.weight }
        var score = if (total == 0) 0.0 else active.sumOf { it.value * it.weight } / total * 100
        // A deal has to be cheaper than something. Shipping, stock and a good seller make a listing easy to buy, not a bargain.
        val marketGap = ref?.takeIf { it > 0 }?.let { (it - eff) / it }
        val solidMarket = marketGap != null && i.marketN >= 3 && i.marketConfidence >= 0.8
        // the store's own "was" price counts for half, and only while there is nothing better to check it against
        val saving = listOfNotNull(marketGap, historyGap, if (solidMarket) null else claimed?.let { it / 2 }).maxOrNull() ?: 0.0
        val ceiling = when {
            saving < 0.02 -> 50.0
            solidMarket && marketGap!! < -0.05 -> 55.0      // dearer than the same thing elsewhere, even if it once cost more
            saving < 0.06 -> 65.0
            else -> 100.0
        }
        if (score > ceiling) {
            score = ceiling
            if (ceiling <= 55.0) flags += "i:No real saving found against similar prices"
        }
        if (!i.inStock) { score = min(score, 25.0); flags += "Out of stock" }
        if (flags.any { it.startsWith("Suspicious") }) score = min(score, 55.0)
        return ScoreResult(score.toInt().coerceIn(0, 100), parts, flags)
    }
}
