import com.dealhunter.app.engine.*
import com.dealhunter.app.net.PriceText
import com.dealhunter.app.net.ProductPage
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** 2.1.0: product pages that list several prices, conditional ("after rebate") prices, and the refitted review models. */
class ProductPriceTest {
    private fun page(ld: String) = """<html><head><script type="application/ld+json">$ld</script></head><body></body></html>"""
    private val url = "https://www.newegg.com/p/N82E1"

    @Test fun oneOfferIsTheShownPrice() {
        val s = ProductPage.parse(page("""{"@type":"Product","name":"SSD","offers":{"@type":"Offer","price":"149.99","itemCondition":"https://schema.org/NewCondition","availability":"https://schema.org/InStock"}}"""), url)
        assertEquals(149.99, s.price!!, 0.001); assertFalse(s.ambiguous); assertEquals("NEW", s.condition)
        assertEquals(149.99, s.priceFor("NEW")!!, 0.001)
        assertNull("a refurbished card against a new page cannot be settled by it", s.priceFor("REFURB"))
    }

    @Test fun severalSellersAtDifferentPricesCannotConfirmOne() {
        // the reported pattern: a $99 offer from another seller sits in the page's data next to the $149 the shopper is shown
        val s = ProductPage.parse(page("""{"@type":"Product","name":"SSD","offers":[
            {"@type":"Offer","price":"149.00","itemCondition":"https://schema.org/NewCondition","availability":"https://schema.org/InStock"},
            {"@type":"Offer","price":"99.00","itemCondition":"https://schema.org/NewCondition","availability":"https://schema.org/InStock"}]}"""), url)
        println("offers array: price=${s.price} ambiguous=${s.ambiguous}")
        assertTrue(s.ambiguous); assertNull(s.priceFor("NEW"))
        // the verdict for an ambiguous page is "not confirmed", never "corrected" to the cheapest seller
        assertEquals(PriceVerify.Kind.UNKNOWN, PriceVerify.judge(149.0, s.priceFor("NEW")).kind)
    }

    @Test fun aFromPriceIsNotThePrice() {
        val agg = ProductPage.parse(page("""{"@type":"Product","name":"SSD","offers":{"@type":"AggregateOffer","lowPrice":"99.00","highPrice":"149.00","offerCount":"6"}}"""), url)
        assertTrue(agg.ambiguous); assertNull(agg.priceFor("NEW"))
        val single = ProductPage.parse(page("""{"@type":"Product","name":"SSD","offers":{"@type":"AggregateOffer","price":"149.00","lowPrice":"149.00","highPrice":"149.00"}}"""), url)
        assertFalse(single.ambiguous); assertEquals(149.0, single.priceFor("NEW")!!, 0.001)
    }

    @Test fun usedOffersDoNotHijackTheNewPrice() {
        val s = ProductPage.parse(page("""{"@type":"Product","name":"SSD","offers":[
            {"@type":"Offer","price":"60.00","itemCondition":"https://schema.org/UsedCondition","availability":"https://schema.org/InStock"},
            {"@type":"Offer","price":"150.00","itemCondition":"https://schema.org/NewCondition","availability":"https://schema.org/InStock"}]}"""), url)
        println("new+used offers: price=${s.price} ambiguous=${s.ambiguous} cond=${s.condition}")
        assertEquals("the new offer is the one for a new card", 150.0, s.price!!, 0.001); assertFalse("a used copy does not make the new price doubtful", s.ambiguous)
    }

    @Test fun conditionalPricesAreNotThePrice() {
        for (t in listOf("\$99.99 After \$50.00 Mail-in Rebate Was \$149.99", "Now \$89.00 with promo code SAVE20", "\$120 after instant savings")) {
            val r = PriceText.read(t)
            println("'$t' -> price=${r.price} list=${r.listPrice} coupon=${r.couponPrice}")
            assertTrue("conditional price must not be the price: $t -> ${r.price}", r.price == null || r.price!! !in listOf(99.99, 89.0, 120.0))
        }
        val plain = PriceText.read("\$149.99 Free shipping")
        assertEquals(149.99, plain.price!!, 0.001)
        assertEquals(24.99, PriceText.read("\$24.99 / 3 pack").price!!, 0.001)
    }
}

class ReviewModelTest {
    private val DAY = 86_400_000L
    private val now = com.dealhunter.app.net.ReviewPages.parseDate("2026-12-01")!!

