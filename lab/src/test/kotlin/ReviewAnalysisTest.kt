import com.dealhunter.app.engine.*
import com.dealhunter.app.net.ReviewPages
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Review reading (real store pages saved from the phone) and review analysis (hand-built and research data sets). */
class ReviewAnalysisTest {
    private fun page(name: String) = java.util.zip.GZIPInputStream(fixture("$name").inputStream()).bufferedReader().readText()
    private val DAY = 86_400_000L
    private val now = ReviewPages.parseDate("2026-11-29")!!

    private val urls = mapOf(
        "amazon" to "https://www.amazon.com/dp/B08QBJ2YMG",
        "bestbuy" to "https://www.bestbuy.com/product/pny-cs900-1tb-internal-ssd-sata/JXF2C42GFR",
        "bhphoto" to "https://www.bhphotovideo.com/c/product/1606520-REG/samsung_mz_77e1t0b_am_1tb_870_evo_sata.html",
        "microcenter" to "https://www.microcenter.com/product/711707/samsung-990-1tb-samsung-v-nand-pcie-gen-4-x4-nvme-m2-internal-ssd",
        "newegg" to "https://www.newegg.com/kingspec-1tb-2-5-sata/p/0D9-000D-00134",
        "walmart" to "https://www.walmart.com/ip/SANDISK-Optimus-GX-7100-1TB-NVMe-Internal-Gaming-SSD-Solid-State-Drive-Gen4-PCIe-M-2-2280-Up-to-7-250-MB-s/18157859662",
    )

    @Test fun storePagesYieldTheirReviews() {
        val got = urls.mapValues { (s, u) -> ReviewPages.parse(page("live_$s.html.gz"), u) }
        got.forEach { (s, d) -> println("$s: avg=${d.average} count=${d.count} reviews=${d.reviews.size} stars=${d.stars} aspects=${d.aspects.size} inc=${d.reviews.count { it.incentivized }} verified=${d.reviews.count { it.verified == true }}") }
        got["walmart"]!!.let { d ->
            assertTrue(d.reviews.size >= 8); assertEquals(listOf(7, 1, 4, 9, 88), d.stars); assertEquals(4.6, d.average!!, 0.05)
            assertTrue("walmart marks incentivized reviews", d.reviews.any { it.incentivized }); assertTrue(d.reviews.any { it.verified == true })
            assertTrue(d.reviews.all { it.date != null })
        }
        got["bestbuy"]!!.let { d -> assertTrue(d.reviews.size >= 4); assertEquals(889, d.count); assertEquals(4.8, d.average!!, 0.01) }
        got["bhphoto"]!!.let { d -> assertEquals(2, d.reviews.size); assertTrue("B&H promotion label", d.reviews.all { it.incentivized }); assertEquals(4775, d.count) }
        got["microcenter"]!!.let { d -> assertEquals(4, d.reviews.size); assertEquals(78, d.count); assertTrue(d.reviews.all { it.date != null && it.rating == 5 }) }
        got["newegg"]!!.let { d -> assertTrue(d.reviews.size >= 6); assertEquals(187, d.count); assertTrue(d.reviews.all { it.rating != null }) }
        got["amazon"]!!.let { d ->
            assertEquals(4.8, d.average!!, 0.01); assertEquals(45751, d.count); assertTrue("Customers say themes", d.aspects.size >= 4)
            assertTrue(d.notes.any { it.contains("signed-in") })
        }
    }

    @Test fun walmartReviewsPageAndExtraPages() {
        val d = ReviewPages.parse(page("reviews_walmart.html.gz"), "https://www.walmart.com/reviews/product/18157859662")
        assertEquals(10, d.reviews.size); assertEquals(109, d.count)
        assertEquals(listOf(
            "https://www.walmart.com/reviews/product/18157859662?sort=submission-desc",
            "https://www.walmart.com/reviews/product/18157859662?sort=submission-desc&page=2"),
            ReviewPages.extraPages(urls["walmart"]!!, null, pages = 2))
        assertTrue(ReviewPages.extraPages(urls["newegg"]!!, null).isEmpty())
        val bb = ReviewPages.extraPages(urls["bestbuy"]!!, page("live_bestbuy.html.gz"))
        assertEquals(listOf("https://www.bestbuy.com/product/name/JXF2C42GFR/sku/6385543/reviews?sort=MOST_RECENT"), bb)
    }

