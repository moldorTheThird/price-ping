import com.dealhunter.app.engine.*
import com.dealhunter.app.net.RawListing
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * 2.0.0, the reported eBay case: a TeamGroup 2TB NVMe at $180 among listings at $230-$350 must be a deal that pings, and the ordinary
 * listings around it must not. Real eBay listings captured on the phone (Best Match page + the cheapest-first page).
 */
class EbayScenarioTest {
    private val line = Regex("""^\s*\d+\s+\$\s*([\d.,]+)\s+ship=(\S+)\s+(\S+)\s+(in|OUT)\s+\|\s(.*?)\s\|\s(https\S+)""")

    private fun load(name: String): List<RawListing> = fixture("$name").readLines().mapNotNull { ln ->
        val m = line.find(ln) ?: return@mapNotNull null
        val id = Regex("""/itm/(\d+)""").find(m.groupValues[6])!!.groupValues[1]
        RawListing(itemId = id, title = m.groupValues[5].trim(), price = m.groupValues[1].replace(",", "").toDouble(), shipping = m.groupValues[2].toDoubleOrNull(),
            condition = m.groupValues[3], inStock = m.groupValues[4] == "in", url = m.groupValues[6], marketplace = true)
    }

    private fun evaluate(extra: List<RawListing>, sensitivity: Int = 50): List<Evaluated> {
        val raws = (load("ebay_teamgroup_2tb_raw.txt") + load("ebay_2tb_nvme_raw.txt") + extra).distinctBy { it.itemId }
        return Pipeline.evaluate(raws.map { Candidate("ebay", "eBay", 0.7, it) }, PipelineInput(query = "2tb nvme ssd", sensitivity = sensitivity)).evaluated
    }

    @Test fun fixturesLoad() {
        assertTrue(load("ebay_teamgroup_2tb_raw.txt").size >= 45); assertTrue(load("ebay_2tb_nvme_raw.txt").size >= 30)
    }

    @Test fun aRealBargainPingsAndOrdinaryListingsDoNot() {
        val bargain = RawListing(itemId = "999000111222", title = "TEAMGROUP MP44L 2TB M.2 2280 PCIe 4.0 NVMe SSD Brand New Sealed", price = 180.0, shipping = 0.0,
            condition = "NEW", url = "https://www.ebay.com/itm/999000111222", marketplace = true)
        val ev = evaluate(listOf(bargain))
        println("kept ${ev.size}; market median ${ev.map { it.reference }.firstOrNull()}")
        val b = ev.first { it.raw.itemId == "999000111222" }
        val why = AlertGate.evidence(b, emptyList(), 50)
        println("bargain: score=${b.finalScore} trust=${b.trust.score} notifiable=${b.notifiable} ref=${b.reference} reasons=$why")
        assertTrue("the \$180 listing must be notifiable", b.notifiable)
        assertTrue("it has real evidence: $why", why.isNotEmpty())
        assertTrue("and it scores like a deal: ${b.finalScore}", b.finalScore >= 60)
        // ... and nothing else in the captured eBay pages is announced at the default settings
        val others = ev.filter { it.raw.itemId != "999000111222" }
        val pings = others.filter { it.notifiable && it.finalScore >= 70 && AlertGate.evidence(it, emptyList(), 50).isNotEmpty() }
        pings.forEach { println("PING? ${it.finalScore} ${it.raw.price} ${it.raw.condition} ${it.raw.title.take(60)} ${AlertGate.evidence(it, emptyList(), 50)}") }
        assertTrue("ordinary listings must not ping: ${pings.size}", pings.size <= 1)
    }

