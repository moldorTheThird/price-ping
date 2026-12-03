import com.dealhunter.app.engine.*
import com.dealhunter.app.net.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/**
 * Randomised invariants for the whole judging pipeline. Thousands of generated markets (messy titles, ranges, auctions, scams,
 * out-of-stock items, odd prices); whatever goes in, these must always hold.
 */
class PipelinePropertyTest {
    private val brands = listOf("Samsung", "Sony", "Dyson", "DEWALT", "Apple", "Logitech", "Crucial", "ASUS", "Generic", "Fanxiang")
    private val nouns = listOf("SSD 1TB NVMe", "Wireless Headphones", "Cordless Drill", "Vacuum Cleaner", "Gaming Mouse", "Monitor 27 inch", "Laptop 16GB", "Router AX3000")
    private val junkWords = listOf("replica", "read description", "for display", "case only", "AAA+", "refurbished", "open box", "new sealed", "1:1", "with coupon", "ships from China")
    private val stores = listOf("ebay" to 0.7, "amazon" to 0.9, "newegg" to 0.8, "walmart" to 0.85, "bhphoto" to 0.9, "microcenter" to 0.85, "costco" to 0.9, "lowes" to 0.9)

    private fun market(r: Random, query: String, n: Int): List<Candidate> {
        val base = 20 + r.nextDouble() * 900
        return (0 until n).map { i ->
            val (sid, rel) = stores[r.nextInt(stores.size)]
            val junk = if (r.nextInt(6) == 0) " " + junkWords[r.nextInt(junkWords.size)] else ""
            val price = when (r.nextInt(12)) { 0 -> base * 0.05; 1 -> base * 4; 2 -> 0.5; 3 -> Double.NaN; else -> base * (0.7 + r.nextDouble() * 0.6) }
            val ship = when (r.nextInt(5)) { 0 -> null; 1 -> 0.0; 2 -> -3.0; else -> r.nextDouble() * 20 }
            Candidate(
                sid, sid, rel,
                RawListing(
                    itemId = "$sid-$i-${r.nextInt(1000)}", title = "$query ${brands[r.nextInt(brands.size)]} M${r.nextInt(900)}X$junk",
                    price = price, priceMax = if (r.nextInt(8) == 0) price * 1.8 else null, shipping = ship,
                    listPrice = if (r.nextInt(3) == 0) price * (1 + r.nextDouble() * 4) else null, inStock = r.nextInt(10) != 0,
                    condition = listOf("NEW", "NEW", "USED", "REFURB", "UNKNOWN")[r.nextInt(5)], url = "https://$sid.example/$i",
                    marketplace = listOf(true, false, null)[r.nextInt(3)], auction = r.nextInt(15) == 0,
                    itemRating = if (r.nextBoolean()) r.nextDouble() * 5 else null, ratingCount = if (r.nextBoolean()) r.nextInt(5000) else null,
                    badges = if (r.nextInt(8) == 0) listOf("estimated-value") else emptyList(), blurb = junk,
                ),
                membership = sid == "costco",
            )
        }
    }

    @Test fun invariantsHoldOnThousandsOfRandomMarkets() {
        val r = Random(20261128)
        var listings = 0
        repeat(3000) { case ->
            val noun = nouns[r.nextInt(nouns.size)]
            val cands = market(r, noun, 1 + r.nextInt(40))
            val inp = PipelineInput(query = noun, sensitivity = r.nextInt(101), minPrice = if (r.nextInt(4) == 0) 10.0 else null, maxPrice = if (r.nextInt(4) == 0) 800.0 else null)
            val res = try { Pipeline.evaluate(cands, inp) } catch (e: Throwable) { throw AssertionError("case $case crashed: $e", e) }
            listings += res.evaluated.size
            val keys = res.evaluated.map { it.key }
            assertEquals("duplicate keys in case $case", keys.size, keys.toSet().size)
            for (e in res.evaluated) {
                assertTrue("score ${e.finalScore} out of range (case $case)", e.finalScore in 0..100)
                assertTrue("trust ${e.trust.score} out of range", e.trust.score in 0..100)
                assertTrue("deal ${e.deal.score} out of range", e.deal.score in 0..100)
                assertTrue("price ${e.raw.price} invalid but kept", e.raw.price.isFinite() && e.raw.price >= 0.99)
                assertTrue("landed < price", e.landed >= e.raw.price - 1e-9)
                assertTrue("final score above deal score", e.finalScore <= e.deal.score)
                if (!e.raw.inStock) assertFalse("out of stock must never notify", e.notifiable)
                if (e.raw.auction) assertFalse("auction must never notify", e.notifiable)
                if (e.raw.priceMax != null && e.raw.priceMax!! > e.raw.price * 1.10) assertFalse("range price must never notify", e.notifiable)
                if (e.trust.score < 45) assertFalse("low trust must never notify", e.notifiable)
                if (inp.minPrice != null) assertTrue(e.raw.price >= inp.minPrice!!)
                if (inp.maxPrice != null) assertTrue(e.raw.price <= inp.maxPrice!!)
                assertTrue("negative shipping kept", (e.raw.shipping ?: 0.0) >= 0.0)
            }
            // deterministic: same input, same output
            val again = Pipeline.evaluate(cands, inp)
            assertEquals("non-deterministic (case $case)", res.evaluated.map { it.key to it.finalScore }, again.evaluated.map { it.key to it.finalScore })
        }
        assertTrue("generator produced too few listings: $listings", listings > 5000)
    }

