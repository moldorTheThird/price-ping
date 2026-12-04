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

    /** Micro Center: "N IN STOCK at <store> - Buy In Store" is not something you can order, so it is never a deal to announce. */
    @Test fun inStoreOnlyIsNotADeal() {
        fun card(id: String, stock: String) = """<li class="product_wrapper"><a data-name="Acme PLA Filament $id" data-price="7.99" data-id="$id" href="/product/$id/x">x</a>
            <div class="price_wrapper"><div class="stock">$stock</div><strike>${'$'}15.99</strike></div></li>"""
        val html = "<ul>" + card("1001", """<span class="inventoryCnt">25+ <span class="msgInStock">IN STOCK</span></span><span class="storeName"> at Acme Store</span> - Buy In Store""") +
            card("1002", """<span class="availabilityTrunc">Usually ships in 5-7 business days.</span>""") + "</ul>"
        val url = "https://www.microcenter.com/search/search_results.aspx?Ntt=x"
        val raws = com.dealhunter.app.net.Extract.parse(org.jsoup.Jsoup.parse(html, url), url, null)
        val store = raws.single { it.itemId == "1001" }; val ships = raws.single { it.itemId == "1002" }
        assertFalse(store.inStock); assertTrue(Stock.IN_STORE_BADGE in store.badges)
        assertTrue(ships.inStock); assertFalse(Stock.IN_STORE_BADGE in ships.badges)
        val r = com.dealhunter.app.engine.Pipeline.evaluate(raws.map { com.dealhunter.app.engine.Candidate("microcenter", "Micro Center", 0.85, it) },
            com.dealhunter.app.engine.PipelineInput(query = "Acme PLA Filament", sensitivity = 100, weights = com.dealhunter.app.engine.ScoreWeights(40, 30, 20, 10)))
        val e = r.evaluated.single { it.raw.itemId == "1001" }
        assertTrue("scored ${e.finalScore}", e.finalScore <= 25)
        assertFalse(e.notifiable)
        assertTrue(Stock.IN_STORE_FLAG in e.flags); assertFalse("Out of stock" in e.flags)
    }

    @Test fun aCheckReadsUnreadPagesFirstWithinItsLimits() {
        val all = (1..10).map { Stock.Candidate("m$it", "microcenter", 100 - it) } + (1..5).map { Stock.Candidate("w$it", "walmart", 90) }
        val known = mapOf("m1" to Stock.Known(true, now - Stock.RECHECK_MS - 1), "m2" to Stock.Known(true, now - 60_000L))
        val got = Stock.pick(all, known, now) { if (it == "walmart") 2 else 6 }.map { it.key }
        assertEquals(2, got.count { it.startsWith("w") })
        assertEquals(6, got.count { it.startsWith("m") })
        assertFalse("read a minute ago", "m2" in got)
        assertFalse("never-read ones come before a re-read", "m1" in got)
        assertTrue(Stock.pick(all, emptyMap(), now, total = 3) { 6 }.size == 3)
    }

    @Test fun aSoldOutDealNeverReadsAsGood() {
        assertEquals(25, Stock.shownScore(81, false))
        assertEquals(12, Stock.shownScore(12, false))
        assertEquals(81, Stock.shownScore(81, true))
    }
}
