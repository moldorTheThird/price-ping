import com.dealhunter.app.engine.Backup
import com.dealhunter.app.engine.Politeness
import com.dealhunter.app.engine.StoreHealth
import com.dealhunter.app.engine.TargetPrice
import org.junit.Assert.*
import org.junit.Test

/** 2.7.0: fewer reasons for a store to show a check, target prices, export and import, quieter store errors. */
class Release270Test {
    @Test fun theBrowserNameFollowsThePhonesBrowserWithoutItsModel() {
        val device = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/147.0.7727.55 Mobile Safari/537.36"
        val ua = Politeness.userAgent(device)
        assertTrue(ua, "Chrome/147.0.0.0" in ua)
        assertFalse("no device model", Regex("SM-|Pixel|ONEPLUS|Build/").containsMatchIn(Politeness.userAgent("Mozilla/5.0 (Linux; Android 14; SM-S918B Build/UP1A) Chrome/130.0.6723.58 Mobile Safari/537.36")))
        assertTrue("Chrome/${Politeness.FALLBACK_VERSION}.0.0.0" in Politeness.userAgent(null))
        assertTrue("an engine older than the fallback keeps the fallback", "Chrome/${Politeness.FALLBACK_VERSION}.0.0.0" in Politeness.userAgent("Chrome/80.0.1.2"))
        assertTrue("Chrome/${Politeness.FALLBACK_VERSION}.0.0.0" in Politeness.userAgent("no version here"))
    }

