import com.dealhunter.app.engine.*
import com.dealhunter.app.net.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class SaleCalendarTest {
    private fun d(y: Int, m: Int, day: Int) = LocalDate.of(y, m, day)
    private fun ev(y: Int, id: String) = SaleCalendar.events(y).first { it.id == id }

    @Test fun holidayDatesFollowTheCalendarRules() {
        assertEquals(d(2026, 11, 20) , ev(2026, "blackfriday").start.plusDays(1))   // week-before start = Thanksgiving-7 = Nov 19
        assertEquals(d(2026, 11, 30), ev(2026, "blackfriday").end)                    // Cyber Monday
        assertEquals(d(2027, 2, 14), ev(2027, "superbowl").end)                       // 2nd Sunday of February
        assertEquals(d(2027, 2, 15), ev(2027, "presidents").end)                      // 3rd Monday of February
        assertEquals(d(2026, 5, 25), ev(2026, "memorial").end)
        assertEquals(d(2026, 9, 7), ev(2026, "labor").end)
        assertEquals(d(2026, 6, 21), ev(2026, "fathersday").end)
        for (y in 2024..2035) for (e in SaleCalendar.events(y)) assertTrue("${e.id} $y ends before it starts", !e.end.isBefore(e.start))
    }

    @Test fun headsUpFiresOnceInTheWindowAndOnlyForMatchingAlerts() {
        val q = listOf("1TB SSD", "DeWalt drill")
        val due = SaleCalendar.dueHeadsUps(d(2026, 11, 17), q, emptySet())
        val bf = due.first { it.first.id == "blackfriday" }
        assertEquals(listOf(0, 1), bf.second)                                          // covers everything
        assertTrue("too early for anything else", due.none { it.first.id != "blackfriday" })
        assertTrue("already sent -> silent", SaleCalendar.dueHeadsUps(d(2026, 11, 17), q, setOf(bf.first.key)).none { it.first.id == "blackfriday" })
        assertTrue("two weeks out is too early", SaleCalendar.dueHeadsUps(d(2026, 11, 1), q, emptySet()).isEmpty())
        // Super Bowl TV sales: relevant to headphones, not to a drill
        val sb = SaleCalendar.dueHeadsUps(d(2027, 1, 30), listOf("Sony headphones", "DeWalt drill"), emptySet()).first { it.first.id == "superbowl" }
        assertEquals(listOf(0), sb.second)
        // Presidents Day covers tools and TVs/audio alike
        assertEquals(listOf(0, 1), SaleCalendar.dueHeadsUps(d(2027, 2, 9), listOf("Sony headphones", "DeWalt drill"), emptySet()).first { it.first.id == "presidents" }.second)
    }

    @Test fun yearEndAndNewYearWrapCorrectly() {
        assertTrue(SaleCalendar.upcoming(d(2026, 12, 30)).any { it.id == "afterxmas" })
        assertTrue("event spanning into January is still running", SaleCalendar.upcoming(d(2027, 1, 2)).any { it.id == "afterxmas" })
        assertTrue(SaleCalendar.upcoming(d(2027, 1, 20), 30).any { it.id == "superbowl" })
        assertTrue(SaleCalendar.upcoming(d(2026, 11, 27)).any { it.id == "blackfriday" && it.runningOn(d(2026, 11, 27)) })
    }

    @Test fun neverCrashesOnOddQueries() {
        for (q in listOf("", " ", "💥", "a".repeat(3000), "null")) SaleCalendar.upcoming(d(2026, 11, 20)).forEach { SaleCalendar.relevant(it, q) }
        for (day in 0 until 800) SaleCalendar.dueHeadsUps(d(2025, 1, 1).plusDays(day.toLong()), listOf("tv", "drill"), emptySet())
    }

    @Test fun feedPostsAnnouncingFutureSalesAreHeldBackFromLiveDeals() {
        val sd = DealFeeds.feeds.first { it.id == "slickdeals" }
        val now = java.util.Calendar.getInstance().apply { set(2026, 10, 10, 12, 0, 0) }.timeInMillis   // Nov 10 2026
        val xml = """<rss><channel>
          <item><title>(starts 11/19) Sony WH-1000XM5 Headphones ${'$'}228 + Free S&H</title><link>https://x.example/a</link></item>
          <item><title>Sony WH-1000XM4 Headphones ${'$'}148 at Amazon</title><link>https://x.example/b</link></item>
          <item><title>Sale starts 12/3: LG C4 65" OLED TV ${'$'}999</title><link>https://x.example/c</link></item>
          </channel></rss>"""
        assertEquals(listOf("https://x.example/b"), DealFeeds.parse(xml, sd, now).map { it.itemId })
        val up = DealFeeds.parseUpcoming(xml, sd, now)
        assertEquals(setOf("https://x.example/a", "https://x.example/c"), up.map { it.url }.toSet())
        assertEquals(228.0, up.first { it.url.endsWith("/a") }.price!!, 0.001)
        // the day a sale starts, it is live
        val later = java.util.Calendar.getInstance().apply { set(2026, 10, 19, 8, 0, 0) }.timeInMillis
        assertTrue(DealFeeds.parse(xml, sd, later).any { it.itemId.endsWith("/a") })
        assertTrue(DealFeeds.parseUpcoming(xml, sd, later).none { it.url.endsWith("/a") })
    }

    @Test fun startDateYearRollover() {
        val dec28 = java.util.Calendar.getInstance().apply { set(2026, 11, 28, 12, 0, 0) }.timeInMillis
        val t = DealFeeds.startOf("(starts 1/5)", dec28)!!
        assertEquals(2027, java.util.Calendar.getInstance().apply { timeInMillis = t }.get(java.util.Calendar.YEAR))
        assertNull(DealFeeds.startOf("starts 13/40", dec28)); assertNull(DealFeeds.startOf("no date", dec28)); assertNull(DealFeeds.startOf("starts 2/31", dec28))
    }

    @Test fun categoryFeedsAreChosenByWhatYouSearch() {
        assertEquals(DealFeeds.general.size, DealFeeds.feedsFor(emptySet()).size)
        assertTrue(DealFeeds.feedsFor(setOf("computers")).any { it.id == "dealnews-computers" })
        assertTrue(DealFeeds.feedsFor(setOf("tools")).any { it.id == "dealnews-home" })
        assertTrue(DealFeeds.feedsFor(setOf("audio", "camera", "computers", "gaming", "office")).size <= DealFeeds.general.size + 2)
        assertEquals(DealFeeds.feedsFor(setOf("audio", "camera")).count { it.cat != null }, 1)   // both map to electronics, no duplicate
    }
}
