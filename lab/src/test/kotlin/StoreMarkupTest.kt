import com.dealhunter.app.engine.StoreHealth
import com.dealhunter.app.net.Extract
import com.dealhunter.app.net.RawListing
import com.dealhunter.app.net.StoreParsers
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

/**
 * One small, hand-written page per store reader, in that store's layout, with made-up products. Captured store pages can't be kept
 * in the repository, so these are what checks the readers on every push: change a reader and its page here must still read.
 */
class StoreMarkupTest {
    private fun read(url: String, body: String): List<RawListing> =
        Extract.parse(Jsoup.parse("<html><body>$body</body></html>", url), url, null)

    private fun check(r: List<RawListing>, title: String, price: Double) {
        assertEquals("listings read: ${r.map { it.title to it.price }}", 1, r.size)
        assertTrue(r[0].title, r[0].title.contains(title))
        assertEquals(price, r[0].price, 0.001)
    }

    @Test fun ebay() = read("https://www.ebay.com/sch/i.html?_nkw=ssd", """
        <ul><li class="s-card"><a href="https://www.ebay.com/itm/123456789012"><div class="s-card__title">Acme Rocket 1TB Solid State Drive</div></a>
        <span class="s-card__price">${'$'}54.99</span><span>Brand New</span><span>Free delivery</span></li></ul>""").let { check(it, "Acme Rocket", 54.99) }

    @Test fun amazon() = read("https://www.amazon.com/s?k=ssd", """
        <div data-component-type="s-search-result" data-asin="B000000001"><h2>Acme Rocket 1TB Solid State Drive, SATA</h2>
        <span class="a-price"><span class="a-offscreen">${'$'}59.99</span></span>
        <span class="a-price a-text-price"><span class="a-offscreen">${'$'}79.99</span></span></div>""").let { check(it, "Acme Rocket", 59.99); assertEquals(79.99, it[0].listPrice!!, 0.001) }

    @Test fun newegg() = read("https://www.newegg.com/p/pl?d=ssd", """
        <div class="item-cell"><a class="item-title" href="https://www.newegg.com/acme/p/N82E16820000001">Acme Rocket 1TB Solid State Drive</a>
        <ul><li class="price-current">${'$'}62.99</li></ul><span>Free shipping</span></div>""").let { check(it, "Acme Rocket", 62.99) }

    @Test fun walmart() = read("https://www.walmart.com/search?q=ssd", """
        <script id="__NEXT_DATA__" type="application/json">{"props":{"searchResult":{"itemStacks":[{"items":[
        {"usItemId":"1000001","name":"Acme Rocket 1TB Solid State Drive","price":57.5,"canonicalUrl":"/ip/acme/1000001","sellerName":"Walmart.com"}]}]}}}</script>""")
        .let { check(it, "Acme Rocket", 57.5) }

    private fun bestbuyCard(sku: Int, filled: Boolean) =
        if (!filled) """<li class="product-list-item-sv" data-testid="$sku" data-product-id="$sku"></li>"""
        else """<li class="product-list-item-sv" data-testid="$sku" data-product-id="$sku"><h2 class="product-list-item-title">Acme Rocket $sku Solid State Drive</h2>
            <div data-testid="price-block-customer-price"><span class="sr-only">${'$'}64.99</span></div><a href="/site/acme/$sku.p?skuId=$sku">view</a></li>"""

    @Test fun bestbuy() = read("https://www.bestbuy.com/site/searchpage.jsp?st=ssd", "<ul>" + bestbuyCard(7000001, true) + "</ul>").let { check(it, "Acme Rocket", 64.99) }

    @Test fun halfLoadedBestBuyPagesAreRecognised() {
        val url = "https://www.bestbuy.com/site/searchpage.jsp?st=ssd"
        fun page(filled: Int, total: Int) = Jsoup.parse("<ul>" + (1..total).joinToString("") { bestbuyCard(7000000 + it, it <= filled) } + "</ul>", url)
        val thin = page(4, 18)
        assertEquals(18, StoreParsers.productBoxes("www.bestbuy.com", thin))
        assertTrue(StoreHealth.partial(18, Extract.parse(thin, url, null).size))
        val full = page(17, 18)
        assertFalse(StoreHealth.partial(18, Extract.parse(full, url, null).size))
        assertNull("only counted for stores that fill their boxes while scrolling", StoreParsers.productBoxes("www.newegg.com", thin))
    }

