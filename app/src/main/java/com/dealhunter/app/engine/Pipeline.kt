package com.dealhunter.app.engine

import com.dealhunter.app.net.ItemKey
import com.dealhunter.app.net.RawListing
import com.dealhunter.app.net.StoreParsers
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

data class Candidate(val sourceId: String, val sourceName: String, val reliability: Double, val raw: RawListing, val membership: Boolean = false)

class PipelineInput(
    val query: String,
    val excludeTerms: String = "",
    val minPrice: Double? = null,
    val maxPrice: Double? = null,
    val condition: String = "ANY",
    val sensitivity: Int = 50,
    val weights: ScoreWeights = ScoreWeights(40, 30, 20, 10),
    val dismissedKeys: Set<String> = emptySet(),
    val dismissedFingerprints: Set<String> = emptySet(),
    val history: (String) -> List<Double> = { emptyList() },
    val marketHistory: List<Double> = emptyList(),
    /** What this search usually costs (new-equivalent, from earlier checks): the reference when the listings found now cannot give one. */
    val usualPrice: Double? = null,
)

data class Evaluated(
    val cand: Candidate,
    val raw: RawListing,
    val key: String,
    val fingerprint: String,
    val landed: Double,
    val eff: Double,
    val deal: ScoreResult,
    val trust: Credibility.Result,
    val finalScore: Int,
    val flags: List<String>,
    val peerCount: Int,
    val reference: Double?,
    /** False for ranges, auctions, out-of-stock and untrustworthy listings: shown in the app but never pushed. */
    val notifiable: Boolean,
    /** How sure the reference price is (0..1) and how many listings it rests on: the notification gate needs both. */
    val refConfidence: Double = 0.0,
    val refN: Int = 0,
) {
    /** [extraFlags]: notes added after scoring ("i:Price confirmed on the store's page"). */
    fun encode(extraFlags: List<String> = emptyList()): String = JSONObject().apply {
        put("deal", deal.score)
        put("parts", JSONArray(deal.parts.map { JSONObject().put("n", it.name).put("v", it.value).put("w", it.weight).put("t", it.note) }))
        put("flags", JSONArray((flags + extraFlags).distinct()))
        put("trust", JSONObject().put("s", trust.score)
            .put("parts", JSONArray(trust.parts.map { JSONObject().put("n", it.name).put("v", it.value).put("w", it.weight).put("t", it.note) }))
            .put("flags", JSONArray(trust.flags)))
    }.toString()
}

data class PipelineResult(val evaluated: List<Evaluated>, val dropped: Map<String, Int>, val marketMedian: Double?, val hint: String? = null)

/**
 * The whole judging process for one search, as a pure function (no Android, no database) so it can be tested exactly
 * as it runs in the app:  validate -> relevance -> stable identity / dismissals -> peers & market reference ->
 * credibility -> deal score -> final score.
 */
object Pipeline {
    private val limitedTime = Regex("""limited[- ]time|offer ends|ends (?:in|today|tonight|soon)|today only|while supplies last|limited supply at this price|flash (?:deal|sale)|lightning deal|deal of the day""", RegexOption.IGNORE_CASE)
    /** [overBudget]: above the alert's maximum price - still real market evidence for the "typical price", but never shown or notified. */
    private class Item(val cand: Candidate, val raw: RawListing, val key: String, val fp: String, val overBudget: Boolean = false) {
        val landed = raw.price + (raw.shipping ?: 0.0)
        val eff = landed / conditionFactor(raw.condition)
        val ambiguous = raw.auction || (raw.priceMax != null && raw.priceMax > raw.price * 1.10) || Credibility.multiSize(raw.title)
    }

    private class Ref(val price: Double, val confidence: Double, val n: Int, val label: String)

