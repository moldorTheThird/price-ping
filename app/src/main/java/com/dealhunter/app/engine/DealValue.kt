package com.dealhunter.app.engine

import kotlin.math.roundToInt

/**
 * How high a Discover pick may score on what is known about its price. Matching the user's interests and being new decide the order
 * among deals; they never make something a deal. A post that shows no saving, by price, by community or by what it says, stays
 * below "Good pick" however well it matches.
 * Pure (no Android) for the desktop lab.
 */
object DealValue {
    /** Nothing says this is cheaper than usual. */
    const val NO_SAVING = 45
    /** Only the seller's own list price says so, and list prices are often padded: good, never great. */
    const val LIST_PRICE_ONLY = 69

    private val recordLow = Regex("""all[- ]?time low|record[- ]low|new low\b|lowest (?:price )?(?:ever\b|(?:we(?:'ve| have) (?:ever )?)(?:seen|tracked))|best price (?:we(?:'ve| have) (?:ever )?)(?:seen|tracked)""", RegexOption.IGNORE_CASE)
    private val average = Regex("""\b(?:\d{2,3}[- ]day|recent|typical|usual|historical) average\b""", RegexOption.IGNORE_CASE)
    private val belowUsual = Regex("""below (?:its|the) [\w\- ]{0,20}(?:average|typical|usual)|(?:\$\d[\d,.]*|\d{1,2}%) (?:less|lower|under|cheaper) than (?:the )?(?:next|average|regular|usual|typical)|lowest price (?:by \$\d|we could find)""", RegexOption.IGNORE_CASE)
    private val giftCard = Regex("""(?:\+|w/|with|and|plus)\s*(?:a\s+)?\$(\d[\d,]*)\s*(?:[\w']+\s+)?(?:e-?)?(?:gift ?card|egc\b|promo(?:tional)? credit|store credit)""", RegexOption.IGNORE_CASE)

    /**
     * [ambiguous]: the post gives a range or a "from" / "up to" price, so it is not one specific deal. [text]: the post's title and
     * summary. [staffPick]: the deal site's editors chose it.
     */
    fun ceiling(price: Double, was: Double?, thumbs: Int?, staffPick: Boolean, text: String, ambiguous: Boolean): Int {
        val off = was?.takeIf { it > price && price > 0 }?.let { (it - price) / it } ?: 0.0
        val gift = giftCard.find(text)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.let { it / (price + it) } ?: 0.0
        val saving = maxOf(off, gift)
        // measured against what it really sells for, not just a struck-through number
        val checked = staffPick || (thumbs ?: 0) >= 50 || average.containsMatchIn(text) || belowUsual.containsMatchIn(text) || recordLow.containsMatchIn(text) || gift >= 0.245
        val bySaving = when {
            ambiguous -> 54
            saving >= 0.245 -> if (checked) 100 else LIST_PRICE_ONLY
            saving >= 0.15 -> 69
            saving >= 0.095 -> 62
            saving >= 0.05 -> 52
            else -> NO_SAVING
        }
        val byCommunity = when {
            thumbs == null -> 0
            thumbs >= 100 -> if (saving >= 0.05) 90 else 75
            thumbs >= 50 -> if (saving >= 0.05) 75 else LIST_PRICE_ONLY      // votes with no price to compare: good, not great
            thumbs >= 25 -> 58
            else -> 0
        }
        val byWords = when {
            ambiguous -> 0
            recordLow.containsMatchIn(text) -> 80
            belowUsual.containsMatchIn(text) -> 69
            else -> 0
        }
        return maxOf(bySaving, byCommunity, byWords, if (staffPick && !ambiguous) 65 else 0)
    }

    /** [score] held under [ceiling], keeping the order of the ones that were held. */
    fun hold(score: Int, ceiling: Int): Int =
        if (score <= ceiling) score else (ceiling - ((100 - score.coerceAtMost(100)) * 0.12).roundToInt()).coerceAtLeast(0)
}
