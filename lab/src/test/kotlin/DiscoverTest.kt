import com.dealhunter.app.engine.Discover
import com.dealhunter.app.engine.Discover.Prefs
import com.dealhunter.app.engine.Discover.Style
import com.dealhunter.app.net.DealFeeds
import com.dealhunter.app.net.RawListing
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Discover: rich feed posts (photo, "was" price, thumbs-up) and ranking by the user's interests, replayed over real captured feeds. */
class DiscoverTest {
    private fun xml(n: String) = java.util.zip.GZIPInputStream(fixture("$n.gz").inputStream()).bufferedReader().readText()
    private val sd = DealFeeds.feeds.first { it.id == "slickdeals" }
    private val dn = DealFeeds.feeds.first { it.id == "dealnews" }
    private val now = 1_795_000_000_000L

    private fun real(): List<DealFeeds.Post> =
        DealFeeds.parsePosts(xml("feed_slickdeals_frontpage.xml"), sd, 0L) + DealFeeds.parsePosts(xml("feed_dealnews.xml"), dn, 0L)

    @Test fun realPostsCarryPhotosSavingsAndPopularity() {
        val sdPosts = DealFeeds.parsePosts(xml("feed_slickdeals_frontpage.xml"), sd, 0L)
        val dnPosts = DealFeeds.parsePosts(xml("feed_dealnews.xml"), dn, 0L)
        println("slickdeals ${sdPosts.size}: photos ${sdPosts.count { it.listing.imageUrl != null }}, was ${sdPosts.count { it.wasPrice != null }}, thumbs ${sdPosts.count { it.thumbs != null }}")
        println("dealnews ${dnPosts.size}: photos ${dnPosts.count { it.listing.imageUrl != null }}, was ${dnPosts.count { it.wasPrice != null }}, category ${dnPosts.count { it.category != null }}")
        assertTrue(sdPosts.size >= 15 && dnPosts.size >= 15)
        // nearly every post has a picture
        assertTrue(sdPosts.count { it.listing.imageUrl != null } >= sdPosts.size * 0.9)
        assertTrue(dnPosts.count { it.listing.imageUrl != null } >= dnPosts.size * 0.9)
        // Slickdeals: thumbs-up on every front-page post; DealNews: categories
        assertTrue(sdPosts.count { it.thumbs != null } >= sdPosts.size * 0.9)
        assertTrue(dnPosts.count { it.category != null } >= dnPosts.size * 0.9)
        // a "was" price is found for a fair share of posts, and is always above the deal price
        assertTrue((sdPosts + dnPosts).count { it.wasPrice != null } >= 10)
        (sdPosts + dnPosts).forEach { p -> p.wasPrice?.let { assertTrue("${p.rawTitle}: was $it vs ${p.listing.price}", it > p.listing.price && it <= p.listing.price * 10) } }
        assertTrue((sdPosts + dnPosts).all { it.postedAt != null })
        // DealNews "<product> for $42": no dangling "for" once the price is cut out
        (sdPosts + dnPosts).forEach { p -> assertFalse("dangling 'for': ${p.listing.title}", Regex("""\sfor\s*$|\sfor\s+(?:w/|\+)""").containsMatchIn(p.listing.title)) }
        // first Slickdeals post in the capture: the UA trainers, "On sale from $124.97", Thumb Score +96
        val ua = sdPosts.first { it.rawTitle.startsWith("UA HB Trainer") }
        assertEquals(124.97, ua.wasPrice!!, 0.01); assertEquals(96, ua.thumbs)
        assertTrue(ua.listing.imageUrl!!.startsWith("https://static.slickdealscdn.com/"))
        // DealNews: "a savings of $68" on a $42 price = $110 regular
        val mask = dnPosts.first { it.rawTitle.contains("Red Light Therapy Face Mask") }
        assertEquals(110.0, mask.wasPrice!!, 0.01); assertEquals("Skin Care", mask.category)
    }

