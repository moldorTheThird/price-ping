import com.dealhunter.app.engine.Announced
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 2.6.6: the same thing is announced once, and again only when it is cheaper. */
class AnnouncedTest {
    private val now = 1_795_000_000_000L
    private val day = 86_400_000L
    private val ssd = "Samsung 990 EVO 1TB NVMe M.2 SSD"

    @Test fun onceUnlessCheaper() {
        val a = Announced()
        assertTrue(a.claim(ssd, 80.0, listOf("amazon:b1"), now))
        for (later in listOf(1L, 2 * day, 30 * day)) assertFalse(a.claim(ssd, 80.0, listOf("amazon:b1"), now + later))
        assertFalse("a few cents lower is not a drop", a.claim(ssd, 79.5, listOf("amazon:b1"), now + 31 * day))
        assertFalse("nor is under 3 percent", a.claim(ssd, 78.0, listOf("amazon:b1"), now + 31 * day))
        assertTrue("really cheaper", a.claim(ssd, 74.0, listOf("amazon:b1"), now + 31 * day))
        assertFalse("measured against the lowest announced, not the last seen", a.claim(ssd, 80.0, listOf("amazon:b1"), now + 32 * day))
        assertFalse(a.claim(ssd, 74.0, listOf("amazon:b1"), now + 32 * day))
    }

    @Test fun theSameProductElsewhereIsTheSameThing() {
        val a = Announced()
        assertTrue(a.claim(ssd, 80.0, listOf("amazon:b1"), now))
        assertFalse("another store, same price", a.allows("Samsung 990 EVO 1TB NVMe SSD", 80.0, listOf("newegg:n1"), now + day))
        assertFalse("a changed title is still the same listing", a.allows("Great drive on sale", 80.0, listOf("amazon:b1"), now + day))
        assertTrue("another size is another product", a.allows("Samsung 990 EVO 2TB NVMe M.2 SSD", 80.0, listOf("newegg:n2"), now + day))
        assertTrue("another product", a.allows("WD Black SN850X 1TB NVMe SSD", 80.0, listOf("newegg:n3"), now + day))
    }

    @Test fun somethingFarCheaperDoesNotHideTheProduct() {
        val a = Announced()
        assertTrue(a.claim(ssd, 12.0, listOf("shop:heatsink"), now))
        assertTrue(a.allows(ssd, 80.0, listOf("amazon:b1"), now + day))
    }

    @Test fun keptAcrossRestartsAndForgottenOnlyWhenLongGone() {
        val dir = File.createTempFile("announced", "").let { it.delete(); it.mkdirs(); it }
        val f = File(dir, "announced.tsv")
        try {
            val a = Announced(f)
            assertTrue(a.isNew)
            assertTrue(a.claim("Acme\tthing\nDeluxe 500", 50.0, listOf("shop:1", "shop|acme thing"), now))
            assertFalse(Announced(f).isNew)
            assertFalse(Announced(f).allows("Acme thing Deluxe 500", 50.0, listOf("shop:1"), now + day))
            // still being offered: remembered from the last time it was held back
            assertFalse(Announced(f).allows("x", 50.0, listOf("shop:1"), now + 150 * day))
            assertFalse(Announced(f).allows("x", 50.0, listOf("shop:1"), now + 300 * day))
            assertTrue("gone for over half a year", Announced(f).allows("x", 50.0, listOf("shop:1"), now + 600 * day))
            Announced(f).clear()
            assertTrue(Announced(f).allows("x", 50.0, listOf("shop:1"), now))
            assertFalse("cleared is not new: old rows are not brought back", Announced(f).isNew)
        } finally { dir.deleteRecursively() }
    }

    @Test fun whatEarlierVersionsAnnouncedIsBroughtOver() {
        val a = Announced()
        a.seed(listOf(Announced.Entry(ssd, 80.0, now, setOf("amazon:b1"))), now)
        assertFalse(a.claim(ssd, 80.0, listOf("amazon:b1"), now + day))
        assertTrue(a.claim(ssd, 70.0, listOf("amazon:b1"), now + day))
    }

    @Test fun twoChecksAtOnceAnnounceItOnce() {
        val a = Announced()
        val won = java.util.concurrent.atomic.AtomicInteger()
        (0 until 8).map { Thread { if (a.claim(ssd, 80.0, listOf("amazon:b1"), now)) won.incrementAndGet() } }.onEach { it.start() }.forEach { it.join() }
        assertEquals(1, won.get())
    }
}
