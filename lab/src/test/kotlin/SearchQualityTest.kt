import com.dealhunter.app.engine.*
import com.dealhunter.app.net.RawListing
import org.junit.Assert.*
import org.junit.Test

/** 2.0.0: the search accepts the right drives and rejects the wrong kind (real eBay / Newegg titles captured on the phone, 2026-12). */
class SearchQualityTest {
    private val q = "2tb nvme ssd"

    @Test fun wrongKindOfDriveIsRejected() {
        val rejected = listOf(
            "New SanDisk 2TB Extreme External Portable SSD Storage USB-C - Sealed in Box",              // external
            "Team Group CX2 2.5\" 1TB SATA III 3D NAND Internal Solid State Drive (SSD)",                // wrong size + SATA
            "WD Blue 2TB SATA 2.5\" Internal SSD",                                                       // SATA
            "Seagate 12TB Internal Hard Drive NVMe",                                                      // 12TB is not 2TB
            "Samsung T7 Shield 2TB Portable SSD USB 3.2",                                                // portable
        )
        rejected.forEach { assertNotNull("should reject: $it", Relevance.why(it, q, "")) }
    }

    @Test fun rightDrivesAreAccepted() {
        val accepted = listOf(
            "Samsung 990 EVO Plus 2TB NVMe M.2 2280 Internal SSD PCIe 4.0/5.0 7250MB/s",
            "Crucial P3 Plus 2TB M.2 PCIe Gen4 x4 Internal Solid State Drive",                           // no "NVMe" word, no "SSD" word
            "TEAMGROUP MP44L 2TB Gen4 M.2 2280 PCIe 4.0 SSD",
            "Samsung 990 PRO 2TB M.2 NVMe Internal Solid State Drive",                                    // no "SSD" word
            "Kingston NV2 2000GB NVMe M.2 SSD",                                                           // 2000GB = 2TB
            "Fanxiang M.2 NVME Gen 4 Internal 1TB 2TB 4TB SSD Lot HeatSink",                              // the size is one of several
            "WD_BLACK SN850X 2 TB NVMe SSD with Heatsink",                                                // "2 TB"
        )
        accepted.forEach { assertNull("should accept: $it -> ${Relevance.why(it, q, "")}", Relevance.why(it, q, "")) }
    }

    @Test fun pcieGenerationAndFormFactor() {
        assertNotNull(Relevance.why("Crucial P3 2TB M.2 PCIe Gen3 x4 NVMe SSD", "2tb gen4 nvme ssd", ""))
        assertNull(Relevance.why("Crucial P3 Plus 2TB M.2 PCIe Gen4 x4 NVMe SSD", "2tb gen4 nvme ssd", ""))
        assertNotNull(Relevance.why("Samsung 990 EVO 1TB NVMe M.2 SSD", "1tb 2.5 sata ssd", ""))
        assertNull(Relevance.why("Crucial MX500 1TB 3D NAND SATA 2.5-inch Internal SSD", "1tb 2.5 sata ssd", ""))
    }

    @Test fun specsAreReadFromTitles() {
        val s = SpecMatch.of("WD_BLACK SN850X 2 TB NVMe M.2 2280 PCIe Gen 4 x4 Internal SSD")
        assertEquals(setOf(2000), s.capacityGb); assertEquals(setOf("nvme"), s.iface); assertEquals(setOf("m2"), s.form); assertEquals(setOf(4), s.gen)
        assertEquals(setOf(1000), SpecMatch.of("1024GB SSD").capacityGb)
        assertEquals(setOf(2000), SpecMatch.of("2000GB").capacityGb)
        assertEquals(setOf(512), SpecMatch.of("512GB").capacityGb)
        assertTrue("external" in SpecMatch.of("Portable SSD 1TB USB-C").form)
    }

    @Test fun differentClassesAreNotPeers() {
        assertTrue(SpecMatch.differentClass("Samsung 990 EVO 2TB NVMe M.2", "Crucial MX500 2TB SATA 2.5"))
        assertTrue(SpecMatch.differentClass("Crucial T705 2TB PCIe Gen5 NVMe", "Crucial P3 2TB PCIe Gen3 NVMe"))
        assertFalse(SpecMatch.differentClass("Samsung 990 EVO 2TB NVMe M.2", "WD Black SN770 2TB NVMe M.2"))
    }