    @Test fun realProductReportsExplainThemselves() {
        for ((s, u) in urls) {
            val main = ReviewPages.parse(page("live_$s.html.gz"), u)
            val d = if (s == "walmart") ReviewPages.combine(main, listOf(ReviewPages.parse(page("reviews_walmart.html.gz"), "https://www.walmart.com/reviews/product/18157859662"))) else main
            val r = ReviewAnalysis.analyze(d, now)
            println("\n== $s: ${r.grade} ${r.trust} conf=${r.confidence} rating=${r.storeRating} adj=${r.adjustedRating}\n   ${r.summary}")
            r.signals.forEach { println("   [${it.impact}] ${it.title}: ${it.detail.take(160)}") }
            r.passed.forEach { println("   ok: $it") }
            assertTrue(r.summary.isNotBlank())
            assertEquals(r, ReviewReport.decode(r.encode()))
        }
        val wm = ReviewAnalysis.analyze(ReviewPages.parse(page("live_walmart.html.gz"), urls["walmart"]!!), now)
        assertTrue("Walmart's incentivized reviews are reported", wm.signals.any { it.id == "incentive" && it.impact < 0 })
        val amazon = ReviewAnalysis.analyze(ReviewPages.parse(page("live_amazon.html.gz"), urls["amazon"]!!), now)
        // 1.9.5: no review text -> a cautious grade from the rating and count alone (low confidence, at most B), not "?"
        assertEquals(1, amazon.confidence); assertTrue(amazon.trust!! <= 84); assertTrue(amazon.summary.contains("didn't show the review texts"))
        val bh = ReviewAnalysis.analyze(ReviewPages.parse(page("live_bhphoto.html.gz"), urls["bhphoto"]!!), now)
        // 2 reviews: graded mostly from the rating; the 2 reward reviews are noted but can't sink it on their own
        assertEquals(1, bh.confidence); assertTrue(bh.summary, bh.summary.contains("reward") && bh.summary.contains("only 2 review texts")); assertTrue(bh.trust!! >= 65)
    }

    // --- hand-built review sets
    private fun organic(): ReviewData {
        val texts = listOf(
            "Installed it in my 2015 MacBook Pro with an adapter. Boot time went from 40 seconds to about 12. Runs a bit warm under load but fine.",
            "Have had it for 6 months now in my gaming PC. Load times in Cyberpunk dropped noticeably. No issues so far.",
            "Died after 3 weeks. Contacted support, the warranty replacement took 10 days. Replacement works so far.",
            "Good value for the price. Not the fastest drive compared to my Samsung, but plenty fast for a secondary games drive.",
            "Cloned my old 500GB drive with Macrium in about 20 minutes. Wife's laptop is usable again.",
            "Works as described. The heatsink didn't fit under my motherboard cover so I had to leave it off.",
            "Speeds are about 3,400 MB/s read in CrystalDiskMark, a little under the box claim. Still happy with it.",
            "Bought two for a NAS cache. One reports a lower TBW than the spec sheet, otherwise solid for 4 months.",
            "My son uses this in his PS5. Took 5 minutes to install and format, games load faster than the internal storage.",
            "Arrived with a dented box but the drive was fine. Been using it daily for work for about a year.",
            "Okay drive. Temperatures hit 70C during long copies which made it throttle. Would buy a heatsink version next time.",
            "Replaced the stock 256GB drive in my Dell. Windows reinstall took 15 minutes. Noticeably snappier.",
            "Price dropped $20 a week after I bought it, annoying. Drive itself is fine.",
            "Our office bought 10 of these for upgrades. Two were dead on arrival, the rest have been reliable for 8 months.",
            "Fast and quiet. Wish it came with a screw, my motherboard didn't have one.",
            "It's fine. Not as fast as advertised in sustained writes, drops to around 900 MB/s after the cache fills.",
            "Upgrade from a SATA SSD, the difference in boot time is small but transfers of big video files are 3x faster.",
            "Third one I've bought. All still running after 2 years in different machines.",
            "Returned it, my laptop BIOS didn't recognize it. Probably a compatibility issue rather than the drive.",
            "Good drive, easy install. Used it for my Steam library, 1.2TB of games moved overnight.",
        )
        val ratings = listOf(4, 5, 2, 4, 5, 4, 4, 4, 5, 5, 3, 5, 4, 3, 4, 3, 4, 5, 2, 5)
        return ReviewData("https://example.com/p/1", "Example", "Acme 1TB NVMe SSD",
            average = 4.1, count = 640, stars = listOf(40, 30, 60, 170, 340),
            reviews = texts.indices.map { i -> Review(texts[i], ratings[i], author = "buyer$i", date = now - (i * 11L + 3) * DAY, verified = i != 7) },
            sample = "the 20 newest reviews", recentSample = true)
    }