    @Test fun microcenter() = read("https://www.microcenter.com/search/search_results.aspx?Ntt=ssd", """
        <ul><li class="product_wrapper"><a data-name="Rocket 1TB Solid State Drive" data-brand="Acme" data-price="55.99" data-id="600001" href="/product/600001/acme-rocket">Rocket</a>
        <span>in stock</span></li></ul>""").let { check(it, "Acme Rocket", 55.99) }

    @Test fun bhphoto() = read("https://www.bhphotovideo.com/c/search?q=ssd", """
        <div class="listItem_x1"><a href="/c/product/1700001-REG/acme_rocket.html"><span data-selenium="miniProductPageName">Acme Rocket 1TB Solid State Drive</span></a>
        <span>${'$'}66.00</span><span>Free delivery</span></div>""").let { check(it, "Acme Rocket", 66.0) }

    @Test fun dell() = read("https://www.dell.com/en-us/search/monitor", """
        <article><h3 class="ps-title"><a href="https://www.dell.com/en-us/shop/acme-monitor/apd/210-0001">Acme Vista 27 Inch Monitor</a></h3>
        <div class="ps-dell-price-amount">${'$'}199.99</div></article>""").let { check(it, "Acme Vista", 199.99) }

    @Test fun gamestop() = read("https://www.gamestop.com/search/?q=controller", """
        <div class="product-tile" data-pid="400001" data-cnstrc-item-name="Acme Wireless Game Controller" data-cnstrc-item-price="39.99">
        <a class="product-tile-link" href="/gaming-accessories/acme-controller/400001.html">Acme</a></div>""").let { check(it, "Acme Wireless", 39.99) }

    @Test fun lowes() = read("https://www.lowes.com/search?searchTerm=drill", """
        <div><div class="js-save-to-list" data-description="Cordless Drill Kit 20-Volt" data-brand="Acme" data-id="500001"></div>
        <a href="/pd/Acme-drill/500001">Acme drill</a><div data-testid="price-message">${'$'}99.00</div></div>""").let { check(it, "Acme Cordless Drill", 99.0) }

    @Test fun officedepot() = read("https://www.officedepot.com/a/search/?q=printer", """
        <div class="od-product-card" data-product-id="800001"><a class="od-product-card-description" title="Acme Laser Printer, Wireless" href="/a/products/800001/acme/">Acme</a>
        <div class="od-graphql-price-region-price">${'$'}129.99</div></div>""").let { check(it, "Acme Laser Printer", 129.99) }

    @Test fun otherShopsAreReadFromStructuredData() = read("https://shop.example/search?q=ssd", """
        <script type="application/ld+json">{"@type":"Product","name":"Acme Rocket 1TB Solid State Drive","offers":{"price":"58.00","url":"https://shop.example/p/1"}}</script>""")
        .let { check(it, "Acme Rocket", 58.0) }

    @Test fun aStoreThatStopsReturningAnythingIsNoticed() {
        fun h(vararg c: Pair<Int, Int>) = c.fold(emptyList<StoreHealth.Read>()) { acc, (q, n) -> StoreHealth.add(acc, StoreHealth.Read(q, n)) }
        assertTrue(StoreHealth.silent(h(1 to 20, 1 to 0, 2 to 0, 1 to 0, 2 to 0), everWorked = true))
        assertFalse("one search that finds nothing is just a rare product", StoreHealth.silent(h(1 to 0, 1 to 0, 1 to 0, 1 to 0), true))
        assertFalse("never worked here: not a change", StoreHealth.silent(h(1 to 0, 2 to 0, 1 to 0, 2 to 0), false))
        assertFalse("it answered recently", StoreHealth.silent(h(1 to 0, 2 to 0, 1 to 3, 2 to 0), true))
        val round = h(1 to 5, -7 to 0)
        assertEquals(round, StoreHealth.decode(StoreHealth.encode(round)))
        assertEquals(StoreHealth.KEEP, (1..30).fold(emptyList<StoreHealth.Read>()) { a, i -> StoreHealth.add(a, StoreHealth.Read(i, i)) }.size)
    }
}
