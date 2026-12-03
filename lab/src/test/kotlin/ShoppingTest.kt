import com.dealhunter.app.engine.*
import com.dealhunter.app.engine.PriceInsight.Pt
import com.dealhunter.app.net.Extract
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset

/** 1.9.0: duplicate alerts, "I bought this" price protection, "Buy now or wait?", and the same product at other stores. */
class ShoppingTest {
    private val day = 86_400_000L
    private val utc = ZoneOffset.UTC
    private fun ts(d: LocalDate) = d.atStartOfDay(utc).toInstant().toEpochMilli() + 12 * 3_600_000L

    // ---------------- duplicate alerts ----------------
    @Test fun duplicateAlertsAreFound() {
        val a = listOf(
            AlertDedupe.A(1, "Desk Lamp", "Cordless LED Desk Lamp", createdAt = 10),
            AlertDedupe.A(2, "Desk Lamp", "cordless led desk lamp", createdAt = 20),
            AlertDedupe.A(3, "SSD", "2.5\" SSD 1TB", maxPrice = 125.0, condition = "NEW", createdAt = 5),
            AlertDedupe.A(4, "ssd", "ssd 1 TB 2.5 inch", maxPrice = 100.0, createdAt = 30),
            AlertDedupe.A(5, "Swirli", "Frosty Swirli", createdAt = 1),
            AlertDedupe.A(6, "Swirli Deluxe", "Frosty Swirli Deluxe", createdAt = 2),
            AlertDedupe.A(7, "Swirli (no pints)", "Frosty Swirli", exclude = "pints", createdAt = 3),
            AlertDedupe.A(8, "Headphones", "Sony headphones", createdAt = 4),
            AlertDedupe.A(9, "Headphone", "sony headphone", createdAt = 6, retailers = "amazon,bestbuy"),
        )
        val g = AlertDedupe.groups(a)
        println(g)
        assertEquals(3, g.size)
        val zap = g.first { 1L in it.ids }
        assertEquals(listOf(1L, 2L), zap.ids); assertEquals(AlertDedupe.Kind.SAME, zap.kind); assertTrue(zap.differences.isEmpty())
        val ssd = g.first { 3L in it.ids }
        assertEquals(listOf(3L, 4L), ssd.ids); assertEquals(AlertDedupe.Kind.SIMILAR, ssd.kind)
        assertTrue(ssd.differences.any { it.startsWith("price:") } && ssd.differences.any { it.startsWith("condition:") })
        val hp = g.first { 8L in it.ids }
        assertEquals(AlertDedupe.Kind.SIMILAR, hp.kind); assertTrue(hp.differences.single().startsWith("stores:"))
        // different words or different excluded words are different alerts
        assertTrue(g.none { 5L in it.ids || 6L in it.ids || 7L in it.ids })
        // words are normalised, but not over-eagerly
        assertEquals(AlertDedupe.words("2.5\" SSD 1TB"), AlertDedupe.words("ssd 1 tb 2.5 inch"))
        assertTrue("cabin" in AlertDedupe.words("cabin tent") && "glass" in AlertDedupe.words("glasses glass"))
        assertEquals("up to \$125, new, all stores", AlertDedupe.describe(a[2]))
    }