    private fun campaign(): ReviewData {
        val generic = listOf(
            "Great product! Love it! Highly recommend!", "Amazing quality, best purchase ever. Highly recommend to everyone!",
            "This product is amazing. I love it so much. Best product ever, highly recommend!", "Perfect! Exactly what I needed. Love love love it!",
            "Excellent product, excellent quality, excellent price. Highly recommend this product!", "Awesome!!! Best SSD ever!!! Must buy!!!",
            "I received this product for free in exchange for my honest review. It is a great product and I love it.",
            "I received this product for free in exchange for my honest review. Great quality and works perfectly, highly recommend.",
            "This SSD is a game-changer! Whether you're a gamer or a professional, it will elevate your setup. I couldn't be happier!",
            "Super fast and super reliable, this drive exceeded my expectations. Overall, I highly recommend it to anyone.",
            "Wow amazing product, my computer is so fast now, I love this product so much, best purchase.",
            "Great product great price great seller. Love it.",
        )
        val copies = List(3) { "Fast shipping, great packaging, the drive works perfectly and my computer is so much faster now. Five stars from me!" }
        val organicFew = organic().reviews.take(6)
        val burstDay = now - 20 * DAY
        val revs = generic.mapIndexed { i, t -> Review(t, 5, author = "user${i % 9}", date = burstDay + (i % 3) * DAY / 2, verified = i % 3 == 0, incentivized = i in 6..7) } +
            copies.mapIndexed { i, t -> Review(t, 5, author = if (i < 2) "Jane D." else "Kim R.", date = burstDay + (i + 1) * DAY / 2, verified = false) } +
            organicFew.mapIndexed { i, r -> r.copy(date = now - (100 + i * 30L) * DAY) }
        return ReviewData("https://example.com/p/2", "Example", "Acme 1TB NVMe SSD", average = 4.8, count = 420,
            stars = listOf(8, 2, 3, 7, 400), reviews = revs, sample = "21 reviews", recentSample = false)
    }

    @Test fun organicReviewsScoreWellAndCampaignsDont() {
        val good = ReviewAnalysis.analyze(organic(), now)
        val bad = ReviewAnalysis.analyze(campaign(), now)
        for (r in listOf(good, bad)) {
            println("\n${r.grade} ${r.trust} conf=${r.confidence} adj=${r.adjustedRating} - ${r.summary}")
            r.signals.forEach { println("   [${it.impact}] ${it.title}: ${it.detail.take(150)}") }
            r.flagged.take(4).forEach { println("   flagged: ${it.reasons} ${it.excerpt.take(70)}") }
        }
        assertTrue("organic set: ${good.trust}", good.trust!! >= 85); assertEquals("A", good.grade); assertEquals(3, good.confidence)
        assertTrue(good.signals.none { it.impact <= -5 })
        assertTrue("campaign set: ${bad.trust}", bad.trust!! < 40)
        val ids = bad.signals.filter { it.impact < 0 }.map { it.id }.toSet()
        for (id in listOf("incentive", "duplicates", "burst", "too-perfect", "same-author", "unverified")) assertTrue("expected $id in $ids", id in ids)
        assertTrue("suspect reviews counted less lower the rating", bad.adjustedRating!! < 4.8)
        assertTrue(bad.flagged.isNotEmpty() && bad.flagged.all { it.reasons.isNotEmpty() })
    }

    @Test fun differentProductReviewsAreNoticed() {
        val shoe = (0 until 8).map { Review(if (it < 5) "These shoes fit true to size and the soles are comfortable for walking all day." else "Drive works, installed in my laptop in 10 minutes.", 5, author = "u$it", date = now - it * 9 * DAY) }
        val r = ReviewAnalysis.analyze(ReviewData("https://example.com/p/3", "Example", "Acme 1TB SSD drive", reviews = shoe), now)
        assertTrue(r.signals.any { it.id == "off-topic" })
    }

    @Test fun commonNamesAndStorePlaceholdersAreNotOneReviewer() {
        val texts = listOf("Works well in my laptop, cloned in 20 minutes.", "Fast drive, my games load quicker than before.", "Good price, installed without trouble.",
            "Runs a little warm under load but fine.", "Replaced an old hard drive, much faster boot.", "Bought for my PS5, easy to install.")
        val names = listOf("justin", "walmartcustomer", "justin", "walmartcustomer", "maria", "kevin")
        val r = ReviewAnalysis.analyze(ReviewData("https://x", "X", "Acme SSD", reviews = texts.indices.map { Review(texts[it], 5, author = names[it], date = now - it * 40L * DAY) }), now)
        assertTrue(r.signals.none { it.id == "same-author" })
        val r2 = ReviewAnalysis.analyze(ReviewData("https://x", "X", "Acme SSD", reviews = texts.indices.map { Review(texts[it], 5, author = if (it < 2) "dealfan_77" else "n$it" + "x", date = now - it * 40L * DAY) }), now)
        assertTrue(r2.signals.any { it.id == "same-author" })
        assertEquals("SANDISK 1TB SSD", ReviewPages.cleanTitle("SANDISK 1TB SSD - Walmart.com"))
        assertEquals("PNY CS900", ReviewPages.cleanTitle("PNY CS900 | Best Buy"))
    }

