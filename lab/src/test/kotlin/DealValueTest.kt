import com.dealhunter.app.engine.DealScorer
import com.dealhunter.app.engine.DealValue
import com.dealhunter.app.engine.Discover
import com.dealhunter.app.engine.ScoreInput
import com.dealhunter.app.engine.ScoreWeights
import com.dealhunter.app.net.DealFeeds
import org.junit.Assert.*
import org.junit.Test

/** 2.6.3: nothing is called a deal unless something shows it is cheaper than usual. */
class DealValueTest {
    private val now = 1_795_000_000_000L
    private val date = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", java.util.Locale.US).format(java.util.Date(now - 4 * 3_600_000L))

    private fun posts(feed: String, vararg titles: String, body: String = ""): List<DealFeeds.Post> {
        val items = titles.mapIndexed { i, t -> "<item><title>${t.replace("&", "&amp;")}</title><link>https://x.example/$i</link><pubDate>$date</pubDate><description>${body.ifEmpty { t.replace("&", "&amp;") }}</description></item>" }
        return DealFeeds.parsePosts("<rss><channel>${items.joinToString("")}</channel></rss>", DealFeeds.feeds.first { it.id == feed }, now)
    }

    /** The reported case: a console bundle at its normal price, matching an interest, posted today. */
    @Test fun aNewMatchingPostWithNoSavingIsNotAGoodPick() {
        val p = posts("techbargains", "Nintendo Switch 2 Gaming Console w/ Mario Kart World Game Download $499")
        assertEquals(499.0, p.single().listing.price, 0.001)
        assertNull(p.single().wasPrice)
        for (affinity in listOf(0, 5)) {
            val pick = Discover.rank(p, Discover.Prefs(interests = setOf("gaming"), affinity = mapOf("gaming" to affinity)), emptySet(), now).single()
            assertTrue("scored ${pick.score}", pick.score <= DealValue.NO_SAVING)
            assertTrue(pick.reasons.any { it.startsWith("No saving shown") })
        }
    }

    @Test fun savingsScoreByHowWellTheyAreBacked() {
        fun scored(body: String) = Discover.rank(posts("dealnews", "Acme Wireless Game Controller for $45", body = body), Discover.Prefs(interests = setOf("gaming")), emptySet(), now).single().score
        val listOnly = scored("It is $25 off, reg. $70.")
        assertTrue("only the list price says so: good, not great ($listOnly)", listOnly in 55..69)
        val backed = scored("It is $25 off its 90-day average of $70, an all-time low.")
        assertTrue("backed by what it really sells for: great ($backed)", backed >= 70)
    }

    @Test fun theCeilingFollowsTheEvidence() {
        fun c(price: Double = 100.0, was: Double? = null, thumbs: Int? = null, staff: Boolean = false, text: String = "Acme thing", vague: Boolean = false) =
            DealValue.ceiling(price, was, thumbs, staff, text, vague)
        assertEquals(DealValue.NO_SAVING, c())
        assertEquals(DealValue.NO_SAVING, c(was = 103.0))
        assertTrue(c(was = 108.0) < 55)
        assertTrue(c(was = 112.0) in 55..69)
        assertTrue(c(was = 125.0) in 55..69)
        assertEquals(DealValue.LIST_PRICE_ONLY, c(was = 135.0))
        assertEquals(DealValue.LIST_PRICE_ONLY, c(was = 300.0, thumbs = 21))
        assertEquals(100, c(was = 135.0, staff = true))
        assertEquals(100, c(was = 135.0, thumbs = 60))
        assertEquals(100, c(was = 135.0, text = "below its 90-day average of $135"))
        assertEquals(DealValue.NO_SAVING, c(thumbs = 21))
        assertTrue("votes but no price to compare: good, not great", c(thumbs = 89) in 55..69)
        assertTrue(c(thumbs = 120) >= 70)
        assertTrue(c(was = 120.0, thumbs = 60) >= 70)
        assertTrue(c(text = "That's an all-time low") >= 70)
        assertTrue(c(text = "the lowest price we've seen") >= 70)
        assertTrue(c(text = "$20 less than the next best price") in 55..69)
        assertEquals(DealValue.NO_SAVING, c(text = "lowest price guarantee, low price every day"))
        assertTrue("a gift card is a saving", c(text = "Acme Console + $50 Amazon Gift Card") >= 55)
        assertTrue("'up to' is not one deal", c(was = 300.0, staff = true, vague = true) < 55)
        assertTrue("held picks keep their order", DealValue.hold(90, 45) > DealValue.hold(60, 45))
        assertTrue(DealValue.hold(90, 45) <= 45)
        assertEquals(38, DealValue.hold(38, 45))
    }