    @Test fun wasPriceReadsCommonPhrasings() {
        assertEquals(129.99, DealFeeds.wasPrice("Headphones ${'$'}79.99 (was ${'$'}129.99)", 79.99)!!, 0.001)
        assertEquals(100.0, DealFeeds.wasPrice("Save ${'$'}50 on this blender", 50.0)!!, 0.001)
        assertEquals(100.0, DealFeeds.wasPrice("Blender 50% off", 50.0)!!, 0.001)
        assertEquals(199.0, DealFeeds.wasPrice("List price: ${'$'}199", 99.0)!!, 0.001)
        assertNull("coupon threshold is not a saving", DealFeeds.wasPrice("${'$'}10 off orders of ${'$'}50", 40.0))
        assertNull("a 'was' below the price is nonsense", DealFeeds.wasPrice("was ${'$'}20", 40.0))
        assertNull("absurd was price", DealFeeds.wasPrice("MSRP ${'$'}9,999", 20.0))
        assertNull(DealFeeds.wasPrice("Nothing to see here", 20.0))
    }

    private fun post(title: String, price: Double, was: Double? = null, thumbs: Int? = null, ageH: Double = 1.0, cat: String? = null,
                     condition: String = "UNKNOWN", badges: List<String> = listOf("community"), store: String = "Amazon") =
        DealFeeds.Post(
            RawListing(itemId = "https://x/$title", title = title, price = price, url = "https://x/${title.hashCode()}", condition = condition, seller = store, badges = badges),
            title, was, cat, thumbs, false, now - (ageH * 3_600_000).toLong(), sd,
        )

    @Test fun interestsDecideWhatShowsAndWhatLeads() {
        val posts = listOf(
            post("Sony WH-1000XM5 Wireless Noise Cancelling Headphones", 248.0, was = 399.99, thumbs = 40),
            post("PS5 DualSense Wireless Controller", 49.0, was = 74.99, thumbs = 60),
            post("Instant Pot Duo 7-in-1 Pressure Cooker", 59.0, was = 99.0, thumbs = 10),
            post("Random kitchen towel set", 9.0),
        )
        val picks = Discover.rank(posts, Prefs(interests = setOf("audio", "gaming"), showPopular = false), now = now)
        assertEquals(listOf("audio", "gaming").toSet(), picks.map { it.interest }.toSet())
        assertEquals("nothing outside the interests without 'trending'", 2, picks.size)
        // custom keywords beat interests
        val k = Discover.rank(posts, Prefs(interests = setOf("audio"), keywords = listOf("pressure cooker")), now = now)
        assertEquals("Instant Pot Duo 7-in-1 Pressure Cooker", k.first().post.listing.title)
        assertEquals("custom", k.first().interest)
        // no preferences at all: everything, ranked by deal quality
        val all = Discover.rank(posts, Prefs(), now = now)
        assertEquals(4, all.size)
        assertEquals("Random kitchen towel set", all.last().post.listing.title)
    }

    @Test fun hardFiltersAreRespected() {
        val posts = listOf(
            post("Refurbished Dyson V8 Vacuum", 199.0, was = 399.0, condition = "REFURB"),
            post("Dyson V15 Detect Vacuum", 549.0, was = 749.0),
            post("Shark Navigator Vacuum subscription box", 99.0),
            post("Shark Robot Vacuum", 149.0, was = 299.0, ageH = 24.0 * 9),   // too old
        )
        val p = Discover.rank(posts, Prefs(interests = setOf("home"), avoid = listOf("subscription"), maxPrice = 500.0, allowRefurb = false), now = now)
        assertTrue("got ${p.map { it.post.listing.title }}", p.isEmpty())
        val q = Discover.rank(posts, Prefs(interests = setOf("home")), now = now)
        assertEquals(3, q.size)
    }

