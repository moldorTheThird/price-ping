import com.dealhunter.app.engine.*
import com.dealhunter.app.net.Extract
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Discover search: what the user types, and filters / sorts over real store results scored by the real pipeline. */
class DealSearchTest {
    @Test fun typedFiltersBecomeFilters() {
        fun p(s: String) = DealSearch.parse(s)
        assertEquals(DealSearch.Parsed("4k monitor", maxPrice = 300.0), p("4k monitor under \$300"))
        assertEquals(DealSearch.Parsed("4k monitor", maxPrice = 300.0), p("4K monitor below 300").let { it.copy(text = it.text.lowercase()) })
        assertEquals(DealSearch.Parsed("thinkpad", 200.0, 400.0, "USED"), p("used thinkpad \$200-\$400"))
        assertEquals(DealSearch.Parsed("ipad", condition = "REFURB"), p("refurbished iPad").let { it.copy(text = it.text.lowercase()) })
        assertEquals(DealSearch.Parsed("lego", 50.0, 100.0), p("LEGO between 50 and 100").let { it.copy(text = it.text.lowercase()) })
        assertEquals(DealSearch.Parsed("gaming laptop", minPrice = 1000.0), p("gaming laptop over \$1k"))
        assertEquals(DealSearch.Parsed("tv", 300.0, 500.0), p("tv \$500-\$300"))          // swapped range
        // product words are not prices
        assertEquals(DealSearch.Parsed("2-pack 12 in pans 1tb"), p("2-pack 12 in pans 1tb"))
        assertEquals(DealSearch.Parsed("ssd 1tb 2.5"), p("ssd 1tb 2.5"))
        assertEquals(DealSearch.Parsed("airpods pro 2"), p("AirPods Pro 2").let { it.copy(text = it.text.lowercase()) })
    }

    @Test fun feedMatching() {
        assertTrue(DealSearch.matches("Samsung 870 EVO 1TB 2.5\" SATA SSD", "samsung ssd"))
        assertTrue(DealSearch.matches("Sony WH-1000XM5 Headphones", "sony headphone"))     // plural / singular
        assertFalse(DealSearch.matches("Samsung 870 EVO 1TB", "samsung monitor"))
        assertFalse(DealSearch.matches("anything", " "))
    }

    private fun storeResults(): List<DealSearch.Hit> {
        val cands = ArrayList<Candidate>()
        for (f in fixtureFiles { f -> f.name.contains("__2-5-ssd-1tb__") }) {
            val host = f.name.substringBefore("__")
            val html = java.util.zip.GZIPInputStream(f.inputStream()).bufferedReader().readText()
            val id = host.removePrefix("www.").substringBefore('.')
            Extract.parse(Jsoup.parse(html, "https://$host/search"), "https://$host/search", null).take(40)
                .forEach { cands += Candidate(id, id.replaceFirstChar { it.uppercase() }, 0.85, it) }
        }
        val r = Pipeline.evaluate(cands, PipelineInput(query = "2.5\" SSD 1TB", sensitivity = 50))
        return DealSearch.hits(r.evaluated)
    }

    @Test fun sortsAndFiltersOverRealStoreResults() {
        val hits = storeResults()
        println("hits=${hits.size} stores=${DealSearch.storeCounts(hits)}")
        assertTrue(hits.size >= 20)
        val none = DealSearch.Filters()
        val best = DealSearch.apply(hits, none, DealSearch.Sort.BEST)
        assertEquals(hits.size, best.size)
        assertTrue(best.zipWithNext().all { (a, b) -> a.score >= b.score })
        val low = DealSearch.apply(hits, none, DealSearch.Sort.PRICE_LOW)
        assertTrue(low.zipWithNext().all { (a, b) -> a.landed <= b.landed })
        val high = DealSearch.apply(hits, none, DealSearch.Sort.PRICE_HIGH)
        assertTrue(high.zipWithNext().all { (a, b) -> a.landed >= b.landed })
        val disc = DealSearch.apply(hits, none, DealSearch.Sort.DISCOUNT)
        assertTrue(disc.zipWithNext().all { (a, b) -> (a.saving ?: -1.0) >= (b.saving ?: -1.0) })
        assertTrue("some results have a known saving", hits.any { it.saving != null })
        val trust = DealSearch.apply(hits, none, DealSearch.Sort.TRUST)
        assertTrue(trust.zipWithNext().all { (a, b) -> a.trust >= b.trust })
        best.take(5).forEach { println("  ${it.score} ${it.storeName} ${it.landed} ${it.savingPct}% ${it.title.take(60)}") }

        val cap = DealSearch.apply(hits, none.copy(maxPrice = 100.0), DealSearch.Sort.BEST)
        assertTrue(cap.isNotEmpty() && cap.all { it.landed <= 100.0 })
        val range = DealSearch.apply(hits, none.copy(minPrice = 60.0, maxPrice = 120.0), DealSearch.Sort.PRICE_LOW)
        assertTrue(range.all { it.landed in 60.0..120.0 })
        val store = DealSearch.storeCounts(hits).first().first
        assertTrue(DealSearch.apply(hits, none.copy(stores = setOf(store)), DealSearch.Sort.BEST).all { it.storeId == store })
        assertTrue(DealSearch.apply(hits, none.copy(inStockOnly = true), DealSearch.Sort.BEST).all { it.inStock })
        assertTrue(DealSearch.apply(hits, none.copy(freeShippingOnly = true), DealSearch.Sort.BEST).all { it.shipping == 0.0 })
        val used = DealSearch.apply(hits, none.copy(condition = "NEW"), DealSearch.Sort.BEST)
        assertTrue(used.all { it.condition == "NEW" || it.condition == "UNKNOWN" })
        assertEquals(3, none.copy(maxPrice = 1.0, inStockOnly = true, condition = "USED").active)
    }
}