    // ---------------- price protection ----------------
    @Test fun priceProtection() {
        val bb = PriceProtection.policyFor("bestbuy", "Best Buy")
        assertEquals(PriceProtection.Kind.ADJUST, bb.kind); assertEquals(15, bb.days)
        assertEquals(PriceProtection.Kind.RETURN, PriceProtection.policyFor("amazon", "Amazon").kind)
        val other = PriceProtection.policyFor("site:3", "Bob's Shop")
        assertEquals(30, other.days); assertTrue(other.summary.startsWith("Bob's Shop"))

        // adjustment: a $5 drop on $100 is worth asking for; returning for it is not
        assertTrue(PriceProtection.meaningful(PriceProtection.Kind.ADJUST, 100.0, 95.0))
        assertFalse(PriceProtection.meaningful(PriceProtection.Kind.ADJUST, 100.0, 98.5))
        assertFalse(PriceProtection.meaningful(PriceProtection.Kind.RETURN, 100.0, 95.0))
        assertTrue(PriceProtection.meaningful(PriceProtection.Kind.RETURN, 100.0, 89.0))
        assertTrue(PriceProtection.meaningful(PriceProtection.Kind.RETURN, 1000.0, 915.0))
        // notify once per real step down, not on every reading
        assertTrue(PriceProtection.shouldNotify(PriceProtection.Kind.ADJUST, 200.0, 180.0, null))
        assertFalse(PriceProtection.shouldNotify(PriceProtection.Kind.ADJUST, 200.0, 179.0, 180.0))
        assertTrue(PriceProtection.shouldNotify(PriceProtection.Kind.ADJUST, 200.0, 170.0, 180.0))

        val bought = 1_795_000_000_000L
        assertEquals(15, PriceProtection.daysLeft(bought, 15, bought))
        assertEquals(1, PriceProtection.daysLeft(bought, 15, bought + 14 * day + 1))
        assertEquals(0, PriceProtection.daysLeft(bought, 15, bought + 16 * day))
        val s1 = PriceProtection.status(PriceProtection.Kind.ADJUST, 200.0, bought, 15, 170.0, 170.0, false, bought + 3 * day)
        assertEquals(PriceProtection.State.DROPPED, s1.state); assertEquals("\$30.00 back is likely", s1.headline); assertEquals(12, s1.daysLeft)
        val s2 = PriceProtection.status(PriceProtection.Kind.ADJUST, 200.0, bought, 15, 199.0, 199.0, false, bought + 3 * day)
        assertEquals(PriceProtection.State.WATCHING, s2.state)
        val s3 = PriceProtection.status(PriceProtection.Kind.ADJUST, 200.0, bought, 15, 150.0, 150.0, false, bought + 20 * day)
        assertEquals(PriceProtection.State.ENDED, s3.state); assertTrue(s3.detail.contains("\$150.00"))
        assertEquals(PriceProtection.State.CLAIMED, PriceProtection.status(PriceProtection.Kind.ADJUST, 200.0, bought, 15, 150.0, 150.0, true, bought).state)
    }

    // ---------------- buy now or wait ----------------
    private fun insight(hist: List<Pt>, current: Double, now: Long, market: List<Pt> = emptyList(), list: Double? = null) = PriceInsight.analyze(hist, market, current, list, now)

