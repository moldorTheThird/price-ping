package com.dealhunter.app.engine

import com.dealhunter.app.DealHunterApp
import com.dealhunter.app.data.ListingEntity
import com.dealhunter.app.net.SearchQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * Discover search on the phone: asks the stores that sell this kind of product (the same readers, store routing, bot-check pauses
 * and scoring pipeline as alerts), and streams the results as each store answers. Nothing is saved to the database: results live
 * in memory (the last few searches for 15 minutes), so searching never grows the app's storage.
 */
object SearchEngine {
    data class StoreStatus(val id: String, val name: String, val state: String, val count: Int = 0, val note: String? = null) {
        val waiting get() = state == WAITING
    }
    const val WAITING = "waiting"; const val DONE = "done"; const val EMPTY = "empty"; const val ERROR = "error"

    data class State(
        val raw: String,
        val parsed: DealSearch.Parsed,
        val running: Boolean,
        val stores: List<StoreStatus>,
        val hits: List<DealSearch.Hit>,
        val at: Long,
        val error: String? = null,
    ) {
        val done get() = stores.count { !it.waiting }
    }

    val state = MutableStateFlow<State?>(null)
    private var job: Job? = null
    private val cache = LinkedHashMap<String, State>()
    private const val TTL = 15 * 60_000L

    fun clear() { job?.cancel(); state.value = null }

    fun search(scope: CoroutineScope, app: DealHunterApp, raw: String, force: Boolean = false) {
        val parsed = DealSearch.parse(raw)
        val q = parsed.text
        job?.cancel()
        if (q.length < 2) { state.value = State(raw, parsed, false, emptyList(), emptyList(), System.currentTimeMillis(), "Type what you're looking for (at least 2 letters).") ; return }
        val key = (q + "|" + parsed.condition + "|" + parsed.minPrice + "|" + parsed.maxPrice).lowercase()
        if (!force) synchronized(cache) { cache[key]?.takeIf { System.currentTimeMillis() - it.at < TTL } }?.let { state.value = it.copy(raw = raw); return }
        job = scope.launch(Dispatchers.IO) {
            val s = app.settings.current()
            val sites = app.db.sites().getAll().filter { it.enabled }
            // the same routing as alerts: a store is only asked about the kinds of products it sells
            val chosen = app.checker.buildSources(s, sites).filter { QueryCategory.worthAsking(it.cats, q) }
            var stores = chosen.map { StoreStatus(it.id, it.name, WAITING) }
            val started = System.currentTimeMillis()
            state.value = State(raw, parsed, true, stores, emptyList(), started)
            if (chosen.isEmpty()) {
                state.value = State(raw, parsed, false, stores, emptyList(), started, "No stores are switched on. Turn some on in Settings > Stores.")
                return@launch
            }
            val reviews = app.db.reviews().since(started - 30L * 86_400_000)
            val revByKey = reviews.filter { it.itemKey != null }.associateBy { it.itemKey!! }
            val revByUrl = reviews.associateBy { it.url }
            val cands = ArrayList<Candidate>()
            val lock = Mutex()
            val gate = Semaphore(4)
            val sq = SearchQuery(q, parsed.minPrice, parsed.maxPrice, parsed.condition ?: "ANY", limit = 40, quick = true)
            fun evaluate(): List<DealSearch.Hit> {
                val r = Pipeline.evaluate(cands.toList(), PipelineInput(
                    query = q, sensitivity = 50, weights = ScoreWeights(s.wMarket, s.wHistory, s.wEase, s.wMomentum),
                ))
                // review checks already made for these products count the same way they do for alerts
                return DealSearch.hits(r.evaluated).map { h ->
                    val rv = revByKey[h.key] ?: revByUrl[ReviewEngine.keyOf(h.url)] ?: return@map h
                    val (sc, bd) = ReviewScore.apply(h.score, h.breakdown, rv.trust, rv.grade, rv.confidence, s.reviewWeight)
                    h.copy(score = sc, breakdown = bd)
                }
            }
            try {
                coroutineScope {
                    for (src in chosen) launch {
                        gate.withPermit {
                            val (list, err) = try { app.checker.fetchSource(src, sq, s) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList<com.dealhunter.app.net.RawListing>() to (e.message ?: "failed") }
                            lock.withLock {
                                cands += list.map { Candidate(src.id, src.name, src.reliability, it, src.membership) }
                                stores = stores.map { st ->
                                    if (st.id != src.id) st
                                    else if (err != null && list.isEmpty()) st.copy(state = ERROR, note = err)
                                    else if (list.isEmpty()) st.copy(state = EMPTY)
                                    else st.copy(state = DONE, count = list.size, note = err)
                                }
                                state.value = State(raw, parsed, true, stores, evaluate(), started)
                            }
                        }
                    }
                }
                val final = State(raw, parsed, false, stores, lock.withLock { evaluate() }, System.currentTimeMillis())
                state.value = final
                synchronized(cache) { cache[key] = final; while (cache.size > 6) cache.remove(cache.keys.first()) }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                state.value = state.value?.copy(running = false, error = "Search failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** A search hit shown with the same card and deal page as alert deals (no alert of its own: alertId -1, never stored). */
    fun DealSearch.Hit.toListing(now: Long = System.currentTimeMillis()) = ListingEntity(
        id = -((key.hashCode().toLong() and 0x7fffffff) + 1), alertId = -1, itemKey = key, retailerId = storeId, retailerName = storeName,
        title = title, price = price, shipping = shipping, listPrice = listPrice, inStock = inStock, condition = condition, url = url,
        imageUrl = imageUrl, score = score, breakdown = breakdown, firstSeen = now, lastSeen = now, credibility = trust, fingerprint = fingerprint,
        productUrl = productUrl,
    )
}
