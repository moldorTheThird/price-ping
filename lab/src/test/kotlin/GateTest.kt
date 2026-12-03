import com.dealhunter.app.engine.*
import com.dealhunter.app.net.RawListing
import org.junit.Assert.*
import org.junit.Test

/** 2.0.0: price verification, the notification gate (real discount, no repeats) and the chart dots. */
class GateTest {
    private val now = 1_795_000_000_000L
    private val H = 3_600_000L

    // ---------------- card price vs the store's page ----------------
    @Test fun judgeCardAgainstPage() {
        assertEquals(PriceVerify.Kind.CONFIRMED, PriceVerify.judge(99.99, 99.99).kind)
        assertEquals(PriceVerify.Kind.CONFIRMED, PriceVerify.judge(99.99, 100.49).kind)          // inside 2%
        val up = PriceVerify.judge(99.0, 149.0)                                                   // the reported Newegg case
        assertEquals(PriceVerify.Kind.CORRECTED, up.kind); assertEquals(149.0, up.price, 0.001); assertTrue(up.note, up.note.contains("$99.00") && up.note.contains("$149.00"))
        assertEquals(PriceVerify.Kind.CORRECTED, PriceVerify.judge(120.0, 99.0).kind)             // cheaper on the page: good news, still corrected
        assertEquals(PriceVerify.Kind.UNKNOWN, PriceVerify.judge(99.0, null).kind)
        assertEquals(PriceVerify.Kind.UNKNOWN, PriceVerify.judge(99.0, 4.99).kind)                // a $4.99 accessory price is not evidence
        assertEquals(PriceVerify.Kind.UNKNOWN, PriceVerify.judge(99.0, 999.0).kind)
    }

    @Test fun rememberedMismatchAppliesWhileTheCardIsUnchanged() {
        val t = PriceVerify.Truth(99.0, 149.0, now - 5 * H)
        assertEquals(149.0, PriceVerify.remembered(99.0, t, now)!!, 0.001)
        assertNull(PriceVerify.remembered(89.0, t, now))                                          // the card changed: forget it
        assertNull(PriceVerify.remembered(99.0, t, now + 4 * 86_400_000L))                        // older than 3 days
        assertNull(PriceVerify.remembered(99.0, null, now))
    }

    @Test fun unreliableStoresNeedProof() {
        assertFalse(PriceVerify.needsProof(3, 1))      // too few checks
        assertFalse(PriceVerify.needsProof(9, 1))      // 10%
        assertTrue(PriceVerify.needsProof(4, 2))       // 33%
    }

    // ---------------- the notification gate ----------------
    private fun listing(id: String, price: Double, store: String = "s$id") =
        Candidate(store, store, 0.9, RawListing(itemId = id, title = "Samsung 990 EVO 1TB NVMe SSD", price = price, shipping = 0.0, condition = "NEW", url = "https://$store.example/p/$id", marketplace = false))

    private fun evaluate(prices: List<Double>) =
        Pipeline.evaluate(prices.mapIndexed { i, p -> listing("a$i", p) }, PipelineInput(query = "samsung 990 evo 1tb")).evaluated

    @Test fun onlyARealDiscountIsAnnounced() {
        val ev = evaluate(listOf(100.0, 101.0, 102.0, 100.0, 99.0, 103.0, 100.0, 78.0, 94.0))
        val deep = ev.first { it.raw.price == 78.0 }; val shallow = ev.first { it.raw.price == 94.0 }; val plain = ev.first { it.raw.price == 101.0 }
        assertTrue(AlertGate.evidence(deep, emptyList(), 50).any { it.contains("below the typical price") })
        assertTrue("6% below is not a deal: ${AlertGate.evidence(shallow, emptyList(), 50)}", AlertGate.evidence(shallow, emptyList(), 50).isEmpty())
        assertTrue(AlertGate.evidence(plain, emptyList(), 50).isEmpty())
        // a stricter alert wants more, an eager one less
        assertEquals(0.20, AlertGate.minDiscount(0), 0.001); assertEquals(0.14, AlertGate.minDiscount(50), 0.001); assertEquals(0.08, AlertGate.minDiscount(100), 0.001)
        assertTrue(AlertGate.evidence(shallow, emptyList(), 100).isEmpty())          // even Eager (8%) wants more than 6%
        assertTrue(AlertGate.evidence(deep, emptyList(), 0).any { it.contains("below the typical price") })   // 22% clears even Strict (20%)
    }

    @Test fun historyCanJustifyANotificationToo() {
        val ev = evaluate(listOf(100.0, 100.0, 100.0))              // no market gap (all equal), but the price is a new low for this listing
        val e = ev.first()
        val hist = listOf(120.0, 118.0, 121.0, 119.0, 120.0, 122.0)
        assertTrue(AlertGate.evidence(e, hist, 50).any { it.contains("lowest price seen") })
        assertTrue(AlertGate.evidence(e, listOf(100.0, 101.0), 50).isEmpty())
    }

