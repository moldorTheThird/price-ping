package com.dealhunter.app.engine

import com.dealhunter.app.net.RawListing
import kotlin.math.max
import kotlin.math.min

/**
 * "Can I trust this listing?" - independent of whether the price is good.
 *
 * Five signals, each 0..1, combined into a 0..100 credibility score:
 *  - Price plausibility (35%): a price far below what comparable listings cost is the classic scam / wrong-item signature
 *  - Seller & feedback  (30%): seller feedback %, product ratings and how many, sales history, first-party vs marketplace
 *  - Source             (15%): how trustworthy the store is, and whether this is the store itself or a third party
 *  - Listing red flags  (15%): "replica", "read description", "photo only", shipping from high-risk regions, variant bait...
 *  - Data completeness   (5%): price is a real figure (not a range), stock and condition are known
 */
object Credibility {
    data class Context(
        val reliability: Double,          // store trust prior 0..1
        val refPrice: Double?,            // what comparable listings cost, in new-equivalent landed terms
        val refConfidence: Double,        // 0..1 how much to trust refPrice (peer count, agreement)
        val peerCount: Int,
    )

    data class Result(val score: Int, val parts: List<Part>, val flags: List<String>) {
        val level: String get() = when { score >= 80 -> "High"; score >= 60 -> "Medium"; score >= 40 -> "Low"; else -> "Risky" }
    }

    private fun clamp(x: Double) = max(0.0, min(1.0, x))
    private fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * clamp(t)

    private val critical = listOf(
        "replica", "counterfeit", "fake", "clone", "knockoff", "knock off", "knock-off", "1:1", "aaa+", "mirror quality", "copy of", "imitation", "bootleg",
    )
    private val strong = listOf(
        "read description", "see description", "read the description", "as is", "as-is", "for display", "display only", "display model", "photo only", "picture only",
        "image only", "box only", "empty box", "case only", "dummy", "not original", "no returns", "no refunds", "untested", "not tested", "sample", "for parts", "parts only", "not working",
        "locked", "icloud locked", "blacklisted", "bad esn", "activation locked",
    )
    private val mild = listOf("gray market", "grey market", "import", "international version", "global version", "no warranty", "unbranded", "no brand", "generic", "oem unbranded")
    private val riskyPlaces = listOf("china", "hong kong", "shenzhen", "guangzhou", "dongguan", "hk", "cn")

    private fun feedbackScore(fb: Double): Double = when {
        fb >= 0.995 -> 1.0; fb >= 0.98 -> 0.9; fb >= 0.96 -> 0.7; fb >= 0.93 -> 0.45; fb >= 0.9 -> 0.25; else -> 0.1
    }

    private fun ratingScore(stars: Double, count: Int): Double {
        val base = when { stars >= 4.6 -> 1.0; stars >= 4.3 -> 0.85; stars >= 4.0 -> 0.7; stars >= 3.5 -> 0.45; else -> 0.2 }
        return lerp(0.55, base, count / 30.0)       // few ratings => stay near neutral
    }

    private val sizeRun = Regex("(?:\\b\\d+\\s?(?:gb|tb)\\b\\D{0,12}){3,}", RegexOption.IGNORE_CASE)

    private val sizePair = Regex("""(?:\b\d+\s?(?:gb|tb)\b\D{0,12}){2,}""", RegexOption.IGNORE_CASE)
    private val driveWords = Regex("""\bssd\b|nvme|m\.2|hard drive|\bhdd\b|flash drive|memory card|micro ?sd|sd card|usb drive|solid state""", RegexOption.IGNORE_CASE)
    private val wholeComputer = Regex("""laptop|notebook|desktop|\bpc\b|computer|\bram\b|\bddr\d|phone|tablet|console|chromebook""", RegexOption.IGNORE_CASE)

    /**
     * "4TB 2TB 1TB", "128GB/256GB/512GB": the price shown may belong to a different size than the one wanted. For a drive, even two sizes in a
     * row ("2TB 4TB", "1TB/2TB") mean a listing with variants whose price is the smallest one's - but not a computer ("16GB RAM 512GB SSD").
     */
    fun multiSize(title: String): Boolean =
        sizeRun.containsMatchIn(title) || (driveWords.containsMatchIn(title) && !wholeComputer.containsMatchIn(title) && variantSizes(title))

