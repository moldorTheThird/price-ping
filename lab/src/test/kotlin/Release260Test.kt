import com.dealhunter.app.engine.DealMatch
import com.dealhunter.app.engine.Discover
import com.dealhunter.app.engine.Pacing
import com.dealhunter.app.engine.PriceInsight
import com.dealhunter.app.engine.PriceVerify
import com.dealhunter.app.engine.Review
import com.dealhunter.app.engine.ReviewAnalysis
import com.dealhunter.app.engine.ReviewData
import com.dealhunter.app.engine.TextCues
import com.dealhunter.app.net.DealFeeds
import com.dealhunter.app.net.RawListing
import org.junit.Assert.*
import org.junit.Test

/** 2.6.0: gentler page checks, quieter background work, more careful reviews, one copy of each deal, a fourth feed. */
class Release260Test {
    private val now = 1_795_000_000_000L
    private val hour = 3_600_000L

    @Test fun aRecentlyConfirmedPriceIsNotAskedForAgainAndNeverCountsAsACorrection() {
        val agreed = PriceVerify.Truth(49.99, 49.99, now - hour)
        assertTrue(PriceVerify.recentlyConfirmed(49.99, agreed, now))
        assertFalse("price moved", PriceVerify.recentlyConfirmed(47.99, agreed, now))
        assertFalse("too long ago", PriceVerify.recentlyConfirmed(49.99, agreed, now + 7 * hour))
        assertNull("an agreeing page is not a correction", PriceVerify.remembered(49.99, agreed, now))
        val differed = PriceVerify.Truth(49.99, 59.99, now - hour)
        assertFalse(PriceVerify.recentlyConfirmed(49.99, differed, now))
        assertEquals(59.99, PriceVerify.remembered(49.99, differed, now)!!, 0.001)
    }

    @Test fun storesThatShowBotChecksGetFewerPageReads() {
        assertEquals(2, PriceVerify.pagesPerCheck("ebay"))
        assertEquals(2, PriceVerify.pagesPerCheck("walmart"))
        assertEquals(3, PriceVerify.pagesPerCheck("newegg"))
        assertTrue(PriceVerify.touchyHost("www.walmart.com"))
        assertFalse(PriceVerify.touchyHost("www.newegg.com"))
    }

    @Test fun quietAlertsSlowDownButNeverFar() {
        assertEquals(30, Pacing.dueAfterMin(30, 0))
        assertEquals(60, Pacing.dueAfterMin(30, Pacing.QUIET_SOME))
        assertEquals(90, Pacing.dueAfterMin(30, Pacing.QUIET_LONG))
        assertEquals(Pacing.CAP_MIN, Pacing.dueAfterMin(120, Pacing.QUIET_LONG))
        assertEquals("a slow interval is never made slower than it is", 720, Pacing.dueAfterMin(720, Pacing.QUIET_LONG))
        assertEquals("a sale is on", 30, Pacing.dueAfterMin(30, Pacing.QUIET_LONG, saleOn = true))
    }

    @Test fun anyChangeOrPingEndsTheQuietStreak() {
        val a = Pacing.signature(listOf("a" to 50.0, "b" to 60.0))
        assertEquals("order does not matter", a, Pacing.signature(listOf("b" to 60.0, "a" to 50.0)))
        assertEquals("cents do not matter", a, Pacing.signature(listOf("a" to 50.2, "b" to 60.0)))
        val cheaper = Pacing.signature(listOf("a" to 45.0, "b" to 60.0))
        assertNotEquals(a, cheaper)
        assertEquals(6, Pacing.nextQuiet(5, a, a, pinged = false))
        assertEquals(0, Pacing.nextQuiet(5, a, cheaper, pinged = false))
        assertEquals(0, Pacing.nextQuiet(5, a, a, pinged = true))
        assertEquals(0, Pacing.nextQuiet(5, null, a, pinged = false))
        assertEquals(Pacing.QUIET_LONG, Pacing.nextQuiet(Pacing.QUIET_LONG, a, a, false))
    }

    @Test fun theHiddenBrowserRestsWhereItAddsNothing() {
        assertTrue(Pacing.renderWorthIt(3, now, now))
        assertFalse(Pacing.renderWorthIt(4, now, now + hour))
        assertTrue("gets another chance after a day", Pacing.renderWorthIt(4, now, now + 25 * hour))
    }

    @Test fun shortHistoryIsSaidOutLoud() {
        assertNotNull(PriceInsight.shortHistory(0))
        assertTrue(PriceInsight.shortHistory(1)!!.contains("1 earlier reading)"))
        assertNull(PriceInsight.shortHistory(3))
        assertTrue(PriceInsight.confidence(2, 0).startsWith("Low"))
        assertTrue(PriceInsight.confidence(6, 5).startsWith("Medium"))
        assertTrue(PriceInsight.confidence(30, 40).startsWith("Good"))
    }