    fun evaluate(cands: List<Candidate>, inp: PipelineInput): PipelineResult {
        val dropped = linkedMapOf<String, Int>()
        fun drop(why: String) { dropped[why] = (dropped[why] ?: 0) + 1 }

        // 1) validate, relevance, identity
        val seenKeys = HashSet<String>()
        val items = ArrayList<Item>()
        val offTopic = ArrayList<String>()
        for (c in cands) {
            val r0 = c.raw
            if (!r0.price.isFinite() || r0.price < 0.99 || r0.shipping?.let { !it.isFinite() || it < 0 } == true) { drop("invalid price"); continue }
            if (StoreParsers.isJunkTitle(r0.title)) { drop("not a product"); continue }
            val r = r0.copy(condition = inferCondition(r0.condition, r0.title))
            if (!Relevance.matches(r.title, inp.query, inp.excludeTerms)) { drop("not relevant"); offTopic += r.title; continue }
            if (Relevance.isAccessory(r.title, inp.query)) { drop("accessory"); continue }
            // Below the minimum: the user's "too good to be true" guard - out entirely. Above the maximum: kept as market evidence only.
            if (inp.minPrice != null && r.price < inp.minPrice) { drop("outside price range"); continue }
            val over = inp.maxPrice != null && r.price > inp.maxPrice
            if ((inp.condition == "NEW" && r.condition == "USED") || (inp.condition == "USED" && r.condition == "NEW")) { drop("condition"); continue }
            val key = ItemKey.canonical(c.sourceId, r); val fp = ItemKey.fingerprint(c.sourceId, r.title)
            if (key in inp.dismissedKeys || fp in inp.dismissedFingerprints) { drop("dismissed"); continue }
            if (!seenKeys.add(key)) { drop("duplicate"); continue }
            items += Item(c, r, key, fp, over)
        }
        // nothing or almost nothing matched while plenty was found: maybe a typo in the search ("1TD SSD")
        val hint = if (items.size <= 1 && offTopic.size >= 4) runCatching { Relevance.hint(inp.query, offTopic) }.getOrNull() else null
        if (items.isEmpty()) return PipelineResult(emptyList(), dropped, null, hint)

        // 2) peers + market reference (two passes: the first spots obvious scam-lows so they can't drag the reference down)
        val n = items.size
        val peerIdx = Comparables.peers(items.map { it.raw.title })
        var suspect = BooleanArray(n)
        var refs: List<Ref?> = emptyList()
        for (pass in 0..1) {
            val sus = suspect
            fun usable(j: Int) = items[j].raw.inStock && !items[j].ambiguous && !sus[j] && "community" !in items[j].raw.badges
            // a sample taken cheapest-first (eBay) is biased towards low prices: fine as the *same product's* peers, but never part of the generic
            // "what this kind of thing costs" pool (it would drag the typical price down and make every cheap listing look like a deal)
            fun unbiased(j: Int) = EbayRecall.CHEAP_SAMPLE !in items[j].raw.badges
            // First-party retailer listings are the anchor: marketplace sellers (eBay, third parties) are what we are checking, not what we measure against.
            fun retailer(j: Int) = usable(j) && items[j].raw.marketplace != true && items[j].cand.reliability >= 0.8
            refs = List(n) { i ->
                val peerPrices = peerIdx[i].filter { usable(it) }.map { items[it].eff }
                val peerRetail = peerIdx[i].filter { retailer(it) }.map { items[it].eff }
                val poolAny = (0 until n).filter { it != i && usable(it) && unbiased(it) }.map { items[it].eff }
                val poolRetail = (0 until n).filter { it != i && retailer(it) && unbiased(it) }.map { items[it].eff }
                val pool = if (poolRetail.size >= 3) poolRetail else poolAny
                val base = when {
                    peerRetail.size >= 2 -> Ref(Comparables.median(peerRetail), 1.0, peerRetail.size, "retailer listings of this product")
                    poolRetail.size >= 3 -> Comparables.robustCenter(poolRetail).let { (c, f) -> Ref(c, 0.8 * f, poolRetail.size, "retailer listings") }
                    peerPrices.size >= 3 -> Ref(Comparables.median(peerPrices), 1.0, peerPrices.size, "similar listings")
                    peerPrices.isNotEmpty() && pool.size >= 3 -> Comparables.robustCenter(pool).let { (c, f) -> Ref(0.5 * Comparables.median(peerPrices) + 0.5 * c, 0.75 * f, peerPrices.size + pool.size, "listings") }
                    pool.size >= 3 -> Comparables.robustCenter(pool).let { (c, f) -> Ref(c, 0.55 * f, pool.size, if (pool === poolRetail) "retailer listings" else "listings") }
                    pool.isNotEmpty() -> Ref(Comparables.median(pool), 0.35, pool.size, "listings")
                    else -> null
                }
                // nothing unbiased to compare with (an alert reading only eBay's cheapest listings): this search's own usual price
                // (confidence 0.4: it informs the score but is never, on its own, evidence that a listing is a deal)
                val base1 = base ?: inp.usualPrice?.takeIf { it > 0 }?.let { Ref(it, 0.4, 3, "this search's usual price") }
                // A listing with its own model code (DCD771, XM5...) that has no same-model peer is being judged against *other* products: say so by trusting that reference less.
                val coded = Comparables.modelTokens(Comparables.tokens(items[i].raw.title).toSet()).isNotEmpty()
                val base2 = if (base1 != null && coded && peerPrices.size < 2) Ref(base1.price, base1.confidence * 0.6, base1.n, base1.label) else base1
                val typ = items[i].raw.typicalPrice?.let { it / conditionFactor(items[i].raw.condition) }
                when {
                    base2 == null && typ != null -> Ref(typ, 0.5, 1, "store reference price")
                    base2 != null && typ != null && base2.confidence < 1.0 -> Ref((base2.price + typ) / 2, minOf(1.0, base2.confidence + 0.2), base2.n, base2.label)
                    else -> base2
                }
            }
            if (pass == 0) suspect = BooleanArray(n) { i -> refs[i]?.let { r -> r.confidence >= 0.35 && items[i].eff < 0.5 * r.price } ?: false }
        }
        // A listing at under a quarter of what comparable items cost is an accessory / part / wrong item, not a deal: drop it.
        val keep = items.indices.filter { i -> refs[i]?.let { r -> !(r.confidence >= 0.55 && items[i].eff < 0.25 * r.price) } ?: true }
        if (keep.size < items.size) {
            repeat(items.size - keep.size) { drop("accessory-priced outlier") }
            val sub = evaluate(keep.map { items[it].cand.copy(raw = items[it].raw) }, inp)
            val merged = LinkedHashMap(dropped); sub.dropped.forEach { (k, v) -> if (k != "duplicate") merged[k] = (merged[k] ?: 0) + v }
            return sub.copy(dropped = merged)
        }
        val poolAll = items.indices.filter { items[it].raw.inStock && !items[it].ambiguous && !suspect[it] && "community" !in items[it].raw.badges && EbayRecall.CHEAP_SAMPLE !in items[it].raw.badges }.map { items[it].eff }
        val marketMedian = poolAll.takeIf { it.isNotEmpty() }?.let { Comparables.trimmedMedian(it) }

        // 3) credibility + deal score + final
        val evals = items.mapIndexed { i, it ->
            val ref = refs[i]
            val peers = peerIdx[i].size
            val trust = Credibility.assess(it.raw, it.eff, Credibility.Context(it.cand.reliability, ref?.price, ref?.confidence ?: 0.0, ref?.n ?: 0))
            // A struck-through "was" price far above what the product really sells for is marketing, not a discount (Dell "Estimated Value", inflated MSRPs):
            // it is not allowed to add to the score, and the listing says so.
            val extraFlags = mutableListOf<String>()
            val inflated = it.raw.listPrice != null && (
                "estimated-value" in it.raw.badges ||
                    (ref != null && ref.confidence >= 0.5 && ref.n >= 3 && it.raw.listPrice > 1.35 * ref.price / conditionFactor(it.raw.condition) && it.raw.listPrice > it.raw.price * 1.25))
            if (inflated) extraFlags += "List price looks inflated - ignoring the claimed discount"
            // "i:" flags are information, not warnings (shown in a neutral colour)
            if (it.cand.membership) extraFlags += "i:Price needs a store membership"
            if ("store-pickup" in it.raw.badges) extraFlags += "i:May be in-store pickup only"
            // A clip-coupon price is real money saved but needs an extra step, so it is information next to the price, never the price itself.
            it.raw.couponPrice?.takeIf { c -> c < it.raw.price && c > it.raw.price * 0.5 }?.let { c -> extraFlags += "i:Coupon available: about \$%.2f after clipping it".format(c) }
            if ("community" in it.raw.badges) {
                extraFlags += "i:Community-reported" + (it.raw.seller?.let { s -> " at $s" } ?: "") + " - confirm the price at the store"
                if ("needs-prime" in it.raw.badges) extraFlags += "i:Price may need Amazon Prime"
                if ("needs-membership" in it.raw.badges) extraFlags += "i:Price needs a store membership"
                if ("needs-coupon" in it.raw.badges) extraFlags += "i:May need a coupon code at checkout"
            }
            if (limitedTime.containsMatchIn(it.raw.blurb)) extraFlags += "i:Limited-time offer - may end soon"
            if ("lowest-30d" in it.raw.badges) extraFlags += "i:Store shows its lowest price in 30 days"
            val reliabilityUsed = if (it.cand.membership) min(it.cand.reliability, 0.72) else it.cand.reliability
            val deal = DealScorer.score(
                ScoreInput(
                    it.raw.price, it.raw.shipping, if (inflated) null else it.raw.listPrice, it.raw.inStock, it.raw.freeShipping, it.raw.condition,
                    it.raw.sellerRating, reliabilityUsed, emptyList(), inp.history(it.key), inp.marketHistory, inp.sensitivity,
                    marketRef = ref?.price, marketN = ref?.n ?: 0, marketConfidence = ref?.confidence ?: 0.0, marketLabel = ref?.label ?: "listings",
                ),
                inp.weights,
            )
            var fin = deal.score * Credibility.factor(trust.score)
            if (trust.score < 40) fin = min(fin, 45.0)
            if (trust.score < 25) fin = min(fin, 30.0)
            if (it.ambiguous) fin = min(fin, if (it.raw.auction) 35.0 else 40.0)
            if (!it.raw.inStock) fin = min(fin, 25.0)
            val all = (deal.flags + trust.flags + extraFlags).distinct()
            // not sold out, but not something you can order either: said in its own words
            val flags = if (Stock.IN_STORE_BADGE in it.raw.badges && !it.raw.inStock) all - "Out of stock" + Stock.IN_STORE_FLAG else all
            Evaluated(
                it.cand, it.raw, it.key, it.fp, it.landed, it.eff, deal, trust, fin.toInt().coerceIn(0, 100), flags, peers, ref?.price,
                notifiable = it.raw.inStock && !it.ambiguous && trust.score >= 55,
                refConfidence = ref?.confidence ?: 0.0, refN = ref?.n ?: 0,
            )
        }
        val shown = evals.filterIndexed { i, _ -> !items[i].overBudget }
        repeat(evals.size - shown.size) { drop("outside price range") }
        return PipelineResult(shown, dropped, marketMedian, hint)
    }
}
