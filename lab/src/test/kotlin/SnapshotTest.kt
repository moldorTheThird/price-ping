import com.dealhunter.app.engine.*
import com.dealhunter.app.net.*
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Regression tests that replay REAL store pages captured from a phone through the app's production extraction + scoring.
 * Run:  PP_SNAPSHOTS=<dir with *.html> gradlew :lab:test
 */
class SnapshotTest {
    private val dir: File? = System.getenv("PP_SNAPSHOTS")?.let { File(it) }?.takeIf { it.isDirectory }

    private fun parse(name: String): List<RawListing> {
        val f = File(dir!!, name); assumeTrue("snapshot $name missing", f.exists())
        val host = name.substringBefore("__"); val url = "https://$host/search"
        return Extract.parse(Jsoup.parse(f.readText(), url), url, null)
    }

    @Test fun ebayPricesAreNotDeliveryFeesOrCoupons() {
        assumeTrue(dir != null)
        val l = parse("www.ebay.com__1tb-nvme-ssd__browser.html")
        assertTrue("expected 20+ eBay listings, got ${l.size}", l.size >= 20)
        // the original bug: a "$9.99 delivery" fee reported as the price
        assertTrue("a delivery fee was read as a price", l.none { it.price == 9.99 })
        val samsung = l.firstOrNull { it.title.contains("990 Pro", true) }; assumeTrue("capture has no 990 Pro listing", samsung != null); samsung!!
        assertEquals(329.99, samsung.price, 0.001); assertEquals(9.99, samsung.shipping ?: -1.0, 0.001)
        // "$237.49 $249.99 $218.49 with coupon": price stays the shown price, coupon is separate
        val coupon = l.firstOrNull { it.title.contains("980 PRO", true) }; assumeTrue("capture has no 980 PRO listing", coupon != null); coupon!!
        assertEquals(237.49, coupon.price, 0.001); assertEquals(218.49, coupon.couponPrice ?: -1.0, 0.001)
        val fanxiang = l.firstOrNull { it.title.startsWith("Fanxiang PS5 1TB") }; assumeTrue("capture has no Fanxiang listing", fanxiang != null); fanxiang!!
        assertEquals(169.99, fanxiang.price, 0.001); assertEquals(135.99, fanxiang.couponPrice ?: -1.0, 0.001)
    }

    @Test fun listingsHaveStableUniqueKeys() {
        assumeTrue(dir != null)
        for (n in listOf("www.ebay.com__1tb-nvme-ssd__browser.html", "www.newegg.com__1tb-nvme-ssd__plain.html", "www.walmart.com__1tb-nvme-ssd__plain.html")) {
            val host = n.substringBefore("__"); val l = parse(n)
            val keys = l.map { ItemKey.canonical(host, it) }
            assertEquals("duplicate keys in $n", keys.size, keys.toSet().size)
            assertTrue("empty key in $n", keys.none { it.isBlank() || it.endsWith(":") })
            // tracking noise must not leak into keys
            assertTrue("tracking params in key of $n", keys.none { it.contains("?") || it.contains("mkcid") || it.contains("amdata") })
        }
    }

    @Test fun amazonBrandOnlyHeadingLayoutStillYieldsRealTitles() {
        assumeTrue(dir != null)
        val l = parse("www.amazon.com__sony-wh-1000xm5__plain.html")
        assertTrue("Amazon parsed only ${l.size}", l.size >= 10)
        assertTrue("brand-only titles", l.all { it.title.length >= 20 })
    }

    @Test fun targetErrorPageIsNotABotCheckAndYieldsNothing() {
        assumeTrue(dir != null)
        assertTrue(parse("www.target.com__1tb__browser.html").isEmpty())
    }

    @Test fun everySnapshotParsesWithSanePrices() {
        assumeTrue(dir != null)
        var total = 0
        for (f in dir!!.listFiles { x -> x.name.endsWith(".html") }!!) {
            val l = parse(f.name); total += l.size
            for (r in l) {
                assertTrue("${f.name}: bad price ${r.price} for '${r.title.take(50)}'", r.price in 0.99..200_000.0)
                assertTrue("${f.name}: junk title '${r.title}'", !StoreParsers.isJunkTitle(r.title))
                r.shipping?.let { assertTrue("${f.name}: shipping $it", it in 0.0..500.0) }
            }
        }
        assertTrue("parsed only $total listings across all snapshots", total > 200)
    }

    @Test fun marketplaceBargainFarFromRetailIsNotNotifiable() {
        assumeTrue(dir != null)
        val cands = mutableListOf<Candidate>()
        for ((store, f) in listOf("newegg" to "www.newegg.com__sony-wh-1000xm5__plain.html", "ebay" to "www.ebay.com__sony-wh-1000xm5__browser.html", "walmart" to "www.walmart.com__sony-wh-1000xm5__plain.html")) {
            assumeTrue(File(dir!!, f).exists())
            parse(f).take(20).forEach { cands += Candidate(store, store, if (store == "ebay") 0.7 else 0.85, it) }
        }
        val res = Pipeline.evaluate(cands, PipelineInput(query = "Sony WH-1000XM5"))
        val retailMedian = DealScorer.median(res.evaluated.filter { it.raw.marketplace != true && it.raw.condition != "USED" }.map { it.eff })
        val tooGood = res.evaluated.filter { it.raw.marketplace == true && it.raw.condition == "NEW" && it.eff < 0.5 * retailMedian }
        assertTrue("expected some too-good-to-be-true new eBay listings in the sample", tooGood.isNotEmpty())
        assertTrue("a listing under half of retail price was notifiable: " + tooGood.filter { it.notifiable }.map { it.raw.title.take(40) }, tooGood.none { it.notifiable })
    }

}

