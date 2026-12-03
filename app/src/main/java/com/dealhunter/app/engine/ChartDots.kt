package com.dealhunter.app.engine

/**
 * The dots on the price-history chart: what the same product (and similar ones) costs at other retailers right now, from listings Price Ping
 * already found (alert deals and the latest search; no extra page loads). One dot per retailer and kind, the cheapest. Pure for the lab.
 */
object ChartDots {
    data class Item(
        val ref: Long, val storeId: String, val store: String, val title: String, val landed: Double, val score: Int, val trust: Int,
        val condition: String, val inStock: Boolean, val url: String, val seenAt: Long, val community: Boolean = false,
    )

    /** [same]: the very same product; otherwise a similar one (same kind and size, other model). [diff]: landed price minus the listing's own. */
    data class Dot(val item: Item, val same: Boolean, val diff: Double)

    private fun condGroup(c: String) = when (c.uppercase()) { "NEW", "UNKNOWN", "ANY", "" -> "NEW"; "REFURB", "REFURBISHED", "RENEWED", "OPEN_BOX" -> "REFURB"; else -> c.uppercase() }
    private val bundle = Regex("""(?i)\b(bundle[ds]?|combo|includes?|w/)(?![a-z])|\s\+\s""")

    private val capacity = Regex("""\d+(gb|tb)""")

    /** Same kind and size, other model: at least 3 meaningful words in common (not counting the brand), the same capacity, the same class. */
    private fun similarKind(a: String, b: String): Boolean {
        val ta = Comparables.tokens(a).toSet(); val tb = Comparables.tokens(b).toSet()
        if (ta.isEmpty() || tb.isEmpty()) return false
        val ca = ta.filter { capacity.matches(it) }.toSet(); val cb = tb.filter { capacity.matches(it) }.toSet()
        if (ca.isNotEmpty() && cb.isNotEmpty() && ca.intersect(cb).isEmpty()) return false
        if (SpecMatch.differentClass(a, b)) return false
        val shared = ta.intersect(tb).size
        return shared >= 3 && shared.toDouble() / minOf(ta.size, tb.size) >= 0.4
    }

    fun find(target: Item, pool: List<Item>, max: Int = 14): List<Dot> {
        val cands = pool.asSequence()
            .filter { it.storeId != target.storeId && it.url != target.url && !it.community && it.storeId != "feeds" }
            .filter { it.trust >= 35 && it.landed > 0 }
            .filter { condGroup(it.condition) == condGroup(target.condition) }
            .filter { it.landed in target.landed * 0.4..target.landed * 2.5 }
            .filter { !Relevance.isAccessory(it.title, target.title) }
            .distinctBy { it.storeId + "|" + it.url }
            .toList()
        if (cands.isEmpty()) return emptyList()
        val targetBundled = bundle.containsMatchIn(target.title)
        val same = cands.filter { bundle.containsMatchIn(it.title) == targetBundled && Comparables.sameProduct(target.title, it.title) }
        val sameRefs = same.map { it.ref }.toSet()
        // similar: the same kind and size of product from another model or brand, but not the same product
        val similar = cands.filter { it.ref !in sameRefs && similarKind(target.title, it.title) }
        fun cheapestPerStore(l: List<Item>) = l.groupBy { it.storeId }.map { (_, v) -> v.sortedWith(compareBy<Item> { !it.inStock }.thenBy { it.landed }).first() }
        val dots = cheapestPerStore(same).sortedBy { it.landed }.take(8).map { Dot(it, true, it.landed - target.landed) } +
            cheapestPerStore(similar).sortedBy { it.landed }.take(8).map { Dot(it, false, it.landed - target.landed) }
        return dots.take(max)
    }
}
