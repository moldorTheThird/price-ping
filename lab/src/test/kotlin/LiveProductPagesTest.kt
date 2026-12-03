import com.dealhunter.app.net.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * Golden test: real product pages the phone received on 2026-11-29 (one per store) must read the same price the store's
 * search page listed for that product.
 */
class LiveProductPagesTest {
    private val cases = listOf(
        Triple("amazon", "https://www.amazon.com/dp/B08QBJ2YMG", 316.22),
        Triple("bestbuy", "https://www.bestbuy.com/product/pny-cs900-1tb-internal-ssd-sata/JXF2C42GFR", 129.99),
        Triple("bhphoto", "https://www.bhphotovideo.com/c/product/1606520-REG/samsung_mz_77e1t0b_am_1tb_870_evo_sata.html", 316.22),
        Triple("gamestop", "https://www.gamestop.com/collectibles/funko/pop/products/funko-pop-games-diablo-iv-druid-5-in-vinyl-figure/391131.html", 8.97),
        Triple("microcenter", "https://www.microcenter.com/product/711707/samsung-990-1tb-samsung-v-nand-pcie-gen-4-x4-nvme-m2-internal-ssd", 179.99),
        Triple("newegg", "https://www.newegg.com/kingspec-1tb-2-5-sata/p/0D9-000D-00134", 114.99),
        Triple("officedepot", "https://www.officedepot.com/a/products/8175274/Lenovo-IdeaPad-5a-2-in-1/", 1349.99),
        Triple("staples", "https://www.staples.com/apricorn-aegis-padlock-assd-3pl256-1tbf-1-tb-2-5-internal-solid-state-drive-taa-compliant/product_IM12MB695", 902.29),
        Triple("walmart", "https://www.walmart.com/ip/SANDISK-Optimus-GX-7100-1TB-NVMe-Internal-Gaming-SSD-Solid-State-Drive-Gen4-PCIe-M-2-2280-Up-to-7-250-MB-s/18157859662", 229.0),
    )

    @Test fun everyStoreReadsTheListedPrice() {
        for ((store, url, listed) in cases) {
            val html = java.util.zip.GZIPInputStream(fixture("live_$store.html.gz").inputStream()).bufferedReader().readText()
            val s = ProductPage.parse(html, url)
            println("$store listed=$listed page=${s.price} was=${s.listPrice} photos=${s.images.size} via=${s.source}")
            assertEquals("$store price", listed, s.price ?: -1.0, 0.001)
            assertTrue("$store photo", s.images.isNotEmpty())
        }
    }
}
