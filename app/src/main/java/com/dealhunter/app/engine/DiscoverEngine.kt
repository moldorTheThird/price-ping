package com.dealhunter.app.engine

import android.content.Context
import com.dealhunter.app.DealHunterApp
import com.dealhunter.app.data.DiscoverContent
import com.dealhunter.app.data.DiscoverEntity
import com.dealhunter.app.net.DealFeeds
import com.dealhunter.app.net.FeedCache
import com.dealhunter.app.work.Notifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Fills the Discover tab: reads the public deal feeds (general + the category feeds for the user's interests), ranks every post
 * with [Discover.rank], stores the picks, and pings for a few standouts. Also remembers what the user does with picks
 * (opened, saved, hidden) as a per-interest "affinity" that nudges future ranking. No keys, no accounts, no bot checks.
 */
object DiscoverEngine {
    /** [unseenGood]: after a pull, how many good picks the user has not looked at yet. */
    data class Result(val picks: Int, val fresh: Int, val notified: Int, val error: String?, val unseenGood: Int = 0)

    val running = MutableStateFlow(false)
    /** "Keep scrolling": a deeper page is being read / there are deeper pages left until the next refresh. */
    val loadingMore = MutableStateFlow(false)
    val moreLeft = MutableStateFlow(true)
    private val lock = Mutex()
    private var lastDealNewsAt = 0L

    private fun sp(ctx: Context) = ctx.getSharedPreferences("discover", Context.MODE_PRIVATE)

    // ---- what the user has already looked at: only a pull adds to it, so the list never reshuffles under their thumb ----
    private fun shownFile(ctx: Context) = java.io.File(ctx.filesDir, "discover_looked.tsv")
    private val passedFlow = MutableStateFlow(DiscoverFresh.Passed(emptyList()))
    val passed: kotlinx.coroutines.flow.StateFlow<DiscoverFresh.Passed> = passedFlow
    private fun readShown(ctx: Context) = runCatching { shownFile(ctx).takeIf { it.exists() }?.let { DiscoverFresh.decode(it.readText()) } }.getOrNull().orEmpty()

    fun loadPassed(ctx: Context) { passedFlow.value = DiscoverFresh.Passed(DiscoverFresh.add(readShown(ctx), emptyList(), System.currentTimeMillis())) }

    /** The picks that were on screen when the user pulled down. */
    private fun pass(ctx: Context, looked: List<DiscoverEntity>, now: Long) {
        val all = DiscoverFresh.add(readShown(ctx), looked.map { DiscoverFresh.Shown(it.itemKey, now, it.price, it.store, it.title) }, now)
        runCatching { shownFile(ctx).writeText(DiscoverFresh.encode(all)) }
        passedFlow.value = DiscoverFresh.Passed(all)
    }

    fun lastRefresh(ctx: Context): Long = sp(ctx).getLong("last", 0L)

    fun affinity(ctx: Context): Map<String, Int> =
        sp(ctx).all.filterKeys { it.startsWith("aff_") }.mapNotNull { (k, v) -> (v as? Int)?.let { k.removePrefix("aff_") to it } }.toMap()

    /** Opened / saved a pick: +1 (saved counts twice). Hid it: -2. Kept within -10..10 so old habits fade. */
    fun learn(ctx: Context, interest: String?, delta: Int) {
        val k = "aff_" + (interest ?: "trending")
        val v = (sp(ctx).getInt(k, 0) + delta).coerceIn(-10, 10)
        sp(ctx).edit().putInt(k, v).apply()
    }

    /** "Delete my preferences": forget what was learned and when Discover last ran. */
    fun forget(ctx: Context) { sp(ctx).edit().clear().apply(); shownFile(ctx).delete(); passedFlow.value = DiscoverFresh.Passed(emptyList()) }

    /** The user's preferences for ranking, with the learned profile when Personalized Discover is on. */
    private suspend fun prefsFor(app: DealHunterApp, s: com.dealhunter.app.data.AppSettings) =
        s.discoverPrefs(affinity(app)).let { if (s.personalized) it.copy(taste = TasteStore.profile(app)) else it }

    /** Background refresh: only when the user set an interval, has preferences, and the last refresh is old enough. */
    suspend fun maybeRefresh(app: DealHunterApp) {
        val s = app.settings.current()
        if (!s.onboarded || s.discoverRefreshMin <= 0 || !(s.hasDiscoverPrefs || s.personalized)) return
        if (System.currentTimeMillis() - lastRefresh(app) < s.discoverRefreshMin * 60_000L * 0.8) return
        refresh(app, notify = true)
    }

    private fun refOf(p: Discover.Pick) = DealMatch.Ref(p.post.listing.title, p.post.listing.seller, p.post.listing.price)
    private fun hiddenRefs(all: List<DiscoverEntity>) = all.filter { it.hidden }.map { DealMatch.Ref(it.title, it.store, it.price) }
    private fun known(all: List<DiscoverEntity>) = DealMatch.Index<DiscoverEntity>().also { ix ->
        all.sortedByDescending { it.saved }.forEach { ix.add(DealMatch.Ref(it.title, it.store, it.price), it) }
    }

    private fun entityOf(p: Discover.Pick, prev: DiscoverEntity?, now: Long): DiscoverEntity {
        val l = p.post.listing
        return DiscoverEntity(
            id = prev?.id ?: 0, itemKey = p.key, title = l.title.take(200), price = l.price, wasPrice = p.post.wasPrice,
            store = l.seller, url = l.url, imageUrl = l.imageUrl ?: prev?.imageUrl, interest = p.interest, score = p.score,
            reasons = p.reasons.joinToString("\n"), source = p.post.feed.name, thumbs = p.post.thumbs,
            postedAt = p.post.postedAt ?: prev?.postedAt ?: now, firstSeen = prev?.firstSeen ?: now, lastSeen = now,
            saved = prev?.saved ?: false, hidden = prev?.hidden ?: false, notifiedAt = prev?.notifiedAt ?: 0L,
            flags = (l.badges.filter { it.startsWith("needs-") } + listOfNotNull(l.condition.takeIf { it == "REFURB" || it == "USED" }?.lowercase())).joinToString(","),
            summary = p.post.summary, coupons = p.post.coupons.joinToString(","), clipCoupon = p.post.clipCoupon, productUrl = l.productUrl,
        )
    }

    /**
     * "Keep scrolling": reads the next deeper page ([DealFeeds.more], one at a time, DealNews 2 s apart as its robots.txt asks), ranks its
     * posts for the user and adds the new ones after the current picks. Reads at most 2 pages per call; returns how many picks were added.
     * The pages start from the top again at the next refresh (whose clean-up also removes these extra picks unless saved).
     */
    suspend fun loadMore(app: DealHunterApp): Int {
        if (!moreLeft.value || loadingMore.value) return 0
        loadingMore.value = true
        try {
            return lock.withLock {
                withContext(Dispatchers.IO) {
                    val s = app.settings.current()
                    val dao = app.db.discover()
                    val prefs = prefsFor(app, s)
                    var next = sp(app).getInt("more_next", 0)
                    var added = 0; var read = 0
                    while (next < DealFeeds.more.size && added < 6 && read < 2) {
                        val f = DealFeeds.more[next]
                        next++; read++
                        if (f.id.startsWith("dealnews")) {
                            val wait = 2_500 - (System.currentTimeMillis() - lastDealNewsAt)
                            if (wait > 0) kotlinx.coroutines.delay(wait)
                            lastDealNewsAt = System.currentTimeMillis()
                        }
                        val now = System.currentTimeMillis()
                        val xml = try { FeedCache.get(f) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: continue
                        val posts = DealFeeds.parsePosts(xml, f, now)
                        val have = known(dao.all())
                        for (p in Discover.rank(posts, prefs, dao.hiddenKeys().toSet(), now, hiddenRefs(dao.all()))) {
                            if (dao.find(p.key) != null || have.find(refOf(p)) != null) continue
                            dao.upsert(entityOf(p, null, now)); added++
                        }
                    }
                    sp(app).edit().putInt("more_next", next).apply()
                    moreLeft.value = next < DealFeeds.more.size
                    android.util.Log.i("Discover", "more: page ${next}/${DealFeeds.more.size} added=$added")
                    added
                }
            }
        } finally { loadingMore.value = false }
    }

    /** [pulled]: the picks on screen when the user pulled to refresh (null for any other refresh): they make way for new ones. */
    suspend fun refresh(app: DealHunterApp, notify: Boolean, pulled: List<DiscoverEntity>? = null): Result = lock.withLock {
        running.value = true
        try { withContext(Dispatchers.IO) { doRefresh(app, notify, pulled) } } finally { running.value = false }
    }

    /** DealNews asks for a pause between requests. */
    private suspend fun pace(f: DealFeeds.Feed) {
        if (!f.id.startsWith("dealnews")) return
        val wait = 2_500 - (System.currentTimeMillis() - lastDealNewsAt)
        if (wait > 0) kotlinx.coroutines.delay(wait)
        lastDealNewsAt = System.currentTimeMillis()
    }

    private suspend fun doRefresh(app: DealHunterApp, notify: Boolean, pulled: List<DiscoverEntity>?): Result {
        val s = app.settings.current()
        val now = System.currentTimeMillis()
        val dao = app.db.discover()
        val prefs = prefsFor(app, s)
        val posts = ArrayList<DealFeeds.Post>()
        val okFeeds = HashSet<String>()
        var lastErr: String? = null
        var failed = 0
        // one feed at a time (the sites ask for a pause between requests); cached copies are reused for 10-30 minutes, less on a pull
        for (f in Discover.feedsFor(prefs)) {
            try {
                if (pulled != null) pace(f)
                val xml = FeedCache.get(f, asked = pulled != null) ?: continue
                posts += DealFeeds.parsePosts(xml, f, now)
                FeedCache.noteUpcoming(DealFeeds.parseUpcoming(xml, f, now))
                okFeeds += f.name
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { failed++; lastErr = f.name }
        }
        if (okFeeds.isEmpty()) return Result(0, 0, 0, "Couldn't reach the deal feeds. Check your connection and try again.")

        val caps = DataManager.caps(app)
        val hadAny = dao.count() > 0
        val before = dao.all()
        val hiddenKeys = dao.hiddenKeys().toSet()
        val hidden = hiddenRefs(before)
        var ranked = Discover.rank(posts, prefs, hiddenKeys, now, hidden)
        if (pulled != null) pass(app, pulled, now)
        val seen = passedFlow.value
        fun looked(p: Discover.Pick) = seen.has(p.key, p.post.listing.title, p.post.listing.seller, p.post.listing.price)
        fun unseenGood() = ranked.count { it.score >= DiscoverFresh.GOOD && !looked(it) }
        // not enough good ones the user hasn't looked at: read further pages until there are
        var pages = 0
        while (pulled != null && pages < DiscoverFresh.MAX_PAGES && pages < DealFeeds.more.size && unseenGood() < DiscoverFresh.WANTED) {
            val f = DealFeeds.more[pages++]
            try {
                pace(f)
                val xml = FeedCache.get(f, asked = true) ?: continue
                posts += DealFeeds.parsePosts(xml, f, now)
                okFeeds += f.name
                ranked = Discover.rank(posts, prefs, hiddenKeys, now, hidden)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { /* one page less */ }
        }
        // when there are more than are kept, the ones not looked at are kept first
        val picks = ranked.sortedBy { if (looked(it)) 1 else 0 }.take(minOf(caps.discoverMax, 150))
        val fresh = ArrayList<DiscoverEntity>()
        val keys = HashSet<String>()
        val have = known(before)
        val taken = HashSet<Long>()
        val exact = picks.mapNotNull { dao.find(it.key)?.id }.toSet()
        for (p in picks) {
            // the same deal may be stored under another site's wording: update that pick (it may be saved) instead of adding a twin
            val prev = dao.find(p.key) ?: have.find(refOf(p))?.takeIf { it.id !in exact && it.id !in taken && it.source != p.post.feed.name }?.let { dao.byId(it.id) }
            prev?.let { taken += it.id }
            keys += prev?.itemKey ?: p.key
            val e = entityOf(p, prev, now)
            if (prev != null) {
                // the user may save / hide this pick while the refresh runs: only its content is written back
                dao.updateContent(DiscoverContent(prev.id, e.title, e.price, e.wasPrice, e.store, e.url, e.imageUrl, e.interest, e.score, e.reasons,
                    e.source, e.thumbs, e.postedAt, e.lastSeen, e.flags, e.summary, e.coupons, e.clipCoupon, e.productUrl))
            } else {
                val id = dao.upsert(e)
                fresh += e.copy(id = id)
            }
        }
        // picks that no longer qualify (preferences changed, or the post left a feed we just read) go, unless saved or hidden
        dao.all().filter { !it.saved && !it.hidden && it.itemKey !in keys && it.source in okFeeds }.map { it.id }.chunked(500).forEach { dao.deleteIds(it) }

        // pings: only new standouts, never on the very first fill, at most 2 per refresh and the user's daily limit
        var sent = 0
        if (notify && s.discoverNotify && hadAny && Notifier.canPost(app)) {
            val announced = DealChecker.announcedFor(app, app.db)
            val room = (s.discoverPerDay - dao.notifiedSince(now - 86_400_000L)).coerceAtLeast(0).coerceAtMost(2)
            // a pick that left the feed and came back, or that an alert already announced, stays quiet unless it is cheaper
            fresh.filter { it.score >= s.discoverNotifyMin && !it.hidden }.sortedByDescending { it.score }.asSequence()
                .filter { announced.claim(it.title, it.price, listOf("d:" + it.itemKey), now) }.take(room).forEach { d ->
                Notifier.notifyDiscover(app, d)
                dao.markNotified(d.id, now); sent++
            }
        }
        // a fresh feed starts the "keep scrolling" pages from the top again
        sp(app).edit().putLong("last", now).putInt("more_next", pages).apply()
        moreLeft.value = true
        val unseen = picks.count { it.score >= DiscoverFresh.GOOD && !looked(it) }
        android.util.Log.i("Discover", "posts=${posts.size} feeds=${okFeeds.size} picks=${picks.size} new=${fresh.size} pinged=$sent pulled=${pulled?.size ?: -1} extraPages=$pages unseenGood=$unseen")
        // one quiet feed among several is not worth a warning on the screen
        return Result(picks.size, fresh.size, sent, if (failed >= 2) "Some deal feeds didn't answer (including $lastErr)" else null, unseen)
    }
}
