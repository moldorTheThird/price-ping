import com.dealhunter.app.engine.Discover
import com.dealhunter.app.engine.Discover.Prefs
import com.dealhunter.app.engine.Taste
import com.dealhunter.app.engine.Taste.Event
import com.dealhunter.app.engine.Taste.Kind
import com.dealhunter.app.net.DealFeeds
import com.dealhunter.app.net.RawListing
import org.junit.Assert.*
import org.junit.Test

/** Personalized Discover: the on-device taste profile and how it changes the ranking. Made-up posts, no captured pages. */
class TasteTest {
    private val now = 1_795_000_000_000L
    private val day = 86_400_000L
    private val feed = DealFeeds.feeds.first { it.id == "dealnews" }

    private fun post(title: String, price: Double = 50.0, was: Double? = 80.0, store: String = "Acme", thumbs: Int? = null) =
        DealFeeds.Post(RawListing(itemId = title, title = title, price = price, url = "https://t.example/${title.hashCode()}", seller = store),
            title, was, null, thumbs, false, now - 3_600_000, feed)

    private val pool = listOf(
        post("Breville Bambino Espresso Machine", 200.0, 300.0), post("DeLonghi Espresso Maker", 90.0, 150.0),
        post("Samsung 990 Pro 2TB NVMe SSD", 140.0, 200.0), post("LEGO Botanicals Orchid", 40.0, 50.0),
        post("Men's Fleece Hoodie", 12.0, 40.0), post("Women's Running Shoes", 35.0, 90.0),
        post("DeWalt 20V Cordless Drill Kit", 99.0, 179.0), post("Cat Litter 40 lb", 15.0, 20.0),
        post("65 inch OLED TV", 999.0, 1500.0), post("Stainless Steel Skillet", 25.0, 60.0),
    )

    private fun profile(vararg e: Event) = Taste.build(e.toList(), now)
    private fun ev(kind: Kind, text: String, ageDays: Int = 0) = Event(now - ageDays * day, kind, text)

    @Test fun topicsKeepWordsAndPairsAndDropNoise() {
        val t = Taste.topics("NEW Breville Bambino Espresso Machine - Black, 2-Pack (Free Shipping)")
        assertTrue(t.containsAll(listOf("breville", "bambino", "espresso", "machine", "espresso machine")))
        assertTrue(listOf("new", "black", "pack", "free", "shipping").none { it in t })
        // "16 GB" and "16GB" are the same, sizes only count next to a word
        val a = Taste.topics("16 GB RAM"); val b = Taste.topics("16GB RAMs")
        assertEquals(a, b); assertTrue("ram" in a && "16gb ram" in a && "16gb" !in a)
        // a skipped word never glues its neighbours together
        assertFalse("coffee grinder" in Taste.topics("Coffee and Grinder"))
    }

    @Test fun nothingKnownMeansNoMatch() {
        val p = Taste.build(emptyList(), now)
        assertTrue(p.isEmpty)
        assertFalse(Taste.match(p, "Espresso Machine", "Acme", null).isMatch)
    }

    @Test fun searchingForSomethingLiftsItToTheTopWithAReason() {
        val taste = profile(ev(Kind.SEARCH, "espresso machine"), ev(Kind.OPEN, "Gaggia Classic Espresso Machine"))
        val plain = Discover.rank(pool, Prefs(), now = now)
        val mine = Discover.rank(pool, Prefs(taste = taste), now = now)
        assertFalse("Espresso" in plain.first().post.listing.title)
        assertTrue(mine.take(2).all { "Espresso" in it.post.listing.title })
        assertTrue(mine.first().reasons.first(), mine.first().reasons.first().contains("espresso", true))
        assertEquals("kitchen", mine.first().interest)
        // the rest of the feed is still there, so it never runs thin
        assertTrue(mine.size >= 6)
    }

    @Test fun anAlertOutweighsAGlance() {
        val taste = profile(ev(Kind.ALERT, "mechanical keyboard"), ev(Kind.OPEN, "LEGO Botanicals Orchid"))
        val m = Taste.match(taste, "Keychron K8 Mechanical Keyboard", "Acme", null)
        val l = Taste.match(taste, "LEGO Botanicals Bouquet", "Acme", null)
        assertTrue(m.isMatch)
        assertTrue("alert ${m.score} vs open ${l.score}", m.score > l.score)
        assertEquals("Because you're watching \"mechanical keyboard\"", m.reason)
    }

    @Test fun hidingPushesSimilarDealsDown() {
        val taste = profile(ev(Kind.HIDE, "Men's Fleece Hoodie"), ev(Kind.HIDE, "Pullover Fleece Hoodie"), ev(Kind.SEARCH, "cordless drill"))
        val ranked = Discover.rank(pool, Prefs(taste = taste), now = now)
        val plain = Discover.rank(pool, Prefs(), now = now)
        val hoodie = { l: List<Discover.Pick> -> l.firstOrNull { "Hoodie" in it.post.listing.title }?.score ?: 0 }
        assertTrue(hoodie(ranked) < hoodie(plain) - 10)
        assertTrue("Drill" in ranked.first().post.listing.title)
    }