    // ---------------- reviews ----------------

    @Test fun phoneReviewsHaveTheirOwnLine() {
        assertTrue(TextCues.isPhone("Acme Galaxy S25 128GB Unlocked Phone"))
        assertTrue(TextCues.isPhone("Apple iPhone 16 Pro 256GB"))
        assertFalse(TextCues.isPhone("Silicone Case for iPhone 16"))
        assertFalse(TextCues.isPhone("USB-C Charger for Android Phone"))
        assertFalse(TextCues.isPhone("Acme 1TB SSD"))
        assertFalse(TextCues.isPhone(null))
        assertTrue(TextCues.thresholdFor("Acme smartphone") >= TextCues.thresholdFor("Acme blender"))
        assertEquals(TextCues.THRESHOLD, TextCues.thresholdFor("Acme blender"), 1e-9)
    }

    private val reused = "I have used this every morning for three weeks now and the lid still closes tightly without leaking anywhere."

    @Test fun theSameWordingHasTheSameFingerprint() {
        assertEquals(ReviewAnalysis.fingerprint(reused), ReviewAnalysis.fingerprint("  " + reused.uppercase().replace(".", "!!")))
        assertNull("short praise is not telling", ReviewAnalysis.fingerprint("Great product, works fine."))
        assertNotEquals(ReviewAnalysis.fingerprint(reused), ReviewAnalysis.fingerprint(reused.replace("three", "four")))
    }

    @Test fun wordingSeenOnAnotherProductIsFlagged() {
        val others = listOf(
            "The hinge feels solid but the paint scratched after a month of daily use in my kitchen.",
            "Bought it for camping and it survived two trips, although the handle gets warm.",
            "My daughter takes it to school and has not complained yet, which is saying something.",
            "Smaller than I expected from the photos, so measure first before ordering one.",
        )
        val data = ReviewData("https://x/1", "X", "Acme Travel Mug", 4.4, 120, reviews = (others + reused).mapIndexed { i, t -> Review(t, 4, author = "p$i") })
        val plain = ReviewAnalysis.analyze(data, now)
        val flagged = ReviewAnalysis.analyze(data, now, setOf(ReviewAnalysis.fingerprint(reused)!!))
        assertTrue(plain.signals.none { it.id == "reused" })
        assertTrue(flagged.signals.any { it.id == "reused" && it.impact < 0 })
        assertTrue(flagged.trust!! < plain.trust!!)
        assertTrue(flagged.flagged.any { "also posted on another product" in it.reasons })
        assertEquals(flagged.flagged.size, com.dealhunter.app.engine.ReviewReport.decode(flagged.encode())!!.flagged.size)
    }

    // ---------------- one copy of each deal ----------------

    private fun same(a: String, b: String, pa: Double = 49.99, pb: Double = pa, sa: String? = "Amazon", sb: String? = sa) =
        DealMatch.same(DealMatch.Ref(a, sa, pa), DealMatch.Ref(b, sb, pb))

    @Test fun twoWordingsOfOneDealMatch() {
        assertTrue(same("Anker 737 Power Bank 24000mAh", "Anker 737 24,000mAh Portable Power Bank".replace(",", "")))
        assertTrue(same("Acme Rocket 2TB NVMe SSD", "Acme Rocket NVMe SSD 2 TB internal drive", sb = null))
        assertTrue(same("LEGO Botanicals Orchid Building Set", "LEGO Botanicals Orchid", 39.99, 39.99, "Amazon", "amazon.com"))
    }

    @Test fun differentDealsDoNot() {
        assertFalse("other capacity", same("Acme Rocket 1TB NVMe SSD", "Acme Rocket 2TB NVMe SSD"))
        assertFalse("other price", same("Acme Rocket 2TB NVMe SSD", "Acme Rocket 2TB NVMe SSD", 49.99, 59.99))
        assertFalse("other store", same("Acme Rocket 2TB NVMe SSD", "Acme Rocket 2TB NVMe SSD", sa = "Amazon", sb = "Newegg"))
        assertFalse("other model", same("Acme Vista V27 Gaming Monitor", "Acme Vista V32 Gaming Monitor"))
        assertFalse("different things at one price", same("Acme Stainless Steel Skillet", "Acme Stainless Steel Water Bottle"))
    }

    private val general = DealFeeds.feeds.first { it.id == "dealnews" }
    private val tb = DealFeeds.feeds.first { it.id == "techbargains" }
    private fun post(title: String, feed: DealFeeds.Feed, thumbs: Int? = null, codes: List<String> = emptyList()) =
        DealFeeds.Post(RawListing(itemId = title + feed.id, title = title, price = 49.99, url = "https://t.example/${title.hashCode()}/${feed.id}", seller = "Amazon"),
            title, 90.0, null, thumbs, false, now - hour, feed, coupons = codes)

