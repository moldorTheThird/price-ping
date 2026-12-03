package com.dealhunter.app.engine

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Reads a listing's price history (what Price Ping itself recorded on every check) and the market's typical price over the same
 * time, and says whether today's price is a real deal or a pricing trick:
 *  - "raise then discount": the price was pushed up shortly before a "sale", so the "discount" mostly undoes the hike;
 *  - a "was" price that was never actually charged while we watched (a reference price, not a former price);
 *  - priced above what the same kind of listing costs elsewhere;
 * and the good cases: lowest price seen, clearly below its usual price, below the market.
 * Pure (no Android) so the desktop lab tests it.
 */
object PriceInsight {
    data class Pt(val ts: Long, val price: Double)
    enum class Verdict(val label: String) {
        REAL_DEAL("Real deal"), GOOD_PRICE("Good price"), TYPICAL("Typical price"), ABOVE_USUAL("Above usual"),
        SUSPICIOUS("Pricing trick likely"), TOO_EARLY("Not enough history yet"),
    }
    /** [bad] = warning (red), false = good news (green), null = neutral information. */
    data class Finding(val kind: String, val text: String, val bad: Boolean?)
    data class Insight(
        val verdict: Verdict, val headline: String, val findings: List<Finding>,
        val low: Double?, val high: Double?, val usual: Double?, val low30: Double?, val days: Int, val points: Int,
        val trendPctPerWeek: Double?, val marketNow: Double?,
    )

    private const val DAY = 86_400_000L

    /** Said on a deal with next to no recorded history, so its score is not read as more certain than it is. null once there is enough. */
    fun shortHistory(readings: Int): String? = when {
        readings >= 3 -> null
        readings == 0 -> "Short price history (first time seen): the score leans on other listings"
        else -> "Short price history ($readings earlier reading${if (readings == 1) "" else "s"}): the score leans on other listings"
    }

    /** How much to trust a verdict drawn from [points] readings over [days] days. */
    fun confidence(points: Int, days: Int): String = when {
        points < 3 || days < 2 -> "Low confidence: very little history"
        points < 10 || days < 14 -> "Medium confidence: history is still building"
        else -> "Good history behind this"
    }
    private fun money(v: Double) = "$%,.2f".format(v)
    private fun pct(v: Double) = "%.0f%%".format(abs(v) * 100)
    private fun day(ts: Long) = SimpleDateFormat("MMM d", Locale.US).format(Date(ts))
    private fun median(v: List<Double>): Double { val s = v.sorted(); val n = s.size; return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2 }