    private val capAny = Regex("""(\d+(?:\.\d+)?)\s?(tb|gb)\b""", RegexOption.IGNORE_CASE)

    /** Two sizes in a row that are variants of one drive (1.4x-4.5x apart: 1TB/2TB, 256GB 512GB), not "32GB RAM 1TB SSD" (a computer: 8x+ apart). */
    private fun variantSizes(title: String): Boolean {
        if (!sizePair.containsMatchIn(title)) return false
        val gb = capAny.findAll(title).mapNotNull { m -> m.groupValues[1].toDoubleOrNull()?.let { if (m.groupValues[2].equals("tb", true)) it * 1000 else it } }.distinct().sorted().toList()
        return gb.zipWithNext().any { (a, b) -> a > 0 && b / a in 1.4..4.5 }
    }

    fun assess(raw: RawListing, eff: Double, ctx: Context): Result {
        val parts = mutableListOf<Part>()
        val flags = mutableListOf<String>()
        val text = (raw.title + " " + raw.blurb).lowercase()

        // 1) Price plausibility
        var priceV = 0.8
        var priceNote = "No comparable listings to check against"
        if (ctx.refPrice != null && ctx.refPrice > 0) {
            val r = eff / ctx.refPrice
            val v = when {
                r >= 0.75 -> 1.0
                r >= 0.60 -> lerp(0.65, 1.0, (r - 0.60) / 0.15)
                r >= 0.45 -> lerp(0.30, 0.65, (r - 0.45) / 0.15)
                r >= 0.30 -> lerp(0.10, 0.30, (r - 0.30) / 0.15)
                else -> 0.05
            }
            priceV = lerp(0.85, v, ctx.refConfidence)       // little evidence => don't punish much
            priceNote = "%.0f%% of what %d comparable listing%s cost".format(r * 100, ctx.peerCount, if (ctx.peerCount == 1) "" else "s")
            if (r < 0.60 && ctx.refConfidence >= 0.4) flags += "Priced %.0f%% below similar listings - verify it's the real item".format((1 - r) * 100)
            if (r < 0.40 && ctx.refConfidence >= 0.4) flags += "Far below market price - likely a scam or the wrong item"
        }
        if (raw.listPrice != null && raw.listPrice > raw.price && raw.typicalPrice == null && 1 - raw.price / raw.listPrice > 0.60) {
            priceV *= 0.75; flags += "Claimed discount is unusually large (%.0f%% off list)".format((1 - raw.price / raw.listPrice) * 100)
        }
        parts += Part("Price plausibility", priceV, 35, priceNote)

        // 2) Seller & feedback
        var sellerV: Double
        val sellerNote: String
        val rating = raw.itemRating; val rc = raw.ratingCount
        when {
            raw.sellerRating != null -> {
                val cf = when { (raw.sellerReviews ?: 100) < 10 -> 0.5; (raw.sellerReviews ?: 100) < 50 -> 0.8; (raw.sellerReviews ?: 1000) < 200 -> 0.92; else -> 1.0 }
                sellerV = feedbackScore(raw.sellerRating) * cf
                sellerNote = "Seller feedback %.1f%%".format(raw.sellerRating * 100) + (raw.sellerReviews?.let { " (%,d ratings)".format(it) } ?: "")
            }
            rating != null && rc != null && rc > 0 -> {
                sellerV = ratingScore(rating, rc)
                sellerNote = "%.1f stars from %,d rating%s".format(rating, rc, if (rc == 1) "" else "s")
            }
            raw.marketplace == false -> { sellerV = 0.95; sellerNote = "Sold by the store itself" }
            raw.marketplace == true -> { sellerV = 0.50; sellerNote = "Third-party seller, no feedback shown" }
            else -> { sellerV = 0.5 + 0.4 * ctx.reliability; sellerNote = "Seller not shown" }
        }
        raw.soldCount?.let { n ->
            if (n >= 100 && sellerV < 0.80) { sellerV = 0.80; }
            else if (n >= 20 && sellerV < 0.65) { sellerV = 0.65 }
        }
        if (raw.soldCount != null && raw.soldCount >= 20) sellerV = min(1.0, sellerV + 0.05)
        if ("ebay-refurbished" in raw.badges || "top-rated" in raw.badges) sellerV = max(sellerV, 0.85)
        parts += Part("Seller & feedback", sellerV, 30, sellerNote)

        // 3) Source
        val srcFactor = when (raw.marketplace) { false -> 1.0; true -> 0.70; null -> 0.85 }
        parts += Part("Source", clamp(ctx.reliability * srcFactor + (if (raw.marketplace == false) 0.1 else 0.0)), 15,
            when (raw.marketplace) { false -> "Store sells it directly"; true -> "Marketplace listing (third-party seller)"; null -> "Seller type unknown" })

        // 4) Red flags in the listing
        var redV = 1.0
        val hit = mutableListOf<String>()
        critical.filter { text.contains(it) }.forEach { redV -= 0.55; hit += it }
        strong.filter { text.contains(it) }.forEach { redV -= 0.30; hit += it }
        mild.filter { text.contains(it) }.forEach { redV -= 0.10; hit += it }
        raw.location?.lowercase()?.let { loc ->
            if (riskyPlaces.any { Regex("\\b" + it + "\\b").containsMatchIn(loc) }) {
                redV -= if (ctx.refPrice != null && eff < 0.85 * ctx.refPrice) 0.45 else 0.20
                flags += "Ships from ${raw.location} - longer shipping and harder returns"
            }
        }
        if (multiSize(raw.title)) { redV -= 0.30; flags += "Title lists several sizes - the price may not be for the size you want" }
        if (hit.isNotEmpty()) flags += "Listing wording: " + hit.distinct().take(3).joinToString(", ")
        redV = clamp(redV)
        parts += Part("Listing wording", redV, 15, if (hit.isEmpty() && redV >= 0.99) "No warning words" else "Warning signs found")

        // 5) Data completeness
        var comp = 1.0
        val isRange = raw.priceMax != null && raw.priceMax > raw.price * 1.10
        if (isRange) { comp -= 0.55; flags += "Price is a range (%.2f to %.2f) - the one shown may not match your option".format(raw.price, raw.priceMax) }
        if (raw.auction) { comp -= 0.4; flags += "Auction - the price shown is only the current bid" }
        if (raw.condition == "UNKNOWN") comp -= 0.15
        parts += Part("Listing clarity", clamp(comp), 5, if (comp >= 0.99) "Clear price and condition" else "Price or condition is unclear")

        val total = parts.sumOf { it.weight }
        var score = (parts.sumOf { it.value * it.weight } / total * 100).toInt().coerceIn(0, 100)
        // Unmistakable red flags can't be outvoted by a nice-looking seller or store
        val ratio = if (ctx.refPrice != null && ctx.refPrice > 0) eff / ctx.refPrice else 1.0
        if (critical.any { text.contains(it) }) score = min(score, 24)
        if (ratio < 0.35 && ctx.refConfidence >= 0.5) score = min(score, 39)
        // A third-party seller at under half the going price is a coin flip with your money, however good the seller looks
        else if (ratio < 0.50 && ctx.refConfidence >= 0.5 && raw.marketplace != false) score = min(score, 44)
        if (ratio < 0.60 && ctx.refConfidence >= 0.5 && raw.location?.lowercase()?.let { loc -> riskyPlaces.any { Regex("\\b" + it + "\\b").containsMatchIn(loc) } } == true) score = min(score, 39)
        return Result(score, parts.filter { it.weight > 0 }, flags.distinct())
    }

    /** How much the trust score tempers the deal score: 100 -> x1.0, 60 -> x0.74, 20 -> x0.48. */
    fun factor(trust: Int): Double = 0.35 + 0.65 * trust / 100.0
}
