import com.dealhunter.app.engine.*
import com.dealhunter.app.net.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Public deal-feed reader, replayed over real captured feeds (Slickdeals front page, DealNews). */
class DealFeedTest {
    private fun xml(n: String) = java.util.zip.GZIPInputStream(fixture("$n.gz").inputStream()).bufferedReader().readText()
    private val sd = DealFeeds.feeds.first { it.id == "slickdeals" }
    private val dn = DealFeeds.feeds.first { it.id == "dealnews" }
    private val now = 1_795_000_000_000L // a moment inside the capture window (2026-11-28)

    @Test fun realFeedsParseIntoSanePricedListings() {
        for ((f, n) in listOf(sd to "feed_slickdeals_frontpage.xml", dn to "feed_dealnews.xml")) {
            val l = DealFeeds.parse(xml(n), f, 0L)
            assertTrue("${f.id}: only ${l.size} listings", l.size >= 15)
            for (x in l) {
                assertTrue("price ${x.price} in '${x.title}'", x.price >= 1.0 && x.price < 20000)
                assertTrue("title keeps the price: '${x.title}'", !x.title.contains('$'))
                assertTrue("title too short: '${x.title}'", x.title.length >= 6)
                assertTrue("not tagged community", "community" in x.badges && x.url.startsWith("http"))
                assertFalse("shipping tail left in '${x.title}'", Regex("""free s&h|free shipping""", RegexOption.IGNORE_CASE).containsMatchIn(x.title))
            }
            assertEquals("duplicate ids", l.size, l.map { it.itemId }.toSet().size)
        }
    }

    @Test fun titleDetailsAreExtracted() {
        val s = """<rss><channel>
          <item><title><![CDATA[256GB Samsung Galaxy Z Fold8 Unlocked Smartphone ${'$'}1500 or less & More + Free S&H]]></title><link>https://x.example/a?utm=1</link></item>
          <item><title><![CDATA[${'$'}169.99: Sony WH-1000XM5 Wireless Headphones, Black at Amazon]]></title><link>https://x.example/b</link></item>
          <item><title><![CDATA[Refurb: Frosty FIZZi 96-Oz Frozen Drink Maker ${'$'}114 + Free S&H w/ Prime]]></title><link>https://x.example/c</link></item>
          <item><title><![CDATA[Costco Members: Greenworks 80V Blower (Tool Only) ${'$'}100 + Free S&H]]></title><link>https://x.example/d</link></item>
          <item><title><![CDATA[Great deal with no price at all]]></title><link>https://x.example/e</link></item>
          </channel></rss>"""
        val l = DealFeeds.parse(s, sd, now).associateBy { it.itemId.substringAfterLast('/') }
        assertEquals(4, l.size)
        val fold = l.getValue("a"); assertEquals(1500.0, fold.price, 0.01); assertNotNull("'or less' must be a range", fold.priceMax); assertEquals("https://x.example/a", fold.itemId)
        val sony = l.getValue("b"); assertEquals(169.99, sony.price, 0.001); assertEquals("Sony WH-1000XM5 Wireless Headphones, Black", sony.title); assertEquals("Amazon", sony.seller)
        val ninja = l.getValue("c"); assertEquals("REFURB", ninja.condition); assertEquals(0.0, ninja.shipping ?: -1.0, 0.0); assertTrue("needs-prime" in ninja.badges)
        assertTrue("needs-membership" in l.getValue("d").badges)
    }

    @Test fun expiredPostsAreDropped() {
        val s = """<rss xmlns:dealnews="x"><channel>
          <item><title>Old Thing Pro 1TB ${'$'}50</title><link>https://x.example/1</link><dealnews:expires>2020-01-01T00:00:00-05:00</dealnews:expires></item>
          <item><title>Live Thing Pro 1TB ${'$'}50</title><link>https://x.example/2</link><dealnews:expires>2099-01-01T00:00:00-05:00</dealnews:expires></item>
          <item><title>EXPIRED: Dead Thing Pro 1TB ${'$'}50</title><link>https://x.example/3</link></item></channel></rss>"""
        assertEquals(listOf("https://x.example/2"), DealFeeds.parse(s, dn, now).map { it.itemId })
    }

    @Test fun garbageFeedsNeverCrash() {
        for (g in listOf("", "<html>blocked</html>", "\u0000\u0001", "<rss><channel><item></item></channel></rss>", "<item><title>x</title></item>", "{\"json\":true}", "<rss>" + "<item>".repeat(500)))
            assertTrue(DealFeeds.parse(g, sd, now).isEmpty())
    }

    @Test fun communityLeadsReachTheUserButNeverMoveTheMarketReference() {
        val real = (0 until 5).map { i -> Candidate("amazon", "Amazon", 0.9, RawListing("a$i", "Samsung 990 Pro 1TB NVMe SSD MZ-V9P1T0B/AM", 100.0 + i, 0.0, url = "https://a/$i", marketplace = false)) }
        val lead = Candidate("feeds", "Community deal feeds", 0.6, RawListing("https://s/f/1", "Samsung 990 Pro 1TB NVMe SSD MZ-V9P1T0B/AM", 60.0, url = "https://s/f/1", seller = "Best Buy", badges = listOf("community", "store:Best Buy")))
        val inp = PipelineInput(query = "Samsung 990 Pro 1TB")
        val with = Pipeline.evaluate(real + lead, inp); val without = Pipeline.evaluate(real, inp)
        val e = with.evaluated.first { it.cand.sourceId == "feeds" }
        assertTrue("community flag missing: ${e.flags}", e.flags.any { it.startsWith("i:Community-reported at Best Buy") })
        assertEquals("a community post moved the market median", without.marketMedian!!, with.marketMedian!!, 0.001)
        for (o in with.evaluated.filter { it.cand.sourceId == "amazon" }) assertEquals(without.evaluated.first { x -> x.key == o.key }.finalScore, o.finalScore)
    }

    @Test fun realFeedsThroughThePipelineStaySane() {
        val all = DealFeeds.feeds.zip(listOf("feed_slickdeals_frontpage.xml", "feed_dealnews.xml")).flatMap { (f, n) -> DealFeeds.parse(xml(n), f, 0L) }
        for (q in listOf("headphones", "laptop", "SSD", "vacuum", "tv")) {
            val res = Pipeline.evaluate(all.map { Candidate("feeds", "Community deal feeds", 0.6, it) }, PipelineInput(query = q))
            for (e in res.evaluated) { assertTrue(e.finalScore in 0..100); assertTrue("not flagged", e.flags.any { it.startsWith("i:Community-reported") }) }
        }
    }
}