    @Test fun aStoresRequestToWaitIsObeyed() {
        val now = 1_795_000_000_000L
        assertEquals(120_000L, Politeness.retryAfterMs("120", now))
        assertEquals("never under a minute", Politeness.MIN_WAIT, Politeness.retryAfterMs("5", now))
        assertEquals("never over six hours", Politeness.MAX_WAIT, Politeness.retryAfterMs("999999999", now))
        assertEquals(Politeness.DEFAULT_WAIT, Politeness.retryAfterMs(null, now))
        assertEquals(Politeness.DEFAULT_WAIT, Politeness.retryAfterMs("soon", now))
        val date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.Instant.ofEpochMilli(now + 600_000).atZone(java.time.ZoneOffset.UTC))
        assertEquals(600_000.0, Politeness.retryAfterMs(date, now).toDouble(), 1000.0)
        assertEquals("a date in the past is the minimum", Politeness.MIN_WAIT, Politeness.retryAfterMs(date, now + 3_600_000))
    }

    @Test fun pageReadsStayAwayLongerEachTime() {
        assertEquals(25 * 60_000L, Politeness.pageRestMs(1))
        assertEquals(50 * 60_000L, Politeness.pageRestMs(2))
        assertEquals(100 * 60_000L, Politeness.pageRestMs(3))
        assertEquals(Politeness.MAX_WAIT, Politeness.pageRestMs(30))
        assertEquals(25 * 60_000L, Politeness.pageRestMs(0))
    }

    @Test fun aTargetPriceIsMetAtOrUnderIncludingShipping() {
        assertTrue(TargetPrice.met(99.99, 100.0)); assertTrue(TargetPrice.met(100.0, 100.0)); assertTrue(TargetPrice.met(100.004, 100.0))
        assertFalse(TargetPrice.met(100.01, 100.0)); assertFalse(TargetPrice.met(50.0, null)); assertFalse(TargetPrice.met(50.0, 0.0)); assertFalse(TargetPrice.met(0.0, 100.0))
        assertEquals("at or under your \$250 target", TargetPrice.reason(250.0))
        assertEquals("\$19.99", TargetPrice.money(19.99))
    }

    @Test fun aStoreThatRefusesAppsDoesNotTurnTheCardRed() {
        val refuse = "${StoreHealth.REFUSES} (nothing to verify) - retrying after 5:00 PM; Google lookup used if set up"
        val bot = "bot check - paused until 5:00 PM"
        assertNull(StoreHealth.cardError(emptyList(), 3))
        assertNull("one refusing store among several", StoreHealth.cardError(listOf("Target" to refuse), 3))
        assertEquals("Amazon: $bot", StoreHealth.cardError(listOf("Target" to refuse, "Amazon" to bot), 3))
        assertNotNull("all it asked: say so, or it looks like no deals", StoreHealth.cardError(listOf("Target" to refuse), 1))
        assertNull("a store the phone's blocker hides", StoreHealth.cardError(listOf("Office Depot" to "Unable to resolve host \"www.officedepot.com\": No address associated with hostname"), 3))
        assertNotNull("Google lookup failing is fixable", StoreHealth.cardError(listOf("Target" to "$refuse; Google lookup: key rejected"), 3))
    }

    private val alert = Backup.Alert(7, "SSD", "1TB SSD", "case", 20.0, 90.0, "NEW", "amazon,newegg", 40, 80, true, 1_700_000_000_000L, "silent", 60.0)
    private val data = Backup.Data(
        alerts = listOf(alert),
        sites = listOf(Backup.Site("My shop", "https://shop.example/s?q={query}", "SELECTORS", ".item", ".t", ".p", "a", "img", true, false)),
        purchases = listOf(Backup.Purchase(7, "k1", "bestbuy", "Best Buy", "Acme Drive", "https://x.example/p", null, 79.99, 1_700_000_000_000L, 15, "ADJUST", "watching")),
        picks = listOf(Backup.Pick("k2", "Acme Mug", 12.0, 20.0, "Acme", "https://x.example/m", null, "home", 70, "r1\nr2", "DealNews", 1_700_000_000_000L, "A mug.")),
        dismissed = listOf(Backup.Dismissed(7, "k3", "fp", "Bad one", "Amazon", 5L)),
        settings = mapOf("intervalMin" to 120, "wifiOnly" to true, "discoverInterests" to listOf("gaming", "home"), "discoverKeywords" to "ssd"),
    )

    @Test fun anExportReadsBackTheSame() {
        val back = Backup.decode(Backup.encode(data))!!
        assertEquals(data.alerts, back.alerts); assertEquals(data.sites, back.sites); assertEquals(data.purchases, back.purchases)
        assertEquals(data.picks, back.picks); assertEquals(data.dismissed, back.dismissed); assertEquals(data.settings, back.settings)
    }

    @Test fun anExportCarriesNoKeysAndNothingAboutThePhone() {
        val text = Backup.encode(data)
        for (word in listOf("cred_", "api_key", "secret", "private_key", "cookie", "password")) assertFalse(word, text.contains(word, true))
    }

    @Test fun aSoundPickedOnAnotherPhoneIsDropped() {
        val text = Backup.encode(data.copy(alerts = listOf(alert.copy(sound = "content://media/external/audio/media/9"))))
        assertNull(Backup.decode(text)!!.alerts.single().sound)
    }

    @Test fun aFileThatIsNotOursIsRefused() {
        assertNull(Backup.decode("not json")); assertNull(Backup.decode("{}")); assertNull(Backup.decode("[]"))
        assertNull(Backup.decode("""{"app":"other","version":1}"""))
        assertNull("a newer format", Backup.decode("""{"app":"price-ping","version":99}"""))
        assertNull(Backup.decode("x".repeat(Backup.MAX_CHARS + 1)))
        assertNotNull(Backup.decode("""{"app":"price-ping","version":1}"""))
    }

    @Test fun badRowsAreSkippedAndBadValuesClamped() {
        val text = """{"app":"price-ping","version":1,
          "alerts":[{"query":""},{"query":"ok","minScore":500,"sensitivity":-4,"condition":"WEIRD","minPrice":-5,"maxPrice":"x","targetPrice":1e300},"junk",{"query":"fine","targetPrice":25.5}],
          "sites":[{"searchUrl":"javascript:alert(1)//{query}"},{"searchUrl":"https://a.example/s"},{"searchUrl":"file:///x/{query}"},{"name":"good","searchUrl":"https://a.example/s?q={query}"}],
          "purchases":[{"title":"t","url":"javascript:x","paid":5},{"title":"t","url":"https://a.example/p","paid":-1},{"title":"t","url":"https://a.example/p","paid":5,"windowDays":999999}],
          "picks":[{"itemKey":"k","title":"t","price":1,"url":"ftp://a"},{"itemKey":"k","title":"t","price":1,"url":"https://a.example/x","imageUrl":"javascript:1"}],
          "settings":{"a":true,"b":3,"c":"s","d":["x",4,"y"],"e":{"z":1},"f":1.5}}"""
        val d = Backup.decode(text)!!
        assertEquals(listOf("ok", "fine"), d.alerts.map { it.query })
        val ok = d.alerts[0]
        assertEquals(100, ok.minScore); assertEquals(0, ok.sensitivity); assertEquals("ANY", ok.condition)
        assertNull(ok.minPrice); assertNull(ok.maxPrice); assertNull("absurd target", ok.targetPrice)
        assertEquals(25.5, d.alerts[1].targetPrice!!, 0.001)
        assertEquals(listOf("good"), d.sites.map { it.name })
        assertEquals(1, d.purchases.size); assertEquals(3650, d.purchases[0].windowDays)
        assertEquals(1, d.picks.size); assertNull(d.picks[0].imageUrl)
        assertEquals(mapOf("a" to true, "b" to 3, "c" to "s", "d" to listOf("x", "y")), d.settings)
    }

    @Test fun twoAlertsThatSearchTheSameAreTheSame() {
        assertTrue(Backup.sameAlert(alert, alert.copy(ref = 99, name = "other", query = " 1tb ssd ")))
        assertFalse(Backup.sameAlert(alert, alert.copy(maxPrice = 100.0)))
        assertFalse(Backup.sameAlert(alert, alert.copy(retailers = "")))
    }

    @Test fun aHugeFileDoesNotMakeAHugeImport() {
        val rows = (0 until 5000).joinToString(",") { """{"query":"item $it"}""" }
        assertEquals(1000, Backup.decode("""{"app":"price-ping","version":1,"alerts":[$rows]}""")!!.alerts.size)
    }
}
