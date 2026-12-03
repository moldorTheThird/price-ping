import com.dealhunter.app.engine.*
import com.dealhunter.app.net.ReviewPages
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * 1.9.5: how many real product pages get a grade instead of "?". Pages that show a rating and how many people gave it, but no review
 * texts (Amazon signed out), get a cautious ratings-only grade (low confidence, never above B) rather than nothing.
 */
class ReviewCoverageTest {
    private fun page(name: String) = java.util.zip.GZIPInputStream(fixture("$name").inputStream()).bufferedReader().readText()
    private val now = ReviewPages.parseDate("2026-11-29")!!

    @Test fun gradedShareOfRealPages() {
        val pages = mapOf(
            "live_amazon_mobile.html.gz" to "https://www.amazon.com/dp/B08QBJ2YMG",
            "live_amazon.html.gz" to "https://www.amazon.com/dp/B08QBJ2YMG",
            "live_bestbuy.html.gz" to "https://www.bestbuy.com/product/pny-cs900-1tb-internal-ssd-sata/JXF2C42GFR",
            "live_bhphoto.html.gz" to "https://www.bhphotovideo.com/c/product/1606520-REG/samsung_mz_77e1t0b_am_1tb_870_evo_sata.html",
            "live_microcenter.html.gz" to "https://www.microcenter.com/product/711707/samsung-990-1tb-samsung-v-nand-pcie-gen-4-x4-nvme-m2-internal-ssd",
            "live_newegg.html.gz" to "https://www.newegg.com/kingspec-1tb-2-5-sata/p/0D9-000D-00134",
            "live_walmart.html.gz" to "https://www.walmart.com/ip/SANDISK-Optimus-GX-7100-1TB-NVMe-Internal-Gaming-SSD-Solid-State-Drive-Gen4-PCIe-M-2-2280-Up-to-7-250-MB-s/18157859662",
        )
        val reports = pages.mapValues { (f, u) -> val h = page(f); ReviewAnalysis.analyze(ReviewPages.parse(Jsoup.parse(h, u), h, u), now) }
        reports.forEach { (f, r) -> println("$f: grade=${r.grade} trust=${r.trust} conf=${r.confidence} n=${r.analysed} rating=${r.storeRating} count=${r.ratingCount}\n   ${r.summary}") }
        val graded = reports.values.count { it.trust != null }
        println("graded $graded of ${reports.size}")
        // Amazon signed out: graded from the rating only, clearly labelled, low confidence, at most a B
        reports["live_amazon_mobile.html.gz"]!!.let { r ->
            assertNotNull(r.trust); assertEquals(1, r.confidence); assertTrue(r.trust!! <= 84)
            assertTrue(r.summary, r.summary.contains("didn't show the review texts"))
        }
        assertTrue("at least 6 of 7 real pages get a grade", graded >= 6)
    }

    @Test fun ratingsOnlyRules() {
        fun rep(avg: Double, count: Int, aspects: List<Aspect> = emptyList()) =
            ReviewAnalysis.analyze(ReviewData("https://example.com/p", "Store", "Thing", avg, count, aspects = aspects), now)
        // a near-perfect score from few buyers is a warning; a believable average from many is reassuring
        val boosted = rep(4.9, 120); val solid = rep(4.4, 8000)
        assertTrue("${boosted.trust} < ${solid.trust}", boosted.trust!! < solid.trust!!)
        assertTrue(solid.trust!! <= 84)
        // too few ratings to say anything
        assertNull(rep(4.5, 8).trust)
        // mixed themes count as real feedback
        val mixed = rep(4.5, 600, listOf(Aspect("Speed", true, 40), Aspect("Value", true, 30), Aspect("Heat", false, 12)))
        assertTrue(mixed.trust!! >= solid.trust!!)
    }
}
