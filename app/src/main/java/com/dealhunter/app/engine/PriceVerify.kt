package com.dealhunter.app.engine

import kotlin.math.abs
import kotlin.math.max

/**
 * "Is the price on the card the price on the store's page?" Search cards sometimes show a different number than the product page:
 * the lowest seller or variant, a promo that ended, a price that moved since the check. A deal alert built on a wrong price is worse
 * than none, so a deal about to be announced is checked against its page first. Pure (no Android) for the desktop lab.
 */
object PriceVerify {
    enum class Kind { CONFIRMED, CORRECTED, UNKNOWN }

    /** [note] is a sentence for the listing's flags; [price] is the price to use from now on (the page's when it differs). */
    data class Outcome(val kind: Kind, val card: Double, val page: Double?, val price: Double, val note: String)

    fun tolerance(card: Double) = max(0.50, card * 0.02)

    fun judge(card: Double, page: Double?): Outcome = when {
        page == null || !page.isFinite() || page <= 0.0 -> Outcome(Kind.UNKNOWN, card, null, card, "Price not confirmed on the store's page")
        // a page "price" that is wildly off (a $4 accessory, a monthly instalment, a mis-read number) is not evidence of anything
        page < card * 0.3 || page > card * 3.0 -> Outcome(Kind.UNKNOWN, card, null, card, "Price not confirmed on the store's page")
        abs(page - card) <= tolerance(card) -> Outcome(Kind.CONFIRMED, card, page, card, "Price confirmed on the store's page")
        page > card -> Outcome(Kind.CORRECTED, card, page, page, "The search card said $%.2f but the store's page shows $%.2f".format(card, page))
        else -> Outcome(Kind.CORRECTED, card, page, page, "The store's page shows $%.2f, less than the search card's $%.2f".format(page, card))
    }

    /** A remembered card-vs-page difference: while the card still shows [card], the real price is [page]. */
    data class Truth(val card: Double, val page: Double, val at: Long)

    /** The page price to use instead of [card] (same card price as when the difference was found, within 3 days), or null. */
    fun remembered(card: Double, truth: Truth?, now: Long): Double? {
        truth ?: return null
        if (now - truth.at > 3L * 86_400_000L || agreed(truth)) return null
        return if (abs(card - truth.card) <= tolerance(truth.card)) truth.page else null
    }

    private fun agreed(truth: Truth) = abs(truth.page - truth.card) < 0.001

    /** How long a "the page agreed" answer is reused before the page is read again. */
    const val CONFIRMED_FOR_MS = 6L * 3_600_000L

    /** The page agreed with this very card price a short while ago: no need to ask the store again. */
    fun recentlyConfirmed(card: Double, truth: Truth?, now: Long): Boolean =
        truth != null && agreed(truth) && now - truth.at in 0..CONFIRMED_FOR_MS && abs(card - truth.card) < 0.005

    /** Stores whose product pages show a bot check when several are read in a row: fewer reads per check, spaced further apart. */
    private val touchy = setOf("ebay", "walmart")
    fun pagesPerCheck(store: String): Int = if (store in touchy) 2 else 3
    fun touchyHost(host: String): Boolean = touchy.any { host.removePrefix("www.") == "$it.com" }

    /** A store whose cards often disagree with its pages (2+ in 5 checks): its deals are only announced once confirmed. */
    fun needsProof(confirmed: Int, corrected: Int): Boolean {
        val n = confirmed + corrected
        return n >= 5 && corrected.toDouble() / n >= 0.20
    }
}
