import com.dealhunter.app.net.DealFeeds
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 1.9.5: what a deal post says - a short summary, promo codes, coupons to clip, and the store's product link (real captured feeds). */
class FeedDetailsTest {
    private fun feed(name: String) = java.util.zip.GZIPInputStream(fixture("$name").inputStream()).bufferedReader().readText()
    private val now = 1_795_000_000_000L

    @Test fun slickdealsPosts() {
        val posts = DealFeeds.parsePosts(feed("feed_slickdeals_frontpage.xml.gz"), DealFeeds.general[0], now)
        posts.forEach { println("${it.listing.title.take(50)} | codes=${it.coupons} clip=${it.clipCoupon} product=${it.listing.productUrl}\n   ${it.summary}") }
        fun p(word: String) = posts.first { word in it.listing.title }
        assertEquals(listOf("BLACKFRIDAY", "EXTRA10"), p("UA HB Trainer").coupons)
        assertEquals(listOf("FEAST"), p("SLUSHi").coupons)
        assertEquals(listOf("CJ9VG5RF"), p("GOOLOO").coupons)
        assertEquals("https://www.amazon.com/dp/B09M9HQG73", p("GOOLOO").listing.productUrl)
        val wolf = p("WOLFBOX")
        assertEquals(listOf("VXDDW1FS"), wolf.coupons); assertEquals("$2.46", wolf.clipCoupon)
        // summaries are readable: no vote counts, links, bulletin-board tags or the repeated copy
        posts.forEach { s ->
            assertFalse(s.summary, s.summary.contains("Thumb Score") || s.summary.contains("http") || s.summary.contains("[LIST]") || s.summary.contains("[*]"))
            assertTrue(s.summary.length <= 245)
        }
        assertTrue(posts.count { it.summary.isNotBlank() } >= posts.size * 0.8)
        // ordinary words are never taken for codes
        assertTrue(posts.flatMap { it.coupons }.none { it.lowercase() in setOf("checkout", "applied", "below", "required") })
    }

    @Test fun dealnewsPosts() {
        val posts = DealFeeds.parsePosts(feed("feed_dealnews.xml.gz"), DealFeeds.general[1], now)
        posts.take(15).forEach { println("${it.listing.title.take(50)} | codes=${it.coupons}\n   ${it.summary}") }
        assertEquals(listOf("EEQOHJ0Z"), posts.first { "Puropal" in it.listing.title }.coupons)
        assertEquals(listOf("H5WN6GZB"), posts.first { "Workpro" in it.listing.title }.coupons)
        assertTrue(posts.first { "Workpro" in it.listing.title }.summary.startsWith("Small electronics repairs"))
        assertTrue(posts.count { it.summary.isNotBlank() } >= posts.size * 0.8)
    }

    @Test fun codesAndClipsInText() {
        assertEquals(listOf("SAVE20"), DealFeeds.coupons("Use code SAVE20 at checkout"))
        assertEquals(listOf("BF25"), DealFeeds.coupons("apply coupon code \"bf25\" in cart"))           // has a digit: a code even in lower case
        assertEquals(emptyList<String>(), DealFeeds.coupons("discount applied automatically, no code needed"))
        assertEquals(emptyList<String>(), DealFeeds.coupons("promo code at checkout"))
        assertEquals("15%", DealFeeds.clipCoupon("clip the 15% off coupon on the product page"))
        assertEquals("", DealFeeds.clipCoupon("Clip coupon on page"))
        assertNull(DealFeeds.clipCoupon("no coupons here"))
    }
}