    @Test fun savingsAndShippingMinimumsAreNotPrices() {
        for (title in listOf("Nautica Winter Clearance Sale: Up to 70% off + free shipping w/ $60", "Tires-Easy Cyber Monday Deals: $200 off",
            "Acme Store: $25 gift card with $100 orders", "Free shipping on orders over $35 at Acme", "Save $50 at Acme today"))
            assertEquals(title, emptyList<DealFeeds.Post>(), posts("dealnews", title))
        assertEquals(24.0, posts("dealnews", "Acme Slim Case for $24 + free shipping w/ $35").single().listing.price, 0.001)
        assertEquals(499.0, posts("techbargains", "Acme Console + $50 Gift Card $499").single().listing.price, 0.001)
        assertEquals(499.0, posts("dealnews", "Save $50: Acme Console for $499").single().listing.price, 0.001)
        assertNull(DealFeeds.wasPrice("Up to 70% off sitewide", 60.0))
        assertNull(DealFeeds.wasPrice("up to $200 off", 200.0))
        assertEquals(200.0, DealFeeds.wasPrice("70% off today", 60.0)!!, 0.5)
    }

    @Test fun theUsualPriceBeatsTheListPrice() {
        assertEquals(24.0, DealFeeds.wasPrice("It is $30 off, and the $20 price is below its 90-day average of $24.", 20.0)!!, 0.001)
        assertNull("at its usual price, whatever the list says", DealFeeds.wasPrice("reg. $50, in line with its 90-day average of $20", 20.0))
        assertEquals(55.0, DealFeeds.wasPrice("That's $10 less than the next best price. List price $90.", 45.0)!!, 0.001)
        val p = posts("dealnews", "Acme Wireless Game Controller for $20", body = "It is $30 off, and the $20 price is below its 90-day average of $24.")
        val pick = Discover.rank(p, Discover.Prefs(interests = setOf("gaming")), emptySet(), now).single()
        assertTrue("17% under the usual price is good, not great: ${pick.score}", pick.score < 70)
    }

    private fun score(price: Double, ref: Double?, history: List<Double> = emptyList(), list: Double? = null, n: Int = 6, conf: Double = 1.0, sensitivity: Int = 50) =
        DealScorer.score(ScoreInput(price, 0.0, list, true, true, "NEW", null, 0.95, emptyList(), history, emptyList(), sensitivity,
            marketRef = ref, marketN = if (ref == null) 0 else n, marketConfidence = if (ref == null) 0.0 else conf), ScoreWeights(40, 30, 20, 10))

    @Test fun storeListingsAtTheGoingPriceAreNotDeals() {
        assertTrue("alone, nothing to compare with", score(499.0, null).score <= 50)
        assertTrue("the going price", score(499.0, 499.0).score <= 50)
        assertTrue("going price for weeks", score(499.0, 499.0, List(30) { 499.0 }, sensitivity = 100).score <= 50)
        assertTrue("no history of change is not 'lowest ever'", score(499.0, 499.0, List(30) { 499.0 }).parts.first { it.name == "Price history" }.value <= 0.5)
        assertTrue("a struck-through price against solid evidence", score(499.0, 499.0, list = 599.0).score <= 50)
        assertTrue("dearer than elsewhere", score(549.0, 499.0, List(10) { 599.0 }).score <= 55)
        assertTrue("a small saving stays under the default alert line", score(480.0, 499.0, sensitivity = 100).score < 70)
        assertTrue(score(499.0, null).flags.any { it.startsWith("i:No real saving") })
    }

    /** A dock listed among consoles must not claim "86% off" a console's price. */
    @Test fun searchSavingsAreNotMadeUpFromUnlikeThings() {
        fun listing(id: String, title: String, price: Double, list: Double? = null) =
            com.dealhunter.app.net.RawListing(itemId = id, title = title, price = price, shipping = 0.0, listPrice = list, condition = "NEW", url = "https://x.example/$id")
        val raws = listOf(listing("1", "Acme Switch Console", 499.99), listing("2", "Acme Switch Console Blue", 499.99), listing("3", "Acme Switch Console Red", 499.0),
            listing("4", "Acme Switch Console White", 499.99), listing("5", "Acme Switch Console Dock", 70.99, 85.99))
        val r = com.dealhunter.app.engine.Pipeline.evaluate(raws.map { com.dealhunter.app.engine.Candidate("s", "Shop", 0.95, it) },
            com.dealhunter.app.engine.PipelineInput(query = "Acme Switch", sensitivity = 50, weights = ScoreWeights(40, 30, 20, 10)))
        val hits = com.dealhunter.app.engine.DealSearch.hits(r.evaluated)
        for (h in hits) {
            assertTrue("${h.title}: claims ${h.savingPct}%", (h.savingPct ?: 0) < 30)
            assertTrue("${h.title}: scored ${h.score}", h.score <= 65)
        }
    }

    @Test fun realStoreBargainsStillScoreHigh() {
        assertTrue(score(349.0, 499.0).score >= 80)
        assertTrue(score(349.0, 499.0, List(10) { 499.0 }).score >= 80)
        assertTrue("price drop on its own history", score(80.0, null, List(10) { 100.0 }).score >= 70)
    }
}