    @Test fun storeLabelsAndSyndicationAreNotDoubleCounted() {
        val texts = listOf("Makes ice cream exactly the way I want it.", "Loud but the sorbet comes out smooth after 24 hours in the freezer.",
            "Pints are small, we bought extra containers.", "Easy to clean, used it every weekend for two months.", "The lid cracked after a month, support replaced it.",
            "My kids love making milkshakes with it.", "Takes some trial and error with recipes.", "Great for protein ice cream, I use it daily.")
        val revs = texts.mapIndexed { i, t -> Review("[This review was collected as part of a promotion.] $t", 5 - i % 3, author = "r$i", date = now - i * 9L * DAY, verified = false, syndicated = true) }
        val r = ReviewAnalysis.analyze(ReviewData("https://x", "X", "Frosty Ice Cream Maker", reviews = revs), now)
        r.signals.forEach { println("${it.impact} ${it.id}") }
        assertTrue("label isn't a script", r.signals.none { it.id == "template" })
        assertTrue("syndicated reviews aren't also counted as unverified", r.signals.none { it.id == "unverified" })
        assertTrue(r.signals.any { it.id == "incentive" } && r.signals.any { it.id == "syndicated" })
    }

    @Test fun amazonSignedInReviewPagesAreRead() {
        assertEquals("B08QBJ2YMG", ReviewPages.asin("https://www.amazon.com/Samsung-870-EVO/dp/B08QBJ2YMG?th=1"))
        assertEquals("B08QBJ2YMG", ReviewPages.asin("https://www.amazon.com/gp/product/B08QBJ2YMG/"))
        assertNull(ReviewPages.asin("https://www.walmart.com/ip/123"))
        assertEquals("https://www.amazon.com/product-reviews/B08QBJ2YMG/?sortBy=recent&reviewerType=all_reviews&pageNumber=2", ReviewPages.amazonReviewPages("https://www.amazon.com/dp/B08QBJ2YMG")[1])
        fun card(id: String, name: String, stars: Int, title: String, date: String, body: String, vine: Boolean) = """
            <div data-hook="review" id="$id" class="a-section review aok-relative">
              <span class="a-profile-name">$name</span>
              <a data-hook="review-title" class="review-title"><i data-hook="review-star-rating" class="a-icon a-star-$stars"><span class="a-icon-alt">$stars.0 out of 5 stars</span></i><span>$title</span></a>
              <span data-hook="review-date">Reviewed in the United States on $date</span>
              ${if (vine) "<span class=\"a-color-success\">Vine Customer Review of Free Product</span>" else "<span data-hook=\"avp-badge\">Verified Purchase</span>"}
              <span data-hook="review-body"><span>$body</span></span>
              <span data-hook="helpful-vote-statement">3 people found this helpful</span>
            </div>"""
        val html = "<html><body><div id=\"cm_cr-review_list\">" +
            card("R1", "Chris P.", 5, "Fast and easy", "March 3, 2026", "Cloned my old drive in 25 minutes, boots in 9 seconds.", false) +
            card("R2", "Sam", 1, "Dead after a month", "February 11, 2026", "Stopped being detected after 4 weeks.", false) +
            card("R3", "Vine fan", 4, "Good", "January 2, 2026", "Decent speeds, runs a little hot.", true) + "</div></body></html>"
        val d = ReviewPages.parse(html, "https://www.amazon.com/product-reviews/B08QBJ2YMG/?sortBy=recent&pageNumber=1")
        d.reviews.forEach { println(it) }
        assertEquals(listOf(5, 1, 4), d.reviews.map { it.rating })
        assertEquals(listOf("Fast and easy", "Dead after a month", "Good"), d.reviews.map { it.title })
        assertEquals(listOf(true, true, false), d.reviews.map { it.verified })
        assertEquals(listOf(false, false, true), d.reviews.map { it.incentivized })
        assertEquals(ReviewPages.parseDate("2026-03-03"), d.reviews[0].date)
        assertTrue(d.recentSample && d.notes.isEmpty())
    }

