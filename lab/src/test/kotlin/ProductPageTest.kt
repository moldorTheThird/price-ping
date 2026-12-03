import com.dealhunter.app.net.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** The deal page reader, on real product pages saved from the stores. */
class ProductPageTest {
    private fun page(n: String, url: String): ProductPage.Snapshot {
        val html = java.util.zip.GZIPInputStream(fixture("product_$n.html.gz").inputStream()).bufferedReader().readText()
        return ProductPage.parse(html, url).also { println("$n -> $it") }
    }

    @Test fun realProductPagesGivePricePhotosAndTitle() {
        val pages = listOf(
            "od" to "https://www.officedepot.com/a/products/3767206/HP-LaserJet-Pro-MFP-4101fdw-Laser/",
            "gs" to "https://www.gamestop.com/pc-gaming/pc-components/hard-drives-ssds/external-hard-drive/products/internal-nvme-ssd-for-playstation-5-1tb-styles-may-vary/419600.html",
            "mc" to "https://www.microcenter.com/product/711707/samsung-990-1tb-samsung-v-nand-pcie-gen-4-x4-nvme-m2-internal-ssd",
            "am" to "https://www.amazon.com/dp/B0BHJJ9Y77",
        )
        for ((n, u) in pages) {
            val s = page(n, u)
            assertNotNull("$n: no price", s.price)
            assertTrue("$n: silly price ${s.price}", s.price!! in 5.0..5000.0)
            assertTrue("$n: no photo", s.images.isNotEmpty() && s.images.all { it.startsWith("https://") })
            assertFalse("$n: no title", s.title.isNullOrBlank())
            if (s.listPrice != null) assertTrue("$n: list ${s.listPrice} <= price", s.listPrice!! > s.price!!)
        }
    }

    @Test fun amazonPhonePageWithSplitPrice() {
        // the page the phone received on 2026-11-29: the "price to pay" offscreen text is blank, the price is in whole + fraction parts
        val s = page("am2", "https://www.amazon.com/dp/B0F1Y2Z3")
        assertEquals(96.65, s.price!!, 0.001); assertEquals(123.99, s.listPrice!!, 0.001)
        assertTrue(s.images.isNotEmpty())
    }

    @Test fun walmartIgnoresSponsoredPricesAndNeweggReads() {
        // Walmart's page data starts with a sponsored product at $189.00; the product itself is $108.53
        val wm = page("wm", "https://www.walmart.com/ip/KingSpec-1TB/18206553956")
        assertEquals(108.53, wm.price!!, 0.001)
        val nw = page("nw", "https://www.newegg.com/team-group-1tb-cx2-sata/p/N82E16820331561")
        assertEquals(120.99, nw.price!!, 0.001); assertTrue(nw.images.isNotEmpty())
    }

    @Test fun productFamilyUsesTheVariantOfThisPage() {
        // Adorama lists 120GB..1.92TB variants on one page; the 120GB page must read the 120GB price ($29.99 in the search capture)
        val ad = page("ad", "https://www.adorama.com/patriot-burst-elite-2-5-inch-sata-iii-ssd/p/pepbe120gs25")
        assertTrue("got ${ad.price}", ad.price!! < 60.0)
        assertTrue(ad.title!!.contains("120"))
    }

    @Test fun structuredDataVariants() {
        val html = """<html><head><meta property="og:image" content="/img/a.jpg">
            <script type="application/ld+json">{"@context":"https://schema.org","@graph":[{"@type":"WebSite"},{"@type":"Product","name":"Widget Pro","image":["https://x.example/1.jpg",{"url":"https://x.example/2.jpg"}],
            "offers":[{"@type":"Offer","price":"129.99","priceCurrency":"USD","availability":"https://schema.org/InStock"},{"@type":"Offer","price":"119.00","availability":"https://schema.org/OutOfStock"}]}]}</script></head></html>"""
        val s = ProductPage.parse(html, "https://x.example/p/1")
        // 2.1.0: the offer a shopper can buy (in stock) is the page's price; a sold-out offer at a lower price is not "the price" and does not make it doubtful
        assertEquals(129.99, s.price!!, 0.001); assertEquals(true, s.inStock); assertFalse(s.ambiguous); assertEquals("Widget Pro", s.title)
        assertEquals(listOf("https://x.example/1.jpg", "https://x.example/2.jpg", "https://x.example/img/a.jpg"), s.images)
        val agg = ProductPage.parse("""<script type="application/ld+json">{"@type":"Product","name":"N","offers":{"@type":"AggregateOffer","lowPrice":49.5,"highPrice":80}}</script>""", "https://x.example/")
        assertEquals(49.5, agg.price!!, 0.001); assertTrue("a 'from' price is flagged", agg.ambiguous)
        val og = ProductPage.parse("""<meta property="product:price:amount" content="1,299.00"><meta property="og:title" content="TV">""", "https://x.example/")
        assertEquals(1299.0, og.price!!, 0.001); assertEquals("TV", og.title)
    }

    @Test fun garbageNeverCrashes() {
        for (g in listOf("", "<html>", "<script type=\"application/ld+json\">{broken", "<script type=\"application/ld+json\">[1,2,null]</script>",
            "<script type=\"application/ld+json\">{\"@type\":\"Product\",\"offers\":{\"price\":\"-5\"}}</script>", "\u0000".repeat(50)))
            assertNull(ProductPage.parse(g, "https://x.example/").price)
    }
}