    @Test fun dealQualityStylesAndAffinityMoveTheScore() {
        val big = post("Sony Bluetooth Speaker", 50.0, was = 150.0)
        val small = post("JBL Bluetooth Speaker", 90.0, was = 100.0)
        val base = Prefs(interests = setOf("audio"))
        val r = Discover.rank(listOf(small, big), base, now = now)
        assertEquals("67% off beats 10% off", "Sony Bluetooth Speaker", r.first().post.listing.title)
        val s0 = r.first { it.post === big }.score
        val withStyle = Discover.rank(listOf(big), base.copy(styles = setOf(Style.BIG_OFF)), now = now).first().score
        assertTrue("$withStyle > $s0", withStyle > s0)
        val liked = Discover.rank(listOf(big), base.copy(affinity = mapOf("audio" to 5)), now = now).first().score
        val disliked = Discover.rank(listOf(big), base.copy(affinity = mapOf("audio" to -5)), now = now).first().score
        assertTrue("$disliked < $s0 < $liked", disliked < s0 && s0 < liked)
        // fresher is better, all else equal
        val fresh = Discover.rank(listOf(post("Sony Speaker A", 50.0, was = 150.0, ageH = 1.0)), base, now = now).first().score
        val stale = Discover.rank(listOf(post("Sony Speaker A", 50.0, was = 150.0, ageH = 120.0)), base, now = now).first().score
        assertTrue(fresh > stale)
    }

    @Test fun sameDealOnTwoFeedsShowsOnceAndHiddenStaysHidden() {
        val a = post("Apple AirPods Pro 2 with USB-C case", 169.0, was = 249.0, thumbs = 80)
        val b = a.copy(feed = dn, thumbs = null, listing = a.listing.copy(url = "https://dealnews/x"))
        val p = Discover.rank(listOf(a, b), Prefs(interests = setOf("audio")), now = now)
        assertEquals(1, p.size); assertEquals(80, p.first().post.thumbs)
        assertTrue(Discover.rank(listOf(a), Prefs(interests = setOf("audio")), hidden = setOf(p.first().key), now = now).isEmpty())
    }

    @Test fun realFeedsRankSensiblyForATechAndGamingFan() {
        val picks = Discover.rank(real(), Prefs(interests = setOf("tech", "gaming"), showPopular = true), now = now)
        println("tech+gaming picks: ${picks.size}")
        picks.take(12).forEach { println("  ${it.score} ${it.interest ?: "trending"} ${it.post.listing.title.take(70)} - ${it.reasons.joinToString("; ")}") }
        assertTrue(picks.isNotEmpty())
        assertTrue(picks.zipWithNext().all { (x, y) -> x.score >= y.score })
        assertTrue("matching picks lead", picks.first().interest != null)
        assertTrue(picks.all { it.score in 0..100 })
    }

    @Test fun fuzzScoresStayInRange() {
        val rnd = java.util.Random(7)
        val words = listOf("laptop", "ssd", "lego", "tent", "drill", "coffee", "shoes", "tv", "ps5", "random", "thing", "pack")
        repeat(2000) { i ->
            val price = 1.0 + rnd.nextInt(3000)
            val p = post((1..4).joinToString(" ") { words[rnd.nextInt(words.size)] } + " $i", price,
                was = if (rnd.nextBoolean()) price * (1 + rnd.nextDouble() * 3) else null, thumbs = if (rnd.nextBoolean()) rnd.nextInt(400) - 50 else null,
                ageH = rnd.nextDouble() * 200)
            val prefs = Prefs(interests = Discover.interests.shuffled(rnd).take(rnd.nextInt(4)).map { it.id }.toSet(),
                styles = Style.entries.filter { rnd.nextBoolean() }.toSet(), affinity = mapOf("tech" to rnd.nextInt(21) - 10))
            Discover.rank(listOf(p), prefs, now = now).forEach { assertTrue(it.score in 0..100) }
        }
    }

    @Test fun watchQueryIsShortAndClean() {
        assertEquals("Sony WH-1000XM5 Wireless Headphones", Discover.watchQuery("Sony WH-1000XM5 Wireless Headphones (Black) w/ Prime"))
        assertTrue(Discover.watchQuery("A B C D E F G H I J").split(' ').size <= 7)
    }
}
