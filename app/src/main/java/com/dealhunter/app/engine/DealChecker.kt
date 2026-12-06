package com.dealhunter.app.engine

import android.content.Context
import com.dealhunter.app.data.*
import com.dealhunter.app.net.*
import com.dealhunter.app.work.Notifier
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class RunSummary(val alertsChecked: Int, val listings: Int, val notified: Int, val errors: List<String>)

/** One pass over all (due) alerts: fetch -> filter -> score -> persist -> notify. */
class DealChecker(
    private val ctx: Context,
    private val db: AppDb,
    private val settings: SettingsRepo,
    /** Test hook: supply fake sources instead of the real stores. */
    private val sourcesOverride: ((AppSettings, List<CustomSiteEntity>) -> List<Source>)? = null,
    private val postNotifications: Boolean = true,
    /** Read each deal's store page before it may be announced. On with notifications; the dev lab turns it on without posting any. */
    private val verifyPrices: Boolean = postNotifications,
    /** Lab hook: sees every store's raw result (before filtering). */
    private val onRaw: ((Source, List<RawListing>, String?) -> Unit)? = null,
    /** What has already been announced. Runs that post nothing (tests, the lab) keep their own, in memory. */
    private val announcedOverride: Announced? = if (postNotifications) null else Announced(),
) {
    suspend fun run(force: Boolean = false, onlyAlert: Long? = null): RunSummary = withContext(Dispatchers.IO) {
        val s = settings.current()
        val now = System.currentTimeMillis()
        val sites = db.sites().getAll().filter { it.enabled }
        // review reports (deal pages opened, links checked, background checks) adjust scores per the user's setting
        val revs = db.reviews().since(now - 30L * 86_400_000)
        val revByKey = revs.filter { it.itemKey != null }.associateBy { it.itemKey!! }
        val revByUrl = revs.associateBy { it.url }
        val autoCands = ArrayList<Pair<Int, Triple<String, String, String>>>()
        val all = db.alerts().getAll().filter { it.enabled }
        // Heads-up for big yearly sales (Black Friday...) that are a few days away and match something being watched. No network.
        if (postNotifications && s.saleHeadsUp) SaleHeadsUp.pingCalendar(ctx, all, java.time.LocalDate.now(), now)
        val today = java.time.LocalDate.now()
        var slowed = 0
        val due = all.filter {
            when {
                onlyAlert != null -> it.id == onlyAlert
                force -> true
                else -> {
                    val age = now - it.lastCheckedAt
                    // an alert that has been quiet for a while waits longer, except while a big sale that covers it is running
                    val saleOn = s.adaptiveChecks && SaleCalendar.upcoming(today, 1).any { e -> SaleCalendar.relevant(e, it.query) }
                    val wait = if (s.adaptiveChecks) Pacing.dueAfterMin(s.intervalMin, PaceStore.quiet(ctx, it.id), saleOn) else s.intervalMin
                    (age >= wait * 60_000L * 0.8).also { isDue -> if (!isDue && age >= s.intervalMin * 60_000L * 0.8) slowed++ }
                }
            }
        }
        if (slowed > 0) WorkLog.add(ctx, skipped = slowed)
        if (due.isEmpty()) return@withContext RunSummary(0, 0, 0, emptyList())

        val sources = sourcesOverride?.invoke(s, sites) ?: buildSources(s, sites)
        val gate = Semaphore(3)
        var budget = s.maxNotifsPerRun
        var listingsTotal = 0; var notified = 0
        val pagesRead = HashMap<String, Int>()          // product pages read per store in this whole run
        // announced once, by any alert or Discover: only a lower price is news again
        val announced = announcedOverride ?: announcedFor(ctx, db)
        val canShow = !postNotifications || Notifier.canPost(ctx)
        val errors = mutableListOf<String>()

        for (alert in due) {
            val picked = if (alert.retailerIds.isEmpty()) sources else sources.filter { it.id in alert.retailerIds }
            // Specialist stores are only asked about products they sell (unless the user picked them for this alert by hand).
            val auto = alert.retailerIds.isEmpty() && sourcesOverride == null && !force && onlyAlert == null
            val askable = if (alert.retailerIds.isEmpty()) picked.filter { QueryCategory.worthAsking(it.cats, alert.query) } else picked
            // stores that keep coming back empty sit some checks out - but never all of them (a mistyped search makes every store look useless)
            val chosen = askable.filter { !auto || !StoreYield.shouldSkip(ctx, alert.id, it.id) }.ifEmpty { askable }
            if (chosen.isEmpty()) {
                db.alerts().markChecked(alert.id, now, "No configured retailers selected")
                continue
            }
            // Ask each store for up to 40 results (pages usually show 24-60); the best [resultsPerAlert] overall are kept.
            val usual = db.prices().history(alert.id, "__market__", now - 21L * 86_400_000).takeIf { it.size >= 2 }?.let { Comparables.median(it) }
            val q = SearchQuery(alert.query, alert.minPrice, alert.maxPrice, alert.condition, limit = 40, marketHint = usual)
            val results = coroutineScope {
                chosen.map { src ->
                    async { gate.withPermit { src to fetchSource(src, q, s, fresh = force, useCache = sourcesOverride == null) } }
                }.awaitAll()
            }
            results.forEach { (src, r) -> onRaw?.invoke(src, r.first, r.second) }
            // Sale announcements the feeds carried ("starts 12/3") that match this alert: tell the user before they begin.
            if (chosen.any { it.id == "feeds" }) {
                val soon = FeedCache.upcomingSnapshot()
                SaleHeadsUp.saveUpcoming(ctx, soon, now)
                if (postNotifications && s.saleHeadsUp) SaleHeadsUp.pingPosts(ctx, alert, soon, now)
            }
            val alertErrors = results.mapNotNull { (src, r) -> r.second?.let { "${src.name}: $it" } }
            errors += alertErrors
            // a half-loaded result ("partial results") still counts as an answer
            val anyOk = results.any { it.second.second == null || it.second.first.isNotEmpty() }
            // Stores that failed, were paused or only partly loaded must not have their deals cleared by this check. Best Buy also
            // answers with an empty page when asked too often.
            val unreliable = results.filter { (src, r) -> r.second != null || (src.id == "bestbuy" && r.first.isEmpty()) }.map { it.first.id }

            // validate -> identity/dismissals -> peers -> credibility -> score (all in the pure Pipeline)
            val since = now - 120L * 86_400_000
            val marketKey = "__market__"
            val histCache = HashMap<String, List<Double>>()
            // A card price that was checked against its store page and found different keeps the page's price while the card shows the same
            // number, so the same wrong card never fires the same wrong alert twice.
            val truth = PriceTruth.load(ctx)
            // and what a store page said about stock counts over a search card that says nothing about it
            val stock = StockMemory.load(ctx)
            var cands = results.flatMap { (src, r) -> r.first.map { Candidate(src.id, src.name, src.reliability, it, src.membership) } }.map { c ->
                val key = ItemKey.canonical(c.sourceId, c.raw)
                val p = PriceVerify.remembered(c.raw.price, truth[key], now)
                val raw = c.raw.copy(inStock = Stock.apply(c.raw.inStock, stock[key], now))
                c.copy(raw = if (p == null) raw else raw.copy(price = p, priceMax = null, badges = raw.badges + "price-corrected"))
            }
            cands.map { ItemKey.canonical(it.sourceId, it.raw) }.toSet().forEach { histCache[it] = db.prices().history(alert.id, it, since) }
            // a new alert starts with what other alerts have already recorded about the same listings
            histCache.filterValues { it.size < 3 }.keys.chunked(400).forEach { keys ->
                db.prices().pointsForKeys(keys, since).groupBy { it.itemKey }.forEach { (k, pts) ->
                    if (pts.size > (histCache[k]?.size ?: 0)) histCache[k] = pts.distinctBy { it.ts to it.price }.map { it.price }
                }
            }
            val dismissedKeys = db.dismissals().keys(alert.id).toSet(); val dismissedFps = db.dismissals().fingerprints(alert.id).toSet()
            val marketHist = db.prices().history(alert.id, marketKey, since)
            fun evaluateNow() = Pipeline.evaluate(
                cands,
                PipelineInput(
                    query = alert.query, excludeTerms = alert.excludeTerms, minPrice = alert.minPrice, maxPrice = alert.maxPrice,
                    condition = alert.condition, sensitivity = alert.sensitivity,
                    weights = ScoreWeights(s.wMarket, s.wHistory, s.wEase, s.wMomentum),
                    dismissedKeys = dismissedKeys, dismissedFingerprints = dismissedFps,
                    history = { histCache[it] ?: emptyList() },
                    marketHistory = marketHist, usualPrice = usual,
                ),
            )
            var result = evaluateNow()

            // What each deal needs before it may speak: review-adjusted score, real evidence of a discount, no repeat, not already announced.
            class Decision(val prev: ListingEntity?, val score: Int, val breakdown: String, val rv: ReviewEntity?, val reasons: List<String>, val worthy: Boolean)
            val verdicts = HashMap<String, PriceVerify.Outcome>()
            val unread = HashSet<String>()   // pages left for the next check: not announced until then
            suspend fun decide(e: Evaluated): Decision {
                val prev = db.listings().find(alert.id, e.key) ?: db.listings().findByFingerprint(alert.id, e.fingerprint)
                val rv = revByKey[e.key] ?: revByUrl[ReviewEngine.keyOf(e.raw.url)]
                val atTarget = TargetPrice.met(e.landed, alert.targetPrice)
                // the user's own price needs no score and no further evidence; everything else about it still has to hold
                val reasons = listOfNotNull(alert.targetPrice?.takeIf { atTarget }?.let { TargetPrice.reason(it) }) +
                    AlertGate.evidence(e, histCache[e.key].orEmpty(), alert.sensitivity)
                val notes = listOfNotNull(
                    verdicts[e.key]?.note?.let { "i:$it" },
                    reasons.takeIf { it.isNotEmpty() }?.let { "i:Worth a ping: " + it.joinToString("; ") },
                    PriceInsight.shortHistory(histCache[e.key]?.size ?: 0)?.let { "i:$it" },
                )
                val (score, breakdown) = ReviewScore.apply(e.finalScore, e.encode(notes), rv?.trust, rv?.grade ?: "?", rv?.confidence ?: 0, s.reviewWeight)
                val worthy = (atTarget || score >= alert.minScore && reasons.isNotEmpty()) && e.notifiable && prev?.dismissed != true &&
                    !ReviewScore.blocksNotification(rv?.trust, rv?.confidence ?: 0, s.reviewWeight) &&
                    announced.allows(e.raw.title, e.landed, listOf(e.key, e.fingerprint), now)
                return Decision(prev, score, breakdown, rv, reasons, worthy)
            }

            // Before announcing a deal, read its store page: a card price that disagrees (the lowest seller, an ended promo) is replaced by the
            // page's and the alert is judged again on the real price. At most 3 pages per pass, two passes.
            if (verifyPrices && sourcesOverride == null) {
                for (pass in 0..1) {
                    val need = result.evaluated.sortedByDescending { it.finalScore }.filter {
                        it.key !in verdicts && it.cand.sourceId != "feeds" && it.notifiable &&
                            (it.finalScore >= alert.minScore - 20 || TargetPrice.met(it.landed, alert.targetPrice)) && decide(it).worthy
                    }.take(3)
                    if (need.isEmpty()) break
                    var changed = false
                    for (e in need) {
                        // the page agreed with this very price a few hours ago: no need to ask again
                        if (PriceVerify.recentlyConfirmed(e.raw.price, truth[e.key], now) && !Stock.due(StockMemory.get(ctx, e.key), now)) {
                            verdicts[e.key] = PriceVerify.judge(e.raw.price, e.raw.price)
                            continue
                        }
                        // some stores show a bot check after a few page reads: leave the rest of their deals unconfirmed (and labelled so)
                        if ((pagesRead[e.cand.sourceId] ?: 0) >= PriceVerify.pagesPerCheck(e.cand.sourceId)) {
                            verdicts[e.key] = PriceVerify.judge(e.raw.price, null)
                            unread += e.key
                            continue
                        }
                        pagesRead[e.cand.sourceId] = (pagesRead[e.cand.sourceId] ?: 0) + 1
                        val snap = runCatching { LiveProduct.fetch(e.raw.url, s.allowBrowserFallback, force = false, background = true).snap }.getOrNull()
                        val page = snap?.priceFor(e.raw.condition)
                        // sold out on its page: judged again as sold out, so it is never announced
                        Stock.fromPage(snap, e.raw.condition)?.let { there ->
                            StockMemory.put(ctx, e.key, there)
                            if (!there && e.raw.inStock) {
                                cands = cands.map { c -> if (ItemKey.canonical(c.sourceId, c.raw) == e.key) c.copy(raw = c.raw.copy(inStock = false)) else c }
                                changed = true
                            }
                        }
                        val o = PriceVerify.judge(e.raw.price, page)
                        verdicts[e.key] = o
                        PriceStats.record(ctx, e.cand.sourceId, o.kind)
                        android.util.Log.i("DealChecker", "verify ${e.cand.sourceId} ${e.key}: card %.2f page %s -> ${o.kind}".format(e.raw.price, page?.let { "%.2f".format(it) } ?: "-"))
                        if (o.kind == PriceVerify.Kind.CONFIRMED) PriceTruth.put(ctx, e.key, PriceVerify.Truth(e.raw.price, e.raw.price, now))
                        if (o.kind == PriceVerify.Kind.CORRECTED) {
                            PriceTruth.put(ctx, e.key, PriceVerify.Truth(e.raw.price, o.price, now))
                            cands = cands.map { c -> if (ItemKey.canonical(c.sourceId, c.raw) == e.key) c.copy(raw = c.raw.copy(price = o.price, priceMax = null, badges = c.raw.badges + "price-corrected")) else c }
                            changed = true
                        }
                    }
                    if (!changed) break
                    result = evaluateNow()
                }
            }
            val ranked = result.evaluated.sortedByDescending { it.finalScore }
            val keep = s.resultsPerAlert.coerceIn(10, 100)
            // a listing at the target price is kept even when its score alone would not make the list
            val evals = ranked.take(keep) + ranked.drop(keep).filter { TargetPrice.met(it.landed, alert.targetPrice) }.take(10)
            android.util.Log.i("DealChecker", "alert ${alert.id}: " + results.joinToString { (src, r) -> "${src.id}=${r.first.size}" } + " raw; ${evals.size} kept; dropped ${result.dropped}")
            listingsTotal += evals.size
            // (what a store yields says nothing about the store when the search itself looks mistyped)
            if (auto && result.hint == null) results.forEach { (src, r) -> if (r.second == null) StoreYield.record(ctx, alert.id, src.id, evals.any { it.cand.sourceId == src.id }) }

            // persist price points (dedup unchanged readings < 12h apart to keep the DB tiny)
            suspend fun point(key: String, price: Double) {
                val last = db.prices().last(alert.id, key)
                if (last == null || last.price != price || now - last.ts > 12 * 3_600_000L)
                    db.prices().insert(PricePoint(alertId = alert.id, itemKey = key, price = price, ts = now))
            }
            result.marketMedian?.let { point(marketKey, it) } // stored in new-equivalent terms
            evals.forEach { point(it.key, it.landed) }

            val notifyList = mutableListOf<ListingEntity>()
            for (e in evals) {
                val d = decide(e)
                val prev = d.prev; val rv = d.rv; val score = d.score
                var lastNotified = prev?.lastNotifiedPrice
                var lastNotifiedAt = prev?.lastNotifiedAt ?: 0L
                if (rv == null && e.raw.inStock && score >= alert.minScore - 10 && prev?.dismissed != true) autoCands += score to Triple(e.raw.url, e.key, e.raw.title)
                // a store whose cards often disagree with its pages is only announced once its price was confirmed
                val unproven = PriceStats.needsProof(ctx, e.cand.sourceId) && verdicts[e.key]?.kind != PriceVerify.Kind.CONFIRMED && verifyPrices && sourcesOverride == null
                // nothing is announced before its page had a chance to say it is sold out
                val looked = !verifyPrices || sourcesOverride != null || e.cand.sourceId == "feeds" || (e.key in verdicts && e.key !in unread)
                val shouldNotify = d.worthy && !unproven && looked && canShow && notifyList.size < minOf(budget, 3) &&
                    announced.claim(e.raw.title, e.landed, listOf(e.key, e.fingerprint), now)
                if (shouldNotify) { lastNotified = e.landed; lastNotifiedAt = now }
                if (prev != null && prev.itemKey != e.key) db.listings().deleteKey(alert.id, prev.itemKey)   // key was upgraded to the stable form
                val entity = ListingEntity(
                    id = prev?.takeIf { it.itemKey == e.key }?.id ?: 0, alertId = alert.id, itemKey = e.key,
                    retailerId = e.cand.sourceId, retailerName = e.cand.sourceName, title = e.raw.title,
                    price = e.raw.price, shipping = e.raw.shipping, listPrice = e.raw.listPrice,
                    inStock = e.raw.inStock, condition = e.raw.condition, url = e.raw.url, imageUrl = e.raw.imageUrl ?: prev?.imageUrl,
                    score = score, breakdown = d.breakdown,
                    firstSeen = prev?.firstSeen ?: now, lastSeen = now,
                    lastNotifiedPrice = lastNotified, dismissed = prev?.dismissed ?: false, active = true,
                    credibility = e.trust.score, priceMax = e.raw.priceMax, lastNotifiedAt = lastNotifiedAt, fingerprint = e.fingerprint,
                    productUrl = e.raw.productUrl,
                )
                val id = db.listings().upsert(entity)
                if (shouldNotify) notifyList += entity.copy(id = if (entity.id != 0L) entity.id else id)
            }
            // deals of a store that did not answer properly are kept for up to a day
            if (anyOk) db.listings().deactivateUnseen(alert.id, now, unreliable, now - 86_400_000L)
            if (anyOk && sourcesOverride == null) PaceStore.record(ctx, alert.id, Pacing.signature(evals.map { it.key to it.landed }), notifyList.isNotEmpty(), countsAsQuiet = !force)

            if (notifyList.isNotEmpty()) {
                budget -= notifyList.size
                notified += notifyList.size
                if (postNotifications) Notifier.notifyDeals(ctx, alert, notifyList)
            }
            db.alerts().markChecked(alert.id, now, StoreHealth.cardError(results.mapNotNull { (src, r) -> r.second?.let { src.name to it } }, results.size))
            // a likely typo is only worth showing when nothing (or one thing) matched; a working search clears it
            if (anyOk) db.alerts().setHint(alert.id, result.hint.takeIf { evals.size <= 1 })
        }

        // Stock for the cards you have not opened: a few store pages per check, never-read and best-scoring first, so a sold-out deal
        // already says so (and ranks last) when you look.
        if (verifyPrices && sourcesOverride == null) runCatching {
            val ids = due.map { it.id }.toSet()
            val rows = db.listings().all().filter { it.alertId in ids && it.active && !it.dismissed && it.inStock && it.retailerId != "feeds" && it.url.startsWith("http") }
            val byKey = rows.groupBy { it.itemKey }
            Stock.pick(rows.map { Stock.Candidate(it.itemKey, it.retailerId, it.score) }, StockMemory.load(ctx), System.currentTimeMillis()) { if (it == "ebay" || it == "walmart") 2 else 6 }
                .forEach { c -> byKey[c.key]?.forEachIndexed { i, row ->
                    if (i == 0) StockReader.read(db, row, s.allowBrowserFallback)
                    else StockMemory.get(ctx, c.key)?.inStock?.let { there -> db.listings().upsert(row.copy(inStock = there, score = Stock.shownScore(row.score, there))) }
                } }
        }.onFailure { if (it is CancellationException) throw it }

        // reviews of the best new deals, checked quietly (readable stores only, 2 per run, each product once a week)
        if (postNotifications && s.reviewAuto && autoCands.isNotEmpty())
            runCatching { ReviewEngine.autoCheck(db, settings, autoCands.sortedByDescending { it.first }.map { it.second }.distinctBy { it.second }) }

        // old data is removed by the daily cleaner (DataManager / CleanupWorker), which follows the storage policy
        RunSummary(due.size, listingsTotal, notified, errors)
    }

    companion object {
        /** The app's record of what it has announced; the first time, filled with what earlier versions announced. */
        suspend fun announcedFor(ctx: Context, db: AppDb): Announced {
            val a = Announced.at(ctx.filesDir)
            if (a.isNew) {
                val now = System.currentTimeMillis()
                val deals = db.listings().notifiedSince(1L).map { Announced.Entry(it.title, it.lastNotifiedPrice ?: it.landed, now, setOf(it.itemKey, it.fingerprint).filter { k -> k.isNotBlank() }.toSet()) }
                val picks = db.discover().all().filter { it.notifiedAt > 0 }.map { Announced.Entry(it.title, it.price, now, setOf("d:" + it.itemKey)) }
                a.seed(deals + picks, now)
            }
            return a
        }
    }

    fun buildSources(s: AppSettings, sites: List<CustomSiteEntity>): List<Source> {
        val builtin = Catalog.all.filter { it.id !in s.disabledRetailers }.mapNotNull { Providers.forRetailer(it, s) }
        return builtin + sites.map { Providers.forSite(it, s) }
    }

    /**
     * Try every legitimate route for one store: its API / page reader, then the free Google lookup.
     * A captcha pauses that store (exponential back-off) rather than being fought. Returns (listings, error-or-null).
     */
    suspend fun fetchSource(src: Source, q: SearchQuery, s: AppSettings, fresh: Boolean = false, useCache: Boolean = true): Pair<List<RawListing>, String?> {
        // two alerts (or an alert and a search) asking one store the same thing share one request: only within a minute on a manual check, else 10
        val cacheKey = SearchCache.key(src.id, q)
        if (useCache) SearchCache.get(cacheKey, if (fresh) 60_000L else 10 * 60_000L)?.let { return it to null }
        var err: String? = null
        val primary = src.provider
        if (primary != null) {
            if (Cooldown.blocked(src.id)) err = when {
                Cooldown.unreadable(src.id) -> "${StoreHealth.REFUSES} - retrying after ${Cooldown.untilText(src.id)}"
                Cooldown.resting(src.id) -> "the store asked the app to slow down - resting until ${Cooldown.untilText(src.id)}"
                else -> "paused after a bot check until ${Cooldown.untilText(src.id)}"
            }
            else try {
                val r = primary.search(q)
                Cooldown.clear(src.id)
                val partial = (primary as? Noted)?.note
                // a read that worked is evidence of the page still being readable (or not); a half-loaded one says nothing either way
                if (useCache && partial == null && primary !is DemoProvider) HealthStore.record(ctx, src.id, q.text, r.size)
                if (r.isNotEmpty()) {
                    // a half-loaded result is used, but never cached: the next check should try for the whole of it
                    if (useCache && partial == null) SearchCache.put(cacheKey, r)
                    return r to partial
                }
                err = partial          // boxes on the page, none of them filled in: say so rather than "nothing found"
            } catch (e: BotBlockException) {
                Cooldown.trip(src.id)
                err = "bot check - paused until ${Cooldown.untilText(src.id)}" + (if (src.id == "ebay") " (free eBay API keys in Settings > Stores avoid this)" else "")
            } catch (e: SlowDownException) {
                Cooldown.restFor(src.id, e.waitMs)
                err = "the store asked the app to slow down - resting until ${Cooldown.untilText(src.id)}"
            } catch (e: SiteUnreadableException) {
                Cooldown.softTrip(src.id)
                err = "${StoreHealth.REFUSES} (nothing to verify) - retrying after ${Cooldown.untilText(src.id)}; Google lookup used if set up"
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                err = e.message ?: e.javaClass.simpleName
                // still the error page after a fresh browser session: the store is limiting this connection - give it a rest
                if (e is ProviderException && err!!.contains("temporary error")) { Cooldown.rest(src.id); err = "the store asked the app to slow down - resting until ${Cooldown.untilText(src.id)}" }
            }
        }
        val cse = cseFor(src.domain, s)
        if (cse != null) {
            try {
                val r = cse.search(q)
                if (r.isNotEmpty()) return r to null
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { err = (err?.plus("; ") ?: "") + "Google lookup: ${e.message}" }
        }
        return emptyList<RawListing>() to err
    }
}
