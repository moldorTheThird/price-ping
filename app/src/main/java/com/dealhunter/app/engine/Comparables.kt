package com.dealhunter.app.engine

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Finds listings that are very likely the *same product* (e.g. the same SSD model at three stores) so a price is
 * compared with its true peers, not with every loosely related result (laptops, flash drives, cables...).
 * Hard rules decide "same kind" (model suffix like Ti/Super/Pro, whole-computer vs part, capacity, model numbers);
 * TF-IDF text similarity is only a low floor, because brand names (ASUS vs Gigabyte) dominate it and must not split one product class.
 */
object Comparables {
    private val filler = setOf(
        "the", "and", "for", "with", "new", "brand", "free", "shipping", "fast", "pack", "set", "kit", "edition", "version", "original", "genuine",
        "official", "warranty", "bulk", "retail", "box", "sealed", "unlocked", "deal", "sale", "hot", "best", "great", "price", "low", "just", "listed",
        "in", "of", "to", "by", "on", "at", "or", "a", "an", "from", "pre", "owned", "used", "refurbished", "renewed", "open", "good", "very", "excellent", "condition",
    )

    /** Suffixes that make a *different product* of the same name: "RTX 4070" vs "RTX 4070 Ti" / "Super", "iPhone 15" vs "15 Pro Max" / "Plus". */
    private val variantWords = setOf("ti", "super", "xt", "xtx", "lite", "mini", "max", "ultra", "plus", "pro", "slim", "evo", "fe")

