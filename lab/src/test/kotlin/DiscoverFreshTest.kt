import com.dealhunter.app.engine.DiscoverFresh
import com.dealhunter.app.engine.DiscoverFresh.Passed
import com.dealhunter.app.engine.DiscoverFresh.Shown
import org.junit.Assert.*
import org.junit.Test

/** 2.6.2: pulling down on Discover brings deals the user has not looked at. Made-up products. */
class DiscoverFreshTest {
    private val now = 1_795_000_000_000L
    private val day = 86_400_000L
    private fun shown(key: String, ts: Long = now, price: Double = 49.99, store: String? = "Amazon", title: String = "Acme Rocket 1TB Solid State Drive $key") =
        Shown(key, ts, price, store, title)

    @Test fun whatWasLookedAtIsRecognisedEvenInAnotherSitesWords() {
        val p = Passed(listOf(shown("a", title = "Acme Rocket 1TB Portable Solid State Drive")))
        assertTrue(p.has("a", "anything", null, 1.0))
        assertTrue("same product, same price, another wording", p.has("zz", "Acme Rocket 1TB Solid State Portable Drive for $50", "Amazon", 49.99))
        assertFalse("a lower price is a new deal", p.has("zz", "Acme Rocket 1TB Portable Solid State Drive", "Amazon", 39.99))
        assertFalse("a different size is a different deal", p.has("zz", "Acme Rocket 2TB Portable Solid State Drive", "Amazon", 49.99))
        assertFalse(Passed(emptyList()).has("a", "Acme", null, 1.0))
    }

    @Test fun newGoodDealsComeFirstAndLookedAtOnesLast() {
        fun t(passed: Boolean, score: Int, arrived: Boolean) = DiscoverFresh.tier(passed, false, score, arrived)
        assertTrue(t(false, 70, true) < t(false, 90, false))
        assertTrue(t(false, 60, false) < t(false, 59, true))
        assertTrue("anything unseen before anything already looked at", t(false, 10, false) < t(true, 99, true))
        assertEquals("before the first pull the order is by score alone", DiscoverFresh.tier(false, true, 10, false), DiscoverFresh.tier(false, true, 99, true))
    }

    @Test fun theMemoryRoundTripsStaysSmallAndForgetsOldDeals() {
        val a = listOf(shown("a", title = "Tab\tand\nnewline"), shown("b", store = null))
        val back = DiscoverFresh.decode(DiscoverFresh.encode(a))
        assertEquals(listOf("a", "b"), back.map { it.key })
        assertEquals("Tab and newline", back[0].title)
        assertNull(back[1].store)
        assertEquals(emptyList<Shown>(), DiscoverFresh.decode("rubbish\n\n"))
        val merged = DiscoverFresh.add(listOf(shown("old", now - 9 * day), shown("a", now - day)), listOf(shown("a", now)), now)
        assertEquals(listOf("a"), merged.map { it.key })
        assertEquals(now, merged[0].ts)
        assertEquals(1_000, DiscoverFresh.add(emptyList(), (0 until 1_500).map { shown("k$it", now - it) }, now).size)
    }
}
