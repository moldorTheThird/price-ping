import com.dealhunter.app.engine.Relevance
import org.junit.Assert.*
import org.junit.Test

/** Real titles from the 2026-11-29 capture of the search  2.5" SSD 1TB  (the user's alert). */
class RelevanceTest {
    private val q = "2.5\" SSD 1TB"

    @Test fun realMatchesAreKept() {
        for (t in listOf(
            "Crucial BX500 1 TB Solid State Drive, 2.5\" Internal, SATA (SATA/600)",                       // "Solid State Drive" = SSD, "1 TB"
            "Kingston - SKC600/1024G - Kingston KC600 1 TB Solid State Drive - 2.5 Internal - SATA (SATA/600)",
            "Internal 1TB SATA SSD, 2.5 Inch SSD SATA III 6Gb/s, Solid State Drive, Compatible with Laptop and PC", // "compatible with" AFTER the product
            "DATO 1TB SSD 2.5\" SATA III Internal Solid State Drive, 3D NAND, Compatible with Laptop",
            "Samsung 870 EVO 1TB SATA III 2.5\" Internal SSD",
            "Timetec 1TB 3D NAND SATA III 6Gb/s 2.5 Inch 7mm (0.28\") Internal Solid State Drive",
            "Fanxiang S101 1TB SSD 2,5 inches SATA III",                                                  // decimal comma
        )) assertNull("should match: $t -> ${Relevance.why(t, q, "")}", Relevance.why(t, q, ""))
    }

    @Test fun nonMatchesAreDropped() {
        for (t in listOf(
            "Sandisk Optimus Pro 8100 1TB BiCS TLC 3D CBA NAND PCIe Gen 5 x4 NVMe M.2 Internal SSD",       // "M.2 ... Gen 5" is not 2.5
            "Samsung 870 EVO 2TB SATA III 2.5\" Internal SSD",
            "PNY CS900 500GB 2.5\" SATA III Internal SSD",
            "Replacement 1TB SSD caddy compatible with 2.5\" drives",                                       // replacement BEFORE the product
            "Samsung 870 EVO 1TB 2.5\" SSD for parts not working",
            "Samsung 990 PRO 1TB PCIe 4.0 NVMe M.2 SSD",
        )) assertNotNull("should NOT match: $t", Relevance.why(t, q, ""))
    }

    @Test fun otherSearchesUnchanged() {
        assertTrue(Relevance.matches("Sony WH-1000XM5 Wireless Noise Canceling Headphones", "Sony WH-1000XM5", ""))
        assertFalse(Relevance.matches("Sony WH-1000XM4 Wireless Headphones", "Sony WH-1000XM5", ""))
        assertTrue(Relevance.matches("Samsung 6.7\" Galaxy S24+ 256GB", "Galaxy 6.7 inch", ""))
        assertFalse(Relevance.matches("Samsung 6.1\" Galaxy S24 256GB 7 inch box", "Galaxy 6.7 inch", ""))
        assertTrue(Relevance.matches("WD 2000GB Blue Hard Drive", "WD 2TB HDD", ""))
        assertFalse(Relevance.matches("Ear pads for Sony WH-1000XM5", "Sony WH-1000XM5", "pads"))
    }

    /** Parts and refills sold under the product's name are accessories; the product sold with them is not (found in Discover search, 1.8.0). */
    @Test fun partsAndRefillsVsTheProduct() {
        val q = "frosty swirli"
        for (t in listOf(
            "Frosty SWIRLi Original Pints 2 Pack with Storage Lids, XSKPLID2CD",
            "Frosty SWIRLi Pints And Lids, 4-1/16\"H x 4-5/16\"W, 2 Pack",
            "Frosty Swirli Replacement Blade Assembly",
        )) assertTrue("accessory: $t", Relevance.isAccessory(t, q))
        for (t in listOf(
            "Frosty NC301 SWIRLi Ice Cream Maker, 7 One-Touch Programs, Silver",
            "Frosty NC501 SWIRLi XL Deluxe 11-in-1 Ice Cream and Frozen Treat Maker with 2 XL Pints",
            "Frosty SWIRLi 5-in-1 Ice Cream Maker, Sorbet, Milkshakes, Frozen Treats, 2 Pints",
            "Frosty Swirli Deluxe 11-in-1, includes (2) 24oz Pints and Lids",
        )) assertFalse("product: $t", Relevance.isAccessory(t, q))
        assertFalse("filter describes the pitcher", Relevance.isAccessory("Brita Large Water Filter Pitcher, 10 Cup", "brita pitcher"))
        assertTrue(Relevance.isAccessory("Shark Navigator Vacuum Replacement Filters 4 Pack", "shark vacuum"))
        assertFalse("asked for on purpose", Relevance.isAccessory("Frosty SWIRLi Original Pints 2 Pack", "frosty swirli pints"))
    }
}