    @Test fun buyOrWait() {
        // During Black Friday (2026: Nov 19-30): a genuine low on a TV -> buy now
        val bf = LocalDate.of(2026, 11, 29); val now = ts(bf)
        val usual = (10..60 step 5).map { Pt(now - it * day, 500.0) }
        val low = BuyAdvice.advise("Samsung 65\" QLED 4K TV", 399.0, insight(usual, 399.0, now, listOf(Pt(now, 480.0))), usual, bf, zone = utc)
        println(low); assertEquals(BuyAdvice.Call.BUY, low.call); assertEquals("blackfriday", low.waitFor?.id)
        // same sale, its usual price -> not a sale price yet
        val typical = BuyAdvice.advise("Samsung 65\" QLED 4K TV", 500.0, insight(usual, 500.0, now), usual, bf, zone = utc)
        println(typical); assertEquals(BuyAdvice.Call.EITHER, typical.call)
        // last year's Black Friday it was much cheaper -> hold on
        val lastBf = ts(LocalDate.of(2025, 11, 28))
        val withLastYear = usual + Pt(lastBf, 349.0)
        val ly = BuyAdvice.advise("Samsung 65\" QLED 4K TV", 450.0, insight(withLastYear, 450.0, now), withLastYear, bf, zone = utc)
        println(ly); assertEquals(BuyAdvice.Call.WAIT, ly.call); assertTrue(ly.reasons.first().contains("\$349.00"))

        // Early November: Black Friday is 13 days away, a typical price on headphones -> wait for it
        val nov6 = LocalDate.of(2026, 11, 6); val n2 = ts(nov6)
        val h2 = (10..60 step 5).map { Pt(n2 - it * day, 300.0) }
        val w = BuyAdvice.advise("Sony WH-1000XM5 headphones", 299.0, insight(h2, 299.0, n2), h2, nov6, zone = utc)
        println(w); assertEquals(BuyAdvice.Call.WAIT, w.call); assertTrue(w.headline.contains("Black Friday")); assertTrue(w.headline.contains("13 days"))
        // ...but a genuine low is a safe buy even then
        val m2 = listOf(Pt(n2, 320.0))
        val g = BuyAdvice.advise("Sony WH-1000XM5 headphones", 229.0, insight(h2, 229.0, n2, m2), h2, nov6, zone = utc)
        println(g); assertEquals(BuyAdvice.Call.BUY, g.call)

        // a pricing trick is never "buy"
        val apr = LocalDate.of(2026, 4, 20); val n3 = ts(apr)
        val trick = listOf(60 to 100.0, 45 to 101.0, 30 to 99.0, 20 to 100.0, 10 to 140.0, 5 to 140.0).map { (d, p) -> Pt(n3 - d * day, p) }
        val t = BuyAdvice.advise("Acme blender", 99.0, insight(trick, 99.0, n3, list = 165.0), trick, apr, zone = utc)
        println(t); assertEquals(BuyAdvice.Call.WAIT, t.call)
        // quiet season, usual price -> no rush; above usual -> wait; no history -> say so
        val h3 = (10..60 step 5).map { Pt(n3 - it * day, 80.0) }
        assertEquals(BuyAdvice.Call.EITHER, BuyAdvice.advise("Acme blender", 80.0, insight(h3, 80.0, n3), h3, apr, zone = utc).call)
        assertEquals(BuyAdvice.Call.WAIT, BuyAdvice.advise("Acme blender", 95.0, insight(h3, 95.0, n3), h3, apr, zone = utc).call)
        val none = BuyAdvice.advise("Acme blender", 80.0, insight(emptyList(), 80.0, n3), emptyList(), apr, zone = utc)
        assertEquals(BuyAdvice.Call.EITHER, none.call); assertEquals("Not enough history yet", none.headline)
        assertEquals(BuyAdvice.Call.EITHER, BuyAdvice.advise("Acme blender", 80.0, null, emptyList(), apr, zone = utc).call)
        // falling steadily -> wait
        val falling = (0..6).map { Pt(n3 - (30 - it * 5) * day, 100.0 - it * 3) }
        val f = BuyAdvice.advise("Acme blender", 80.0, insight(falling, 80.0, n3), falling, apr, zone = utc)
        println(f)
        assertNotEquals(BuyAdvice.Call.EITHER, f.call)
        // every advice has at least one reason the user can read
        listOf(low, typical, ly, w, g, t, none, f).forEach { assertTrue(it.reasons.isNotEmpty() && it.reasons.none { r -> r.isBlank() || r == "." }) }
    }

    /** A search result has no price history: during a sale the deal score (vs the other stores) decides. Found on the phone, 1.9.0. */
    @Test fun buyOrWaitWithoutHistory() {
        val cm = LocalDate.of(2026, 11, 30); val now = ts(cm)
        fun a(score: Int, trust: Int) = BuyAdvice.advise("Samsung 870 EVO 1TB SATA SSD", 199.99, insight(emptyList(), 199.99, now), emptyList(), cm, zone = utc, dealScore = score, trust = trust)
        val good = a(77, 74); println(good); assertEquals(BuyAdvice.Call.BUY, good.call); assertTrue(good.reasons.any { "deal score is 77" in it.lowercase() })
        val fair = a(60, 90); println(fair); assertEquals(BuyAdvice.Call.EITHER, fair.call); assertTrue(fair.headline.contains("fair"))
        val poor = a(35, 90); println(poor); assertEquals(BuyAdvice.Call.EITHER, poor.call); assertTrue(poor.headline.contains("not on this price"))
        val shady = a(85, 30); assertNotEquals(BuyAdvice.Call.BUY, shady.call)     // a great score the app doesn't trust is no reason to buy
        // outside a sale, no history: a strong score still reads as a good price
        val apr = LocalDate.of(2026, 4, 20)
        assertEquals(BuyAdvice.Call.BUY, BuyAdvice.advise("Acme blender", 50.0, insight(emptyList(), 50.0, ts(apr)), emptyList(), apr, zone = utc, dealScore = 80, trust = 90).call)
    }