/** Golden tests for the 1.0 store readers. These use real pages bundled in lab/fixtures, so they run everywhere (no phone capture needed). */
class StoreReaderFixtureTest {
    private fun page(name: String): List<RawListing> {
        val gz = fixture("$name.gz")
        val html = java.util.zip.GZIPInputStream(gz.inputStream()).bufferedReader().readText()
        val host = name.substringBefore("__"); val url = "https://$host/search"
        return Extract.parse(Jsoup.parse(html, url), url, null)
    }

    @Test fun bhPhotoReadsPriceAndStrikethrough() {
        val l = page("www.bhphotovideo.com__sony-wh-1000xm5__plain.html")
        assertTrue("B&H parsed ${l.size}", l.size >= 5)
        val xm5 = l.first { it.title.contains("WH-1000XM5") && it.title.contains("Black") }
        assertEquals(229.0, xm5.price, 0.001); assertEquals(379.0, xm5.listPrice ?: -1.0, 0.001)
        assertTrue("'Used from' must never be the price", l.none { it.price == 159.95 })
        assertTrue(l.all { it.marketplace == false && it.itemId.matches(Regex("""\d+-[A-Z]+""")) })
    }

    @Test fun microCenterReadsDataAttributesNotWishlistText() {
        val l = page("www.microcenter.com__1tb-nvme-ssd__plain.html")
        assertTrue("Micro Center parsed ${l.size}", l.size >= 15)
        assertTrue("wishlist link text used as title", l.none { it.title.contains("wishlist", true) })
        val s990 = l.first { it.title.contains("990", true) && it.title.contains("Samsung", true) }
        assertEquals(179.99, s990.price, 0.001)
        assertEquals("711707", s990.itemId)
    }

    @Test fun dellEstimatedValueIsNeverADiscount() {
        val l = page("www.dell.com__sony-wh-1000xm5__browser.html")
        assertTrue("Dell parsed ${l.size}", l.size >= 8)
        val withEst = l.filter { "estimated-value" in it.badges }
        assertTrue("expected Dell cards with an Estimated Value", withEst.isNotEmpty())
        assertTrue("Dell 'Estimated Value' must not become a list price", withEst.all { it.listPrice == null })
        assertTrue(l.all { it.price in 5.0..5000.0 && it.marketplace == false })
    }

    @Test fun gameStopReadsLoadedTilesOnly() {
        val l = page("www.gamestop.com__1tb-nvme-ssd__browser.html")
        assertTrue(l.isNotEmpty())
        val ssd = l.first { it.title.contains("NVMe SSD Card") }
        assertEquals(129.99, ssd.price, 0.001)
        assertTrue("junk titles: " + l.map { it.title }, l.none { StoreParsers.isJunkTitle(it.title) || it.title.equals("Delivery Method", true) })
    }

    @Test fun lowesReadsMainResultsAndCarousels() {
        val l = page("www.lowes.com__dewalt__browser.html")
        assertTrue("Lowe's parsed ${l.size}", l.size >= 10)
        assertTrue("price text leaked into a title", l.none { it.title.contains("$") || it.title.contains("bought last week") })
        val b5 = l.first { it.title.contains("5 Ah 5 Ah Battery") }
        assertEquals(199.0, b5.price, 0.001); assertEquals(299.0, b5.listPrice ?: -1.0, 0.001)
        assertTrue(l.all { it.title.startsWith("DEWALT", true) || it.title.length > 15 })
    }

    @Test fun officeDepotReadsProductCards() {
        val l = page("www.officedepot.com__hp-laser-printer__plain.html")
        assertTrue("Office Depot parsed ${l.size}", l.size >= 10)
        val hp = l.first { it.title.contains("4101fdw") }
        assertEquals(459.0, hp.price, 0.001); assertEquals(659.0, hp.listPrice ?: -1.0, 0.001)
    }

    @Test fun genericReaderHandlesHomeDepotAndAdorama() {
        val hd = page("www.homedepot.com__dewalt__browser.html")
        assertTrue("Home Depot parsed ${hd.size}", hd.size >= 8)
        assertTrue(hd.none { StoreParsers.isJunkTitle(it.title) })
        val ad = page("www.adorama.com__1tb-nvme-ssd__browser.html")
        assertTrue("Adorama parsed ${ad.size}", ad.size >= 15)
        val crucial = ad.first { it.title.startsWith("Crucial P310") }
        assertEquals(124.99, crucial.price, 0.001)
    }

