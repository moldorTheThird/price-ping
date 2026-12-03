import com.dealhunter.app.net.*
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Deal cards show the store's product photo: the readers must pick the real photo, not a lazy-loading placeholder. */
class PhotoTest {
    private fun page(name: String): List<RawListing> {
        val html = java.util.zip.GZIPInputStream(fixture("$name.gz").inputStream()).bufferedReader().readText()
        val host = name.substringBefore("__"); val url = "https://$host/search"
        return Extract.parse(Jsoup.parse(html, url), url, null)
    }

    @Test fun mostListingsCarryARealPhoto() {
        for (n in listOf("www.amazon.com__2-5-ssd-1tb__plain.html", "www.walmart.com__2-5-ssd-1tb__plain.html",
            "www.newegg.com__2-5-ssd-1tb__plain.html", "www.staples.com__2-5-ssd-1tb__browser.html",
            "www.bhphotovideo.com__2-5-ssd-1tb__plain.html", "www.lowes.com__dewalt__browser.html")) {
            val l = page(n)
            val withPhoto = l.count { it.imageUrl != null }
            println("$n: $withPhoto/${l.size} with photo; e.g. ${l.firstOrNull { it.imageUrl != null }?.imageUrl}")
            assertTrue("$n: only $withPhoto/${l.size} have a photo", l.isNotEmpty() && withPhoto >= l.size * 0.8)
            assertTrue("$n: placeholder kept", l.mapNotNull { it.imageUrl }.all { Extract.realImage(it) })
        }
    }

    @Test fun placeholdersAreRecognised() {
        assertFalse(Extract.realImage("https://images-na.ssl-images-amazon.com/images/G/01/x-locale/common/grey-pixel.gif"))
        assertFalse(Extract.realImage("data:image/gif;base64,R0lGOD"))
        assertFalse(Extract.realImage("https://x.example/icons/logo.svg"))
        assertTrue(Extract.realImage("https://m.media-amazon.com/images/I/51YwKU-01DL._AC_SX148_SY213_QL70_.jpg"))
    }
}