    @Test fun sameProductSpacedCapacity() {
        // the listing Newegg had for $289.99 on the phone, against Amazon's
        assertTrue(Comparables.sameProduct("Samsung 870 EVO 1TB SATA 2.5\" Internal Solid State Drive (MZ-77E1T0B/AM)", "Samsung 870 EVO SATA 2.5\" 1 TB Internal Solid State Drive SSD"))
        assertFalse(Comparables.sameProduct("Samsung 870 EVO 1TB SATA SSD", "Samsung 870 EVO SATA 2 TB Internal SSD"))
        // only one side names the model code: matched from either side (Walmart's listing went missing from Newegg's deal page)
        val newegg = "Samsung 870 EVO SATA 2.5\" 1 TB Internal Solid State Drive SSD"; val walmart = "Samsung 870 EVO SATA 2.5\" SSD 1TB (MZ-77E1T0B/AM)"
        assertTrue(Comparables.sameProduct(newegg, walmart)); assertTrue(Comparables.sameProduct(walmart, newegg))
        // ...but a different model with a code is still a different product
        assertFalse(Comparables.sameProduct("Samsung 870 QVO SATA 2.5\" 1TB SSD (MZ-77Q1T0B/AM)", newegg))
    }

    // ---------------- Amazon, signed out (the mobile product page the app receives, captured 2026-11-29) ----------------
    @Test fun amazonSignedOutProductPage() {
        val html = java.util.zip.GZIPInputStream(fixture("live_amazon_mobile.html.gz").inputStream()).bufferedReader().readText()
        val url = "https://www.amazon.com/dp/B08QBJ2YMG"
        val d = com.dealhunter.app.net.ReviewPages.parse(Jsoup.parse(html, url), html, url)
        println("rating=${d.average} count=${d.count} reviews=${d.reviews.size} stars=${d.stars} aspects=${d.aspects.size} notes=${d.notes}")
        assertEquals(4.8, d.average!!, 0.001)
        assertEquals(45_754, d.count)
        // signed out, Amazon shows no review text ("Sign in to see customer reviews"): the report says how to get them
        assertTrue(d.reviews.isEmpty())
        assertTrue(d.notes.any { it.contains("signed-in") })
    }

    // ---------------- Best Buy's late-2026 search page (hidden browser, not on screen: only the first card is built) ----------------
    @Test fun bestBuySearchPage2026() {
        val html = java.util.zip.GZIPInputStream(fixture("bestbuy_search_2026-11.html.gz").inputStream()).bufferedReader().readText()
        val u = "https://www.bestbuy.com/site/searchpage.jsp?st=1tb+ssd"
        val got = Extract.parse(Jsoup.parse(html, u), u, null)
        got.forEach { println("${it.itemId} ${it.price} list=${it.listPrice} typ=${it.typicalPrice} ship=${it.shipping} ${it.title.take(70)} ${it.url.take(80)}") }
        val samsung = got.single { it.itemId == "6680742" }
        assertEquals(179.99, samsung.price, 0.001)
        assertTrue(samsung.title.startsWith("Samsung - Internal SSD 990 1TB"))
        assertEquals(229.99, samsung.typicalPrice!!, 0.001)
        assertTrue(samsung.url.contains("/sku/6680742") || samsung.url.contains("6680742"))
        // loading placeholders are never read as products
        assertTrue(got.all { it.title.length > 10 && it.price > 1 })
    }