    fun analyze(item: List<Pt>, market: List<Pt>, current: Double, listPrice: Double?, now: Long): Insight {
        val pts = (item.filter { it.price.isFinite() && it.price > 0 && it.ts <= now }.sortedBy { it.ts } +
            Pt(now, current)).distinctBy { it.ts }
        val mk = market.filter { it.price.isFinite() && it.price > 0 && it.ts <= now }.sortedBy { it.ts }
        val findings = ArrayList<Finding>()
        val days = ((pts.last().ts - pts.first().ts) / DAY).toInt()
        val prices = pts.map { it.price }
        val low = prices.minOrNull(); val high = prices.maxOrNull()
        val low30 = pts.filter { it.ts >= now - 30 * DAY }.minOfOrNull { it.price }
        val history = pts.dropLast(1)
        val enough = history.size >= 2 && days >= 2

        // "usual" price: what it cost before the last week (or before now, if we only have a short history)
        val older = history.filter { it.ts < now - 7 * DAY }
        val usual = when {
            older.size >= 2 -> median(older.map { it.price })
            history.isNotEmpty() -> median(history.map { it.price })
            else -> null
        }

        // market (median of comparable listings, recorded each check)
        val marketNow = mk.lastOrNull()?.price
        if (marketNow != null) {
            val r = current / marketNow - 1
            when {
                r <= -0.10 -> findings += Finding("below-market", "${pct(r)} below the typical price of similar listings (${money(marketNow)})", false)
                r >= 0.10 -> findings += Finding("above-market", "${pct(r)} above the typical price of similar listings (${money(marketNow)})", true)
                else -> findings += Finding("at-market", "About the typical price of similar listings (${money(marketNow)})", null)
            }
            val mOld = mk.filter { it.ts in (now - 35 * DAY)..(now - 20 * DAY) }.map { it.price }
            if (mOld.isNotEmpty()) {
                val mChange = marketNow / median(mOld) - 1
                if (abs(mChange) >= 0.08) findings += Finding("market-trend",
                    "The whole market is ${if (mChange < 0) "cheaper" else "pricier"} than a month ago (${if (mChange < 0) "-" else "+"}${pct(mChange)}), not just this store", null)
            }
        }

        var suspicious = false
        if (enough) {
            // 1) raise-then-discount: a peak in the last 30 days well above the price before it, and today's "sale" lands back near that earlier price
            val window = history.filter { it.ts >= now - 30 * DAY }
            val peak = window.maxByOrNull { it.price }
            if (peak != null) {
                val before = history.filter { it.ts < peak.ts }
                if (before.size >= 2 && (peak.ts - before.first().ts) >= 3 * DAY) {
                    val base = median(before.map { it.price })
                    if (peak.price >= base * 1.12 && current <= base * 1.05 && current < peak.price * 0.95) {
                        suspicious = true
                        findings += Finding("hike-then-cut",
                            "Price was raised to ${money(peak.price)} around ${day(peak.ts)} (${pct(peak.price / base - 1)} above its earlier ${money(base)}), " +
                                "then \"cut\" to ${money(current)}: the discount mostly undoes the hike", true)
                    }
                }
            }
            // 2) a "was" price that was never charged while we watched
            if (listPrice != null && listPrice > current * 1.05 && days >= 14 && high != null && high < listPrice * 0.92) {
                suspicious = true
                findings += Finding("never-charged",
                    "The \"was\" price ${money(listPrice)} was never charged in the $days days Price Ping watched (highest seen ${money(high)}): it is a reference price, not a real former price", true)
            }
            // 3) genuine lows
            if (low != null && current <= low + 0.001 && days >= 7 && usual != null && current < usual * 0.97)
                findings += Finding("lowest", "Lowest price in the $days days Price Ping has watched, ${pct(current / usual - 1)} below its usual ${money(usual)}", false)
            else if (usual != null && current < usual * 0.95)
                findings += Finding("below-usual", "${pct(current / usual - 1)} below its usual ${money(usual)}", false)
            else if (usual != null && current > usual * 1.05)
                findings += Finding("above-usual", "${pct(current / usual - 1)} above its usual ${money(usual)}", true)
        } else if (listPrice != null && marketNow != null && listPrice > marketNow * 1.35 && listPrice > current * 1.25) {
            findings += Finding("inflated-list", "The \"was\" price ${money(listPrice)} is far above what similar listings cost (${money(marketNow)})", true)
        }

        // trend over the last 30 days: least-squares slope, as % per week of the average price
        val recent = pts.filter { it.ts >= now - 30 * DAY }
        val trend = if (recent.size >= 3 && (recent.last().ts - recent.first().ts) >= 3 * DAY) {
            val x0 = recent.first().ts.toDouble()
            val xs = recent.map { (it.ts - x0) / DAY }; val ys = recent.map { it.price }
            val mx = xs.average(); val my = ys.average()
            val den = xs.sumOf { (it - mx) * (it - mx) }
            if (den > 0) xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / den * 7 / my else null
        } else null
        if (trend != null && abs(trend) >= 0.02) findings += Finding("trend", "Trend: ${if (trend < 0) "falling" else "rising"} about ${pct(trend)} a week", null)

        val good = findings.any { it.bad == false }
        val belowMarket = findings.any { it.kind == "below-market" }
        val verdict = when {
            suspicious -> Verdict.SUSPICIOUS
            !enough -> Verdict.TOO_EARLY
            findings.any { it.kind == "lowest" } && (belowMarket || marketNow == null) -> Verdict.REAL_DEAL
            findings.any { it.kind == "below-usual" } && belowMarket -> Verdict.REAL_DEAL
            good -> Verdict.GOOD_PRICE
            findings.any { it.bad == true } -> Verdict.ABOVE_USUAL
            else -> Verdict.TYPICAL
        }
        val headline = when (verdict) {
            Verdict.SUSPICIOUS -> "Careful: this \"deal\" looks like a pricing trick"
            Verdict.TOO_EARLY -> when {
                belowMarket -> "Below the market today; price history builds up with each check"
                findings.any { it.kind == "above-market" } -> "Above the market today; price history builds up with each check"
                else -> "Price history builds up with each check (${pts.size} reading${if (pts.size == 1) "" else "s"} so far)"
            }
            Verdict.REAL_DEAL -> "A genuine low: cheaper than usual and than similar listings"
            Verdict.GOOD_PRICE -> "A good price"
            Verdict.ABOVE_USUAL -> "Pricier than usual - probably worth waiting"
            Verdict.TYPICAL -> "Its usual price - no special deal right now"
        }
        return Insight(verdict, headline, findings, low, high, usual, low30, days, pts.size, trend, marketNow)
    }
}
