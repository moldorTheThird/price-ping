import com.dealhunter.app.engine.PriceInsight
import com.dealhunter.app.engine.PriceInsight.Pt
import com.dealhunter.app.engine.PriceInsight.Verdict
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PriceInsightTest {
    private val day = 86_400_000L
    private val now = 1_795_000_000_000L
    private fun series(vararg p: Pair<Int, Double>) = p.map { (d, v) -> Pt(now - d * day, v) }

    @Test fun raiseThenDiscountIsCalledOut() {
        // $100 for weeks, pushed to $140 ten days ago, now "40% off" back to $99
        val h = series(60 to 100.0, 45 to 101.0, 30 to 99.0, 20 to 100.0, 10 to 140.0, 5 to 140.0)
        val r = PriceInsight.analyze(h, emptyList(), 99.0, 165.0, now)
        assertEquals(Verdict.SUSPICIOUS, r.verdict)
        assertTrue(r.findings.any { it.kind == "hike-then-cut" && it.bad == true })
    }

    @Test fun wasPriceNeverChargedIsCalledOut() {
        val h = series(40 to 80.0, 30 to 79.0, 20 to 81.0, 10 to 80.0)
        val r = PriceInsight.analyze(h, emptyList(), 79.0, 149.0, now)
        assertEquals(Verdict.SUSPICIOUS, r.verdict)
        assertTrue(r.findings.any { it.kind == "never-charged" })
    }

    @Test fun genuineLowIsARealDeal() {
        val h = series(50 to 200.0, 40 to 205.0, 30 to 199.0, 20 to 202.0, 10 to 200.0)
        val m = series(30 to 210.0, 10 to 205.0, 0 to 205.0)
        val r = PriceInsight.analyze(h, m, 159.0, 199.0, now)
        assertEquals(Verdict.REAL_DEAL, r.verdict)
        assertEquals(159.0, r.low!!, 0.001)
        assertTrue(r.findings.any { it.kind == "below-market" && it.bad == false })
    }

    @Test fun ordinaryAndPricierAreSaidPlainly() {
        val h = series(50 to 100.0, 40 to 100.0, 30 to 100.0, 20 to 100.0, 10 to 100.0)
        assertEquals(Verdict.TYPICAL, PriceInsight.analyze(h, emptyList(), 100.0, null, now).verdict)
        assertEquals(Verdict.ABOVE_USUAL, PriceInsight.analyze(h, emptyList(), 115.0, null, now).verdict)
    }

    @Test fun newListingsAreTooEarlyButStillComparedToTheMarket() {
        val r = PriceInsight.analyze(emptyList(), series(1 to 120.0, 0 to 120.0), 90.0, 300.0, now)
        assertEquals(Verdict.TOO_EARLY, r.verdict)
        assertTrue(r.findings.any { it.kind == "below-market" }); assertTrue(r.findings.any { it.kind == "inflated-list" })
        assertTrue(r.headline.startsWith("Below the market"))
    }

    @Test fun wholeMarketMovingIsNotCreditedToTheStore() {
        val h = series(30 to 100.0, 25 to 98.0, 10 to 90.0, 5 to 85.0)
        val m = series(30 to 100.0, 25 to 100.0, 5 to 85.0, 0 to 84.0)
        assertTrue(PriceInsight.analyze(h, m, 84.0, null, now).findings.any { it.kind == "market-trend" })
    }

    @Test fun trendSlope() {
        val h = (0..28 step 4).map { Pt(now - (28 - it) * day, 100.0 - it) }
        val r = PriceInsight.analyze(h.dropLast(1), emptyList(), 72.0, null, now)
        assertTrue("trend ${r.trendPctPerWeek}", r.trendPctPerWeek!! < -0.05)
    }

    @Test fun fuzzNeverCrashesAndStaysConsistent() {
        val rnd = Random(3)
        repeat(3000) {
            val n = rnd.nextInt(0, 40)
            val h = (0 until n).map { Pt(now - rnd.nextLong(0, 200 * day), listOf(Double.NaN, -1.0, 0.0, rnd.nextDouble(1.0, 2000.0))[if (rnd.nextInt(10) == 0) rnd.nextInt(3) else 3]) }
            val m = (0 until rnd.nextInt(0, 10)).map { Pt(now - rnd.nextLong(0, 60 * day), rnd.nextDouble(1.0, 2000.0)) }
            val cur = rnd.nextDouble(1.0, 2000.0)
            val r = PriceInsight.analyze(h, m, cur, if (rnd.nextBoolean()) cur * rnd.nextDouble(0.5, 3.0) else null, now)
            assertTrue(r.low!! <= cur + 1e-9 && r.high!! >= cur - 1e-9)
            assertTrue(r.points >= 1 && r.days >= 0 && r.headline.isNotBlank())
            if (r.verdict == Verdict.SUSPICIOUS) assertTrue(r.findings.any { it.bad == true })
        }
    }
}
