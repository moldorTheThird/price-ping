package com.dealhunter.app.engine

import com.dealhunter.app.net.ProductPage

/**
 * Stock as the store's product page says it. Search result cards often don't mention that something is sold out, so what the page said
 * is remembered and counts over the card. Pure (no Android) for the desktop lab.
 */
object Stock {
    /** [inStock] null: the page was read (or tried) and did not say. */
    data class Known(val inStock: Boolean?, val at: Long)

    /** A page is not asked again sooner than this. */
    const val RECHECK_MS = 3 * 3_600_000L
    /** "Sold out" is believed over the search card for this long. */
    const val REMEMBER_MS = 24 * 3_600_000L

    /** What [snap] says about the item on a card in [cardCondition]; null when it is not a product page or is about another condition. */
    fun fromPage(snap: ProductPage.Snapshot?, cardCondition: String): Boolean? {
        if (snap?.price == null) return null
        fun group(c: String?) = when (c?.uppercase()) { null, "", "UNKNOWN", "ANY" -> null; "NEW" -> "NEW"; "REFURB", "REFURBISHED", "RENEWED", "OPEN_BOX" -> "REFURB"; else -> "USED" }
        val page = group(snap.condition); val card = group(cardCondition)
        return if (page != null && card != null && page != card) null else snap.inStock
    }

    /** The stock to show for a card that says [cardSays]. */
    fun apply(cardSays: Boolean, known: Known?, now: Long): Boolean =
        if (known?.inStock == false && now - known.at < REMEMBER_MS) false else cardSays

    fun due(known: Known?, now: Long): Boolean = known == null || now - known.at >= RECHECK_MS

    fun encode(k: Known): String = "${when (k.inStock) { true -> "1"; false -> "0"; null -> "?" }}|${k.at}"
    fun decode(s: String): Known? {
        val f = s.split('|')
        val at = f.getOrNull(1)?.toLongOrNull() ?: return null
        return Known(when (f[0]) { "1" -> true; "0" -> false; else -> null }, at)
    }

    /** The score shown for a deal: nothing sold out reads as a good deal. */
    fun shownScore(score: Int, inStock: Boolean): Int = if (inStock) score else minOf(score, 25)
}
