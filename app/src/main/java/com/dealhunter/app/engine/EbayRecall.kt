package com.dealhunter.app.engine

import com.dealhunter.app.net.RawListing


/**
 * eBay's default "Best Match" order puts promoted and popular listings first, so the genuinely cheap ones (a TeamGroup 2TB NVMe at $180
 * when most listings are $230-$350) often never make the first page. The fix is to ask for the cheapest listings *above a price floor*:
 * the floor keeps $5 cables and scam "2TB" listings out of the way, and the sort puts the real bargains on page one.
 * Pure (no Android): the web reader and the Browse API reader share these rules, and the lab tests them.
 */
object EbayRecall {
    /**
     * The lowest price worth asking for: 55% of the typical price (new-equivalent), rounded down to a multiple of $5, never below $5.
     * A listing under about half the going price is a scam, an accessory or the wrong item (the app itself distrusts those), and at
     * 40% they filled the whole first page of the cheapest-first list; real bargains sit at 60-90% of the typical price.
     */
    fun priceFloor(typical: Double?): Double? {
        val t = typical?.takeIf { it >= 25.0 } ?: return null
        return (kotlin.math.floor(t * 0.55 / 5.0) * 5.0).coerceAtLeast(5.0)
    }

    /** A typical price from the first (Best Match) page: the trimmed median of its prices. Needs 8+ listings to be meaningful. */
    fun typicalOf(prices: List<Double>): Double? {
        val p = prices.filter { it > 1.0 }
        return if (p.size >= 8) Comparables.trimmedMedian(p) else null
    }

    /** eBay's condition filter value for the alert's condition (1000 = New, 3000 = Used); "" = no filter. */
    fun conditionParam(condition: String): String = when (condition.uppercase()) { "NEW" -> "&LH_ItemCondition=1000"; "USED" -> "&LH_ItemCondition=3000"; else -> "" }

    /** The extra URL parameters for the cheapest-first page: price + shipping ascending, 120 per page, price floor, condition. */
    fun sortedParams(floor: Double?, condition: String): String =
        "&_sop=15&_ipg=120" + (floor?.let { "&_udlo=${it.toInt()}" } ?: "") + conditionParam(condition)

    /** Marks listings found only by the cheapest-first read: a sample biased towards low prices, never used to work out the typical price. */
    const val CHEAP_SAMPLE = "cheap-sample"

    private fun keyOf(r: RawListing) = Regex("""/itm/(?:[^/?#]*/)?(\d{9,})""").find(r.url)?.groupValues?.get(1) ?: r.itemId.ifBlank { r.url }

    /** [best] (Best Match page) plus the cheapest-first listings it did not contain, those flagged [CHEAP_SAMPLE]. */
    fun mergeCheap(best: List<RawListing>, cheapest: List<RawListing>): List<RawListing> {
        val have = best.map { keyOf(it) }.toHashSet()
        return best + cheapest.filter { have.add(keyOf(it)) }.map { if (CHEAP_SAMPLE in it.badges) it else it.copy(badges = it.badges + CHEAP_SAMPLE) }
    }

    /** Both pages as one list, each item once (eBay item number, else URL), the cheapest-first page's extras added after the first. */
    fun merge(first: List<RawListing>, second: List<RawListing>): List<RawListing> {
        val seen = HashSet<String>()
        fun key(r: RawListing) = Regex("""/itm/(?:[^/?#]*/)?(\d{9,})""").find(r.url)?.groupValues?.get(1) ?: r.itemId.ifBlank { r.url }
        return (first + second).filter { seen.add(key(it)) }
    }
}