    fun tokens(title: String): List<String> =
        Relevance.fold(title).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 && it !in filler }

    private val capacityToken = Regex("\\d+(gb|tb)")

    private val systemWords = Regex("gaming pc|desktop pc|desktop computer|gaming desktop|gaming laptop|laptop computer|prebuilt|pre-built|all-in-one|\\bpc,|computer,")

    /** The "kind" of product a title is: a variant suffix set (Ti/Super/Pro/Max...) plus whether it is a whole computer rather than a part. */
    private fun kind(title: String, toks: Set<String>): Set<String> =
        toks.filter { it in variantWords }.toMutableSet().also { if (systemWords.containsMatchIn(Relevance.fold(title))) it += "__system" }

    /**
     * Short model codes in a title (DCB205, 1000xm5, v15, rtx4070...): letters AND digits, 3-8 chars, and not a unit such as 20v, 5ah, 1tb, 120hz.
     * Longer codes are store SKUs / part numbers whose spelling differs between stores, so they are ignored here.
     */
    private val unitSuffix = Regex("""^\d+(?:gb|tb|mb|v|ah|mah|w|wh|hz|mm|cm|in|oz|lb|lbs|pk|mp|k|x|ghz|mhz|gbps|mbps|fps|nm|pcs|pc|ct|l|ml|gal|ft|yr|yrs)$""")
    private val modelShape = Regex("""^(?=.*\d)(?=.*[a-z])[a-z0-9]{3,8}$""")
    fun modelTokens(toks: Set<String>): Set<String> = toks.filter { modelShape.matches(it) && !unitSuffix.matches(it) && !it.startsWith("0") }.toSet()

    /** Two sets of model codes describe the same product if any code of one contains (or is) a code of the other ("1000xm5" ~ "1000xm5sa"). */
    private fun sameModel(a: Set<String>, b: Set<String>): Boolean = a.any { x -> b.any { y -> x == y || (x.length >= 3 && y.length >= 3 && (x.contains(y) || y.contains(x))) } }

    fun peers(titles: List<String>, threshold: Double = 0.08): List<IntArray> {
        val n = titles.size
        val toks = titles.map { tokens(it).toSet() }
        val df = HashMap<String, Int>()
        toks.forEach { s -> s.forEach { df[it] = (df[it] ?: 0) + 1 } }
        fun idf(t: String) = ln((n + 1.0) / ((df[t] ?: 0) + 1.0)) + 1.0
        val w = toks.map { s -> s.associateWith { idf(it) } }
        val norm = w.map { v -> sqrt(v.values.sumOf { it * it }) }
        val variant = toks.mapIndexed { i, s -> kind(titles[i], s) }
        val capacity = toks.map { s -> s.filter { capacityToken.matches(it) }.toSet() }
        val models = toks.map { modelTokens(it) }
        return List(n) { i ->
            (0 until n).filter { j ->
                if (j == i || norm[i] == 0.0 || norm[j] == 0.0) return@filter false
                if (variant[i] != variant[j]) return@filter false          // "4070 Ti" is not a "4070"; a gaming PC is not a graphics card
                if (SpecMatch.differentClass(titles[i], titles[j])) return@filter false   // NVMe vs SATA, Gen3 vs Gen5, internal vs external
                if (capacity[i].isNotEmpty() && capacity[j].isNotEmpty() && capacity[i].intersect(capacity[j]).isEmpty()) return@filter false   // 1TB vs 2TB
                // Two different model codes (a DCD771 drill vs a DCB205 battery) are two products, whatever else the titles share.
                val bothCoded = models[i].isNotEmpty() && models[j].isNotEmpty()
                if (bothCoded && !sameModel(models[i], models[j])) return@filter false
                var dot = 0.0
                for ((t, a) in w[i]) w[j][t]?.let { b -> dot += a * b }
                // Without a shared model code the titles must be clearly alike, not merely from the same brand.
                dot / (norm[i] * norm[j]) >= (if (bothCoded) threshold else maxOf(threshold, 0.22))
            }.toIntArray()
        }
    }

    /**
     * Stricter than [peers]: is [b] very likely the *same product* as [a] (for "also at other stores")? Same variant, same capacity,
     * and either a shared model code or nearly the same words. Brand words must match too, so "Samsung 990 Pro 1TB" never equals
     * "WD Black SN850X 1TB" however alike the rest reads. Bundles and accessories ("with case", "pints") are left to the caller.
     */
    private val spacedCapacity = Regex("""(?i)\b(\d+(?:\.\d+)?)\s+(tb|gb)\b""")

    fun sameProduct(a0: String, b0: String): Boolean {
        // "1 TB" and "1TB" are the same capacity
        val a = spacedCapacity.replace(a0, "$1$2"); val b = spacedCapacity.replace(b0, "$1$2")
        val ta = tokens(a).toSet(); val tb = tokens(b).toSet()
        if (ta.isEmpty() || tb.isEmpty()) return false
        if (kind(a, ta) != kind(b, tb)) return false
        val ca = ta.filter { capacityToken.matches(it) }.toSet(); val cb = tb.filter { capacityToken.matches(it) }.toSet()
        if (ca != cb && (ca.isNotEmpty() || cb.isNotEmpty())) return false
        // numbers that name a product size or generation ("65" inch TV, "15" iPhone, "4070") must agree when both titles have them
        val na = ta.filter { it.all(Char::isDigit) && it.length in 2..4 }.toSet(); val nb = tb.filter { it.all(Char::isDigit) && it.length in 2..4 }.toSet()
        if (na.isNotEmpty() && nb.isNotEmpty() && na.intersect(nb).isEmpty()) return false
        val ma = modelTokens(ta); val mb = modelTokens(tb)
        val inter = ta.intersect(tb).size.toDouble()
        val jaccard = inter / ta.union(tb).size
        val overlap = inter / minOf(ta.size, tb.size)
        // the first word of a title is nearly always the brand: two different brands are two products
        val brandA = ta.firstOrNull { it.any(Char::isLetter) && it.length >= 2 }
        val brandOk = brandA == null || brandA in tb || tokens(b).firstOrNull() in ta
        if (!brandOk) return false
        if (ma.isNotEmpty() && mb.isNotEmpty()) return sameModel(ma, mb) && overlap >= 0.35
        // only one title names the model code ("... SSD 1TB (MZ-77E1T0B/AM)"): compare the rest of the words, without the code and its
        // store suffix, so the code isn't counted against them
        val ra = ta - ma - setOf("am", "us", "na", "ww"); val rb = tb - mb - setOf("am", "us", "na", "ww")
        val rInter = ra.intersect(rb).size.toDouble()
        val rJaccard = if (ra.isEmpty() || rb.isEmpty()) 0.0 else rInter / ra.union(rb).size
        val rOverlap = if (ra.isEmpty() || rb.isEmpty()) 0.0 else rInter / minOf(ra.size, rb.size)
        return rJaccard >= 0.55 || rOverlap >= 0.8 && minOf(ra.size, rb.size) >= 3
    }

    fun median(v: List<Double>): Double {
        val s = v.sorted(); val n = s.size
        return if (n == 0) 0.0 else if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
    }

    fun percentile(v: List<Double>, q: Double): Double {
        val s = v.sorted(); if (s.isEmpty()) return 0.0
        val pos = q * (s.size - 1); val lo = kotlin.math.floor(pos).toInt(); val hi = kotlin.math.ceil(pos).toInt()
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }

    /**
     * A market centre that survives mixed product classes (e.g. a graphics card search that also returns whole gaming PCs).
     * Tight prices -> trimmed median at full confidence. Widely spread prices (p75/p25 > 1.8) -> the 35th percentile at reduced confidence,
     * because the dearer group is probably a different kind of product.
     */
    fun robustCenter(v: List<Double>): Pair<Double, Double> {
        if (v.size < 5) return median(v) to 1.0
        val p25 = percentile(v, 0.25); val p75 = percentile(v, 0.75)
        val spread = if (p25 > 0) p75 / p25 else 1.0
        // wildly different price levels (3x+) mean the pool is a mix of different kinds of product: a "typical price" is barely meaningful
        return if (spread > 3.0) percentile(v, 0.35) to 0.35 else if (spread > 1.8) percentile(v, 0.35) to 0.6 else trimmedMedian(v) to 1.0
    }

    /** Median after dropping the cheapest and dearest ~15% (robust against scam lows and "bundle" highs). */
    fun trimmedMedian(v: List<Double>): Double {
        if (v.size < 6) return median(v)
        val s = v.sorted(); val k = (s.size * 0.15).toInt()
        return median(s.subList(k, s.size - k))
    }
}