    @Test fun dismissedListingsNeverReturnWhateverTheirPrice() {
        val r = Random(7)
        repeat(300) {
            val cands = market(r, "SSD 1TB NVMe", 12)
            val base = Pipeline.evaluate(cands, PipelineInput(query = "SSD 1TB NVMe"))
            if (base.evaluated.isEmpty()) return@repeat
            val gone = base.evaluated.first()
            val cheaper = cands.map { c -> if (ItemKey.canonical(c.sourceId, c.raw) == gone.key) c.copy(raw = c.raw.copy(price = maxOf(1.0, c.raw.price * 0.5))) else c }
            val res = Pipeline.evaluate(cheaper, PipelineInput(query = "SSD 1TB NVMe", dismissedKeys = setOf(gone.key), dismissedFingerprints = setOf(gone.fingerprint)))
            assertTrue("dismissed listing came back", res.evaluated.none { it.key == gone.key || it.fingerprint == gone.fingerprint })
        }
    }

    @Test fun lowerPriceNeverLowersTheDealScore() {
        val r = Random(99)
        var checked = 0
        repeat(400) {
            val cands = market(r, "Wireless Headphones", 10).filter { it.raw.price.isFinite() && it.raw.price > 5 && it.raw.inStock && it.raw.priceMax == null && !it.raw.auction }
            val inp = PipelineInput(query = "Wireless Headphones")
            val base = Pipeline.evaluate(cands, inp).evaluated
            val target = base.firstOrNull { it.raw.condition == "NEW" && it.raw.listPrice == null } ?: return@repeat
            val cheaper = cands.map { c -> if (ItemKey.canonical(c.sourceId, c.raw) == target.key) c.copy(raw = c.raw.copy(price = c.raw.price * 0.9)) else c }
            val after = Pipeline.evaluate(cheaper, inp).evaluated.firstOrNull { it.key == target.key } ?: return@repeat
            assertTrue("10% cheaper lowered the deal score ${target.deal.score} -> ${after.deal.score}", after.deal.score >= target.deal.score - 3)
            checked++
        }
        assertTrue("only $checked monotonic checks ran", checked > 50)
    }

    @Test fun hostileTitlesNeverCrashParsersOrKeys() {
        val r = Random(5)
        val weird = listOf("", " ", "\u0000", "💥".repeat(300), "<script>alert(1)</script>", "a".repeat(5000), "$$$ 1,2,3 $", "null", "SSD\n1TB\tNVMe", "ＳＳＤ １ＴＢ")
        repeat(500) {
            val t = weird[r.nextInt(weird.size)] + (if (r.nextBoolean()) " 1TB SSD" else "")
            val c = Candidate("ebay", "ebay", 0.7, RawListing(itemId = t.take(20), title = t, price = 10.0 + r.nextInt(500), url = "https://x.example/$it"))
            Pipeline.evaluate(listOf(c, c.copy(raw = c.raw.copy(itemId = "other"))), PipelineInput(query = "SSD 1TB"))
            ItemKey.canonical("ebay", c.raw); ItemKey.fingerprint("ebay", t); Comparables.tokens(t)
        }
    }
}