    // ---- eBay: ask for the cheapest listings above a floor ----
    @Test fun ebayFloorAndMerge() {
        assertEquals(135.0, EbayRecall.priceFloor(250.0)!!, 0.001)       // 55% of $250, a multiple of $5
        assertEquals(95.0, EbayRecall.priceFloor(180.0)!!, 0.001)
        assertNull(EbayRecall.priceFloor(null)); assertNull(EbayRecall.priceFloor(12.0))
        assertNull(EbayRecall.typicalOf(listOf(200.0, 210.0)))      // too few to know
        assertEquals(240.0, EbayRecall.typicalOf(listOf(230.0, 235.0, 240.0, 240.0, 245.0, 250.0, 255.0, 260.0))!!, 15.0)
        assertEquals("&_sop=15&_ipg=120&_udlo=135&LH_ItemCondition=1000", EbayRecall.sortedParams(135.0, "NEW"))
        assertEquals("&_sop=15&_ipg=120", EbayRecall.sortedParams(null, "ANY"))
        val a = RawListing("1", "A", 200.0, url = "https://www.ebay.com/itm/123456789012")
        val b = RawListing("2", "A again", 180.0, url = "https://www.ebay.com/itm/123456789012?hash=x")
        val c = RawListing("3", "C", 181.0, url = "https://www.ebay.com/itm/999999999999")
        assertEquals(listOf("A", "C"), EbayRecall.merge(listOf(a), listOf(b, c)).map { it.title })
    }
}

/** 2.0.0: titles that name the drive without saying "NVMe" or "SSD", and brands written in more than one way (real eBay titles). */
class SearchRecallTest {
    private fun ok(title: String, q: String) = assertNull("should match '$q': $title -> ${Relevance.why(title, q, "")}", Relevance.why(title, q, ""))
    private fun no(title: String, q: String) = assertNotNull("should NOT match '$q': $title", Relevance.why(title, q, ""))

    @Test fun m2WithoutTheWordsNvmeOrSsd() {
        ok("TeamGroup 2280mm T-Force Z44A5 Series 2TB M.2 SSD", "2tb nvme ssd")
        ok("Team Group MP34 TM8FP6002T0C101 2TB,Internal,M.2 2280 Hard Drive", "2tb nvme ssd")
        no("Samsung 870 EVO 2TB M.2 SATA SSD", "2tb nvme ssd")                       // SATA M.2 is not NVMe
    }

    @Test fun brandsWrittenSeveralWays() {
        ok("Team TForce Z4 Series Z44A7Q 2TB M.2 NVMe SSD (TM8FFW002T0C134)", "teamgroup 2tb nvme ssd")
        ok("TEAMGROUP MP44L 2TB SLC Cache NVMe PCIe Gen 4x4 M.2 2280", "teamgroup 2tb nvme ssd")
        ok("Team Group MP33 2TB SSD M.2 2280 NVMe", "teamgroup 2tb nvme ssd")
        ok("Western Digital Black SN850X 2TB NVMe SSD", "wd 2tb nvme ssd")
        no("Samsung 990 PRO 2TB NVMe SSD", "teamgroup 2tb nvme ssd")                 // another brand
    }
}

class SearchFormsTest {
    private fun ok(title: String, q: String) = assertNull("should match '$q': $title -> ${Relevance.why(title, q, "")}", Relevance.why(title, q, ""))
    private fun no(title: String, q: String) = assertNotNull("should NOT match '$q': $title", Relevance.why(title, q, ""))

    @Test fun pluralsOrdinalsAndSpellings() {
        ok("Anker Soundcore Life P3 True Wireless Earbud", "soundcore earbuds")
        ok("Apple AirPods Pro (2nd Generation) with MagSafe Case USB-C", "airpods pro 2")
        ok("Sony PlayStation 5 Console Digital Edition", "sony ps5")             // ps5 = playstation 5 (as "playstation5" once compacted)
        ok("Anker 65W USB-C Charger", "anker 65w usbc charger")
        ok("LG 65\" Class C3 OLED 4K UHD Smart TV", "lg 65 oled 4k tv")
        no("Apple AirPods Pro (1st Generation)", "airpods pro 2")                // the other generation is not the product
        no("Anker Soundcore Life P3 Case Only", "soundcore earbuds")
    }
}
