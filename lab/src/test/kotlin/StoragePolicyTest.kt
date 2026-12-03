import com.dealhunter.app.engine.StoragePolicy
import com.dealhunter.app.engine.StoragePolicy.P
import org.junit.Assert.*
import org.junit.Test

/** Storage caps and history thinning: small, but nothing that charts and verdicts rely on is lost. */
class StoragePolicyTest {
    private val day = 86_400_000L
    private val now = 1_795_000_000_000L

    @Test fun recentHistoryIsKeptWhole() {
        val pts = (0 until 60).map { P(it.toLong(), "a|k", now - it * 12 * 3_600_000L, 100.0 + it % 5) }   // twice a day, 30 days
        assertTrue(StoragePolicy.thin(pts, now, 400).isEmpty())
    }

    @Test fun olderHistoryKeepsDailyThenWeeklyLowsAndHighs() {
        var id = 0L
        val pts = ArrayList<P>()
        for (d in 0 until 200) for (h in 0 until 4) pts += P(id++, "a|k", now - d * day - h * 6 * 3_600_000L, 100.0 + ((d * 7 + h * 3) % 11))
        val drop = StoragePolicy.thin(pts, now, 10_000).toSet()
        val kept = pts.filter { it.id !in drop }
        // every day 31..90 keeps at most 2 readings, every week beyond keeps at most 2
        val mid = kept.filter { now - it.ts in (30 * day + 1)..(90 * day) }.groupBy { it.ts / day }
        assertTrue(mid.values.all { it.size <= 2 })
        val old = kept.filter { now - it.ts > 90 * day }.groupBy { it.ts / (7 * day) }
        assertTrue(old.values.all { it.size <= 2 })
        // the overall low and high survive (so "lowest ever" and "raised before the sale" still work)
        assertEquals(pts.minOf { it.price }, kept.minOf { it.price }, 0.0)
        assertEquals(pts.maxOf { it.price }, kept.maxOf { it.price }, 0.0)
        assertTrue("${kept.size} of ${pts.size} kept", kept.size < pts.size / 2)
        // the newest reading is never dropped
        assertTrue(pts.maxBy { it.ts }.id !in drop)
    }

    @Test fun perListingCapDropsOldestFirstButKeepsNewest() {
        val pts = (0 until 50).map { P(it.toLong(), "a|k", now - it * 3_600_000L, 10.0 + it) }
        val drop = StoragePolicy.thin(pts, now, 20).toSet()
        val kept = pts.filter { it.id !in drop }
        assertEquals(20, kept.size)
        assertTrue(0L !in drop)
        assertTrue(kept.all { it.id < 20 })
    }

    @Test fun seriesAreThinnedIndependently() {
        val a = (0 until 10).map { P(it.toLong(), "1|a", now - 100 * day - it * 3_600_000L, 5.0 + it) }
        val b = listOf(P(100, "1|b", now - 100 * day, 9.0))
        val drop = StoragePolicy.thin(a + b, now, 400).toSet()
        assertTrue(100L !in drop)
        assertEquals(8, drop.size)   // a's ten same-week readings -> low + high
    }

    @Test fun filesTrimOldestFirstAndSpareFilesInUse() {
        val f = listOf(
            StoragePolicy.FileInfo("old", 40, now - 10 * day), StoragePolicy.FileInfo("mid", 40, now - 5 * day),
            StoragePolicy.FileInfo("new", 40, now - 1 * day), StoragePolicy.FileInfo("busy", 40, now - 1_000),
        )
        assertEquals(listOf("old", "mid"), StoragePolicy.trimFiles(f, 80, now))
        assertTrue(StoragePolicy.trimFiles(f, 1_000, now).isEmpty())
        assertFalse("busy" in StoragePolicy.trimFiles(f, 0, now))
    }

    @Test fun limitGrowsWithAlertsAndNeverSqueezesWhatAlertsShow() {
        assertEquals(60, StoragePolicy.limitMb(StoragePolicy.AUTO, 0))
        assertEquals(260, StoragePolicy.limitMb(StoragePolicy.AUTO, 20))
        assertEquals(500, StoragePolicy.limitMb(StoragePolicy.AUTO, 200))
        assertEquals(60, StoragePolicy.limitMb(50, 0))          // old 50 MB setting = Auto
        assertEquals(250, StoragePolicy.limitMb(250, 40))
        val c = StoragePolicy.caps(260, perAlert = 100)
        assertEquals(300, c.listingsPerAlert)
        // squeezing keeps more deals per alert than an alert shows, and 30+ days of history
        for (shown in listOf(10, 50, 100)) assertTrue(StoragePolicy.squeeze(StoragePolicy.caps(60, shown), shown).listingsPerAlert > shown)
        val sq = StoragePolicy.squeeze(c, 100)
        assertTrue(sq.priceDays >= 90 && sq.inactiveDays < c.inactiveDays && sq.reviewDays < c.reviewDays)
        assertTrue(c.cacheBytes in 20L * 1_048_576..60L * 1_048_576)
        assertEquals("1.5 MB", StoragePolicy.size(1_572_864))
    }
}