    // wording of today's models (modelled on the Flowerly / GESIS corpora: smooth, specific-sounding, positive, no slips)
    private val modern = listOf(
        "Order arrived fast and in perfect condition, no cracks or scuffs. The metal holder feels super sturdy, and the bowl snaps in tight. Took seconds to attach to the crate, and my pup took to it immediately. Really impressed with how clean and simple the setup is right out of the box.",
        "Honestly surprised by how solid this feels for the price. The build quality is excellent, the finish is clean, and it performs exactly as described. Setup was effortless and everything worked right away. I would happily recommend it to anyone looking for a reliable option.",
        "This exceeded my expectations in every way. The materials feel premium, the design is sleek, and it delivers consistent performance day after day. Whether you are a beginner or an expert, it is a genuinely great choice. Highly recommended.",
        "Solid purchase overall. It feels well made, looks great on the desk, and the performance has been consistently smooth. Delivery was quick and the packaging protected everything nicely. Totally worth the money and I would buy it again without hesitation.",
        "I recently picked this up and I am genuinely impressed. The quality is far better than I expected at this price, and it has been working flawlessly since day one. A great value that delivers exactly what it promises.",
        "Great product that does exactly what it says. Easy to set up, feels durable, and the results have been consistently impressive. Shipping was fast and the seller was responsive. Definitely recommend it to anyone who wants reliable quality.",
        "The performance is smooth and the build feels robust. I was skeptical at first, but it has proven to be a dependable addition to my setup. Everything arrived on time and well packaged. Worth every penny.",
        "Fantastic value for the money. It looks sleek, feels sturdy, and works seamlessly right out of the box. I have been using it daily and it has held up beautifully. A must have for anyone who wants quality without overspending.",
    )
    private val real = listOf(
        "Died after 3 weeks. Contacted support, the warranty replacement took 10 days. Replacement works so far.",
        "ok i guess. fits my 2015 macbook but gets hot when copying big files, throttled to like 900MB/s",
        "Bought two for the NAS. One reports lower TBW than the spec sheet, otherwise fine after 4 months",
        "Not as fast as advertised but my son's ps5 doesn't care. installed in 5 min, the screw was missing tho",
        "Works. Box was dented. Price dropped $20 a week later, annoying.",
        "third one I've bought, still running after 2 years in different machines. no complaints",
        "Returned it, my laptop bios didn't see it. probably not the drives fault",
        "Good drive, easy install. Moved my 1.2TB steam library overnight.",
    )

    @Test fun modernLookingReviewsScoreHigherThanRealOnes() {
        val a = modern.map { TextCues.suspicion(it, 5) }; val b = real.map { TextCues.suspicion(it, 4) }
        println("modern-style: " + a.joinToString { "%.2f".format(it) } + "   real: " + b.joinToString { "%.2f".format(it) } + "  threshold ${TextCues.THRESHOLD}")
        assertTrue("average suspicion modern ${a.average()} vs real ${b.average()}", a.average() > b.average() + 0.2)
        assertTrue("most real reviews stay under the line: ${b.count { it >= TextCues.THRESHOLD }} of ${b.size}", b.count { it >= TextCues.THRESHOLD } <= 1)
        assertTrue("curly quotes and dashes make no difference", Math.abs(TextCues.suspicion(real[2].replace("'", "’"), 4) - TextCues.suspicion(real[2], 4)) < 1e-9)
    }

    /** Reviews that read as polished as today's models write, from several 'buyers', over months, verified: nothing but the wording gives them away. */
    @Test fun aQuietCampaignOfModernWordingDoesNotGetAnA() {
        val revs = (0 until 24).map { i -> Review(modern[i % modern.size] + if (i >= modern.size) " " + listOf("Five stars.", "Thanks!", "Will order again.")[i % 3] else "", 5, author = "buyer${i * 7}x", date = now - (i * 9L + 2) * DAY, verified = true) }
        val r = ReviewAnalysis.analyze(ReviewData("https://x", "x", "Acme Dog Bowl Holder", average = 4.9, count = 90, reviews = revs, recentSample = true), now)
        println("quiet campaign: ${r.grade} ${r.trust} ${r.signals.map { it.id + ":" + it.impact }}")
        assertTrue("no A for reviews that all read like one template: ${r.trust}", r.trust!! < 85)
    }

