package com.dealhunter.app.engine

/**
 * "Also at": the same product at other stores, from what Price Ping already found (alert deals and search results; no extra page loads).
 * One offer per store (its cheapest), the same condition as the deal being looked at, accessories and bundles left out, cheapest first.
 * Pure (no Android) so the desktop lab tests it.
 */
object OtherStores {
    data class Offer(
        val ref: Long, val storeId: String, val store: String, val title: String, val price: Double, val landed: Double,
        val condition: String, val inStock: Boolean, val trust: Int, val url: String, val seenAt: Long, val community: Boolean = false,
    )
    data class Result(val offers: List<Offer>, val cheapest: Offer?, val saving: Double) {
        /** "This is the lowest price found" when nothing else is cheaper. */
        val thisIsLowest get() = cheapest == null
    }

    /** Clearly a bundle (the product plus extras): never the same offer as the product alone. A plain "with" ("headphones with mic") is not. */
    private val bundle = Regex("""(?i)\b(bundle[ds]?|combo|includes?|w/)(?![a-z])|\s\+\s|\bwith\s+(?:free|bonus|\d+\s*(?:pack|pk|pints?|extra))""")

    private fun condGroup(c: String) = when (c.uppercase()) { "NEW", "UNKNOWN", "ANY", "" -> "NEW"; "REFURB", "REFURBISHED", "RENEWED", "OPEN_BOX" -> "REFURB"; else -> c.uppercase() }

    /**
     * [target] is the deal on screen; [pool] everything found recently. Trust below 35 (likely a scam or a wrong price) is left out,
     * so "cheaper elsewhere" never points at a listing the app itself distrusts.
     */
    fun find(target: Offer, pool: List<Offer>, max: Int = 6): Result {
        val targetBundled = bundle.containsMatchIn(target.title)
        val same = pool.asSequence()
            .filter { it.storeId != target.storeId && it.url != target.url }
            .filter { it.trust >= 35 && it.price > 0 }
            .filter { condGroup(it.condition) == condGroup(target.condition) }
            .filter { bundle.containsMatchIn(it.title) == targetBundled }
            .filter { !Relevance.isAccessory(it.title, target.title) }
            .filter { Comparables.sameProduct(target.title, it.title) }
            // a price wildly off the deal's own is a different product that happens to read alike (a case, a 10-pack)
            .filter { it.landed in target.landed * 0.4..target.landed * 2.5 }
            .groupBy { it.storeId }
            .map { (_, offers) -> offers.sortedWith(compareBy<Offer> { !it.inStock }.thenBy { it.landed }.thenByDescending { it.seenAt }).first() }
            .sortedWith(compareBy<Offer> { !it.inStock }.thenBy { it.landed })
            .take(max)
            .toList()
        val cheaper = same.filter { it.inStock && !it.community && it.landed < target.landed - 0.5 }.minByOrNull { it.landed }
        return Result(same, cheaper, cheaper?.let { target.landed - it.landed } ?: 0.0)
    }
}
