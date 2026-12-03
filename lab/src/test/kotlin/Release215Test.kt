import com.dealhunter.app.net.Extract
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

/** 2.1.5: a Newegg card names the seller's offer its price belongs to; the deal must open on that offer (the "$99 card, $149 page" mismatch). */
class NeweggOfferTest {
    private fun card(path: String, price: String, cents: String, sold: String, options: String) = """
        <div class="goods-container"><div class="goods-info">
          <a href="https://www.newegg.com/$path" class="goods-title" title="Team Group MP33 256GB NVMe SSD">Team Group MP33 256GB NVMe SSD</a>
          <div class="goods-price-group"><div class="goods-price-col"><div class="goods-price font-s is-horizontal"><div class="goods-price-main">
            <div class="goods-price-current"><span class="goods-price-symbol">$</span><span class="goods-price-value"><strong>$price</strong><sup>.$cents</sup></span></div></div>
            $options</div></div>$sold</div></div></div>"""

    private fun parse(vararg cards: String) = Extract.parse(Jsoup.parse("<html><body>${cards.joinToString("")}</body></html>", "https://www.newegg.com/p/pl?d=ssd"), "https://www.newegg.com/p/pl?d=ssd", null)

    @Test fun marketplaceCardKeepsItsSellersOffer() {
        val l = parse(card("team-group-256gb-mp33/p/N82E16820331415", "75", "90",
            """<div class="goods-avail-col"><div class="goods-msg goods-sold-by">Sold by <a href="https://www.newegg.com/Seller-Store/Hot-Deals-4-Less"><strong><span>Hot Deals 4 Less</span></strong></a></div></div>""",
            """<div class="goods-msg font-s goods-more-options"><a href="https://www.newegg.com/team-group-256gb-mp33/p/N82E16820331415?Item=9SIA1K6JCC3030#moreBuyOptions">More options from ${'$'}58.99 - ${'$'}82.84</a></div>""")).single()
        assertEquals(75.90, l.price, 0.001)
        assertTrue("opens the seller's own offer: ${l.url}", l.url.endsWith("/p/N82E16820331415?Item=9SIA1K6JCC3030"))
        assertEquals("Hot Deals 4 Less", l.seller)
    }

    @Test fun storeOwnCardNeedsNoOfferId() {
        val l = parse(card("team-group-1tb/p/N82E16820331833", "131", "99", "", "")).single()
        assertEquals(131.99, l.price, 0.001)
        assertEquals("https://www.newegg.com/team-group-1tb/p/N82E16820331833", l.url)
    }

    @Test fun offerIdMatchingTheProductIsDropped() {
        val l = parse(card("x-ssd/p/N82E16820331999", "50", "00", "",
            """<div class="goods-more-options"><a href="https://www.newegg.com/x-ssd/p/N82E16820331999?Item=N82E16820331999#moreBuyOptions">More options from ${'$'}45.00</a></div>""")).single()
        assertEquals("https://www.newegg.com/x-ssd/p/N82E16820331999", l.url)
    }
}