    @Test fun pastedReviewsAreSplitAndRead() {
        val pasted = """
            Top reviews from the United States

            Chris P.
            5.0 out of 5 stars Fast and easy
            Reviewed in the United States on March 3, 2026
            Size: 1TB Verified Purchase
            Put it in my laptop, cloned in 25 minutes. Boots in 9 seconds now.
            12 people found this helpful
            Helpful
            Report

            Sam
            1.0 out of 5 stars Dead after a month
            Reviewed in the United States on February 11, 2026
            Verified Purchase
            Stopped being detected after 4 weeks. Returned it.
            Helpful
            Report

            Vine fan
            4.0 out of 5 stars Good for the price
            Reviewed in the United States on January 2, 2026
            Vine Customer Review of Free Product
            Decent speeds, runs a little hot.
        """.trimIndent()
        val d = ReviewPages.parsePasted(pasted)
        d.reviews.forEach { println(it) }
        assertEquals(3, d.reviews.size)
        assertEquals(listOf(5, 1, 4), d.reviews.map { it.rating })
        assertEquals(listOf(true, true, null), d.reviews.map { it.verified })
        assertEquals(listOf(false, false, true), d.reviews.map { it.incentivized })
        assertEquals("Fast and easy", d.reviews[0].title)
        assertEquals("Chris P.", d.reviews[0].author)
        assertEquals(ReviewPages.parseDate("2026-03-03"), d.reviews[0].date)
        assertTrue(d.reviews[0].text.startsWith("Put it in my laptop"))
        // plain paragraphs without star lines
        val plain = ReviewPages.parsePasted("Great product love it\n\nWorks fine after two months of daily use.\n\nBroke in a week")
        assertEquals(3, plain.reviews.size)
    }

    @Test fun dealFactorAndUrls() {
        assertEquals(1.0, ReviewAnalysis.dealFactor(30, 3, 0), 0.0)
        assertEquals(1.0, ReviewAnalysis.dealFactor(null, 3, 2), 0.0)
        assertEquals(1.0, ReviewAnalysis.dealFactor(80, 3, 2), 0.0)
        assertTrue(ReviewAnalysis.dealFactor(20, 3, 2) < ReviewAnalysis.dealFactor(20, 3, 1))
        assertTrue(ReviewAnalysis.dealFactor(20, 1, 2) > ReviewAnalysis.dealFactor(20, 3, 2))
        assertEquals(0.65, ReviewAnalysis.dealFactor(0, 3, 2), 0.001)
        assertTrue(ReviewAnalysis.dealFactor(95, 3, 1) in 1.0..1.05)
        assertEquals("https://www.amazon.com/dp/B08QBJ2YMG", ReviewPages.cleanUrl("Look: https://www.amazon.com/dp/B08QBJ2YMG?ref_=x&th=1&psc=1 cool"))
        assertEquals("https://www.walmart.com/ip/123456?selected=true", ReviewPages.cleanUrl("https://www.walmart.com/ip/123456?selected=true&utm_source=x"))
        assertNull(ReviewPages.cleanUrl("no link here"))
    }

    /** Builds product-sized review sets from the Salminen data (set PP_REVIEW_DATA to the CSV) and checks the grades separate. */
    @Test fun researchDataSets() {
        val path = System.getenv("PP_REVIEW_DATA") ?: ""
        assumeTrue("PP_REVIEW_DATA not set", path.isNotBlank() && File(path).exists())
        val all = ReviewTrain.readCsv(File(path)).shuffled(java.util.Random(5))
        val real = all.filter { it.fake == 0 }; val fake = all.filter { it.fake == 1 }
        val rnd = java.util.Random(11)
        fun set(fakeShare: Double): Int? {
            val revs = (0 until 25).map { i ->
                val e = if (rnd.nextDouble() < fakeShare) fake[rnd.nextInt(fake.size)] else real[rnd.nextInt(real.size)]
                Review(e.text, e.rating, author = "a$i${rnd.nextInt(100000)}", date = now - rnd.nextInt(300) * DAY)
            }
            return ReviewAnalysis.analyze(ReviewData("https://example.com", "x", reviews = revs), now).trust
        }
        for (share in listOf(0.0, 0.5, 1.0)) {
            val t = (0 until 200).mapNotNull { set(share) }
            val low = t.count { it < 70 } * 100 / t.size
            println("fake share $share: mean trust ${t.average().toInt()}, graded C or worse: $low%")
        }
        val genuine = (0 until 200).mapNotNull { set(0.0) }
        val bots = (0 until 200).mapNotNull { set(1.0) }
        assertTrue(genuine.average() > bots.average() + 10)
        assertTrue("genuine sets rarely graded C or worse", genuine.count { it < 70 } < 20)
    }
}
