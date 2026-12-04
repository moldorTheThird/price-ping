package com.dealhunter.app.engine

import java.io.File

/**
 * Everything the user has already been notified about, kept apart from the results themselves: a listing that drops out of a search
 * and comes back, the same product at another store or under another alert, and a Discover pick that returns are all old news.
 * It speaks again only when the price is lower than the lowest one announced.
 * Pure (no Android) so the desktop lab tests it. [file] null = memory only (tests).
 */
class Announced(private val file: File? = null) {
    /** [seen]: when it was announced, or last held back; forgotten 180 days after that. */
    data class Entry(val title: String, val price: Double, val seen: Long, val keys: Set<String>)

    companion object {
        const val KEEP_MS = 180L * 86_400_000L
        const val MAX = 3000
        /** "Lower" means at least this much and this share: a few cents of wobble is not a price drop. */
        const val MIN_DOLLARS = 1.0
        const val MIN_SHARE = 0.03

        private val open = HashMap<String, Announced>()
        /** One shared instance per folder, so two checks running at once cannot both announce the same thing. */
        fun at(dir: File): Announced = synchronized(open) { File(dir, "announced.tsv").let { f -> open.getOrPut(f.absolutePath) { Announced(f) } } }
    }

    private var list: ArrayList<Entry>? = null

    /** True until anything has been written: the time to bring over what was announced before this record existed. */
    @get:Synchronized val isNew: Boolean get() = list == null && file != null && !file.exists()

    private fun entries(): ArrayList<Entry> = list ?: ArrayList(
        runCatching { file?.takeIf { it.exists() }?.readLines() }.getOrNull().orEmpty().mapNotNull { line ->
            val p = line.split('\t')
            val price = p.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
            val seen = p.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
            Entry(p.getOrNull(2) ?: return@mapNotNull null, price, seen, p.drop(3).filter { it.isNotEmpty() }.toSet())
        },
    ).also { list = it }

    private fun clean(s: String) = s.replace(Regex("[\\t\\r\\n]+"), " ")

    private fun save(now: Long) {
        val l = entries()
        l.removeAll { now - it.seen > KEEP_MS }
        if (l.size > MAX) { l.sortBy { it.seen }; l.subList(0, l.size - MAX).clear() }
        val f = file ?: return
        runCatching {
            val tmp = File(f.path + ".tmp")
            tmp.writeText(l.joinToString("") { e -> "${e.price}\t${e.seen}\t${clean(e.title)}\t${e.keys.joinToString("\t") { clean(it) }}\n" })
            if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
        }
    }

    /** May this be announced? [keys]: whatever identifies the listing itself; the title also matches the same product elsewhere. */
    @Synchronized fun allows(title: String, price: Double, keys: Collection<String>, now: Long): Boolean {
        val l = entries()
        val ids = keys.filter { it.isNotBlank() }.map { clean(it) }.toSet()
        val t = clean(title)
        val same = l.indices.filter { i ->
            val e = l[i]
            // by title alone, something announced for under half this price is probably an accessory, not this product
            now - e.seen <= KEEP_MS && (e.keys.any { it in ids } || (e.price >= price * 0.5 && (e.title.equals(t, ignoreCase = true) || Comparables.sameProduct(t, e.title))))
        }
        if (same.isEmpty()) return true
        val lowest = same.minOf { l[it].price }
        if (price <= lowest - maxOf(MIN_DOLLARS, lowest * MIN_SHARE) + 1e-9) return true
        // still around: remembered for longer (written at most once a day)
        val old = same.filter { now - l[it].seen > 86_400_000L }
        if (old.isNotEmpty()) { old.forEach { l[it] = l[it].copy(seen = now) }; save(now) }
        return false
    }

    /** [allows], and if so it is recorded as announced in the same step. */
    @Synchronized fun claim(title: String, price: Double, keys: Collection<String>, now: Long): Boolean {
        if (!allows(title, price, keys, now)) return false
        entries().add(Entry(clean(title), price, now, keys.filter { it.isNotBlank() }.map { clean(it) }.toSet()))
        save(now)
        return true
    }

    /** What earlier versions had announced. */
    @Synchronized fun seed(old: List<Entry>, now: Long) {
        entries().addAll(old)
        save(now)
    }

    @Synchronized fun clear() {
        list = ArrayList()
        save(0L)
    }
}
