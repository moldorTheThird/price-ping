package com.dealhunter.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dealhunter.app.DealHunterApp
import com.dealhunter.app.data.*
import com.dealhunter.app.net.Providers
import com.dealhunter.app.net.SearchQuery
import com.dealhunter.app.work.Scheduler
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val a = app as DealHunterApp

    val settings: StateFlow<AppSettings?> = a.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val alerts: StateFlow<List<AlertEntity>> = a.db.alerts().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val deals: StateFlow<List<ListingEntity>> = a.db.listings().observeVisible().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val sites: StateFlow<List<CustomSiteEntity>> = a.db.sites().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val checking = MutableStateFlow(false)

    /** Stores that hit a bot check and haven't succeeded since: these get a "Verify in browser" button. */
    val blocked = MutableStateFlow<Set<String>>(emptySet())
    fun refreshBlocked() = viewModelScope.launch {
        val ids = Catalog.all.map { it.id } + a.db.sites().getAll().map { "site:${it.id}" }
        blocked.value = ids.filter { com.dealhunter.app.net.Cooldown.needsVerify(it) }.toSet()
    }
    init { refreshBlocked() }

    /** Called when the user presses Done in the verify browser: reset that store and immediately re-check every alert. */
    fun afterVerify(sourceId: String?) {
        sourceId?.let { com.dealhunter.app.net.Cooldown.clear(it) }
        refreshBlocked()
        if (checking.value) message.tryEmit("A check is already running - it will pick up your verified session next time")
        else { message.tryEmit("Re-checking your alerts with the verified session..."); runNow() }
    }

    /** A tapped deal notification: highlight it on the Deals tab and offer to open the store page. */
    val popupDeal = MutableStateFlow<ListingEntity?>(null)
    val focusId = MutableStateFlow<Long?>(null)
    fun showDeal(id: Long) = viewModelScope.launch {
        val d = a.db.listings().byId(id) ?: return@launch
        focusId.value = d.id; detail.value = d
    }
    fun closePopup() { popupDeal.value = null }

    /** The deal shown full-screen (from the list or a notification). */
    val detail = MutableStateFlow<ListingEntity?>(null)
    fun openDetail(d: ListingEntity) { detail.value = d; noteDeal(com.dealhunter.app.engine.Taste.Kind.DEAL_OPEN, d) }
    fun closeDetail() { detail.value = null }

    /** This listing's recorded prices and the market's typical price for the same alert, oldest first (last 400 days: last year's sale included). */
    suspend fun history(d: ListingEntity): Pair<List<com.dealhunter.app.engine.PriceInsight.Pt>, List<com.dealhunter.app.engine.PriceInsight.Pt>> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val since = System.currentTimeMillis() - 400L * 86_400_000
            // a search result has no alert: its history is the same product's readings under any alert (if one tracks it)
            if (d.alertId < 0) return@withContext a.db.prices().pointsAnyAlert(d.itemKey, since).map { com.dealhunter.app.engine.PriceInsight.Pt(it.ts, it.price) } to emptyList()
            // while this alert's own history is short, readings of the same listing under other alerts fill it in
            val own = a.db.prices().points(d.alertId, d.itemKey, since)
            val readings = if (own.size >= 3) own else a.db.prices().pointsAnyAlert(d.itemKey, since).distinctBy { it.ts to it.price }.let { if (it.size > own.size) it else own }
            readings.map { com.dealhunter.app.engine.PriceInsight.Pt(it.ts, it.price) } to
                a.db.prices().points(d.alertId, "__market__", since).map { com.dealhunter.app.engine.PriceInsight.Pt(it.ts, it.price) }
        }

    /** Read the deal's own store page now; a price found there is added to its history and a missing photo is saved. */
    suspend fun liveCheck(d: ListingEntity, force: Boolean): com.dealhunter.app.net.LiveProduct.Result {
        val s = a.settings.current()
        val r = com.dealhunter.app.net.LiveProduct.fetch(d.url, s.allowBrowserFallback, force)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (d.alertId < 0) return@withContext   // search results are not stored
            val p = r.snap?.priceFor(d.condition)   // null when the page lists several sellers' prices or another condition: it cannot settle this card
            // a community post's page is not the store's product page: its price is not recorded as this listing's price
            if (p != null && d.retailerId != "feeds" && p in d.price * 0.3..d.price * 3.0) {
                val landed = p + (d.shipping ?: 0.0); val now = System.currentTimeMillis()
                val last = a.db.prices().last(d.alertId, d.itemKey)
                if (last == null || kotlin.math.abs(last.price - landed) > 0.005 || now - last.ts > 12 * 3_600_000L)
                    a.db.prices().insert(PricePoint(alertId = d.alertId, itemKey = d.itemKey, price = landed, ts = now))
                // the search card and the store's page disagree: keep the page's price (and remember it while the card keeps saying the old one)
                val o = com.dealhunter.app.engine.PriceVerify.judge(d.price, p)
                com.dealhunter.app.net.PriceStats.record(a, d.retailerId, o.kind)
                if (o.kind == com.dealhunter.app.engine.PriceVerify.Kind.CORRECTED) {
                    com.dealhunter.app.net.PriceTruth.put(a, d.itemKey, com.dealhunter.app.engine.PriceVerify.Truth(d.price, p, now))
                    a.db.listings().byId(d.id)?.let { cur -> a.db.listings().upsert(cur.copy(price = p, priceMax = null)) }
                }
            }
            com.dealhunter.app.net.StockReader.keep(a.db, d, r)
        }
        return r
    }

    private val pageReads = ArrayList<Pair<String, Long>>()
    /**
     * Reads the store pages of the deal cards on screen, so a sold-out one says so without being opened. One page at a time, each at most
     * every 3 hours, at most 8 per store and 24 in all per 10 minutes; a store that showed a bot check is left alone. Cancelled when the
     * cards scroll away.
     */
    suspend fun checkStock(ids: List<Long>) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val s = a.settings.current()
        for (id in ids) {
            val d = a.db.listings().byId(id) ?: continue
            if (d.alertId < 0 || d.retailerId == "feeds" || !d.url.startsWith("http")) continue
            val now = System.currentTimeMillis()
            val known = com.dealhunter.app.net.StockMemory.get(a, d.itemKey)
            // the search result itself said it can't be bought: nothing to ask the page
            if (!d.inStock && known == null) continue
            if (!com.dealhunter.app.engine.Stock.due(known, now)) continue
            val room = synchronized(pageReads) {
                pageReads.removeAll { now - it.second > 10 * 60_000L }
                (pageReads.size < 24 && pageReads.count { it.first == d.retailerId } < 8).also { if (it) pageReads += d.retailerId to now }
            }
            if (!room) continue
            com.dealhunter.app.net.StockReader.read(a.db, d, s.allowBrowserFallback)
            kotlinx.coroutines.delay(1_000)
        }
    }
    val message = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** A message with an Undo button (hide / dismiss). */
    val undoable = MutableSharedFlow<Pair<String, () -> Unit>>(extraBufferCapacity = 4)

    // ---------------- Personalized Discover ----------------
    private val personalizedNow get() = settings.value?.personalized == true
    /** Remembers an action for Personalized Discover; does nothing while the setting is off. */
    fun note(kind: com.dealhunter.app.engine.Taste.Kind, text: String, interest: String? = null, store: String? = null) =
        com.dealhunter.app.engine.TasteStore.record(a, personalizedNow, kind, text, interest, store)
    fun notePick(kind: com.dealhunter.app.engine.Taste.Kind, d: DiscoverEntity) = note(kind, d.title, d.interest, d.store)
    fun noteDeal(kind: com.dealhunter.app.engine.Taste.Kind, d: ListingEntity) = note(kind, d.title, store = d.retailerName)

    val tasteProfile = MutableStateFlow<com.dealhunter.app.engine.Taste.Profile?>(null)
    fun loadTaste() = viewModelScope.launch {
        tasteProfile.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.dealhunter.app.engine.TasteStore.profile(a) }
    }
    /** On: re-rank straight away. Off: stop recording and delete what was recorded. */
    fun setPersonalized(on: Boolean) = viewModelScope.launch {
        a.settings.update { it.copy(personalized = on, personalizeOffered = true) }
        if (!on) { com.dealhunter.app.engine.TasteStore.clear(a); tasteProfile.value = null }
        Scheduler.sync(a)
        message.tryEmit(if (on) "Personalized Discover is on - re-ranking your picks" else "Personalized Discover is off - recorded activity deleted")
        refreshDiscoverNow()
        if (on) loadTaste()
    }
    fun declinePersonalized() = updateSettings { it.copy(personalizeOffered = true) }
    fun muteTopic(term: String) = viewModelScope.launch {
        com.dealhunter.app.engine.TasteStore.mute(a, term); loadTaste().join(); refreshDiscoverNow()
    }
    fun clearActivity() = viewModelScope.launch {
        com.dealhunter.app.engine.TasteStore.clear(a); loadTaste().join()
        message.tryEmit("Recorded activity deleted")
        refreshDiscoverNow()
    }

    // ---------------- Discover ----------------
    val discover: StateFlow<List<DiscoverEntity>> = a.db.discover().observeVisible().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val discoverRunning = com.dealhunter.app.engine.DiscoverEngine.running
    val discoverDetail = MutableStateFlow<DiscoverEntity?>(null)
    val discoverError = MutableStateFlow<String?>(null)
    fun discoverLast(): Long = com.dealhunter.app.engine.DiscoverEngine.lastRefresh(a)
    val discoverLoadingMore = com.dealhunter.app.engine.DiscoverEngine.loadingMore
    val discoverMoreLeft = com.dealhunter.app.engine.DiscoverEngine.moreLeft
    /** The end of the Discover feed was reached: read the next page of deals. */
    fun loadMoreDiscover() = viewModelScope.launch { runCatching { com.dealhunter.app.engine.DiscoverEngine.loadMore(a) } }

    val discoverPassed = com.dealhunter.app.engine.DiscoverEngine.passed
    /** Pick ids that have been on screen since the last pull. */
    private val onScreen = HashSet<Long>()
    fun sawPicks(ids: Collection<Long>) { onScreen += ids }

    /** The user pulled down: what they have looked at makes way for deals they haven't. [headline]: the Top picks row. */
    suspend fun pullDiscover(headline: List<DiscoverEntity>): com.dealhunter.app.engine.DiscoverEngine.Result {
        val ids = onScreen + headline.map { it.id }
        val looked = discover.value.filter { it.id in ids }
        val r = com.dealhunter.app.engine.DiscoverEngine.refresh(a, notify = false, pulled = looked)
        discoverError.value = r.error
        if (r.error == null || r.picks > 0) {
            onScreen.clear()
            if (r.unseenGood == 0) message.tryEmit("No new great deals right now - try again a little later")
        }
        return r
    }

    /** Refresh picks now (after editing interests, or on opening the tab). Never pings: the user is looking at the screen. */
    suspend fun refreshDiscoverNow(): com.dealhunter.app.engine.DiscoverEngine.Result {
        val r = com.dealhunter.app.engine.DiscoverEngine.refresh(a, notify = false)
        discoverError.value = r.error
        return r
    }
    fun refreshDiscover() = viewModelScope.launch { refreshDiscoverNow() }
    /** Opening the tab: refresh when the picks are older than 30 minutes. */
    fun discoverOpened() {
        if (System.currentTimeMillis() - discoverLast() > 30 * 60_000L && !discoverRunning.value) refreshDiscover()
    }
    fun openDiscover(d: DiscoverEntity) {
        discoverDetail.value = d
        com.dealhunter.app.engine.DiscoverEngine.learn(a, d.interest, 1)
        notePick(com.dealhunter.app.engine.Taste.Kind.OPEN, d)
    }
    fun closeDiscover() { discoverDetail.value = null }
    fun showDiscover(id: Long) = viewModelScope.launch { a.db.discover().byId(id)?.let { openDiscover(it) } }
    private val saveLock = kotlinx.coroutines.sync.Mutex()
    private val lastSaveToggle = HashMap<Long, Long>()
    /**
     * Save / unsave a pick (swipe or bookmark). Flips what is *stored* (never a copy the screen held, which may be stale), one toggle at a
     * time, and a repeat on the same pick within 0.4 s (a double swipe, a spammed button) is ignored. Unsaving takes back what saving taught
     * Discover, so toggling back and forth never inflates an interest.
     */
    fun toggleDiscoverSaved(id: Long) = viewModelScope.launch {
        saveLock.withLock {
            val now = System.currentTimeMillis()
            if (now - (lastSaveToggle[id] ?: 0L) < 400) return@withLock
            lastSaveToggle[id] = now
            val cur = a.db.discover().byId(id) ?: return@withLock
            val saved = !cur.saved
            a.db.discover().setSaved(id, saved)
            com.dealhunter.app.engine.DiscoverEngine.learn(a, cur.interest, if (saved) 2 else -2)
            notePick(if (saved) com.dealhunter.app.engine.Taste.Kind.SAVE else com.dealhunter.app.engine.Taste.Kind.UNSAVE, cur)
            if (discoverDetail.value?.id == id) discoverDetail.value = cur.copy(saved = saved)
        }
    }
    fun hideDiscover(d: DiscoverEntity) = viewModelScope.launch {
        a.db.discover().setHidden(d.id, true)
        com.dealhunter.app.engine.DiscoverEngine.learn(a, d.interest, -2)
        notePick(com.dealhunter.app.engine.Taste.Kind.HIDE, d)
        if (discoverDetail.value?.id == d.id) discoverDetail.value = null
        undoable.tryEmit("Hidden - Discover will show fewer like it" to {
            viewModelScope.launch { a.db.discover().setHidden(d.id, false); com.dealhunter.app.engine.DiscoverEngine.learn(a, d.interest, 2); notePick(com.dealhunter.app.engine.Taste.Kind.UNHIDE, d) }
        })
    }
    /** The alert that already watches these search words, if any. */
    fun watchingQuery(q: String, alerts: List<AlertEntity>): AlertEntity? = alerts.firstOrNull { it.query.trim().equals(q.trim(), ignoreCase = true) }
    /** The alert that already watches this pick (same search words), if any. */
    fun watchingAlert(d: DiscoverEntity, alerts: List<AlertEntity>): AlertEntity? = watchingQuery(com.dealhunter.app.engine.Discover.watchQuery(d.title), alerts)
    /** "Watching" tapped: show the Alerts tab. */
    fun openWatched() { discoverDetail.value = null; detail.value = null; goTab.tryEmit("alerts") }
    private val watchBusy = java.util.Collections.synchronizedSet(HashSet<String>())
    /** "Watch price": turn a pick into an alert (price cap 10% above today's price), then check it straight away. Never twice. */
    fun watchDiscover(d: DiscoverEntity) = notePick(com.dealhunter.app.engine.Taste.Kind.WATCH, d).let { watch(com.dealhunter.app.engine.Discover.watchQuery(d.title), maxPrice = kotlin.math.ceil(d.price * 1.10)) }
    /** "Watch price" on a search result's deal page. */
    fun watchListing(d: ListingEntity) = watch(com.dealhunter.app.engine.Discover.watchQuery(d.title), maxPrice = kotlin.math.ceil(d.landed * 1.10))
    /** "Watch this search": the search words and its price / condition / store filters become an alert. */
    fun watchSearch(text: String, f: com.dealhunter.app.engine.DealSearch.Filters) =
        watch(text, maxPrice = f.maxPrice, minPrice = f.minPrice, condition = if (f.condition == "REFURB" || f.condition == "USED" || f.condition == "NEW") f.condition else "ANY", stores = f.stores)

    /** One alert per search words: a second tap, a double tap or the same words from another screen only say where it is. */
    private fun watch(q0: String, maxPrice: Double?, minPrice: Double? = null, condition: String = "ANY", stores: Set<String> = emptySet()) = viewModelScope.launch {
        val s = a.settings.current()
        val q = q0.trim()
        if (q.length < 2) return@launch
        if (!watchBusy.add(q.lowercase())) return@launch     // a double tap while the first one is saving
        try {
            val existing = a.db.alerts().getAll().firstOrNull { it.query.trim().equals(q, ignoreCase = true) }
            if (existing != null) { message.tryEmit("Already watching \"${existing.name}\" - see the Alerts tab"); return@launch }
            val alert = AlertEntity(name = q.take(40), query = q, minPrice = minPrice, maxPrice = maxPrice, condition = condition,
                retailers = stores.joinToString(","), minScore = s.defaultThreshold)
            val id = a.db.alerts().upsert(alert)
            Scheduler.sync(a)
            runNow(id)
            message.tryEmit("Watching \"$q\"" + (maxPrice?.let { " up to ${"$%,.0f".format(it)}" } ?: "") + " - first check running, see the Alerts tab")
        } finally { watchBusy.remove(q.lowercase()) }
    }

    // ---------------- Discover search ----------------
    val search = com.dealhunter.app.engine.SearchEngine.state
    val searchFilters = MutableStateFlow(com.dealhunter.app.engine.DealSearch.Filters())
    val searchSort = MutableStateFlow(com.dealhunter.app.engine.DealSearch.Sort.BEST)
    private val searchPrefs get() = a.getSharedPreferences("search", android.content.Context.MODE_PRIVATE)
    val recentSearches = MutableStateFlow(searchPrefs.getString("recent", "").orEmpty().split('\n').filter { it.isNotBlank() })
    /** Runs a search; filters typed into the words ("under $300", "refurbished") become filter chips the user can change. */
    /** Newly saved API keys are tried straight away, so a typo shows now instead of as a silent gap in the next check. */
    fun checkKeys(store: String, values: Map<String, String>) {
        com.dealhunter.app.net.ApiKeys.forget(store)
        if (store != "ebay") return
        val id = values["app_id"].orEmpty(); val secret = values["cert_id"].orEmpty()
        if (id.isBlank() || secret.isBlank()) return
        viewModelScope.launch {
            try {
                com.dealhunter.app.net.EbayProvider(id, secret).verify()
                message.tryEmit("eBay accepted your keys")
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                message.tryEmit(if (com.dealhunter.app.net.ApiKeys.accepted.value["ebay"] == false) "eBay rejected those keys - check the App ID and Cert ID" else "Couldn't reach eBay to test the keys")
            }
        }
    }

    fun runSearch(text: String, force: Boolean = false) {
        val t = text.trim()
        if (t.isEmpty()) return
        val p = com.dealhunter.app.engine.DealSearch.parse(t)
        if (!force) note(com.dealhunter.app.engine.Taste.Kind.SEARCH, p.text.ifBlank { t })
        searchFilters.value = com.dealhunter.app.engine.DealSearch.Filters(minPrice = p.minPrice, maxPrice = p.maxPrice, condition = p.condition ?: "ANY")
        com.dealhunter.app.engine.SearchEngine.search(viewModelScope, a, t, force)
        val list = (listOf(t) + recentSearches.value.filterNot { it.equals(t, ignoreCase = true) }).take(8)
        recentSearches.value = list
        searchPrefs.edit().putString("recent", list.joinToString("\n")).apply()
    }
    fun clearSearch() = com.dealhunter.app.engine.SearchEngine.clear()
    fun forgetRecentSearches() { recentSearches.value = emptyList(); searchPrefs.edit().remove("recent").apply() }
    /** A result opens the same deal page as alert deals (live price, history, review check). */
    fun openHit(h: com.dealhunter.app.engine.DealSearch.Hit) { with(com.dealhunter.app.engine.SearchEngine) { val l = h.toListing(); detail.value = l; noteDeal(com.dealhunter.app.engine.Taste.Kind.DEAL_OPEN, l) } }
    /** "Delete my preferences": interests, keywords, styles, what was learned, and all Discover picks (saved and hidden too). */
    fun deleteDiscoverPrefs() = viewModelScope.launch {
        a.settings.update { it.withoutDiscoverPrefs() }
        com.dealhunter.app.engine.DiscoverEngine.forget(a)
        com.dealhunter.app.engine.TasteStore.clear(a); tasteProfile.value = null
        a.db.discover().deleteAll()
        discoverDetail.value = null
        Scheduler.sync(a)
        message.tryEmit("Your Discover preferences were deleted")
    }
    /** After editing interests: save, re-rank straight away and (re)schedule background refreshes. */
    fun finishDiscoverSetup() = viewModelScope.launch {
        a.settings.update { it.copy(discoverSetupDone = true) }
        Scheduler.sync(a)
        refreshDiscoverNow()
    }

    // ---------------- Storage ----------------
    val storage = MutableStateFlow<com.dealhunter.app.engine.DataManager.Usage?>(null)
    val storageRunning = com.dealhunter.app.engine.DataManager.running
    fun loadStorage() = viewModelScope.launch { storage.value = com.dealhunter.app.engine.DataManager.usage(a) }
    fun lastCleanup() = com.dealhunter.app.engine.DataManager.last(a)
    fun cleanUpNow() = viewModelScope.launch {
        val r = com.dealhunter.app.engine.DataManager.cleanup(a, vacuum = true)
        storage.value = com.dealhunter.app.engine.DataManager.usage(a)
        message.tryEmit(if (r.rows == 0 && r.bytes < 1024) "Already tidy - nothing to remove" else "Cleaned up: ${r.rows} rows, ${com.dealhunter.app.engine.StoragePolicy.size(r.bytes)} freed")
    }

    fun updateSettings(reschedule: Boolean = false, block: (AppSettings) -> AppSettings) = viewModelScope.launch {
        a.settings.update(block)
        if (reschedule) Scheduler.sync(a)
    }

    /** The alert card's "did you mean" fix: corrects the search (and the name when it was the search) and checks it again. */
    fun fixAlertQuery(alert: AlertEntity, query: String) = viewModelScope.launch {
        val cur = a.db.alerts().get(alert.id) ?: return@launch
        val rename = cur.name.trim().equals(cur.query.trim(), ignoreCase = true)
        a.db.alerts().upsert(cur.copy(query = query, name = if (rename) query else cur.name, hint = null))
        com.dealhunter.app.engine.StoreYield.forget(a, cur.id)       // the stores that came back empty for the typo get asked again
        com.dealhunter.app.engine.PaceStore.forget(a, cur.id)
        a.db.listings().retireAll(cur.id)
        message.tryEmit("Search changed to \"$query\" - checking it now")
        runNow(cur.id)
    }

    fun saveAlert(alert: AlertEntity) = viewModelScope.launch {
        // a new alert identical to an existing one (same words, price range, condition and stores) would only double the work and the pings
        if (alert.id == 0L) a.db.alerts().getAll().firstOrNull { o ->
            o.query.trim().equals(alert.query.trim(), true) && o.excludeTerms.trim().equals(alert.excludeTerms.trim(), true) &&
                o.minPrice == alert.minPrice && o.maxPrice == alert.maxPrice && o.condition == alert.condition && o.retailers == alert.retailers
        }?.let { dup -> message.tryEmit("You already have this alert (\"${dup.name}\")"); return@launch }
        // editing an alert's search: whatever the stores' empty answers to the old words taught the app no longer applies
        if (alert.id != 0L && a.db.alerts().get(alert.id)?.query?.trim()?.equals(alert.query.trim(), true) == false) com.dealhunter.app.engine.StoreYield.forget(a, alert.id)
        // an edited search or filter: its old results and its quiet streak no longer apply
        val before = if (alert.id != 0L) a.db.alerts().get(alert.id) else null
        if (before != null) {
            com.dealhunter.app.engine.PaceStore.forget(a, alert.id)
            if (!before.query.trim().equals(alert.query.trim(), true) || before.excludeTerms != alert.excludeTerms || before.minPrice != alert.minPrice ||
                before.maxPrice != alert.maxPrice || before.condition != alert.condition || before.retailers != alert.retailers) a.db.listings().retireAll(alert.id)
        }
        val id = a.db.alerts().upsert(alert).let { if (alert.id != 0L) alert.id else it }
        Scheduler.sync(a)
        if (alert.enabled) runNow(id)
    }

    fun deleteAlert(id: Long) = viewModelScope.launch {
        a.db.listings().deleteForAlert(id)
        a.db.prices().deleteForAlert(id); a.db.dismissals().deleteForAlert(id)
        a.db.alerts().delete(id)
        com.dealhunter.app.engine.PaceStore.forget(a, id)
        Scheduler.sync(a)
    }

    fun setAlertEnabled(id: Long, on: Boolean) = viewModelScope.launch {
        a.db.alerts().setEnabled(id, on)
        Scheduler.sync(a)
    }

    fun setThreshold(id: Long, v: Int) = viewModelScope.launch { a.db.alerts().setMinScore(id, v) }

    fun dismissDeal(id: Long) = viewModelScope.launch {
        a.db.listings().byId(id)?.let { l ->
            a.db.dismissListing(l)
            noteDeal(com.dealhunter.app.engine.Taste.Kind.DISMISS, l)
            undoable.tryEmit("Deal dismissed" to { viewModelScope.launch { a.db.dismissals().remove(l.alertId, l.itemKey); a.db.listings().undismiss(l.id) } })
        }
    }
    val dismissedCount = a.db.dismissals().observeCount()
    fun restoreDismissed() = viewModelScope.launch {
        a.db.dismissals().clear()
        a.db.listings().undismissAll()
    }

    /** A check asked for while one is running: it runs right after (a new alert would otherwise wait for the next background run). */
    private var pendingRun: Long? = null
    private var pendingAll = false
    fun runNow(onlyAlert: Long? = null) {
        if (checking.value) {
            if (onlyAlert == null) pendingAll = true else pendingRun = onlyAlert
            message.tryEmit(if (onlyAlert == null) "A check is already running - another one starts when it finishes" else "Checking your new alert as soon as the current check finishes")
            return
        }
        viewModelScope.launch {
            checking.value = true
            try {
                val r = a.checker.run(force = true, onlyAlert = onlyAlert)
                val msg = when {
                    r.alertsChecked == 0 -> "No enabled alerts to check"
                    r.errors.isNotEmpty() && r.listings == 0 -> "Checked, but: ${r.errors.first()}"
                    else -> "Checked ${r.alertsChecked} alert(s): ${r.listings} listings, ${r.notified} notification(s)"
                }
                message.tryEmit(msg)
                // purchases being watched (each at most every 6 hours) ride along
                runCatching { com.dealhunter.app.engine.PurchaseWatch.run(a) }
                // the storage watcher runs after manual checks too (cache trim; full clean-up once a day)
                runCatching { com.dealhunter.app.engine.DataManager.maybeRun(a) }
            } catch (e: Exception) {
                message.tryEmit("Check failed: ${e.message}")
            } finally {
                checking.value = false; refreshBlocked()
                val next = pendingRun; val all = pendingAll
                pendingRun = null; pendingAll = false
                if (all) runNow() else if (next != null) runNow(next)
            }
        }
    }

    // ---------------- Duplicate alerts ----------------
    private val dupPrefs get() = a.getSharedPreferences("duplicates", android.content.Context.MODE_PRIVATE)
    private val dupDismissed = MutableStateFlow(dupPrefs.getStringSet("dismissed", emptySet()).orEmpty())
    /** Alerts that watch the same words, minus suggestions the user put off with "Not now" (until those alerts change). */
    val duplicateGroups: StateFlow<List<com.dealhunter.app.engine.AlertDedupe.Group>> = combine(alerts, dupDismissed) { list, dismissed ->
        com.dealhunter.app.engine.AlertDedupe.groups(list.map { it.toDedupe() }).filter { it.signature !in dismissed }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    fun notNowDuplicates(g: com.dealhunter.app.engine.AlertDedupe.Group) {
        val set = dupDismissed.value + g.signature
        dupDismissed.value = set; dupPrefs.edit().putStringSet("dismissed", set).apply()
    }
    /** Merge [g] into [keep]: one alert, the found deals and price history of all of them. */
    fun mergeAlerts(g: com.dealhunter.app.engine.AlertDedupe.Group, keep: Long) = viewModelScope.launch {
        val names = alerts.value.filter { it.id in g.ids }
        a.db.mergeAlerts(keep, g.ids.filter { it != keep })
        Scheduler.sync(a)
        val kept = names.firstOrNull { it.id == keep }?.name ?: "the alert"
        message.tryEmit("Merged ${g.ids.size} alerts into \"$kept\" - deals and price history kept")
    }

    // ---------------- Purchases ("I bought this") ----------------
    val purchases: StateFlow<List<PurchaseEntity>> = a.db.purchases().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val purchaseOpen = MutableStateFlow<PurchaseEntity?>(null)
    fun purchaseFor(d: ListingEntity): Flow<PurchaseEntity?> = a.db.purchases().observeFor(d.itemKey, d.url)
    fun showPurchase(id: Long) = viewModelScope.launch { a.db.purchases().byId(id)?.let { detail.value = null; purchaseOpen.value = it; goTab.tryEmit("alerts") } }
    /** "I bought this" on a deal page. [daysAgo] lets a purchase made earlier still use the rest of its window. */
    fun bought(d: ListingEntity, paid: Double, daysAgo: Int, windowDays: Int, pauseAlert: Boolean) = viewModelScope.launch {
        val now = System.currentTimeMillis()
        val p = com.dealhunter.app.engine.PurchaseWatch.newPurchase(d.alertId, d.itemKey, d.retailerId, d.retailerName, d.title, d.url, d.imageUrl,
            paid, now - daysAgo * 86_400_000L, windowDays, now)
        // today's price is already known from the deal; a purchase made days ago is checked straight away
        val id = a.db.purchases().upsert(if (daysAgo > 0) p.copy(lastCheckedAt = 0, lastPrice = d.price, lowest = minOf(paid, d.price)) else p)
        if (pauseAlert && d.alertId > 0) a.db.alerts().setEnabled(d.alertId, false)
        Scheduler.sync(a)
        val left = com.dealhunter.app.engine.PriceProtection.daysLeft(p.boughtAt, p.windowDays, now)
        message.tryEmit(if (left > 0) "Watching for a price drop for $left more day${if (left == 1) "" else "s"} - see Alerts > Bought" else "That window has already closed - saved under Alerts > Bought")
        if (daysAgo > 0 && left > 0) com.dealhunter.app.engine.PurchaseWatch.run(a, onlyId = id)
    }
    fun updatePurchase(p: PurchaseEntity) = viewModelScope.launch { a.db.purchases().upsert(p); if (purchaseOpen.value?.id == p.id) purchaseOpen.value = p; Scheduler.sync(a) }
    fun claimPurchase(p: PurchaseEntity) = updatePurchase(p.copy(status = "claimed"))
    fun deletePurchase(p: PurchaseEntity) = viewModelScope.launch {
        android.util.Log.i("Purchases", "removed by the user: #${p.id} ${p.status}")
        a.db.purchases().delete(p.id); purchaseOpen.value = null; Scheduler.sync(a)
        undoable.tryEmit("Purchase removed" to { viewModelScope.launch { a.db.purchases().upsert(p); Scheduler.sync(a) } })
    }
    val purchaseChecking = MutableStateFlow(false)
    fun checkPurchase(p: PurchaseEntity) = viewModelScope.launch {
        purchaseChecking.value = true
        try {
            com.dealhunter.app.engine.PurchaseWatch.run(a, force = true, onlyId = p.id, notify = false)
            // the sheet shows the result itself (a message would be drawn underneath it)
            a.db.purchases().byId(p.id)?.let { purchaseOpen.value = it }
        } finally { purchaseChecking.value = false }
    }

    // ---------------- Same product at other stores ----------------
    /** The same product elsewhere, from deals the alerts found and the current search's results (no extra page loads). */
    fun otherStores(d: ListingEntity): com.dealhunter.app.engine.OtherStores.Result {
        fun ListingEntity.offer() = com.dealhunter.app.engine.OtherStores.Offer(id, retailerId, retailerName, title, price, landed, condition, inStock, credibility, url, lastSeen, retailerId == "feeds")
        val fresh = System.currentTimeMillis() - 3L * 86_400_000
        val pool = deals.value.filter { it.lastSeen >= fresh } +
            (search.value?.hits.orEmpty().map { with(com.dealhunter.app.engine.SearchEngine) { it.toListing() } })
        return com.dealhunter.app.engine.OtherStores.find(d.offer(), pool.distinctBy { it.retailerId + "|" + it.url }.map { it.offer() })
    }
    /** Opens another store's offer: a stored deal, or a search result. */
    fun openOffer(o: com.dealhunter.app.engine.OtherStores.Offer) = openByRef(o.ref)
    private fun openByRef(ref: Long) {
        val l = deals.value.firstOrNull { it.id == ref }
            ?: search.value?.hits?.map { with(com.dealhunter.app.engine.SearchEngine) { it.toListing() } }?.firstOrNull { it.id == ref }
        if (l != null) { focusId.value = l.id; detail.value = l }
    }

    // ---------------- Price chart dots ----------------
    /** What the same product (and similar ones) costs at other retailers right now: the dots on the price-history chart. */
    fun chartDots(d: ListingEntity): List<com.dealhunter.app.engine.ChartDots.Dot> {
        fun ListingEntity.item() = com.dealhunter.app.engine.ChartDots.Item(id, retailerId, retailerName, title, landed, score, credibility, condition, inStock, url, lastSeen, retailerId == "feeds")
        val fresh = System.currentTimeMillis() - 3L * 86_400_000
        val pool = deals.value.filter { it.lastSeen >= fresh && !it.dismissed } +
            (search.value?.hits.orEmpty().map { with(com.dealhunter.app.engine.SearchEngine) { it.toListing() } })
        return com.dealhunter.app.engine.ChartDots.find(d.item(), pool.distinctBy { it.retailerId + "|" + it.url }.map { it.item() })
    }
    fun openChartItem(i: com.dealhunter.app.engine.ChartDots.Item) = openByRef(i.ref)

    fun saveSite(site: CustomSiteEntity) = viewModelScope.launch { a.db.sites().upsert(site) }
    fun deleteSite(id: Long) = viewModelScope.launch { a.db.sites().delete(id) }
    fun setSiteEnabled(id: Long, on: Boolean) = viewModelScope.launch { a.db.sites().setEnabled(id, on) }

    suspend fun testSite(site: CustomSiteEntity, query: String): Pair<List<com.dealhunter.app.net.RawListing>, String?> = try {
        val st = a.settings.current()
        val res = Providers.forSite(site, st).provider!!.search(SearchQuery(query))
        res to null
    } catch (e: com.dealhunter.app.net.SiteUnreadableException) {
        emptyList<com.dealhunter.app.net.RawListing>() to "This store's site refuses to show results to the app (there is no check to complete). Set up the free Google lookup in Stores to cover it."
    } catch (e: com.dealhunter.app.net.BotBlockException) {
        emptyList<com.dealhunter.app.net.RawListing>() to "This site showed a bot check / captcha. Open it with \"Verify in browser\" in Settings > Stores, complete the check yourself, then test again."
    } catch (e: Exception) { emptyList<com.dealhunter.app.net.RawListing>() to "Couldn't load it: ${e.message}" }

    val testResults = MutableStateFlow<List<com.dealhunter.app.engine.TestResult>?>(null)
    val testRunning = MutableStateFlow(false)
    fun runSelfTest() {
        if (testRunning.value) return
        viewModelScope.launch {
            testRunning.value = true
            testResults.value = com.dealhunter.app.engine.SelfTest.run(a)
            testRunning.value = false
        }
    }

    fun runBackgroundJobNow() = viewModelScope.launch {
        Scheduler.runOnce(a, a.settings.current())
        message.tryEmit("Background job queued - runs when battery/network constraints are met")
    }

    fun runLab(query: String) { viewModelScope.launch { if (query == "probe") com.dealhunter.app.engine.Lab.probe(a) else com.dealhunter.app.engine.Lab.run(a, query) } }

    /** Writes alerts, own sites, saved picks, purchases and preferences (never store keys) to the file the user chose. */
    fun exportData(uri: android.net.Uri) = viewModelScope.launch {
        val ok = runCatching {
            val text = com.dealhunter.app.engine.BackupStore.export(a.db, a.settings.current())
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { a.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }
        }.isSuccess
        message.tryEmit(if (ok) "Exported. Store keys and sign-ins are not in the file." else "Could not write that file")
    }

    fun importData(uri: android.net.Uri) = viewModelScope.launch {
        val data = runCatching {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                a.contentResolver.openInputStream(uri)!!.use { stream ->
                    val max = com.dealhunter.app.engine.Backup.MAX_CHARS
                    val buf = CharArray(max + 1); var n = 0
                    val reader = stream.reader()
                    while (n <= max) { val r = reader.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                    com.dealhunter.app.engine.Backup.decode(String(buf, 0, n))
                }
            }
        }.getOrNull()
        if (data == null) { message.tryEmit("That is not a Price Ping export"); return@launch }
        val added = runCatching { com.dealhunter.app.engine.BackupStore.import(a.db, a.settings, data) }.getOrNull()
        if (added == null) { message.tryEmit("Could not import that file"); return@launch }
        Scheduler.sync(a)
        message.tryEmit(added.text())
        if (added.alerts > 0) runNow()
    }

    /** Forgets the cookies stores have set in the app (this also signs out of Amazon here). */
    fun clearStoreCookies() = viewModelScope.launch {
        android.webkit.CookieManager.getInstance().removeAllCookies(null)
        android.webkit.CookieManager.getInstance().flush()
        a.settings.update { it.copy(amazonReviews = false) }
        message.tryEmit("Store cookies cleared")
    }

    fun clearHistory() = viewModelScope.launch {
        a.db.prices().deleteAll(); a.db.listings().deleteAll(); a.db.dismissals().clear()
        com.dealhunter.app.engine.Announced.at(a.filesDir).clear()
        com.dealhunter.app.engine.HealthStore.clear(a)
        com.dealhunter.app.engine.PaceStore.clear(a)
        com.dealhunter.app.engine.WorkLog.clear(a)
        com.dealhunter.app.net.PriceTruth.clear(a)
        com.dealhunter.app.net.PriceStats.clear(a)
        com.dealhunter.app.net.StockMemory.clear(a)
        com.dealhunter.app.net.RenderMemory.clear()
        com.dealhunter.app.net.BrowserFirst.clear()
        message.tryEmit("History and deals cleared")
    }

    // ---------------- Review check ----------------
    val reviewChecks: StateFlow<List<ReviewEntity>> = a.db.reviews().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** The report shown full-screen. */
    val reviewOpen = MutableStateFlow<ReviewEntity?>(null)
    val reviewBusy = MutableStateFlow(false)
    val reviewError = MutableStateFlow<String?>(null)
    /** A link shared to the app (Share -> Price Ping) or handed over from a deal page, for the Reviews tab to pick up. */
    val reviewIncoming = MutableStateFlow<Pair<String, Boolean>?>(null)   // text, paste mode
    /** The tab the user tapped while already on it (Discover: back to the top of the feed, or out of search). */
    val tabReselect = MutableSharedFlow<String>(extraBufferCapacity = 2)
    /** Tab requests from overlays (which live outside the navigation graph). */
    val goTab = MutableSharedFlow<String>(extraBufferCapacity = 2)

    fun openReview(e: ReviewEntity) { reviewOpen.value = e }
    fun closeReview() { reviewOpen.value = null }
    /** The page whose reviews describe this deal: the store's product page; for a community post, the product page the post links to. */
    fun reviewUrl(d: ListingEntity): String? = if (d.retailerId == "feeds") d.productUrl else d.url
    fun reviewFor(d: ListingEntity): Flow<ReviewEntity?> = a.db.reviews().observeFor(com.dealhunter.app.engine.ReviewEngine.keyOf(reviewUrl(d) ?: d.url), d.itemKey)
    fun amazonSignedInNow(): Boolean = com.dealhunter.app.net.AmazonAccount.signedIn()
    /** From a review card: sign in to Amazon (the deal page closes; the sign-in page opens over the current tab). */
    fun askAmazonSignIn() { detail.value = null; discoverDetail.value = null; goTab.tryEmit("amazon/signin") }
    val reviewRunning = com.dealhunter.app.engine.ReviewEngine.running

    /** Shared text (a link, usually) arrives: show it on the Reviews tab and check it. */
    fun incomingShare(text: String) {
        reviewIncoming.value = text to (com.dealhunter.app.net.ReviewPages.cleanUrl(text) == null && text.length > 200)
        goTab.tryEmit("reviews")
    }
    /** From a deal page whose store can't be read automatically: open the Reviews tab in paste mode with the link filled in. */
    fun pasteReviewsFor(url: String) {
        reviewIncoming.value = url to true
        detail.value = null
        goTab.tryEmit("reviews")
    }

    fun checkLink(text: String, force: Boolean = false) {
        if (reviewBusy.value) return
        viewModelScope.launch {
            reviewBusy.value = true; reviewError.value = null
            val s = a.settings.current()
            val o = com.dealhunter.app.engine.ReviewEngine.check(a.db, a.settings, text, origin = "link", allowBrowser = s.allowBrowserFallback, force = force)
            reviewBusy.value = false
            o.entity?.let { note(com.dealhunter.app.engine.Taste.Kind.REVIEW, it.title, store = it.store) }
            if (o.entity != null) reviewOpen.value = o.entity else reviewError.value = o.error
        }
    }
    fun checkPasted(text: String, url: String?) {
        if (reviewBusy.value) return
        viewModelScope.launch {
            reviewBusy.value = true; reviewError.value = null
            val o = com.dealhunter.app.engine.ReviewEngine.checkPasted(a.db, text, url?.takeIf { it.isNotBlank() })
            reviewBusy.value = false
            if (o.entity != null) reviewOpen.value = o.entity else reviewError.value = o.error
        }
    }
    /** The deal page's review check (reads the same product page download as the live price). */
    suspend fun dealReview(d: ListingEntity, force: Boolean): com.dealhunter.app.engine.ReviewEngine.Outcome {
        val s = a.settings.current()
        val url = reviewUrl(d) ?: return com.dealhunter.app.engine.ReviewEngine.Outcome(null, null, "This post doesn't link to a store's product page")
        return com.dealhunter.app.engine.ReviewEngine.check(a.db, a.settings, url, d.itemKey, d.title, if (d.alertId < 0) "search" else "deal", allowBrowser = s.allowBrowserFallback, force = force)
    }
    fun recheckReview(e: ReviewEntity) = viewModelScope.launch {
        if (!e.url.startsWith("http")) return@launch
        reviewBusy.value = true
        val o = com.dealhunter.app.engine.ReviewEngine.check(a.db, a.settings, e.url, e.itemKey, e.title, e.origin, allowBrowser = a.settings.current().allowBrowserFallback, force = true)
        reviewBusy.value = false
        if (o.entity != null) { reviewOpen.value = o.entity; message.tryEmit("Reviews checked again") } else message.tryEmit(o.error ?: "Couldn't check again")
    }
    fun deleteReview(e: ReviewEntity) = viewModelScope.launch {
        a.db.reviews().delete(e.id)
        if (reviewOpen.value?.id == e.id) reviewOpen.value = null
        // deals keep no review effect once the report is gone
        a.db.listings().byKeyOrUrl(e.itemKey ?: "\u0000", e.url).forEach { l ->
            val base = com.dealhunter.app.engine.ReviewScore.baseOf(l.breakdown, l.score)
            val (sc, bd) = com.dealhunter.app.engine.ReviewScore.apply(base, l.breakdown, null, "?", 0, 0)
            a.db.listings().setScore(l.id, sc, bd)
        }
        undoable.tryEmit("Review check deleted" to { viewModelScope.launch { a.db.reviews().upsert(e); com.dealhunter.app.engine.ReviewEngine.applyToDeals(a.db, a.settings, e) } })
    }
    /** After the Amazon sign-in page: remember the choice only when a session really exists. */
    fun amazonSignedIn() = viewModelScope.launch {
        android.webkit.CookieManager.getInstance().flush()
        val ok = com.dealhunter.app.net.AmazonAccount.signedIn()
        a.settings.update { it.copy(amazonReviews = ok) }
        message.tryEmit(if (ok) "Signed in to Amazon - full Amazon reviews will be read when you check a product" else "Not signed in to Amazon - nothing changed")
    }
    fun amazonSignOut() = viewModelScope.launch {
        com.dealhunter.app.net.AmazonAccount.signOut()
        a.settings.update { it.copy(amazonReviews = false) }
        message.tryEmit("Signed out of Amazon in Price Ping")
    }
    /** "Clear all" on the Reviews tab: one message, deal scores back to ignoring reviews. */
    fun clearReviews() = viewModelScope.launch {
        val all = a.db.reviews().since(0)
        a.db.reviews().deleteAll()
        com.dealhunter.app.engine.ReviewMemory.clear(a)
        reviewOpen.value = null
        all.forEach { e ->
            a.db.listings().byKeyOrUrl(e.itemKey ?: "\u0000", e.url).forEach { l ->
                val (sc, bd) = com.dealhunter.app.engine.ReviewScore.apply(com.dealhunter.app.engine.ReviewScore.baseOf(l.breakdown, l.score), l.breakdown, null, "?", 0, 0)
                a.db.listings().setScore(l.id, sc, bd)
            }
        }
        message.tryEmit("Cleared ${all.size} review check${if (all.size == 1) "" else "s"}")
    }
    fun setReviewWeight(w: Int) = viewModelScope.launch {
        a.settings.update { it.copy(reviewWeight = w) }
        com.dealhunter.app.engine.ReviewEngine.reapplyAll(a.db, a.settings)
    }

    fun retailersReady(s: AppSettings): List<String> =
        Catalog.all.filter { it.id !in s.disabledRetailers && Providers.forRetailer(it, s) != null }.map { it.id }
}