    // ---------------- same product, other stores ----------------
    private fun offers(): List<OtherStores.Offer> {
        val out = ArrayList<OtherStores.Offer>()
        var i = 0L
        for (f in fixtureFiles { f -> f.name.contains("__2-5-ssd-1tb__") }) {
            val host = f.name.substringBefore("__"); val id = host.removePrefix("www.").substringBefore('.')
            val html = java.util.zip.GZIPInputStream(f.inputStream()).bufferedReader().readText()
            Extract.parse(Jsoup.parse(html, "https://$host/search"), "https://$host/search", null).take(40).forEach {
                out += OtherStores.Offer(i++, id, id, it.title, it.price, it.price + (it.shipping ?: 0.0), it.condition, it.inStock, 80, it.url, 0)
            }
        }
        return out
    }

    @Test fun sameProductAtOtherStores() {
        val pool = offers()
        println("pool=${pool.size} stores=${pool.map { it.storeId }.toSet()}")
        var matched = 0
        for (t in pool.filter { Regex("(?i)samsung 870|crucial mx500|wd blue|sandisk|pny|kingston|teamgroup|silicon power").containsMatchIn(it.title) }.distinctBy { it.title.take(30) }) {
            val r = OtherStores.find(t, pool)
            if (r.offers.isEmpty()) continue
            matched++
            println("${t.storeId} ${t.landed} ${t.title.take(70)}")
            r.offers.forEach { println("   = ${it.storeId} ${it.landed} ${it.title.take(70)}") }
            // the same brand and the same capacity, always
            val brand = Comparables.tokens(t.title).first()
            r.offers.forEach { o ->
                assertTrue("brand: ${t.title} vs ${o.title}", brand in Comparables.tokens(o.title))
                assertTrue("one per store", r.offers.count { it.storeId == o.storeId } == 1)
                assertNotEquals(t.storeId, o.storeId)
            }
        }
        println("targets with matches: $matched")
        assertTrue(matched >= 3)

        // hand-made cases: same model, different words; different models; capacities; accessories; trust
        fun o(store: String, title: String, p: Double, trust: Int = 80, cond: String = "NEW") = OtherStores.Offer(0, store, store, title, p, p, cond, true, trust, "https://$store/${title.hashCode()}", 0)
        val target = o("amazon", "Samsung 870 EVO 1TB 2.5 Inch SATA III Internal SSD (MZ-77E1T0B/AM)", 89.99)
        val pool2 = listOf(
            o("walmart", "SAMSUNG 870 EVO 1TB SATA 2.5\" Internal Solid State Drive MZ-77E1T0B", 84.99),
            o("newegg", "Samsung 870 EVO 2TB 2.5\" SATA III SSD MZ-77E2T0B/AM", 149.99),
            o("bestbuy", "Samsung 870 QVO 1TB SATA 2.5\" Internal SSD", 79.99),
            o("ebay", "Samsung 870 EVO 1TB SSD MZ-77E1T0B", 60.0, trust = 20),
            o("bh", "Crucial MX500 1TB 3D NAND SATA 2.5 Inch Internal SSD", 69.99),
            o("walmart", "Samsung 870 EVO 1TB 2.5\" SSD Renewed", 70.0, cond = "REFURB"),
            o("staples", "Samsung 870 EVO 1TB SATA 2.5\" SSD Bundle with USB Enclosure", 95.0),
        )
        val r2 = OtherStores.find(target, pool2)
        println(r2)
        assertEquals(listOf("walmart"), r2.offers.map { it.storeId })
        assertEquals(84.99, r2.cheapest!!.landed, 0.001); assertEquals(5.0, r2.saving, 0.001)
        assertTrue(OtherStores.find(r2.offers.first().copy(landed = 50.0, price = 50.0, storeId = "x"), listOf(target)).thisIsLowest)
    }
}
