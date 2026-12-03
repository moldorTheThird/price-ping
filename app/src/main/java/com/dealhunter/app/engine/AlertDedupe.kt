package com.dealhunter.app.engine

/**
 * Finds alerts that watch the same thing, so the user can merge them (one alert = one check, one ping, one price history).
 *  - SAME: the same search words (in any order, any case, "2.5 inch" = 2.5"), same excluded words, price range, condition and stores.
 *  - SIMILAR: the same search words and excluded words, but a different price range, condition or store choice.
 * Different words ("Frosty Swirli" vs "Frosty Swirli Deluxe") are different products and are never grouped.
 * Pure (no Android) so the desktop lab tests it.
 */
object AlertDedupe {
    data class A(
        val id: Long, val name: String, val query: String, val exclude: String = "", val minPrice: Double? = null, val maxPrice: Double? = null,
        val condition: String = "ANY", val retailers: String = "", val createdAt: Long = 0, val enabled: Boolean = true,
    )
    enum class Kind { SAME, SIMILAR }
    /** [ids] oldest first (the oldest has the longest price history, so it is the natural one to keep). */
    data class Group(val ids: List<Long>, val kind: Kind, val differences: List<String>) {
        /** Stable id for "Not now", so a dismissed suggestion stays dismissed until the alerts change. */
        val signature: String get() = ids.sorted().joinToString(",")
    }

    private val filler = setOf("the", "a", "an", "for", "with", "and", "of", "in", "inch", "inches", "new")
    private val inches = Regex("""^(\d+(?:\.\d+)?)in$""")
    private val unitGlue =Regex("""(\d+(?:\.\d+)?)\s+(tb|gb|mb|in|hz|w|v|mah|qt|oz|lb|ft|pk|pack|ct|k)\b""")

    /** The words that matter in a search, normalised: lower case, units glued to numbers, plurals folded, inch marks and filler dropped. */
    fun words(q: String): Set<String> {
        val s = unitGlue.replace(Relevance.fold(q).replace("\"", " in ").replace("''", " in "), "$1$2")
        return s.split(Regex("""[^a-z0-9.]+""")).map { it.trim('.') }.filter { it.isNotEmpty() && it !in filler }
            .map { w -> if (w.length > 3 && w.all(Char::isLetter) && w.endsWith("s") && !w.endsWith("ss")) w.dropLast(1) else w }
            .map { w -> inches.matchEntire(w)?.groupValues?.get(1) ?: w }   // 2.5in = 2.5 (the inch mark is optional in searches)
            .toSet()
    }

    private fun stores(csv: String) = csv.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    private fun money(v: Double) = "$%,.0f".format(v)
    private fun range(a: A) = when {
        a.minPrice != null && a.maxPrice != null -> "${money(a.minPrice)}-${money(a.maxPrice)}"
        a.maxPrice != null -> "up to ${money(a.maxPrice)}"
        a.minPrice != null -> "from ${money(a.minPrice)}"
        else -> "any price"
    }
    private fun cond(c: String) = when (c) { "ANY" -> "any condition"; "REFURB" -> "refurbished"; else -> c.lowercase() }

    /** What one alert is set to, in a few words ("up to $200, new, 3 stores"). */
    fun describe(a: A): String = listOf(range(a), cond(a.condition), stores(a.retailers).let { if (it.isEmpty()) "all stores" else "${it.size} store${if (it.size == 1) "" else "s"}" }).joinToString(", ")

    fun groups(alerts: List<A>): List<Group> {
        val byWords = alerts.filter { words(it.query).isNotEmpty() }
            .groupBy { words(it.query).sorted().joinToString(" ") + "|" + words(it.exclude).sorted().joinToString(" ") }
        return byWords.values.filter { it.size > 1 }.map { g ->
            val sorted = g.sortedWith(compareBy<A> { it.createdAt }.thenBy { it.id })
            val f = sorted.first()
            val same = sorted.all { it.minPrice == f.minPrice && it.maxPrice == f.maxPrice && it.condition == f.condition && stores(it.retailers) == stores(f.retailers) }
            val diffs = ArrayList<String>()
            if (!same) {
                if (sorted.map { it.minPrice to it.maxPrice }.distinct().size > 1) diffs += "price: " + sorted.joinToString(" vs ") { range(it) }
                if (sorted.map { it.condition }.distinct().size > 1) diffs += "condition: " + sorted.joinToString(" vs ") { cond(it.condition) }
                if (sorted.map { stores(it.retailers) }.distinct().size > 1) diffs += "stores: " + sorted.joinToString(" vs ") { a -> stores(a.retailers).let { if (it.isEmpty()) "all" else "${it.size}" } }
            }
            Group(sorted.map { it.id }, if (same) Kind.SAME else Kind.SIMILAR, diffs)
        }.sortedBy { it.ids.first() }
    }
}
