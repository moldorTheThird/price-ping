import com.dealhunter.app.engine.*
import com.dealhunter.app.net.*
import org.junit.Assert.*
import org.junit.Test

/** A price limit hides listings - it must not hide the market they are measured against. */
class BudgetTest {
    private fun c(id: String, price: Double, title: String = "Crucial BX500 1TB 2.5\" SATA SSD") =
        Candidate("amazon", "Amazon", 0.9, RawListing(id, "$title $id", price, 0.0, url = "https://a.example/$id", marketplace = false, condition = "NEW"))

    @Test fun overBudgetListingsStillSetTheTypicalPrice() {
        val market = listOf(150.0, 155.0, 160.0, 165.0, 170.0, 158.0).mapIndexed { i, p -> c("m$i", p) }
        val deal = c("deal", 110.0)
        val inp = PipelineInput(query = "BX500 1TB SSD", maxPrice = 125.0)
        val r = Pipeline.evaluate(market + deal, inp)
        assertEquals("only the in-budget listing is shown", listOf(110.0), r.evaluated.map { it.raw.price })
        val e = r.evaluated.single()
        assertTrue("reference ${e.reference} should come from the whole market", e.reference!! > 145.0)
        assertTrue("a 30% saving should score as a deal, got ${e.finalScore}", e.finalScore >= 65)
        assertEquals(6, r.dropped["outside price range"])
        assertTrue("market median includes the over-budget listings", r.marketMedian!! > 145.0)
    }

    @Test fun belowMinimumIsStillExcludedCompletely() {
        val market = listOf(150.0, 155.0, 160.0).mapIndexed { i, p -> c("m$i", p) }
        val r = Pipeline.evaluate(market + c("cheap", 20.0), PipelineInput(query = "BX500 1TB SSD", minPrice = 50.0))
        assertTrue(r.evaluated.none { it.raw.price < 50.0 })
    }
}