    @Test fun repeatsNeedAFurtherDropAndTime() {
        assertTrue(AlertGate.repeatOk(null, 0, 100.0, now))
        assertFalse(AlertGate.repeatOk(100.0, now - 30 * H, 99.0, now))            // 1% lower: not news
        assertFalse(AlertGate.repeatOk(100.0, now - 2 * H, 80.0, now))             // 20% lower, but 2 hours ago
        assertTrue(AlertGate.repeatOk(100.0, now - 30 * H, 85.0, now))
        assertFalse(AlertGate.repeatOk(20.0, now - 30 * H, 18.5, now))             // under $3 and under 10%
    }

    @Test fun theSameProductAtAnotherStoreIsNotAnnouncedTwice() {
        val recent = listOf(AlertGate.Recent("Samsung 990 EVO 1TB NVMe SSD", 80.0, now - 5 * H))
        assertTrue(AlertGate.covered("Samsung 990 EVO 1TB NVMe M.2 SSD", 82.0, recent, now))        // 2.5% more: same news
        assertFalse(AlertGate.covered("Samsung 990 EVO 1TB NVMe M.2 SSD", 70.0, recent, now))       // cheaper: new news
        assertFalse(AlertGate.covered("Samsung 990 EVO 2TB NVMe M.2 SSD", 82.0, recent, now))       // different size
        assertFalse(AlertGate.covered("Samsung 990 EVO 1TB NVMe M.2 SSD", 82.0, recent, now + 4 * 86_400_000L))
    }

    // ---------------- the chart dots ----------------
    private fun item(ref: Long, store: String, title: String, landed: Double, score: Int = 60, trust: Int = 80, cond: String = "NEW") =
        ChartDots.Item(ref, store, store, title, landed, score, trust, cond, true, "https://$store.example/$ref", now)

    @Test fun dotsShowTheSameProductAndSimilarOnesAtOtherStores() {
        val target = item(1, "newegg", "Samsung 990 EVO 1TB NVMe M.2 SSD", 100.0)
        val pool = listOf(
            item(2, "amazon", "Samsung 990 EVO 1TB NVMe M.2 SSD", 95.0),                    // same product
            item(3, "amazon", "Samsung 990 EVO 1TB NVMe M.2 SSD", 99.0),                    // same store, dearer: only the cheapest shows
            item(4, "bestbuy", "Samsung 990 EVO 1TB PCIe 4.0 NVMe SSD", 110.0),             // same product, other wording
            item(5, "walmart", "WD Black SN770 1TB NVMe M.2 SSD", 90.0),                    // similar
            item(6, "ebay", "Samsung 990 EVO 2TB NVMe M.2 SSD", 150.0),                      // other size: neither
            item(7, "ebay", "Samsung 990 EVO 1TB NVMe M.2 SSD (used)", 70.0, cond = "USED"),    // other condition
            item(8, "newegg", "Samsung 990 EVO 1TB NVMe M.2 SSD", 60.0),                    // the same store as the listing itself
            item(9, "shady", "Samsung 990 EVO 1TB NVMe M.2 SSD", 40.0, trust = 20),         // distrusted
            item(10, "target", "Crucial MX500 1TB SATA 2.5 SSD", 70.0),                      // SATA: another class
        )
        val dots = ChartDots.find(target, pool)
        val by = dots.associateBy { it.item.ref }
        assertEquals(setOf(2L, 4L, 5L), by.keys)
        assertTrue(by[2]!!.same); assertTrue(by[4]!!.same); assertFalse(by[5]!!.same)
        assertEquals(-5.0, by[2]!!.diff, 0.001)
    }
}

class MultiSizeTest {
    @Test fun listingsWithSeveralSizesAreAmbiguous() {
        val multi = listOf(
            "Kingchuxing NVMe M.2 SSD 2TB 4TB PCIe Gen 3 x4 Internal Solid State Drive LOT",
            "Fanxiang M.2 NVME Gen 4 Internal 1TB 2TB 4TB SSD Lot HeatSink 7300MBS",
            "WD Blue SATA SSD 1TB / 2TB 2.5 inch",
        )
        val single = listOf(
            "Samsung 990 PRO 2TB NVMe M.2 SSD", "PNY CS900 2.5\" 1TB SATA III SSD", "Dell Inspiron Laptop 16GB RAM 512GB SSD",
            "Crucial P3 Plus 2TB PCIe 4.0 NVMe SSD up to 5000MB/s", "SanDisk 128GB microSD card", "Lenovo ThinkPad 32GB 1TB SSD Windows 11",
        )
        multi.forEach { assertTrue("multi-size: $it", com.dealhunter.app.engine.Credibility.multiSize(it)) }
        single.forEach { assertFalse("single size: $it", com.dealhunter.app.engine.Credibility.multiSize(it)) }
    }
}
