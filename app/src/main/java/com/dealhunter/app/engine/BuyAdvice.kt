package com.dealhunter.app.engine

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * "Buy now or wait?": one plain answer for a deal page, from what Price Ping knows for sure:
 *  - the price-history verdict (a genuine low, its usual price, a pricing trick, above usual, falling),
 *  - the sale calendar (a big sale that covers this kind of product is on now, or starts soon),
 *  - what this product cost during the same sale last year, when Price Ping was already watching it then.
 * It never invents numbers: sale depth is only quoted from the product's own recorded history. Pure (no Android) so the lab tests it.
 */
object BuyAdvice {
    enum class Call(val label: String) { BUY("Buy now"), WAIT("Wait"), EITHER("No rush either way") }
    data class Advice(val call: Call, val headline: String, val reasons: List<String>, val waitFor: SaleEvent? = null)

    private const val DAY = 86_400_000L
    private fun m(v: Double) = "$%,.2f".format(v)
    private fun pct(v: Double) = "%.0f%%".format(kotlin.math.abs(v) * 100)
    private fun date(ts: Long, zone: ZoneId) = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()

    /**
     * [title] decides which sales cover the product. [history] is this product's recorded prices (any age; last year's sale is looked up
     * in it). [insight] may be null while history is still loading.
     */
    fun advise(
        title: String, current: Double, insight: PriceInsight.Insight?, history: List<PriceInsight.Pt>, today: LocalDate,
        inStock: Boolean? = null, zone: ZoneId = ZoneId.systemDefault(),
        /** The deal score and trust (0..100): with no price history yet (a search result) they are the only comparison with other stores. */
        dealScore: Int? = null, trust: Int? = null,
    ): Advice {
        val reasons = ArrayList<String>()
        val events = SaleCalendar.upcoming(today, 30).filter { SaleCalendar.relevant(it, title) }
        val running = events.firstOrNull { it.runningOn(today) }
        val next = events.filter { !it.runningOn(today) }.minByOrNull { it.start }

        // last year's price during the same sale, from the product's own history
        fun lastYear(e: SaleEvent): Double? {
            val prev = SaleCalendar.events(e.start.year - 1).firstOrNull { it.id == e.id } ?: return null
            return history.filter { val d = date(it.ts, zone); !d.isBefore(prev.start) && !d.isAfter(prev.end) }.minOfOrNull { it.price }
        }

        val v = insight?.verdict
        val bad = insight?.findings.orEmpty()
        val lowOrGood = v == PriceInsight.Verdict.REAL_DEAL || v == PriceInsight.Verdict.GOOD_PRICE
        val marketKnown = bad.any { it.kind in setOf("below-market", "above-market", "at-market") }
        val scoreGood = !marketKnown && dealScore != null && dealScore >= 70 && (trust ?: 0) >= 50
        val scorePoor = !marketKnown && dealScore != null && dealScore < 45
        val belowMarket = bad.any { it.kind == "below-market" } || scoreGood
        val trend = insight?.trendPctPerWeek
        if (inStock == false) reasons += "It's out of stock right now, so the price may change when it's back."

        // 1) a pricing trick is never a reason to buy
        if (v == PriceInsight.Verdict.SUSPICIOUS) {
            reasons += bad.filter { it.bad == true }.map { it.text }.take(2)
            next?.let { reasons += "${it.name} ${whenText(it, today)}, a better moment to look again." }
            return Advice(Call.WAIT, "Wait: the \"discount\" looks like a pricing trick", reasons, next)
        }

        // 2) a big sale for this kind of product is on now
        if (running != null) {
            val ly = lastYear(running)
            if (ly != null && ly < current * 0.95) {
                reasons += "During last year's ${running.name} it was ${m(ly)} (${pct(ly / current - 1)} less than today). It may still drop before the sale ends ${SaleCalendar.dateText(running.end)}."
                return Advice(Call.WAIT, "Hold on: it was cheaper in last year's sale", reasons, running)
            }
            if (lowOrGood || belowMarket) {
                reasons += "${running.name} is on now (until ${SaleCalendar.dateText(running.end)}), and this price is worth taking."
                reasons += (if (lowOrGood) insight?.headline ?: "" else if (scoreGood) "Its deal score is $dealScore: well below what the other stores ask today" else "Cheaper than similar listings today") + "."
                ly?.let { reasons += "It's at or below last year's sale price (${m(it)})." }
                return Advice(Call.BUY, "Buy now: a good price during ${running.name}", reasons, running)
            }
            if (v == PriceInsight.Verdict.ABOVE_USUAL) {
                reasons += "Even with ${running.name} on, it costs more than usual" + (insight.usual?.let { " (usually ${m(it)})" } ?: "") + "."
                return Advice(Call.WAIT, "Wait: no sale on this one", reasons)
            }
            val fair = !scorePoor && (v == null || v == PriceInsight.Verdict.TOO_EARLY)
            reasons += "${running.name} is on now (until ${SaleCalendar.dateText(running.end)}), " +
                (if (fair) "and this price is fair" + (dealScore?.let { " (deal score $it)" } ?: "") + " but not a standout. Check again before it ends."
                 else "but this isn't a sale price for it yet. Check again before it ends.")
            insight?.takeIf { it.verdict != PriceInsight.Verdict.TOO_EARLY || it.points > 1 }?.let { reasons += it.headline }
            return Advice(Call.EITHER, if (fair) "Sale on: a fair price, not a standout" else "Sale on, but not on this price yet", reasons, running)
        }

        // 3) a big sale for it starts soon
        if (next != null) {
            val days = next.daysUntilStart(today)
            val ly = lastYear(next)
            if (v == PriceInsight.Verdict.REAL_DEAL && (ly == null || ly >= current)) {
                reasons += insight.headline + "."
                reasons += "${next.name} ${whenText(next, today)}; it might match this, but a genuine low is a safe buy."
                return Advice(Call.BUY, "Buy now: a genuine low", reasons, next)
            }
            if (ly != null && ly < current * 0.95) reasons += "During last year's ${next.name} it was ${m(ly)} (${pct(ly / current - 1)} less than today)."
            reasons += "${next.name} ${whenText(next, today)}" + (if (next.estimated) " (usual dates)" else "") + ": " + next.note.replaceFirstChar { it.lowercase() }
            if (days <= 30) return Advice(Call.WAIT, "Wait for ${next.name.substringBefore(" (")} (${if (days <= 1) "starts tomorrow" else "in $days days"})", reasons, next)
        }

        // 4) the history alone
        return when {
            v == PriceInsight.Verdict.ABOVE_USUAL -> Advice(Call.WAIT, "Wait: it's pricier than usual", reasons + listOfNotNull(insight.usual?.let { "It usually costs ${m(it)}; you'll get a ping when it's back down." }))
            trend != null && trend <= -0.02 -> Advice(Call.WAIT, "Wait: the price is falling", reasons + "It has been falling about ${pct(trend)} a week over the last month.")
            v == PriceInsight.Verdict.REAL_DEAL -> Advice(Call.BUY, "Buy now: a genuine low", reasons + (insight.headline + "."))
            v == PriceInsight.Verdict.GOOD_PRICE -> Advice(Call.BUY, "A good time to buy", reasons + ((insight.findings.firstOrNull { it.bad == false }?.text ?: insight.headline) + "."))
            v == PriceInsight.Verdict.TYPICAL -> Advice(Call.EITHER, "Its usual price", reasons + "No big sale for it in the next month, so buying now is fine if you need it; waiting may bring a deal.")
            belowMarket -> Advice(Call.BUY, "Looks like a good price", reasons + ((if (scoreGood) "Its deal score is $dealScore: cheaper than the other stores today" else "Cheaper than similar listings today") + "; there isn't enough history yet to compare with its own past prices."))
            else -> Advice(Call.EITHER, "Not enough history yet", reasons + "Price Ping needs a few more days of prices to tell whether this is a good moment; no big sale for it in the next month.")
        }
    }

    private fun whenText(e: SaleEvent, today: LocalDate): String {
        val d = e.daysUntilStart(today)
        return when { e.runningOn(today) -> "is on until ${SaleCalendar.dateText(e.end)}"; d == 1L -> "starts tomorrow"; else -> "starts ${SaleCalendar.dateText(e.start)} (in $d days)" }
    }
}
