package com.dealhunter.app.engine

import kotlin.math.roundToInt

/**
 * Discover search, the pure part: reads what the user typed (including plain-English filters like "under $300" or "refurbished"),
 * turns scored listings into search hits, and filters / sorts them. No Android, so the desktop lab tests it.
 */
object DealSearch {
    enum class Sort(val label: String) {
        BEST("Best deal"), PRICE_LOW("Price: low to high"), PRICE_HIGH("Price: high to low"), DISCOUNT("Biggest discount"), TRUST("Most trusted"),
    }

    data class Filters(
        val minPrice: Double? = null,
        val maxPrice: Double? = null,
        /** ANY | NEW | USED | REFURB */
        val condition: String = "ANY",
        /** Store ids to show; empty = all. */
        val stores: Set<String> = emptySet(),
        val inStockOnly: Boolean = false,
        val freeShippingOnly: Boolean = false,
        /** Hide community deal posts (show store listings only). */
        val storesOnly: Boolean = false,
    ) {
        val active: Int get() = listOf(minPrice != null || maxPrice != null, condition != "ANY", stores.isNotEmpty(), inStockOnly, freeShippingOnly, storesOnly).count { it }
    }

    /** What the user typed, split into the words sent to stores and the filters it implied. */
    data class Parsed(val text: String, val minPrice: Double? = null, val maxPrice: Double? = null, val condition: String? = null)

    private val num = """\$?\s*(\d{1,6}(?:[.,]\d{1,2})?)\s*(k)?"""
    private val between = Regex("""(?i)(?<![\w.])(?:between\s+)?$num\s*(?:-|–|to|and)\s*$num(?![\w.])""")
    private val under = Regex("""(?i)\b(?:under|below|less than|cheaper than|max|up to|<)\s*$num""")
    private val over = Regex("""(?i)\b(?:over|above|more than|at least|min|>)\s*$num""")
    private fun amount(v: String, k: String?): Double? = v.replace(',', '.').toDoubleOrNull()?.let { if (!k.isNullOrBlank()) it * 1000 else it }

    /**
     * "4k monitor under $300" -> text "4k monitor", max 300. "used thinkpad $200-$400" -> text "thinkpad", 200..400, USED.
     * Words that are part of a product ("1TB", "2-pack", "12 in") are left alone: a price needs a $ sign or a price word.
     */
    fun parse(raw: String): Parsed {
        var t = " " + raw.trim() + " "
        var min: Double? = null; var max: Double? = null; var cond: String? = null
        under.find(t)?.let { m -> max = amount(m.groupValues[1], m.groupValues[2]); t = t.replace(m.value, " ") }
        over.find(t)?.let { m -> min = amount(m.groupValues[1], m.groupValues[2]); t = t.replace(m.value, " ") }
        between.findAll(t).firstOrNull { it.value.contains('$') || it.value.contains("between", true) }?.let { m ->
            min = amount(m.groupValues[1], m.groupValues[2]); max = amount(m.groupValues[3], m.groupValues[4]); t = t.replace(m.value, " ")
        }
        Regex("""(?i)\b(refurbished|refurb|renewed|open[- ]box)\b""").find(t)?.let { cond = "REFURB"; t = t.replace(it.value, " ") }
        Regex("""(?i)\b(used|pre-?owned|second[- ]hand)\b""").find(t)?.let { cond = "USED"; t = t.replace(it.value, " ") }
        Regex("""(?i)\bbrand new\b|\bnew in box\b""").find(t)?.let { cond = "NEW"; t = t.replace(it.value, " ") }
        val text = t.replace(Regex("""\s+"""), " ").trim().trim(',', '-', ';')
        val lo = min; val hi = max
        return if (lo != null && hi != null && lo > hi) Parsed(text, hi, lo, cond) else Parsed(text, lo, hi, cond)
    }

