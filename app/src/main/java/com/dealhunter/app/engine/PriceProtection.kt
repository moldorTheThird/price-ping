package com.dealhunter.app.engine

import kotlin.math.ceil
import kotlin.math.max

/**
 * "I bought this": after a purchase, Price Ping keeps watching the product until the store's window closes and says when the price
 * fell enough to claim the difference.
 *  - ADJUST: the store refunds the difference when its own price drops within N days (Best Buy, Target, Costco, Staples, Newegg).
 *  - RETURN: no price adjustment, but the item can be returned within N days, so a big enough drop is worth a return-and-rebuy
 *    (Amazon, Walmart and most others).
 * Windows are the usual ones as of late 2026 and change with membership level, product type and holiday rules; the user can change
 * the number of days, and the app always says "check the store's terms". Pure (no Android) so the desktop lab tests it.
 */
object PriceProtection {
    enum class Kind { ADJUST, RETURN }
    data class Policy(val kind: Kind, val days: Int, val summary: String, val howTo: String)

    private const val DAY = 86_400_000L

    private val policies = mapOf(
        "bestbuy" to Policy(Kind.ADJUST, 15, "Best Buy usually refunds the difference if its own price drops within 15 days (longer for paid members; not during its holiday blackout).",
            "Ask Best Buy for a price adjustment: in the app or at bestbuy.com > Orders > Get help, by chat, or at a store with your receipt."),
        "target" to Policy(Kind.ADJUST, 14, "Target usually adjusts the price if Target's own price drops within 14 days.",
            "Ask Target for a price adjustment: Target app > Orders > Help, chat at target.com, or Guest Services with the receipt."),
        "costco" to Policy(Kind.ADJUST, 30, "Costco usually adjusts the price if its price drops within 30 days.",
            "Ask Costco for a price adjustment: costco.com > Customer Service > Price adjustment request, or the membership counter."),
        "staples" to Policy(Kind.ADJUST, 14, "Staples usually refunds the difference if its price drops within 14 days.",
            "Ask Staples for a price adjustment at a store or from customer service, with your receipt or order number."),
        "newegg" to Policy(Kind.ADJUST, 7, "Newegg usually credits the difference on items it sells itself if the price drops within 7 days (as store credit; marketplace sellers excluded).",
            "Ask Newegg for price protection: newegg.com > Help > Price match, with your order number."),
        "amazon" to Policy(Kind.RETURN, 30, "Amazon doesn't adjust prices, but most items can be returned within 30 days.",
            "Amazon has no price adjustment: return it (Orders > Return or replace) and buy it again at the new price, or ask customer service for a goodwill credit."),
        "walmart" to Policy(Kind.RETURN, 30, "Walmart doesn't adjust prices after you buy, but most items can be returned within 30 days.",
            "Walmart has no price adjustment: return it (Account > Purchase history > Start a return) and buy it again at the new price."),
        "homedepot" to Policy(Kind.RETURN, 90, "Home Depot accepts most returns within 90 days (some categories less).",
            "Ask Home Depot's customer service about the lower price, or return it and buy it again at the new price."),
        "lowes" to Policy(Kind.RETURN, 90, "Lowe's accepts most returns within 90 days (some categories less).",
            "Ask Lowe's customer service about the lower price, or return it and buy it again at the new price."),
        "ebay" to Policy(Kind.RETURN, 30, "On eBay each seller sets its own returns; many accept 30 days.",
            "eBay sellers rarely refund a price drop: check the seller's return policy before returning and rebuying."),
    )
    private fun fallback(store: String) = Policy(Kind.RETURN, 30, "$store's window isn't known to Price Ping; 30 days is a common return window.",
        "Ask $store about a price adjustment, or return it within its return window and buy it again at the new price.")

    fun policyFor(retailerId: String, storeName: String): Policy = policies[retailerId] ?: fallback(storeName.ifBlank { "The store" })

    /** Is a drop worth telling the user? A price adjustment is a quick request; a return-and-rebuy is a chore, so it needs more. */
    fun meaningful(kind: Kind, paid: Double, now: Double): Boolean {
        val drop = paid - now
        return if (kind == Kind.ADJUST) drop >= max(3.0, paid * 0.03) else drop >= max(10.0, paid * 0.08)
    }

    /** A new reading is worth a (new) notification: meaningful, and clearly below what the user was last told about. */
    fun shouldNotify(kind: Kind, paid: Double, now: Double, lastNotified: Double?): Boolean =
        meaningful(kind, paid, now) && (lastNotified == null || now <= lastNotified - max(2.0, lastNotified * 0.02))

    fun daysLeft(boughtAt: Long, windowDays: Int, now: Long): Int = ceil((boughtAt + windowDays * DAY - now) / DAY.toDouble()).toInt().coerceAtLeast(0)
    fun open(boughtAt: Long, windowDays: Int, now: Long): Boolean = now < boughtAt + windowDays * DAY

    data class Status(val state: State, val daysLeft: Int, val drop: Double, val headline: String, val detail: String)
    enum class State { WATCHING, DROPPED, ENDED, CLAIMED }

    private fun m(v: Double) = "$%,.2f".format(v)

    fun status(kind: Kind, paid: Double, boughtAt: Long, windowDays: Int, current: Double?, lowest: Double?, claimed: Boolean, now: Long): Status {
        val left = daysLeft(boughtAt, windowDays, now)
        val drop = if (current != null) paid - current else 0.0
        val dayWord = if (left == 1) "day" else "days"
        return when {
            claimed -> Status(State.CLAIMED, left, drop, "Claimed", "You marked this as claimed. Price Ping stopped watching it.")
            !open(boughtAt, windowDays, now) -> Status(State.ENDED, 0, drop, "Window closed",
                lowest?.takeIf { it < paid - 0.005 }?.let { "The lowest price seen while it was open was ${m(it)} (${m(paid - it)} below what you paid)." }
                    ?: "The price never dropped below what you paid while the window was open.")
            current != null && meaningful(kind, paid, current) -> Status(State.DROPPED, left, drop,
                if (kind == Kind.ADJUST) "${m(drop)} back is likely" else "${m(drop)} cheaper now",
                "Now ${m(current)}, you paid ${m(paid)}. $left $dayWord left to " + (if (kind == Kind.ADJUST) "ask for the difference." else "return it and buy it again."))
            current != null && drop > 0.005 -> Status(State.WATCHING, left, drop, "${m(drop)} lower - not worth a claim yet",
                "Now ${m(current)}, you paid ${m(paid)}. Watching for $left more $dayWord.")
            else -> Status(State.WATCHING, left, drop, "Watching for a drop", (current?.let { "Now ${m(it)}, you paid ${m(paid)}. " } ?: "You paid ${m(paid)}. ") + "Watching for $left more $dayWord.")
        }
    }
}