    @Test fun nothingWrongIsNotAnAutomaticA() {
        // a few short ordinary reviews with no dates or verified marks: no warnings, but no evidence either
        val revs = real.mapIndexed { i, t -> Review(t, listOf(4, 3, 4, 4, 3, 5, 2, 5)[i], author = "p$i") }
        val r = ReviewAnalysis.analyze(ReviewData("https://x", "x", "Acme SSD", reviews = revs), now)
        println("plain set: ${r.grade} ${r.trust} conf=${r.confidence}")
        assertTrue("${r.trust}", r.trust!! in 60..84)
    }

    @Test fun paidAndSteeredReviewsAreCaught() {
        val sentences = listOf("Works fine, charges my phone quickly.", "Seller contacted me and offered a full refund after I left five stars, so here it is. Product is okay.",
            "I got a gift card for this review. Nice cable though.", "Asked me to change my review after they sent a replacement, so four stars now.", "Sturdy cable, 6 feet, bought two for the car.",
            "Cable is fine, a bit stiff. Used for 2 months.", "Fast charging works with my Pixel. Kept it in my office.", "Does the job.")
        val revs = sentences.mapIndexed { i, t -> Review(t, 5, author = "z$i", date = now - (i * 20L + 3) * DAY, verified = i % 2 == 0) }
        val r = ReviewAnalysis.analyze(ReviewData("https://x", "x", "USB-C cable", reviews = revs), now)
        println(r.signals.map { it.id + ":" + it.impact })
        assertTrue(r.signals.any { it.id == "solicited" && it.impact < 0 })
    }

    @Test fun reviewsOpeningTheSameWayAreNoticed() {
        val revs = (0 until 12).map { i -> Review(if (i < 6) "I recently purchased this ${listOf("blender", "unit", "thing", "machine", "mixer", "gadget")[i]} and it works great for smoothies every morning." else "Arrived ${i} days late, but the ${listOf("lid", "jar", "blade", "base", "cord", "dial")[i - 6]} feels solid after weeks of use.", 5, author = "q$i", date = now - (i * 17L + 2) * DAY, verified = true) }
        val r = ReviewAnalysis.analyze(ReviewData("https://x", "x", "Acme Blender", reviews = revs), now)
        println(r.signals.map { it.id + ":" + it.impact })
        assertTrue(r.signals.any { it.id == "openers" })
    }

    @Test fun unverifiedReviewersRatingHigherIsReported() {
        val revs = (0 until 12).map { i -> Review("Review number $i about the kettle: heats water in about 4 minutes and the lid sits fine.", if (i % 2 == 0) 5 else 3, author = "k$i", date = now - (i * 13L + 1) * DAY, verified = i % 2 == 1) }
        val r = ReviewAnalysis.analyze(ReviewData("https://x", "x", "Acme Kettle", reviews = revs), now)
        println(r.signals.map { it.id + ":" + it.impact })
        assertTrue(r.signals.any { it.id == "verified-gap" })
    }

    /** With the research corpora (PP_REVIEW_ROOT): how many of today's fakes and real reviews cross the line. Skipped when they are not on this PC. */
    @Test fun researchCorporaFlagRates() {
        val root = System.getenv("PP_REVIEW_ROOT") ?: ""
        assumeTrue("PP_REVIEW_ROOT not set", root.isNotBlank() && File(root, "modern/modern-fake-reviews.csv").exists())
        val all = ReviewData2.loadAll(File(root)).groupBy { it.src }
        fun share(src: String, n: Int = 1500): Double { val l = all[src]!!.shuffled(java.util.Random(99)).take(n); return l.count { TextCues.suspicion(it.text, it.rating) >= TextCues.THRESHOLD } * 1.0 / l.size }
        val real = share("salminen"); val ds = share("deepseek"); val glm = share("glm"); val gl = share("gesis-llm")
        println("flagged: real=%.3f deepseek=%.3f glm=%.3f gesis-llm=%.3f".format(real, ds, glm, gl))
        // the 2.0.0 model: real 4.8%, DeepSeek 0.5%, GLM 0.4%, GPT-4/WizardLM 6.8%
        assertTrue(real < 0.07); assertTrue("DeepSeek $ds", ds > 0.6); assertTrue("GLM $glm", glm > 0.6); assertTrue("GPT-4 class $gl", gl > 0.45)
    }
}