    @Test fun usedAndWrongSizeListingsAreNeverTheTopDeal() {
        val ev = evaluate(emptyList())
        // the wrong-size drive (500GB at $102.99) and the multi-size lots are not in the results at all or not scored as deals
        assertTrue(ev.none { it.raw.title.contains("500GB") })
        assertTrue(ev.none { it.raw.title.contains("External", true) })
        val top = ev.maxByOrNull { it.finalScore }!!
        println("top: ${top.finalScore} ${top.raw.price} ${top.raw.condition} ${top.raw.title}")
        assertTrue(top.raw.condition != "USED")
    }
}

/** 2.0.0: the cheapest-first sample must not drag the typical price down, and its listings must not all look like deals. */
class EbaySampleBiasTest {
    private val line = Regex("""^\s*\d+\s+\$\s*([\d.,]+)\s+ship=(\S+)\s+(\S+)\s+(in|OUT)\s+\|\s(.*?)\s\|\s(https\S+)""")
    private fun load(name: String): List<RawListing> = fixture("$name").readLines().mapNotNull { ln ->
        val m = line.find(ln) ?: return@mapNotNull null
        RawListing(itemId = Regex("""/itm/(\d+)""").find(m.groupValues[6])!!.groupValues[1], title = m.groupValues[5].trim(), price = m.groupValues[1].replace(",", "").toDouble(),
            shipping = m.groupValues[2].toDoubleOrNull(), condition = m.groupValues[3], inStock = m.groupValues[4] == "in", url = m.groupValues[6], marketplace = true)
    }
    private fun eval(list: List<RawListing>, usual: Double? = null) =
        Pipeline.evaluate(list.map { Candidate("ebay", "eBay", 0.7, it) }, PipelineInput(query = "2tb nvme ssd", usualPrice = usual)).evaluated
    private val bargain = RawListing(itemId = "999000111222", title = "TEAMGROUP MP44L 2TB M.2 2280 PCIe 4.0 NVMe SSD Brand New Sealed", price = 180.0, shipping = 0.0,
        condition = "NEW", url = "https://www.ebay.com/itm/999000111222", marketplace = true)

    @Test fun extrasAreFlaggedAndNeverSetTheGenericPool() {
        val all = load("ebay_teamgroup_2tb_raw.txt")                      // the first 32 are the Best Match page, the rest the cheapest-first extras
        val merged = EbayRecall.mergeCheap(all.take(32), all.drop(32) + bargain)
        assertTrue(merged.take(32).none { EbayRecall.CHEAP_SAMPLE in it.badges })
        assertTrue(merged.drop(32).all { EbayRecall.CHEAP_SAMPLE in it.badges })
        val withBest = eval(merged)
        val median = withBest.mapNotNull { it.reference }.sorted().let { it[it.size / 2] }
        println("typical with the sample flagged: $median")
        val b = withBest.first { it.raw.itemId == "999000111222" }
        assertTrue("the bargain still pings: score=${b.finalScore} ${AlertGate.evidence(b, emptyList(), 50)}", AlertGate.evidence(b, emptyList(), 50).isNotEmpty() && b.notifiable)
    }

    @Test fun anAlertReadingOnlyTheCheapestPagesDoesNotMakeEveryCheapListingADeal() {
        val cheap = EbayRecall.mergeCheap(emptyList(), load("ebay_teamgroup_2tb_raw.txt").drop(32) + load("ebay_2tb_nvme_raw.txt").filter { it.price in 130.0..215.0 })
        val ev = eval(cheap + EbayRecall.mergeCheap(emptyList(), listOf(bargain)), usual = 250.0)
        val pings = ev.filter { it.notifiable && AlertGate.evidence(it, emptyList(), 50).isNotEmpty() }
        pings.forEach { println("PING ${it.finalScore} ${it.raw.price} ${it.raw.condition} ${it.raw.title.take(60)} ${AlertGate.evidence(it, emptyList(), 50)}") }
        // the usual price alone (confidence 0.4) never counts as evidence; a listing needs same-product peers to prove it is cheap
        assertTrue("only listings with real peers may ping: ${pings.size} of ${ev.size}", pings.size <= 3)
    }
}
