import com.dealhunter.app.engine.Stock
import com.dealhunter.app.net.DealFeeds
import com.dealhunter.app.net.ImageUrls
import com.dealhunter.app.net.ProductPage
import org.junit.Assert.*
import org.junit.Test

/** 2.6.4: pictures that were missing, and sold-out items that did not say so. */
class PhotoStockTest {
    private val now = 1_795_000_000_000L

    private fun post(feed: String, extra: String) = DealFeeds.parsePosts(
        "<rss><channel><item><title>Acme Steel Balloon Whisk $2 at Walmart</title><link>https://x.example/bargain/1/</link>$extra</item></channel></rss>",
        DealFeeds.feeds.first { it.id == feed }, now).single()

    /** Ben's Bargains writes its picture links without "https:". */
    @Test fun aPictureLinkWithoutASchemeIsStillAPicture() {
        val p = post("bensbargains", """<description><![CDATA[<img align="right" src="//cdn.example/media/img/450/306305.webp" /><p>On clearance.</p>]]></description>""")
        assertEquals("https://cdn.example/media/img/450/306305.webp", p.listing.imageUrl)
        assertEquals("https://x.example/img/a.jpg", post("bensbargains", """<description><![CDATA[<img src="/img/a.jpg">]]></description>""").listing.imageUrl)
        assertEquals("https://cdn.example/b.jpg", post("dealnews", """<media:content url="//cdn.example/b.jpg" />""").listing.imageUrl)
        assertNull(post("bensbargains", """<description><![CDATA[<img src="data:image/gif;base64,R0lGOD">]]></description>""").listing.imageUrl)
    }

    @Test fun pictureLinks() {
        assertEquals("https://a.example/x.jpg", ImageUrls.fix("http://a.example/x.jpg"))
        assertEquals("https://a.example/x.jpg", ImageUrls.fix("  //a.example/x.jpg "))
        assertNull(ImageUrls.fix("x.jpg"))
        assertNull(ImageUrls.fix(""))
        assertNull(ImageUrls.fix(null))
        assertTrue("a hiccup is retried soon", ImageUrls.retryAfterMs(null) <= 60_000L && ImageUrls.retryAfterMs(503) <= 60_000L)
        assertTrue("a missing picture is not", ImageUrls.retryAfterMs(404) > 600_000L)
    }

    private fun page(stock: String, price: String = "7.99", condition: String = "NewCondition") = ProductPage.parse(
        """<html><head><script type="application/ld+json">{"@type":"Product","name":"Acme Filament","offers":{"@type":"Offer","price":"$price","itemCondition":"https://schema.org/$condition","availability":"https://schema.org/$stock"}}</script></head><body></body></html>""",
        "https://shop.example/p/1")

    @Test fun theProductPageSaysSoldOut() {
        assertEquals(false, Stock.fromPage(page("OutOfStock"), "NEW"))
        assertEquals(true, Stock.fromPage(page("InStock"), "NEW"))
        assertNull("a used offer says nothing about the new item", Stock.fromPage(page("OutOfStock", condition = "UsedCondition"), "NEW"))
        assertNull("a bot check is not a sold-out page", Stock.fromPage(ProductPage.parse("<html><title>Attention Required</title></html>", "https://shop.example/p/1"), "NEW"))
        assertNull(Stock.fromPage(null, "NEW"))
    }

    @Test fun walmartSaysItInItsPageData() {
        fun wm(status: String) = ProductPage.parse("""<html><body><div data-testid="price-wrap"><span itemprop="price">${'$'}22.00</span></div>
            <script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"initialData":{"data":{"product":{"availabilityStatus":"$status"},"ads":{"availabilityStatus":"IN_STOCK"}}}}}}</script></body></html>""", "https://www.walmart.com/ip/1")
        assertEquals(false, Stock.fromPage(wm("OUT_OF_STOCK"), "NEW"))
        assertEquals(true, Stock.fromPage(wm("IN_STOCK"), "NEW"))
        assertNull(Stock.fromPage(wm("SOMETHING_ELSE"), "NEW"))
    }

    /** Saved store pages: the stock answer is there to be read. */
    @Test fun savedStorePagesAnswer() {
        for ((name, url) in listOf("product_wm" to "https://www.walmart.com/ip/1", "product_mc" to "https://www.microcenter.com/product/1")) {
            val f = java.io.File("fixtures/$name.html.gz")
            org.junit.Assume.assumeTrue(f.exists())
            assertEquals(name, true, ProductPage.parse(java.util.zip.GZIPInputStream(f.inputStream()).bufferedReader().readText(), url).inStock)
        }
    }

    /** The search card keeps saying "available"; what the page said wins, for a day. */
    @Test fun soldOutIsRememberedOverTheSearchCard() {
        val out = Stock.Known(false, now)
        assertFalse(Stock.apply(true, out, now + 3_600_000L))
        assertTrue("not for ever", Stock.apply(true, out, now + Stock.REMEMBER_MS + 1))
        assertFalse("an in-stock page does not overrule a card that says sold out", Stock.apply(false, Stock.Known(true, now), now))
        assertTrue(Stock.apply(true, null, now))
        assertTrue(Stock.apply(true, Stock.Known(null, now), now))
        assertTrue(Stock.due(null, now))
        assertFalse(Stock.due(out, now + 60_000L))
        assertTrue(Stock.due(out, now + Stock.RECHECK_MS))
        for (k in listOf(out, Stock.Known(true, 5L), Stock.Known(null, 7L))) assertEquals(k, Stock.decode(Stock.encode(k)))
        assertNull(Stock.decode("junk"))
    }

    @Test fun aSoldOutDealNeverReadsAsGood() {
        assertEquals(25, Stock.shownScore(81, false))
        assertEquals(12, Stock.shownScore(12, false))
        assertEquals(81, Stock.shownScore(81, true))
    }
}