    @Test fun discoverShowsOneCopyAndKeepsTheCode() {
        val picks = Discover.rank(listOf(
            post("Acme Rocket 1TB Portable SSD", general, thumbs = 60),
            post("Acme Rocket Portable SSD 1 TB", tb, codes = listOf("SAVE10")),
        ), Discover.Prefs(), now = now)
        assertEquals(1, picks.size)
        assertEquals(listOf("SAVE10"), picks[0].post.coupons)
        assertTrue(picks[0].reasons.any { it.startsWith("Also posted on") })
    }

    @Test fun twoNearlyIdenticalPostsFromOneSiteAreBothKept() {
        val picks = Discover.rank(listOf(post("Acme Rocket 1TB Portable SSD in Blue", general), post("Acme Rocket 1TB Portable SSD in Red", general)), Discover.Prefs(), now = now)
        assertEquals(2, picks.size)
    }

    @Test fun aHiddenDealStaysHiddenUnderAnotherSitesWording() {
        val hidden = listOf(DealMatch.Ref("Acme Rocket 1TB Portable SSD", "Amazon", 49.99))
        assertTrue(Discover.rank(listOf(post("Acme Rocket Portable SSD 1 TB", tb)), Discover.Prefs(), now = now, hiddenDeals = hidden).isEmpty())
    }

    // ---------------- codes and the new feed ----------------

    @Test fun codesWrittenWithoutTheWordCodeAreRead() {
        assertEquals(listOf("WOOTPC20"), DealFeeds.coupons("Be sure to enter WOOTPC20 during checkout to see the price."))
        assertEquals(listOf("SAVE15"), DealFeeds.coupons("Use SAVE15 at checkout."))
        assertEquals(listOf("SAVE10", "EXTRA5"), DealFeeds.coupons("Stack codes SAVE10 and EXTRA5 for the full discount."))
        assertTrue(DealFeeds.coupons("Add it to your cart and use PayPal at checkout.").isEmpty())
        assertTrue(DealFeeds.coupons("The discount applies automatically at checkout.").isEmpty())
    }

    private val tbXml = """<?xml version='1.0'?><rss version="0.91"><channel><title>TechBargains.com</title>
        <item><title><![CDATA[Acme Rocket 1TB Portable SSD $49.99]]></title><link>https://www.amazon.com/gp/product/B000000001/ref=x?psc=1</link>
          <description><![CDATA[<a href='https://www.amazon.com/gp/product/B000000001'>Acme</a>]]></description><pubDate>Thu, 03 Dec 2026 12:00:00 +0000</pubDate>
          <vendorname>Amazon</vendorname><category>Storage</category><imagelink><![CDATA[https://img.example/a.png]]></imagelink></item>
        <item><title><![CDATA[Gift Card $100 + Bonus $10 Card $100]]></title><link>https://redirect.example/c?url=one</link><pubDate>Thu, 03 Dec 2026 11:00:00 +0000</pubDate><vendorname>Woot!</vendorname></item>
        <item><title><![CDATA[Shoe Sale: Up to 50% Off]]></title><link>https://redirect.example/c?url=two</link></item>
        </channel></rss>"""

    @Test fun techBargainsPostsAreRead() {
        val posts = DealFeeds.parsePosts(tbXml, tb, now)
        assertEquals(2, posts.size)
        val ssd = posts[0]
        assertEquals("Acme Rocket 1TB Portable SSD", ssd.listing.title)
        assertEquals(49.99, ssd.listing.price, 0.001)
        assertEquals("Amazon", ssd.listing.seller)
        assertEquals("Storage", ssd.category)
        assertEquals("https://img.example/a.png", ssd.listing.imageUrl)
        assertEquals("https://www.amazon.com/gp/product/B000000001", ssd.listing.productUrl)
        // the price is the last figure in the title, and "Woot!" is just "Woot"
        assertEquals(100.0, posts[1].listing.price, 0.001)
        assertEquals("Woot", posts[1].listing.seller)
        assertTrue(posts[1].listing.title.startsWith("Gift Card"))
        assertTrue("community" in ssd.listing.badges)
    }

    @Test fun entitiesLeftInsideCdataAreDecoded() {
        val xml = "<rss><channel><item><title><![CDATA[Acme 8&quot; Skillet &amp; Lid $21.00]]></title><link>https://s.example/1</link></item></channel></rss>"
        assertEquals("Acme 8\" Skillet & Lid", DealFeeds.parsePosts(xml, tb, now).single().listing.title)
    }

    @Test fun onlyTheNewestPostsOfAHugeFeedAreRead() {
        val xml = "<rss><channel>" + (1..600).joinToString("") { "<item><title>Acme Widget Model $it \$9.99</title><link>https://s.example/$it</link></item>" } + "</channel></rss>"
        assertEquals(250, DealFeeds.parsePosts(xml, tb, now).size)
    }
}
