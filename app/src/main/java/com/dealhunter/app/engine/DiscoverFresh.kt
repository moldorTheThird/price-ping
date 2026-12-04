package com.dealhunter.app.engine

/**
 * What "pull down for new deals" means: a deal that was on screen when the user pulled has been looked at, so it makes way for ones
 * that have not. Pure (no Android) for the desktop lab.
 */
object DiscoverFresh {
    /** A score this high is a "really good" deal: the same line the Top picks carousel uses. */
    const val GOOD = 60
    /** How many unseen good deals a pull tries to find before it stops reading further pages. */
    const val WANTED = 8
    /** Further pages one pull may read looking for them. */
    const val MAX_PAGES = 6
    /** Posts leave the feeds after [Discover.MAX_AGE_DAYS], so there is nothing to remember beyond that. */
    private const val KEEP_MS = 8L * 86_400_000
    private const val KEEP_COUNT = 1_000

    data class Shown(val key: String, val ts: Long, val price: Double, val store: String?, val title: String)

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
    fun encode(list: List<Shown>): String = list.joinToString("") { "${clean(it.key)}\t${it.ts}\t${it.price}\t${clean(it.store.orEmpty())}\t${clean(it.title).take(200)}\n" }
    fun decode(text: String): List<Shown> = text.split('\n').mapNotNull { line ->
        val f = line.split('\t')
        if (f.size < 5) null else Shown(f[0], f[1].toLongOrNull() ?: return@mapNotNull null, f[2].toDoubleOrNull() ?: return@mapNotNull null, f[3].ifBlank { null }, f[4])
    }

    /** [old] with [more] added (the newest sighting of a deal wins), without what is too old to matter. */
    fun add(old: List<Shown>, more: List<Shown>, now: Long): List<Shown> =
        (old + more).associateBy { it.key }.values.filter { now - it.ts <= KEEP_MS }.sortedByDescending { it.ts }.take(KEEP_COUNT)

    /** The deals already looked at: by key, and by what they are, so another site's wording of one counts too. A lower price is a new deal. */
    class Passed(list: List<Shown>) {
        private val keys = list.mapTo(HashSet()) { it.key }
        private val index = DealMatch.Index<Boolean>().also { ix -> list.forEach { ix.add(DealMatch.Ref(it.title, it.store, it.price), true) } }
        val isEmpty = list.isEmpty()
        fun has(key: String, title: String, store: String?, price: Double): Boolean =
            !isEmpty && (key in keys || index.find(DealMatch.Ref(title, store, price)) != null)
    }

    /**
     * Where a pick belongs after a pull, lowest first: 0 good and just arrived, 1 good and not looked at yet, 2 not looked at but weaker,
     * 3 already looked at. With nothing looked at yet everything is level, so the order stays by score.
     */
    fun tier(passed: Boolean, nothingPassed: Boolean, score: Int, justArrived: Boolean): Int = when {
        nothingPassed -> 0
        passed -> 3
        score < GOOD -> 2
        justArrived -> 0
        else -> 1
    }
}
