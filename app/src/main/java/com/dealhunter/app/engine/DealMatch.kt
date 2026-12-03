package com.dealhunter.app.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Is this the same deal, posted by two deal sites in their own words? Same price, no disagreement about the store, mostly the same
 * words, and no disagreement about the numbers that tell products apart (sizes, capacities, model numbers, pack counts).
 * Pure (no Android) for the desktop lab.
 */
object DealMatch {
    class Ref(val title: String, val store: String?, val price: Double) {
        val words: Set<String> = tokens(title)
        val numbers: Set<String> = words.filter { w -> w.any(Char::isDigit) }.toSet()
        val shop: String? = store?.lowercase()?.replace(Regex("""\.com\b|[^a-z0-9]"""), "")?.takeIf { it.isNotEmpty() }
    }

    private val filler = setOf("the", "and", "for", "with", "at", "on", "in", "of", "to", "or", "your", "only", "just", "now", "new", "deal", "free", "shipping",
        "shipped", "sale", "off", "get", "from", "more", "prime", "members", "w")
    private val unit = Regex("""(\d+(?:\.\d+)?)\s*[- ]?\s*(tb|gb|mb|inch|in\b|"|oz|qt|lb|ft|mm|pack|piece|pc|count|ct|watt|w\b|v\b|mah)""")

    fun tokens(title: String): Set<String> {
        val joined = unit.replace(title.lowercase()) { m ->
            val u = when (m.groupValues[2]) { "in", "\"" -> "inch"; "piece", "pc" -> "pc"; "count", "ct" -> "ct"; else -> m.groupValues[2] }
            " " + m.groupValues[1] + u + " "
        }
        return joined.split(Regex("""[^a-z0-9.]+""")).map { it.trim('.') }.filter { (it.length > 1 || it.any(Char::isDigit)) && it !in filler }.toSet()
    }

    private fun unitOf(n: String) = n.dropWhile { it.isDigit() || it == '.' }

    /** "2tb" against "1tb" is a different product; a number only one title mentions is not. */
    private fun clash(a: Set<String>, b: Set<String>): Boolean {
        val onlyA = a - b; val onlyB = b - a
        if (onlyA.isEmpty() || onlyB.isEmpty()) return false
        // both name something the other doesn't: same kind of measure, or two different model numbers
        return onlyA.any { x -> onlyB.any { y -> unitOf(x) == unitOf(y) || (x.first().isLetter() && y.first().isLetter()) } }
    }

    fun same(a: Ref, b: Ref): Boolean {
        if (abs(a.price - b.price) > max(0.5, min(a.price, b.price) * 0.01)) return false
        if (a.shop != null && b.shop != null && a.shop != b.shop) return false
        if (a.words.isEmpty() || b.words.isEmpty() || clash(a.numbers, b.numbers)) return false
        val common = a.words.count { it in b.words }
        val small = min(a.words.size, b.words.size)
        val union = a.words.size + b.words.size - common
        return common >= 3 && (common.toDouble() / union >= 0.6 || (common >= 4 && common.toDouble() / small >= 0.75)) ||
            common == union && common >= 2
    }

    /** A bucketed index so that comparing a few hundred posts stays cheap. */
    class Index<T> {
        private val buckets = HashMap<Long, MutableList<Pair<Ref, T>>>()
        private fun bucket(price: Double) = Math.floor(Math.log(max(1.0, price)) / Math.log(1.03)).toLong()
        fun find(ref: Ref): T? {
            val b = bucket(ref.price)
            for (k in b - 1..b + 1) buckets[k]?.firstOrNull { same(it.first, ref) }?.let { return it.second }
            return null
        }
        fun add(ref: Ref, value: T) { buckets.getOrPut(bucket(ref.price)) { ArrayList() } += ref to value }
    }
}
