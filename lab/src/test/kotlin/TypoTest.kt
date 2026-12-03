import com.dealhunter.app.engine.Relevance
import org.junit.Assert.*
import org.junit.Test

/** 1.9.5: "1 TB SSD" means "1TB SSD", and a mistyped alert ("1TD SSD") gets a "did you mean" fix instead of silently finding nothing. */
class TypoTest {
    private val ssds = listOf(
        "Samsung 990 EVO Plus 1TB PCIe Gen 4 NVMe M.2 SSD", "Crucial P3 Plus 1TB PCIe Gen4 NVMe M.2 SSD", "WD_BLACK SN770 1TB NVMe SSD",
        "SanDisk 1TB Extreme Portable SSD", "Kingston NV3 1TB M.2 2280 NVMe SSD", "Samsung T7 Shield 2TB Portable SSD",
    )

    @Test fun spacedUnits() {
        assertTrue(Relevance.matches("Samsung 990 EVO Plus 1TB NVMe SSD", "1 TB SSD", ""))
        assertTrue(Relevance.matches("Crucial P3 1 TB NVMe SSD", "1TB SSD", ""))
        assertTrue(Relevance.matches("Anker 20000 mAh power bank", "20000mah power bank", ""))
        assertFalse(Relevance.matches("Samsung T7 2TB Portable SSD", "1 TB SSD", ""))
    }

    @Test fun suggestsTheFix() {
        assertEquals("1TB SSD", Relevance.suggest("1TD SSD", ssds))
        assertEquals("1tb ssd", Relevance.suggest("1tb sdd", ssds))
        assertEquals("samsung ssd", Relevance.suggest("samsnug ssd", ssds))
        // the number never changes: "3TB" is not a typo of "1TB"/"2TB"
        assertNull(Relevance.suggest("3TB SSD", ssds))
        // a search that already works gets no suggestion
        assertNull(Relevance.suggest("1TB SSD", ssds))
        val h = Relevance.hint("1TD SSD", ssds)!!
        assertEquals("No listing mentions '1td' - did you mean '1TB SSD'?", h.substringBefore('|'))
        assertEquals("1TB SSD", h.substringAfter('|'))
    }
}