    @Test fun oldHabitsFadeButStandingSignalsDoNot() {
        val recent = profile(ev(Kind.SEARCH, "espresso machine", 1)).topics.getValue("espresso").weight
        val old = profile(ev(Kind.SEARCH, "espresso machine", 60)).topics.getValue("espresso").weight
        assertEquals(recent * 0.25, old, recent * 0.05)
        assertTrue(profile(ev(Kind.SEARCH, "espresso machine", 200)).isEmpty)
        assertFalse(profile(ev(Kind.ALERT, "espresso machine", 200)).isEmpty)
    }

    @Test fun reopeningTheSamePickCountsOnceADay() {
        val once = profile(ev(Kind.OPEN, "LEGO Orchid")).topics.getValue("lego").weight
        val spam = Taste.build(List(40) { ev(Kind.OPEN, "LEGO Orchid") }, now).topics.getValue("lego").weight
        assertEquals(once, spam, 1e-9)
    }

    @Test fun removedTopicsAreForgotten() {
        val e = listOf(ev(Kind.SEARCH, "lego"))
        assertTrue(Taste.match(Taste.build(e, now), "LEGO Botanicals Orchid", null, null).isMatch)
        val muted = Taste.build(e, now, setOf("lego"))
        assertTrue(muted.topTopics().none { it.term == "lego" })
        assertNull(muted.topics["lego"])
    }

    @Test fun commonWordsSayLittle() {
        val titles = (1..40).map { "Acme Kit number $it" } + "Acme Telescope"
        val rare = Taste.rarity(titles)
        assertTrue(rare("kit") < 0.3)
        assertEquals(1.0, rare("telescope"), 1e-9)
    }

    @Test fun aStoreAloneIsNotAMatch() {
        val p = Taste.build(listOf(Event(now, Kind.VISIT, "Garden Hose", null, "Acme")), now)
        assertFalse(Taste.match(p, "Wool Socks", "Acme", null).isMatch)
    }

    @Test fun theFeedStaysVaried() {
        val many = (1..8).map { post("Model $it Espresso Machine", 100.0 + it, 200.0) } + post("DeWalt Cordless Drill", 99.0, 190.0)
        val ranked = Discover.rank(many, Prefs(taste = profile(ev(Kind.SEARCH, "espresso machine"), ev(Kind.SEARCH, "cordless drill"))), now = now)
        assertTrue("drill should be in the first 4: ${ranked.map { it.post.listing.title to it.score }}", ranked.take(4).any { "Drill" in it.post.listing.title })
    }

    @Test fun learnedCategoriesBringTheirFeeds() {
        val taste = profile(ev(Kind.SEARCH, "gaming monitor"), ev(Kind.SAVE, "27 inch Gaming Monitor"))
        assertTrue(Discover.feedsFor(Prefs(taste = taste)).size > Discover.feedsFor(Prefs()).size)
    }

    @Test fun hardFiltersStillApply() {
        val taste = profile(ev(Kind.SEARCH, "espresso machine"))
        val r = Discover.rank(pool, Prefs(taste = taste, maxPrice = 100.0, avoid = listOf("delonghi")), now = now)
        assertTrue(r.none { it.post.listing.price > 100 || "DeLonghi" in it.post.listing.title })
    }

    @Test fun storageFormatRoundTripsAndTrims() {
        val e = Event(now, Kind.SAVE, "Tab\there\nand there", "tech", "Acme")
        val d = Taste.decode(Taste.encode(e))!!
        assertEquals(Kind.SAVE, d.kind); assertEquals("Tab here and there", d.text); assertEquals("tech", d.interest); assertEquals("Acme", d.store)
        assertNull(Taste.decode("garbage")); assertNull(Taste.decode("1\tNOPE\tx\t\t"))
        val big = (1..900).map { Event(now - it * 1000, Kind.OPEN, "x$it") } + Event(now - 200 * day, Kind.OPEN, "ancient")
        val t = Taste.trim(big, now)
        assertEquals(Taste.MAX_EVENTS, t.size); assertTrue(t.none { it.text == "ancient" }); assertEquals("x1", t.last().text)
    }

    @Test fun aPartThatComesWithSomethingElseIsNotAMatch() {
        val p = profile(ev(Kind.ALERT, "mechanical keyboard"))
        val keyboard = Taste.match(p, "Keychron Mechanical Keyboard", null, null)
        val computer = Taste.match(p, "Acme Tower Desktop Computer w/ Mechanical Keyboard", null, null)
        assertTrue(keyboard.isMatch)
        assertNotEquals("Because you're watching \"mechanical keyboard\"", computer.reason)
        assertTrue("keyboard ${keyboard.score} vs computer ${computer.score}", keyboard.score > computer.score + 0.2)
    }

    @Test fun learnedActivityAloneNeverShrinksTheFeedAndMatchesComeFirst() {
        val taste = profile(ev(Kind.ALERT, "cordless drill"))
        val ranked = Discover.rank(pool, Prefs(taste = taste), now = now)
        assertEquals(Discover.rank(pool, Prefs(), now = now).size, ranked.size)
        assertTrue(ranked.first().post.listing.title.contains("Drill"))
    }

    @Test fun topTopicsPreferThePairOverItsWords() {
        val top = profile(ev(Kind.SEARCH, "espresso machine"), ev(Kind.SAVE, "Espresso Machine")).topTopics()
        assertEquals("espresso machine", top.first().term)
        assertTrue(top.none { it.term == "espresso" || it.term == "machine" })
    }
}