    @Test fun inflatedListPriceDoesNotInflateTheScore() {
        // five stores agree a drive costs ~$100; one store claims it was $500 and is on sale for $95
        fun c(id: String, price: Double, list: Double? = null) = Candidate(id, id, 0.9, RawListing(itemId = "$id-1", title = "Acme X1 1TB NVMe SSD", price = price, listPrice = list, url = "https://$id.example/x"))
        val cands = listOf(c("a", 100.0), c("b", 102.0), c("c", 98.0), c("d", 101.0), c("honest", 95.0, 120.0), c("inflated", 95.0, 500.0))
        val res = Pipeline.evaluate(cands, PipelineInput(query = "Acme X1 1TB NVMe SSD"))
        val honest = res.evaluated.first { it.cand.sourceId == "honest" }; val infl = res.evaluated.first { it.cand.sourceId == "inflated" }
        assertTrue("inflated list price should be flagged: ${infl.flags}", infl.flags.any { it.contains("inflated") })
        assertTrue("honest list price must not be flagged", honest.flags.none { it.contains("inflated") })
        assertTrue("inflated claim scored ${infl.finalScore} vs honest ${honest.finalScore}", infl.finalScore <= honest.finalScore)
    }

    @Test fun membershipPriceIsFlagged() {
        fun c(id: String, price: Double, member: Boolean) = Candidate(id, id, 0.9, RawListing(itemId = "$id-1", title = "Acme X1 Headphones", price = price, url = "https://$id.example/x"), member)
        val res = Pipeline.evaluate(listOf(c("a", 100.0, false), c("b", 101.0, false), c("c", 99.0, false), c("club", 80.0, true)), PipelineInput(query = "Acme X1 Headphones"))
        assertTrue(res.evaluated.first { it.cand.sourceId == "club" }.flags.any { it.contains("membership") })
    }

    @Test fun queryCategoryRouting() {
        assertTrue(QueryCategory.worthAsking(setOf("home", "tools"), "DeWalt 20V drill"))
        assertFalse(QueryCategory.worthAsking(setOf("home", "tools"), "1TB NVMe SSD"))
        assertTrue(QueryCategory.worthAsking(setOf("computers"), "Samsung 990 Pro 1TB SSD"))
        assertTrue("unknown product asks every store", QueryCategory.worthAsking(setOf("gaming"), "rare vintage lamp"))
        assertTrue("general stores are always asked", QueryCategory.worthAsking(emptySet(), "anything"))
        assertTrue(QueryCategory.worthAsking(setOf("electronics"), "Sony WH-1000XM5 headphones"))
        assertFalse(QueryCategory.worthAsking(setOf("gaming"), "Dyson V15 vacuum"))
    }

    @Test fun differentModelCodesAreNotPeers() {
        val titles = listOf(
            "DEWALT 20V MAX Cordless Drill Driver DCD771C2", "DeWalt DCD771C2 20V Max Drill Kit with 2 batteries", "DEWALT 20V MAX 5.0Ah Battery 2-Pack DCB205-2",
            "Sony WH-1000XM5 Wireless Headphones", "Sony WH-1000XM5SA Noise Cancelling Headphones Black",
        )
        val peers = Comparables.peers(titles)
        assertTrue("same drill model should be peers", 1 in peers[0])
        assertFalse("a battery is not a drill", 2 in peers[0] || 0 in peers[2])
        assertTrue("1000xm5 ~ 1000xm5sa", 4 in peers[3])
        assertFalse(3 in peers[0])
        assertEquals(setOf("dcd771c2"), Comparables.modelTokens(Comparables.tokens("DEWALT 20V MAX 5.0Ah Cordless Drill DCD771C2 1TB").toSet()))
    }

    @Test fun wildlyMixedPoolGivesLowConfidenceCentre() {
        val (c, conf) = Comparables.robustCenter(listOf(20.0, 30.0, 35.0, 50.0, 120.0, 300.0, 450.0, 600.0))
        assertTrue("confidence $conf for a 3x+ spread", conf <= 0.35)
        assertTrue(c < 200)
        assertEquals(1.0, Comparables.robustCenter(listOf(99.0, 100.0, 101.0, 102.0, 103.0, 104.0)).second, 0.0)
    }

    @Test fun couponIsInformationNotThePrice() {
        val mk = { id: String, price: Double, coupon: Double? -> Candidate(id, id, 0.9, RawListing(itemId = "$id-1", title = "Acme X1 Headphones", price = price, couponPrice = coupon, url = "https://$id.example/x")) }
        val res = Pipeline.evaluate(listOf(mk("a", 100.0, null), mk("b", 101.0, null), mk("c", 99.0, null), mk("withcoupon", 100.0, 85.0), mk("silly", 100.0, 10.0)), PipelineInput(query = "Acme X1 Headphones"))
        val wc = res.evaluated.first { it.cand.sourceId == "withcoupon" }
        assertEquals("the shown price stays the price", 100.0, wc.raw.price, 0.0)
        assertTrue(wc.flags.any { it.startsWith("i:Coupon") })
        assertTrue("an implausible coupon price (90% off) is ignored", res.evaluated.first { it.cand.sourceId == "silly" }.flags.none { it.contains("Coupon") })
    }
}