    data class Hit(
        val key: String,
        val title: String,
        val price: Double,
        val shipping: Double?,
        val listPrice: Double?,
        val storeId: String,
        val storeName: String,
        val url: String,
        val imageUrl: String?,
        val score: Int,
        val trust: Int,
        val condition: String,
        val inStock: Boolean,
        val community: Boolean,
        /** Saving vs what similar listings cost, or vs the store's "was" price when there is nothing to compare with, 0..1. */
        val saving: Double?,
        val breakdown: String,
        val fingerprint: String,
        /** Community posts: the store's own product page the post links to. */
        val productUrl: String? = null,
        /** [saving] is only against the store's own "was" price. */
        val savingVsList: Boolean = false,
    ) {
        val landed get() = price + (shipping ?: 0.0)
        val savingPct get() = saving?.let { (it * 100).roundToInt() }
    }

    fun hits(evals: List<Evaluated>): List<Hit> = evals.map { e ->
        // what the same sort of thing costs beats the struck-through number; a suspiciously low price is a question, not a saving
        val odd = e.flags.any { it.startsWith("Suspicious") }
        val ref = if (odd) null else e.reference ?: e.raw.listPrice?.takeIf { it > e.raw.price }
        Hit(
            key = e.key, title = e.raw.title, price = e.raw.price, shipping = e.raw.shipping, listPrice = e.raw.listPrice,
            storeId = e.cand.sourceId, storeName = e.cand.sourceName, url = e.raw.url, imageUrl = e.raw.imageUrl,
            score = e.finalScore, trust = e.trust.score, condition = e.raw.condition, inStock = e.raw.inStock,
            community = e.cand.sourceId == "feeds" || "community" in e.raw.badges,
            saving = ref?.let { r -> ((r - e.landed) / r).coerceIn(0.0, 0.95) }?.takeIf { it >= 0.01 },
            breakdown = e.encode(), fingerprint = e.fingerprint, productUrl = e.raw.productUrl, savingVsList = e.reference == null,
        )
    }

    private fun conditionOf(c: String) = when (c) { "NEW", "UNKNOWN" -> "NEW"; else -> c }

    fun apply(hits: List<Hit>, f: Filters, sort: Sort): List<Hit> {
        val kept = hits.filter { h ->
            (f.minPrice == null || h.landed >= f.minPrice) && (f.maxPrice == null || h.landed <= f.maxPrice) &&
                (f.condition == "ANY" || conditionOf(h.condition) == f.condition) &&
                (f.stores.isEmpty() || h.storeId in f.stores) &&
                (!f.inStockOnly || h.inStock) && (!f.freeShippingOnly || h.shipping == 0.0) && (!f.storesOnly || !h.community)
        }
        return when (sort) {
            Sort.BEST -> kept.sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.landed })
            Sort.PRICE_LOW -> kept.sortedWith(compareBy<Hit> { it.landed }.thenByDescending { it.score })
            Sort.PRICE_HIGH -> kept.sortedWith(compareByDescending<Hit> { it.landed }.thenByDescending { it.score })
            Sort.DISCOUNT -> kept.sortedWith(compareByDescending<Hit> { it.saving ?: -1.0 }.thenByDescending { it.score })
            Sort.TRUST -> kept.sortedWith(compareByDescending<Hit> { it.trust }.thenByDescending { it.score })
        }
    }

    /** Stores present in the hits, with how many results each has (for the store filter), most first. */
    fun storeCounts(hits: List<Hit>): List<Triple<String, String, Int>> =
        hits.groupBy { it.storeId }.map { (id, l) -> Triple(id, l.first().storeName, l.size) }.sortedByDescending { it.third }

    /** Discover picks that match a query (every word, in any order); for the instant "In your feed" results. */
    fun matches(title: String, query: String): Boolean {
        val words = query.lowercase().split(Regex("""[^a-z0-9.]+""")).filter { it.length >= 2 }
        if (words.isEmpty()) return false
        val t = title.lowercase()
        return words.all { w -> t.contains(w) || (w.endsWith("s") && t.contains(w.dropLast(1))) }
    }
}
