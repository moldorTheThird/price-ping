package com.dealhunter.app.engine

import android.content.Context
import android.util.Log
import androidx.room.Room
import com.dealhunter.app.DealHunterApp
import com.dealhunter.app.data.*
import com.dealhunter.app.net.*
import com.dealhunter.app.ui.toTemplate
import com.dealhunter.app.ui.cleanPrice
import com.dealhunter.app.ui.cleanQuery
import com.dealhunter.app.ui.normalizeUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

data class TestResult(val name: String, val ok: Boolean, val detail: String)

/**
 * Simulated end-to-end tests. Scripted fake stores feed the real pipeline (filter -> score -> persist -> notify decision)
 * inside a throwaway in-memory database, so nothing touches real alerts or sends notifications.
 */
object SelfTest {
    private fun L(id: String, title: String, price: Double, ship: Double? = 0.0, stock: Boolean = true, cond: String = "NEW", list: Double? = null) =
        RawListing(itemId = id, title = title, price = price, shipping = ship, listPrice = list, inStock = stock, condition = cond, url = "https://t.example/$id")

    private class Fake(val calls: IntArray = IntArray(1), val f: (Int) -> List<RawListing>) : Provider {
        override suspend fun search(q: SearchQuery): List<RawListing> { calls[0]++; return f(calls[0]) }
    }

    private fun src(id: String, p: Provider) = Source("t:$id", id, 0.8, p)

    private fun market(prefix: String = "m", base: Double = 300.0, n: Int = 5, title: String = "Sony XM5 Wireless Headphones") =
        (0 until n).map { L("$prefix$it", "$title #$it", base + it * 3 - 6) }

    suspend fun run(ctx: Context): List<TestResult> = withContext(Dispatchers.Default) {
        val app = ctx.applicationContext as DealHunterApp
        val out = mutableListOf<TestResult>()
        fun rec(name: String, ok: Boolean, detail: String = "") { out += TestResult(name, ok, detail); Log.i("SelfTest", "${if (ok) "PASS" else "FAIL"} $name $detail") }

        suspend fun scenario(name: String, alert: AlertEntity, sources: List<Source>, body: suspend (DealChecker, AppDb, Long) -> Unit) {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            sources.forEach { Cooldown.clear(it.id) }
            try {
                val id = db.alerts().upsert(alert)
                val checker = DealChecker(ctx, db, app.settings, { _, _ -> sources }, postNotifications = false)
                body(checker, db, id)
            } catch (e: Throwable) {
                rec(name, false, "CRASH ${e.javaClass.simpleName}: ${e.message}")
            } finally { sources.forEach { Cooldown.clear(it.id) }; db.close() }
        }
        fun alert(q: String = "sony xm5", thr: Int = 60, exclude: String = "", minP: Double? = null, maxP: Double? = null, cond: String = "ANY") =
            AlertEntity(name = "t", query = q, minScore = thr, excludeTerms = exclude, minPrice = minP, maxPrice = maxP, condition = cond)

        // 1. A genuine deal outscores the pack and is notified
        scenario("1 genuine deal is found and notified", alert(), listOf(
            src("a", Fake { market() }), src("b", Fake { listOf(L("deal", "Sony XM5 Wireless Headphones deal", 190.0)) }),
        )) { c, db, id ->
            val r = c.run(force = true); val ls = db.listings().forAlert(id)
            val deal = ls.firstOrNull { it.itemKey.endsWith("deal") }; val top = ls.maxOfOrNull { it.score }
            rec("1 genuine deal is found and notified", deal != null && deal.score == top && deal.score >= 80 && r.notified >= 1, "deal=${deal?.score} top=$top notified=${r.notified}")
        }

        // 2. Accessory-priced outliers are dropped, not scored as deals
        scenario("2 extreme low outlier (accessory) dropped", alert(), listOf(
            src("a", Fake { market() + L("acc", "Sony XM5 Wireless Headphones Ear Hook", 12.0) }),
        )) { c, db, id ->
            c.run(force = true)
            rec("2 extreme low outlier (accessory) dropped", db.listings().forAlert(id).none { it.price == 12.0 }, "")
        }

        // 3. Out-of-stock cheap item: low score, never notified
        scenario("3 out-of-stock item never notified", alert(), listOf(
            src("a", Fake { market() + L("oos", "Sony XM5 Wireless Headphones OOS", 150.0, stock = false) }),
        )) { c, db, id ->
            val r = c.run(force = true); val oos = db.listings().forAlert(id).first { it.itemKey.endsWith("oos") }
            rec("3 out-of-stock item never notified", oos.score <= 25 && oos.lastNotifiedPrice == null && r.notified == 0, "score=${oos.score} notified=${r.notified}")
        }

        // 4. Captcha: source paused with back-off, others still work, paused source not re-hit
        val blocked = Fake { throw BotBlockException("Bot check / captcha") }
        scenario("4 captcha pauses source, others continue", alert(), listOf(src("x", blocked), src("y", Fake { market() }))) { c, db, id ->
            val r1 = c.run(force = true)
            val callsAfter1 = blocked.calls[0]
            c.run(force = true)
            val ok = Cooldown.blocked("t:x") && r1.errors.any { it.contains("bot check", true) } && db.listings().forAlert(id).isNotEmpty() && blocked.calls[0] == callsAfter1
            rec("4 captcha pauses source, others continue", ok, "blocked=${Cooldown.blocked("t:x")} calls=${blocked.calls[0]}/$callsAfter1 errors=${r1.errors}")
        }

        // 5. Errors / empty results never crash and are reported
        scenario("5 provider crash + empty results survive", alert(), listOf(
            src("boom", Fake { throw IllegalStateException("boom") }), src("empty", Fake { emptyList() }), src("http", Fake { throw ProviderException("HTTP 500") }),
        )) { c, db, id ->
            val r = c.run(force = true)
            rec("5 provider crash + empty results survive", r.alertsChecked == 1 && r.errors.size >= 2 && db.alerts().get(id)?.lastError != null, "errors=${r.errors}")
        }

        // 6. Announced once: again only for a lower price, even after the result was cleared and found anew
        var p = 200.0
        scenario("6 announced once, again only when cheaper", alert(), listOf(src("a", Fake { market() + L("T", "Sony XM5 Wireless Headphones target", p) }))) { c, db, id ->
            val n1 = c.run(force = true).notified
            val n2 = c.run(force = true).notified
            p = 197.0                                  // a couple of dollars of wobble: quiet
            val n3 = c.run(force = true).notified
            db.listings().deleteForAlert(id)           // the result was cleared; the listing comes back
            val n4 = c.run(force = true).notified
            p = 180.0                                  // really cheaper: news
            val n5 = c.run(force = true).notified
            p = 200.0
            val n6 = c.run(force = true).notified
            p = 180.0                                  // back to a price already announced
            val n7 = c.run(force = true).notified
            rec("6 announced once, again only when cheaper", listOf(n1, n2, n3, n4, n5, n6, n7) == listOf(1, 0, 0, 0, 1, 0, 0), "runs=$n1,$n2,$n3,$n4,$n5,$n6,$n7")
        }

        // 7. Garbage prices are rejected
        scenario("7 invalid prices rejected", alert(), listOf(src("a", Fake {
            market() + listOf(L("z", "Sony XM5 Wireless Headphones zero", 0.0), L("n", "Sony XM5 Wireless Headphones neg", -5.0),
                L("nan", "Sony XM5 Wireless Headphones nan", Double.NaN), L("inf", "Sony XM5 Wireless Headphones inf", Double.POSITIVE_INFINITY),
                L("ns", "Sony XM5 Wireless Headphones badship", 100.0, ship = -9.0))
        }))) { c, db, id ->
            c.run(force = true); val ls = db.listings().forAlert(id)
            rec("7 invalid prices rejected", ls.none { it.itemKey.let { k -> k.endsWith("z") || k.endsWith(":n") || k.endsWith("nan") || k.endsWith("inf") || k.endsWith("ns") } } && ls.all { it.price.isFinite() && it.price > 0 }, "kept=${ls.size}")
        }

        // 8. Exclude words + price bounds
        scenario("8 exclude words and price bounds", alert(exclude = "case, cover", minP = 50.0, maxP = 500.0), listOf(src("a", Fake {
            market() + listOf(L("c", "Sony XM5 Wireless Headphones carry case", 280.0), L("hi", "Sony XM5 Wireless Headphones Limited Gold", 900.0), L("lo", "Sony XM5 Wireless Headphones tiny", 20.0))
        }))) { c, db, id ->
            c.run(force = true); val ls = db.listings().forAlert(id)
            rec("8 exclude words and price bounds", ls.none { it.title.contains("case") } && ls.all { it.price in 50.0..500.0 } && ls.size == 5, "kept=${ls.size}")
        }

        // 9. Condition inference + condition filter
        scenario("9 condition inferred from title and filtered", alert(cond = "NEW"), listOf(src("a", Fake {
            market() + listOf(L("r", "Refurbished Sony XM5 Wireless Headphones", 210.0, cond = "UNKNOWN"), L("u", "Sony XM5 Wireless Headphones used good", 180.0, cond = "UNKNOWN").copy(title = "Sony XM5 Wireless Headphones pre-owned"))
        }))) { c, db, id ->
            c.run(force = true); val ls = db.listings().forAlert(id)
            val refurb = ls.firstOrNull { it.title.startsWith("Refurbished") }
            rec("9 condition inferred from title and filtered", refurb?.condition == "REFURB" && ls.none { it.title.contains("pre-owned") }, "refurb=${refurb?.condition} n=${ls.size}")
        }

        // 10. Notification budget respected
        scenario("10 per-run notification cap", alert(thr = 40), listOf(src("a", Fake { market(base = 300.0, n = 9) + (0 until 6).map { L("d$it", "Sony XM5 Wireless Headphones deal $it", 150.0 + it) } }))) { c, _, _ ->
            val r = c.run(force = true)
            rec("10 per-run notification cap", r.notified <= app.settings.current().maxNotifsPerRun && r.notified > 0, "notified=${r.notified}")
        }

        // 11. Scorer properties
        run {
            val w = ScoreWeights(40, 30, 20, 10)
            fun sc(price: Double, stock: Boolean = true, sens: Int = 50, mkt: List<Double> = listOf(300.0, 305.0, 310.0, 295.0)) =
                DealScorer.score(ScoreInput(price, 0.0, null, stock, true, "NEW", 0.95, 0.9, mkt, emptyList(), emptyList(), sens), w).score
            val mono = sc(200.0) > sc(250.0) && sc(250.0) > sc(300.0)
            val bounded = listOf(1.0, 150.0, 300.0, 5000.0).all { sc(it) in 0..100 }
            val noMarket = DealScorer.score(ScoreInput(100.0, 0.0, null, true, true, "NEW", null, 0.8, emptyList(), emptyList(), emptyList(), 50), w).score in 0..100
            val eager = sc(270.0, sens = 90) > sc(270.0, sens = 10)
            val suspicious = sc(40.0) <= 55
            rec("11 scorer: monotonic, bounded, sensitivity, safe on no data", mono && bounded && noMarket && eager && suspicious, "mono=$mono bounded=$bounded none=$noMarket eager=$eager susp=$suspicious")
        }

        // 12. Extraction strategies on sample pages
        run {
            fun ex(html: String, url: String = "https://shop.example/s?q=x") = Extract.parse(Jsoup.parse(html, url), url, null)
            val ld = ex("""<script type="application/ld+json">{"@type":"Product","name":"Widget Pro 3000","sku":"W1","offers":{"@type":"Offer","price":"1,019.99","availability":"https://schema.org/OutOfStock"}}</script>""")
            val ldList = ex("""<script type="application/ld+json">{"@graph":[{"@type":"Product","name":"Alpha Gadget One","offers":[{"price":10}]},{"@type":"Product","name":"Beta Gadget Two","offers":{"price":"20.50"}}]}</script>""")
            val next = ex("""<script id="__NEXT_DATA__" type="application/json">{"props":{"items":[{"title":"Gaming Mouse Ultra X","price":{"value":29.99},"url":"/p/1"},{"title":"Gaming Keyboard Pro","salePrice":"59.00","url":"/p/2"}]}}</script>""")
            val micro = ex("""<div itemscope itemtype="https://schema.org/Product"><span itemprop="name">Micro Widget Max</span><meta itemprop="price" content="12.34"><a href="/m">x</a></div>""")
            val cards = ex("""<ul><li><a href="/p/1"><img src="a.jpg"><h3>Gaming Mouse Ultra</h3></a><span>$29.99</span></li><li><a href="/p/2"><img src="b.jpg"><h3>Gaming Keyboard Pro</h3></a><span>$59.00</span> <s>$79.00</s></li></ul>""")
            val amazon = ex("""<div data-component-type="s-search-result"><h2><a href="/dp/B1"><span>Sony WH-1000XM5 Headphones</span></a></h2><span class="a-price"><span class="a-offscreen">${'$'}328.00</span></span></div>""", "https://www.amazon.com/s?k=x")
            val newegg = ex("""<div class="item-cell"><a class="item-title" href="/p/N82E16820000001">Sony WH-1000XM5 Wireless</a><li class="price-current">${'$'}<strong>299</strong><sup>.99</sup></li></div>""", "https://www.newegg.com/p/pl?d=x")
            val none = ex("<html><body><p>Nothing to see</p></body></html>")
            val ok = ld.size == 1 && ld[0].price == 1019.99 && !ld[0].inStock &&
                ldList.size == 2 && next.size == 2 && micro.size == 1 && micro[0].price == 12.34 &&
                cards.size == 2 && cards[1].price == 59.0 && amazon.size == 1 && amazon[0].price == 328.0 && newegg.size == 1 && none.isEmpty()
            rec("12 extraction: JSON-LD, graph, NEXT_DATA, microdata, cards, Amazon/Newegg presets", ok,
                "ld=${ld.size} graph=${ldList.size} next=${next.size} micro=${micro.size} cards=${cards.size} amz=${amazon.size}/${amazon.firstOrNull()?.price} neg=${newegg.size}/${newegg.firstOrNull()?.price} none=${none.size}")
        }

        // 13. Helpers: URL template, price parsing, block detection, quiet hours
        run {
            val t1 = toTemplate("https://x.com/search?q=laptop", "laptop") == "https://x.com/search?q={query}"
            val t2 = toTemplate("https://laptop.com/s/laptop", "laptop") == "https://laptop.com/s/{query}"
            val t3 = toTemplate("https://x.com/s?q=gaming+mouse", "gaming mouse") == "https://x.com/s?q={query}"
            val t4 = toTemplate("https://x.com/s?q=banana", "laptop") == null
            val pr = parsePrice("\$1,299.99") == 1299.99 && parsePrice("Free") == null && parsePrice("12") == 12.0 && parsePrice(null) == null && parsePrice("0.00") == null
            val bl = looksBlocked("<html>Please complete the CAPTCHA</html>") && !looksBlocked("<html>Welcome shoppers</html>")
            val s = AppSettings(quietEnabled = true, quietStart = 22 * 60, quietEnd = 7 * 60)
            val qh = inQuietHours(s, 23 * 60 + 30) && inQuietHours(s, 3 * 60) && !inQuietHours(s, 12 * 60) && !inQuietHours(s.copy(quietEnabled = false), 23 * 60)
            val inf = inferCondition("UNKNOWN", "Restored Sony XM5") == "REFURB" && inferCondition("UNKNOWN", "Sony XM5") == "NEW" && inferCondition("USED", "Refurbished") == "USED"
            val rel = Relevance.matches("Sony WH-1000XM5 Wireless", "sony xm5", "") && !Relevance.matches("Sony WH-1000XM4 Wireless", "sony xm5", "") &&
                !Relevance.matches("Case for Sony WH-1000XM5", "sony xm5", "")
            rec("13 helpers: URL template, prices, bot detect, quiet hours, relevance", t1 && t2 && t3 && t4 && pr && bl && qh && rel && inf, "tpl=$t1$t2$t3$t4 price=$pr block=$bl quiet=$qh rel=$rel")
        }

        // 14. Demo store through the real pipeline twice (history accrues, no crash)
        scenario("14 demo store, repeated runs", alert(q = "Kindle Paperwhite", thr = 60), listOf(Providers.forRetailer(Catalog.byId("demo")!!, AppSettings())!!)) { c, db, id ->
            c.run(force = true); c.run(force = true); c.run(force = true)
            val ls = db.listings().forAlert(id)
            rec("14 demo store, repeated runs", ls.size >= 5 && ls.all { it.score in 0..100 }, "listings=${ls.size}")
        }
        // 15. Notification channels: default has the bundled sound, silent has none, each custom sound gets its own channel
        run {
            val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
            val n = com.dealhunter.app.work.Notifier
            val problems = mutableListOf<String>()
            val d = n.channelFor(ctx, null)
            val dSound = nm.getNotificationChannel(d)?.sound?.toString().orEmpty()
            if (d != n.DEFAULT_CHANNEL) problems += "default channel id=$d"
            if (!dSound.startsWith("android.resource://")) problems += "default sound=$dSound"
            val sl = n.channelFor(ctx, "silent")
            val slSound = nm.getNotificationChannel(sl)?.sound
            if (slSound != null) problems += "silent channel reports a sound: $slSound"
            // distinct sounds must map to distinct, stable channel ids (pure logic)
            val i1 = n.channelIdFor("content://media/external/audio/media/11"); val i2 = n.channelIdFor("content://media/external/audio/media/12")
            if (i1 == i2 || i1 == n.channelIdFor(null) || i1 == n.channelIdFor("silent") || i1 != n.channelIdFor("content://media/external/audio/media/11")) problems += "custom channel ids not distinct/stable"
            // a REAL, resolvable custom sound: import the bundled file into the Notifications folder and use that
            var custom = "import unavailable"
            val stored = com.dealhunter.app.ui.Sounds.import(ctx, n.defaultSoundUri(ctx))
            if (stored != null) {
                val want = android.net.Uri.parse(stored)
                val c = n.channelFor(ctx, stored)
                val got = nm.getNotificationChannel(c)?.sound
                custom = "asked=$want got=$got"
                if (c == d || c == sl) problems += "custom sound shares a channel id"
                // Android may rewrite a media address (extra ?title=...&canonical=1), so compare where it points, not the exact text
                if (got == null) problems += "custom sound was dropped"
                else if (got.authority != want.authority || got.path != want.path) problems += "custom sound changed to $got"
                nm.deleteNotificationChannel(c)
                runCatching { ctx.contentResolver.delete(want, null, null) }
            }
            rec("15 sound channels: default bundled, silent none, custom distinct", problems.isEmpty(), "sdk=${android.os.Build.VERSION.SDK_INT} default=$dSound; $custom; problems=$problems")
        }

        // 16. Importing a user audio file into the shared Notifications folder (readable by the system), then cleaning up
        run {
            val stored = com.dealhunter.app.ui.Sounds.import(ctx, com.dealhunter.app.work.Notifier.defaultSoundUri(ctx))
            var readable = false
            if (stored != null) {
                readable = runCatching { ctx.contentResolver.openInputStream(android.net.Uri.parse(stored))!!.use { it.read() >= 0 } }.getOrDefault(false)
                runCatching { ctx.contentResolver.delete(android.net.Uri.parse(stored), null, null) }
            }
            rec("16 audio file import to Notifications folder", stored != null && stored.startsWith("content://media") && readable, "uri=$stored readable=$readable")
        }

        // ───────── Fuzz / edge-case suite ─────────

        // 17. International text, symbols and stop-words must still match sensibly
        run {
            data class C(val title: String, val q: String, val expect: Boolean)
            val cases = listOf(
                C("Sony ヘッドホン WH-1000XM5", "ヘッドホン", true),
                C("Ünïcödé Café Machine Deluxe", "unicode cafe", true),
                C("Écouteurs Bose QC45", "ecouteurs bose", true),
                C("سماعة Bose QC45", "سماعة", true),
                C("Привет Phone X", "привет", true),
                C("🎧 Headphones Pro", "🎧 headphones", true),
                C("AT&T Galaxy S24 Ultra", "at&t galaxy s24", true),
                C("100% Cotton Towel Set", "100% cotton", true),
                C("The Legend of Zelda", "the", true),
                C("A", "a", true),
                C("Widget", "!!!", false),
                C("Widget", "   ", false),
                C("iPhone 15 Pro", "iphone-15", true),
                C("DYSON V15 DETECT", "dyson v15", true),
                C("Dyson V12 Detect", "dyson v15", false),
                C("Samsung 55\" QLED TV", "samsung 55\" qled", true),
                C("Nintendo Switch OLED", "nintendo   switch\tOLED\n", true),
            )
            val bad = cases.filter { Relevance.matches(it.title, it.q, "") != it.expect }.map { "'${it.q.trim()}'~'${it.title}' want ${it.expect}" }
            rec("17 international text, symbols, stop-words match correctly", bad.isEmpty(), bad.joinToString("; "))
        }

        // 18. Hostile search terms through the full pipeline + database round-trip
        run {
            val queries = listOf(
                "a", "the", "!!!", "%%%", "%s%d%n", "100% cotton", "AT&T", "50% off #1 deal?", "'; DROP TABLE alerts;--", "\" OR 1=1 --",
                "<script>alert(1)</script>", "{query}", "\\", ".*", "(", "[", "😀 emoji 🎧", "日本語 ヘッドホン", "مرحبا بالعالم", "Ünïcödé Åccents",
                "x".repeat(5000), "line1\nline2", "tab\tchar", "null", "NaN", "-5", "1e999", "../../etc/passwd", "ＦＵＬＬ ｗｉｄｔｈ",
            )
            val failures = mutableListOf<String>()
            var slowest = 0L
            kotlinx.coroutines.runBlocking {
                for (q in queries) {
                    val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
                    try {
                        val id = db.alerts().upsert(AlertEntity(name = q.take(40), query = q, minScore = 50))
                        val titles = listOf("$q item one", "$q item two", "$q Item three 3", "Unrelated Gadget 9000")
                        val prov = Fake { titles.mapIndexed { i, t -> L("w$i", t, 100.0 + i * 5) } }
                        val t0 = System.nanoTime()
                        val checker = DealChecker(ctx, db, app.settings, { _, _ -> listOf(src("w", prov)) }, postNotifications = false)
                        checker.run(force = true)
                        slowest = maxOf(slowest, (System.nanoTime() - t0) / 1_000_000)
                        val back = db.alerts().get(id)
                        if (back?.query != q) failures += "roundtrip '${q.take(20)}'"
                        if (db.alerts().getAll().size != 1) failures += "table damaged by '${q.take(20)}'"
                        val ls = db.listings().forAlert(id)
                        if (ls.any { it.title.contains("Unrelated") && q.length > 3 && q != "null" }) failures += "unrelated item matched '${q.take(20)}'"
                        if (ls.any { it.score !in 0..100 }) failures += "bad score '${q.take(20)}'"
                    } catch (e: Throwable) { failures += "CRASH '${q.take(20)}': ${e.javaClass.simpleName} ${e.message?.take(60)}" }
                    finally { db.close() }
                }
            }
            rec("18 ${queries.size} hostile search terms: no crash, text preserved, DB intact", failures.isEmpty() && slowest < 2000, "slowest=${slowest}ms ${failures.take(6)}")
        }

        // 19. URL encoding survives every query; template builder handles odd input
        run {
            val qs = listOf("a b", "AT&T", "100%", "50% off #1?", "日本語", "😀", "a+b=c", "x/y\\z", "{query}", "q\"uote'", "tab\tnl\n", "ünï")
            val encOk = qs.all { runCatching { java.net.URLDecoder.decode(enc(it), "UTF-8") == it }.getOrDefault(false) }
            val tpl = listOf(
                Triple("https://x.com/s?q=日本語", "日本語", "https://x.com/s?q={query}"),
                Triple("https://x.com/s?q=a%26b", "a&b", "https://x.com/s?q={query}"),
                Triple("https://x.com/s?q=c%2B%2B", "c++", "https://x.com/s?q={query}"),
                Triple("  https://x.com/s?q=laptop  ", "laptop", "https://x.com/s?q={query}"),
                Triple("https://x.com/s?q=Laptop", "laptop", "https://x.com/s?q={query}"),
                Triple("https://x.com/search/laptop/page1", "laptop", "https://x.com/search/{query}/page1"),
                Triple("https://laptop.com/", "laptop", ""),
            )
            val bad = tpl.filter { (u, w, e) -> (toTemplate(u, w) ?: "") != e }.map { "${it.first} + '${it.second}' -> ${toTemplate(it.first, it.second)}" }
            rec("19 URL encoding and search-address templating with odd input", encOk && bad.isEmpty(), "enc=$encOk $bad")
        }

        // 20. Price text from real pages is messy
        run {
            val cases = listOf(
                "\$1,299.99" to 1299.99, "USD 12.50" to 12.5, "From \$20" to 20.0, "\$12.5" to 12.5, "1,234" to 1234.0,
                "12,50" to 12.5, "9,99 €" to 9.99, "\$.99" to 0.99, "\$1,299.99 - \$1,499.00" to 1299.99, "Free" to null, "" to null,
                "   " to null, "\$0" to null, "0.00" to null, "N/A" to null, "Sale: \$1,000" to 1000.0, "£15" to 15.0,
            )
            val bad = cases.filter { (t, e) -> parsePrice(t) != e }.map { "'${it.first}' -> ${parsePrice(it.first)} (want ${it.second})" }
            rec("20 messy price text parsing", bad.isEmpty(), bad.joinToString("; "))
        }

        // 21. Hostile / huge pages: no crash, bounded time
        run {
            val failures = mutableListOf<String>()
            fun timed(name: String, limitMs: Long, f: () -> Unit) {
                val t0 = System.nanoTime()
                try { f() } catch (e: Throwable) { failures += "$name CRASH ${e.javaClass.simpleName}" }
                val ms = (System.nanoTime() - t0) / 1_000_000
                Log.i("SelfTest", "   perf $name = ${ms}ms")
                if (ms > limitMs) failures += "$name took ${ms}ms"
            }
            fun ex(html: String) = Extract.parse(Jsoup.parse(html, "https://shop.example/s"), "https://shop.example/s", null)
            timed("malformed JSON-LD", 2000) { ex("""<script type="application/ld+json">{{{ not json</script><script type="application/ld+json">{"@type":"Product","name":"Trunc""") }
            timed("deep JSON", 5000) { ex("""<script id="__NEXT_DATA__" type="application/json">${"[".repeat(20000)}${"]".repeat(20000)}</script>""") }
            timed("2000 product cards", 4000) {
                val sb = StringBuilder("<ul>")
                for (i in 0 until 2000) sb.append("""<li><div class="p"><a href="/p/$i"><img src="i$i.jpg"><h3>Gadget Number $i Deluxe Edition</h3></a><span class="x">${'$'}${10 + i}.99</span></div></li>""")
                val r = ex(sb.append("</ul>").toString()); if (r.size < 20) failures += "cards found only ${r.size} (cap is 40)"
            }
            timed("30000 nested divs", 4000) { ex("<div>".repeat(30000) + "Hello ${'$'}5" + "</div>".repeat(30000)) }
            timed("huge JSON-LD list", 4000) {
                val items = (0 until 5000).joinToString(",") { """{"@type":"Product","name":"Item number $it","offers":{"price":"${it + 1}.00"}}""" }
                val r = ex("""<script type="application/ld+json">[$items]</script>"""); if (r.size != 60) failures += "ld found ${r.size} (expected the 60-listing cap)"
            }
            timed("hostile fields", 2000) {
                val r = ex("""<script type="application/ld+json">{"@type":"Product","name":"${"N".repeat(100000)}","offers":{"price":"99999999999999999999999"}}</script>""")
                if (r.any { !it.price.isFinite() }) failures += "non-finite price"
            }
            timed("script-in-title", 1000) { val r = ex("""<script type="application/ld+json">{"@type":"Product","name":"<img src=x onerror=alert(1)> Widget","offers":{"price":"5"}}</script>"""); if (r.size != 1) failures += "xss title dropped" }
            rec("21 hostile and huge pages: no crash, bounded time", failures.isEmpty(), failures.joinToString("; "))
        }
        // 22. Input sanitising used by the wizards
        run {
            val p = listOf("1,000" to "1000", "abc" to "", "$50.25" to "50.25", "12.3.4" to "12.34", "-5" to "5", "" to "", "9999999999999" to "999999999")
            val badP = p.filter { cleanPrice(it.first) != it.second }.map { "'${it.first}'->'${cleanPrice(it.first)}'" }
            val q = cleanQuery("  a \n\t b   c ") == "a b c"
            val u = normalizeUrl("http://x.com/s?q=1") == "https://x.com/s?q=1" && normalizeUrl("www.x.com/s") == "https://www.x.com/s" &&
                normalizeUrl("javascript:alert(1)") == "javascript:alert(1)" && normalizeUrl("  https://x.com ") == "https://x.com"
            rec("22 input sanitising: price fields, query whitespace, URL scheme", badP.isEmpty() && q && u, "$badP q=$q u=$u")
        }
        // 23. All weights at zero must not zero every score
        run {
            val inp = ScoreInput(190.0, 0.0, null, true, true, "NEW", 0.95, 0.9, listOf(300.0, 305.0, 310.0, 295.0), emptyList(), emptyList(), 50)
            val z = DealScorer.score(inp, ScoreWeights(0, 0, 0, 0)).score
            val d = DealScorer.score(inp, ScoreWeights(40, 30, 20, 10)).score
            rec("23 all-zero scoring weights fall back to defaults", z == d && z > 60, "zero=$z default=$d")
        }
        // 24. "Needs verification" state and the verify page URL
        run {
            val id = "t:verify"
            com.dealhunter.app.net.Cooldown.clear(id)
            val a0 = com.dealhunter.app.net.Cooldown.needsVerify(id)
            com.dealhunter.app.net.Cooldown.trip(id)
            val a1 = com.dealhunter.app.net.Cooldown.needsVerify(id)
            com.dealhunter.app.net.Cooldown.clear(id)
            val a2 = com.dealhunter.app.net.Cooldown.needsVerify(id)
            val al = listOf(AlertEntity(name = "x", query = "Sony XM5 & more", enabled = true))
            val u1 = com.dealhunter.app.ui.verifyUrl("https://www.ebay.com/sch/i.html?_nkw={query}&LH_BIN=1", al)
            val u2 = com.dealhunter.app.ui.verifyUrl("https://www.amazon.com/s?k={query}", emptyList())
            val ok = !a0 && a1 && !a2 && u1 == "https://www.ebay.com/sch/i.html?_nkw=Sony+XM5+%26+more&LH_BIN=1" && u2 == "https://www.amazon.com/s?k=laptop"
            rec("24 verify state (needs check -> cleared) and real search-page URL", ok, "states=$a0,$a1,$a2 u1=$u1 u2=$u2")
        }
        // 25. The browser engine really runs JavaScript and returns the rendered page (regression: callbacks never fired for a detached WebView)
        run {
            val page = "data:text/html;charset=utf-8," + java.net.URLEncoder.encode("<html><body><script>document.body.innerHTML='<p id=x>RENDERED-' + (40+2) + '</p>'</script></body></html>", "UTF-8").replace("+", "%20")
            val t0 = System.currentTimeMillis()
            val html = kotlinx.coroutines.runBlocking { com.dealhunter.app.net.WebFetcher.render(page, 15_000) }
            val ms = System.currentTimeMillis() - t0
            rec("25 browser engine renders a JavaScript-built page", html != null && html.contains("RENDERED-42") && ms < 120_000, "ms=$ms (includes waiting for a check that is using the browser) len=${html?.length}")
        }
        // 26. Dismissed deals stay gone: across re-checks, price drops and even a changed listing id / tracking URL
        var dealPrice = 190.0; var dealId = "X1"
        scenario("26 dismissed deal never comes back", alert(), listOf(src("a", Fake { market() + L(dealId, "Sony XM5 Wireless Headphones flash deal", dealPrice) }))) { c, db, id ->
            c.run(force = true)
            val first = db.listings().forAlert(id).first { it.title.contains("flash deal") }
            db.dismissListing(first)
            dealPrice = 150.0; dealId = "X2"           // cheaper AND re-listed under a different id
            val r2 = c.run(force = true)
            val r3 = c.run(force = true)
            val visible = db.listings().forAlert(id).count { it.title.contains("flash deal") && it.active && !it.dismissed }
            rec("26 dismissed deal never comes back", visible == 0 && r2.notified == 0 && r3.notified == 0, "visible=$visible notified=${r2.notified},${r3.notified}")
        }

        // 27. Price roles: coupons, delivery fees, list prices and ranges are never mistaken for the price
        run {
            val bad = mutableListOf<String>()
            fun chk(text: String, price: Double?, ship: Double? = null, coupon: Double? = null, max: Double? = null, list: Double? = null) {
                val r = PriceText.read(text)
                if (r.price != price || (ship != null && r.shipping != ship) || (coupon != null && r.couponPrice != coupon) || (max != null && r.priceMax != max) || (list != null && r.listPrice != list))
                    bad += "'$text' -> ${r.price}/${r.shipping}/${r.couponPrice}/${r.priceMax}/${r.listPrice}"
            }
            chk("Pre-Owned \$237.49 \$249.99 \$218.49 with coupon Buy It Now +\$9.99 delivery in 2-4 days", 237.49, ship = 9.99, coupon = 218.49, list = 249.99)
            chk("Brand New \$169.99 \$135.99 with coupon Free delivery", 169.99, coupon = 135.99)
            chk("+\$9.99 delivery", null)
            chk("\$89.99 to \$149.99 Buy It Now", 89.99, max = 149.99)
            chk("Save: \$70.00 (35%) \$129.99 \$199.99 Free Shipping", 129.99, list = 199.99)
            chk("MSI SSD + \$30 off w/ promo code BFF585, limited offer \$179.90 More options from \$169.00", 179.90)
            rec("27 price roles (coupon, delivery, list, range, options)", bad.isEmpty(), bad.joinToString(" | "))
        }

        // 28. Credibility: a too-good-to-be-true replica from a risky region is flagged, never notified; honest listings stay trusted
        scenario("28 scam-looking listing flagged and not notified", alert(thr = 40), listOf(src("a", Fake {
            market() + RawListing(itemId = "scam", title = "Sony XM5 Wireless Headphones AAA+ replica 1:1 read description", price = 79.0, shipping = 0.0, inStock = true,
                condition = "NEW", url = "https://t.example/scam", location = "Shenzhen, China", marketplace = true)
        }))) { c, db, id ->
            c.run(force = true); val ls = db.listings().forAlert(id)
            val scam = ls.firstOrNull { it.itemKey.endsWith("scam") }; val good = ls.filter { !it.itemKey.endsWith("scam") }
            rec("28 scam-looking listing flagged and not notified", scam != null && scam.credibility < 40 && scam.score <= 30 && scam.lastNotifiedPrice == null && good.all { it.credibility >= 70 },
                "scam trust=${scam?.credibility} score=${scam?.score} good trust=${good.map { it.credibility }}")
        }

        // 29. Target-style pages: scripts that merely mention "captcha" are not a bot check; "page unavailable" is not verifiable
        run {
            val targetLike = "<html><body><iframe id=\"px-captcha-modal\" style=\"display:block\"></iframe><script>var px='px-captcha';window._pxAppId='x';</script><div>skip to main content Target Circle We're sorry! This page is currently unavailable. Please try again later.</div></body></html>"
            val realCheck = "<html><head><title>Robot Check</title></head><body><form action='/errors/validateCaptcha'>Enter the characters you see below</form></body></html>"
            val pxWidget = "<html><body><div id=\"px-captcha\"></div></body></html>"
            val long = "<html><body>" + "<p>product result</p>".repeat(900) + "<script>/* captcha */</script></body></html>"
            val ok = !looksBlocked(targetLike) && looksUnavailable(targetLike) && looksBlocked(realCheck) && looksBlocked(pxWidget) && !looksBlocked(long) && !looksUnavailable(long)
            rec("29 bot-check vs unreadable page detection (Target loop)", ok, "t=${looksBlocked(targetLike)}/${looksUnavailable(targetLike)} real=${looksBlocked(realCheck)} px=${looksBlocked(pxWidget)} long=${looksBlocked(long)}")
        }

        // 30. Stable identity: tracking parameters / sponsored redirects never change an item's key
        run {
            val a = ItemKey.canonical("ebay", RawListing(itemId = "https://www.ebay.com/itm/1234567890?_skw=ssd&hash=item1&amdata=enc%3AAAA", title = "x y z", price = 5.0, url = "https://www.ebay.com/itm/1234567890?mkcid=1&mkevt=1"))
            val b = ItemKey.canonical("ebay", RawListing(itemId = "https://www.ebay.com/itm/1234567890?epid=77", title = "x y z", price = 6.0, url = "https://www.ebay.com/itm/1234567890"))
            val c2 = ItemKey.canonical("walmart", RawListing(itemId = "1", title = "t", price = 5.0, url = "https://www.walmart.com/ip/Some-Name/5551212?classType=VARIANT&athbdg=L1600"))
            val d2 = ItemKey.canonical("walmart", RawListing(itemId = "2", title = "t", price = 5.0, url = "https://www.walmart.com/ip/Other-Slug/5551212"))
            val fp1 = ItemKey.fingerprint("ebay", "Samsung 990 PRO 1TB  NVMe!!"); val fp2 = ItemKey.fingerprint("ebay", "samsung 990 pro 1tb nvme")
            rec("30 item identity stable across tracking params and slugs", a == b && c2 == d2 && a != c2 && fp1 == fp2, "ebay=$a/$b walmart=$c2/$d2 fp=$fp1/$fp2")
        }
        // 31. Accessories (cases, ear hooks, "for AirPods") are not the product; deliberate accessory searches still work
        run {
            val bad = mutableListOf<String>()
            fun acc(t: String, q: String, want: Boolean) { if (Relevance.isAccessory(t, q) != want) bad += "'${t.take(40)}' q='$q' want=$want" }
            acc("2 Pairs Ear Hooks for AirPods Pro 2 & 1, Anti-Slip", "airpods pro 2", true)
            acc("Rugged Armor Designed for AirPods Pro 2 Case (2022/2023)", "airpods pro 2", true)
            acc("For Apple AirPods Pro 2 Aluminum Metal Case Cover", "airpods pro 2", true)
            acc("AirPods Pro 2 USB-C MagSafe Case ONLY A2968", "airpods pro 2", true)
            acc("Heatsink for PS5 M.2 NVMe SSD Cooler", "nvme ssd", true)
            acc("Apple AirPods Pro 2 with MagSafe Charging Case (USB-C)", "airpods pro 2", false)
            acc("Samsung 990 PRO 1TB NVMe SSD for PS5 and PC", "samsung 990 pro 1tb", false)
            acc("Sony WH-1000XM5 Wireless Noise Canceling Headphones", "sony xm5", false)
            acc("Silicone Case for AirPods Pro 2", "airpods pro 2 case", false)
            acc("Apple AirPods Pro 2 Wireless Earbuds", "airpods pro 2", false)
            rec("31 accessory detection (and deliberate accessory searches)", bad.isEmpty(), bad.joinToString("; "))
        }

        // 32. Catalog integrity: every store is well-formed and the category routing sends queries to the right shops
        run {
            val bad = mutableListOf<String>()
            val ids = Catalog.all.map { it.id }
            if (ids.size != ids.toSet().size) bad += "duplicate store ids"
            Catalog.all.filter { it.kind == Kind.WEB && it.searchUrl != null }.forEach { if ("{query}" !in it.searchUrl!!) bad += "${it.id}: searchUrl lacks {query}" }
            Catalog.all.forEach { if (it.reliability !in 0.3..1.0) bad += "${it.id}: reliability ${it.reliability}" }
            fun route(cats: Set<String>, q: String, want: Boolean) { if (QueryCategory.worthAsking(cats, q) != want) bad += "route $cats '$q' want=$want" }
            route(setOf("home", "tools"), "DeWalt 20V drill", true); route(setOf("home", "tools"), "1TB NVMe SSD", false)
            route(setOf("computers"), "Samsung 990 Pro 1TB", true); route(setOf("gaming"), "Dyson V15 vacuum", false)
            route(setOf("electronics"), "Sony WH-1000XM5 headphones", true); route(setOf("gaming"), "quirky unknown gadget", true); route(emptySet(), "anything", true)
            rec("32 store catalog (${ids.size} stores) and category routing", bad.isEmpty(), bad.joinToString("; "))
        }

        // 33. New store readers on small HTML samples shaped like the real pages
        run {
            val bad = mutableListOf<String>()
            fun ex(html: String, host: String) = Extract.parse(Jsoup.parse(html, "https://$host/search"), "https://$host/search", null)
            val mc = ex("<ul><li id='pwrapper_0' class='product_wrapper'><a class='favorite' href='https://account.microcenter.com/x' data-name='990 1TB NVMe SSD' data-id='711707' data-price='179.99' data-brand='Samsung'><span>Add SKU:047084 to wishlist</span></a><a class='image2 productClickItemV2' data-name='990 1TB NVMe SSD' data-id='711707' data-price='179.99' data-brand='Samsung' href='/product/711707/samsung-990'></a><div>Original price \$229.99 Sale \$179.99</div></li></ul>", "www.microcenter.com")
            if (mc.size != 1 || mc[0].price != 179.99 || !mc[0].title.startsWith("Samsung") || mc[0].title.contains("wishlist", true)) bad += "microcenter ${mc.map { it.title + it.price }}"
            val bh = ex("<div id='listingRootSection'><div class='listItem_x'><a href='/c/product/1706293-REG/sony.html'><h3 data-selenium='miniProductPageName'>Sony WH-1000XM5 Headphones</h3></a><div>407 In Stock \$229.00 \$379.00 Black Friday Savings \$150.00 Free Delivery Used from \$159.95</div></div></div>", "www.bhphotovideo.com")
            if (bh.size != 1 || bh[0].price != 229.0 || bh[0].listPrice != 379.0) bad += "bh ${bh.map { it.title + it.price + it.listPrice }}"
            val dl = ex("<div class='card'><h3 class='ps-title'><a href='https://www.dell.com/en-us/shop/x/apd/jbl/pntg51/abc'>JBL Soundgear Clips Open-Ear Headphones</a></h3><div>Offer ID PNTG51</div><span class='strike-through ps-original-price-amount'>\$180.00</span><span class='ps-dell-price-amount'>\$130.00</span></div>", "www.dell.com")
            if (dl.size != 1 || dl[0].price != 130.0 || dl[0].listPrice != null || "estimated-value" !in dl[0].badges) bad += "dell ${dl.map { it.title + it.price + it.listPrice }}"
            rec("33 Micro Center / B&H / Dell readers (price roles, Estimated Value ignored)", bad.isEmpty(), bad.joinToString("; "))
        }

        // 34. Inflated "was" prices earn nothing; membership and pickup-only prices are flagged
        run {
            fun c(id: String, price: Double, list: Double? = null, member: Boolean = false, badges: List<String> = emptyList()) =
                Candidate(id, id, 0.9, RawListing(itemId = "$id-1", title = "Acme X1 1TB NVMe SSD", price = price, listPrice = list, url = "https://$id.example/x", badges = badges), member)
            val res = Pipeline.evaluate(listOf(c("a", 100.0), c("b", 102.0), c("c", 98.0), c("d", 101.0), c("honest", 95.0, 120.0), c("inflated", 95.0, 500.0), c("club", 90.0, null, true), c("pickup", 92.0, null, false, listOf("store-pickup"))),
                PipelineInput(query = "Acme X1 1TB NVMe SSD"))
            fun f(id: String) = res.evaluated.first { it.cand.sourceId == id }
            val ok = f("inflated").flags.any { it.contains("inflated") } && f("honest").flags.none { it.contains("inflated") } &&
                f("club").flags.any { it.contains("membership") } && f("pickup").flags.any { it.contains("pickup") } && f("inflated").finalScore <= f("honest").finalScore
            rec("34 inflated list price / membership / pickup-only handling", ok, "infl=${f("inflated").flags} club=${f("club").flags}")
        }

        // 35. Model codes keep different products apart (a drill is not its battery) and part-number spellings still match
        run {
            val titles = listOf("DEWALT 20V MAX Cordless Drill Driver DCD771C2", "DeWalt DCD771C2 20V Max Drill Kit with 2 batteries", "DEWALT 20V MAX 5.0Ah Battery 2-Pack DCB205-2",
                "Sony WH-1000XM5 Wireless Headphones", "Sony WH-1000XM5SA Noise Cancelling Headphones Black")
            val p = Comparables.peers(titles)
            val ok = 1 in p[0] && 2 !in p[0] && 4 in p[3] && 3 !in p[0]
            rec("35 model-code peer matching", ok, p.joinToString { it.joinToString("") })
        }

        // 36. Power saver: a store that keeps returning nothing sits out more and more checks, and one useful result resets it
        run {
            val id = -4242L; val st = "unit"
            StoreYield.forget(ctx, id)
            val seq = ArrayList<Boolean>()
            repeat(3) { StoreYield.record(ctx, id, st, false) }            // 3 empty checks in a row
            repeat(3) { seq += StoreYield.shouldSkip(ctx, id, st) }         // skip 1, then asked again
            StoreYield.record(ctx, id, st, false)                          // 4th miss => sits out 2
            repeat(3) { seq += StoreYield.shouldSkip(ctx, id, st) }
            StoreYield.record(ctx, id, st, true)                           // useful result resets everything
            val reset = !StoreYield.shouldSkip(ctx, id, st)
            StoreYield.forget(ctx, id)
            val ok = seq == listOf(true, false, true, true, false, true) && reset && StoreYield.skipRuns(2) == 0 && StoreYield.skipRuns(12) == 8
            rec("36 store back-off after empty checks", ok, "seq=$seq reset=$reset")
        }
        // 37. Public deal feeds: price/store/condition read from post titles, expired and priceless posts dropped, community leads never move the market reference
        run {
            val f = DealFeeds.feeds.first()
            val xml = "<rss><channel>" +
                "<item><title><![CDATA[\$169.99: Sony WH-1000XM5 Wireless Headphones at Amazon]]></title><link>https://x.example/a?r=1</link></item>" +
                "<item><title><![CDATA[Refurb: Frosty Fizzi Drink Maker \$114 + Free S&H w/ Prime]]></title><link>https://x.example/b</link></item>" +
                "<item><title><![CDATA[A post with no price at all]]></title><link>https://x.example/c</link></item>" +
                "<item><title><![CDATA[EXPIRED: Old Gadget Pro \$20]]></title><link>https://x.example/d</link></item></channel></rss>"
            val l = DealFeeds.parse(xml, f)
            val sony = l.firstOrNull { it.title.startsWith("Sony") }
            val ninja = l.firstOrNull { it.title.contains("Frosty") }
            val real = (0 until 5).map { i -> Candidate("amazon", "Amazon", 0.9, RawListing("a\$i", "Sony WH-1000XM5 Wireless Headphones Black", 300.0 + i, 0.0, url = "https://a/\$i", marketplace = false)) }
            val lead = Candidate("feeds", "Community deal feeds", 0.6, sony!!.copy(price = 120.0))
            val inp = PipelineInput(query = "Sony WH-1000XM5")
            val a = Pipeline.evaluate(real, inp).marketMedian; val b = Pipeline.evaluate(real + lead, inp).marketMedian
            val flagged = Pipeline.evaluate(real + lead, inp).evaluated.firstOrNull { it.cand.sourceId == "feeds" }?.flags?.any { it.startsWith("i:Community-reported") } == true
            val ok = l.size == 2 && sony.price == 169.99 && sony.seller == "Amazon" && sony.itemId == "https://x.example/a" &&
                ninja?.condition == "REFURB" && ninja.shipping == 0.0 && "needs-prime" in ninja.badges && a == b && flagged
            rec("37 community deal feeds", ok, "n=${l.size} sony=${sony.price}/${sony.seller} median=$a/$b flagged=$flagged")
        }
        // 38. Live: the two public feeds answer without any key or bot check and yield priced posts
        run {
            val got = try { DealFeedProvider().search(SearchQuery("anything")) } catch (e: Exception) { null }
            rec("38 live public deal feeds", got != null && got.size >= 10 && got.all { it.price >= 1.0 && it.url.startsWith("http") }, "posts=${got?.size}")
        }
        // 39. Upcoming sales: yearly calendar + announced sales in the feeds
        run {
            val today = java.time.LocalDate.of(2026, 11, 17)
            val due = SaleCalendar.dueHeadsUps(today, listOf("1TB SSD", "DeWalt drill"), emptySet())
            val bf = due.firstOrNull { it.first.id == "blackfriday" }
            val again = SaleCalendar.dueHeadsUps(today, listOf("1TB SSD"), setOf(bf?.first?.key ?: "-")).none { it.first.id == "blackfriday" }
            val f = DealFeeds.feeds.first()
            val nowMs = java.util.Calendar.getInstance().apply { set(2026, 10, 10, 12, 0, 0) }.timeInMillis
            val xml = "<rss><channel><item><title>(starts 11/19) Sony WH-1000XM5 Headphones $228 + Free S&H</title><link>https://x.example/a</link></item>" +
                "<item><title>Sony WH-1000XM4 Headphones $148 at Amazon</title><link>https://x.example/b</link></item></channel></rss>"
            val x = xml
            val live = DealFeeds.parse(x, f, nowMs); val soon = DealFeeds.parseUpcoming(x, f, nowMs)
            val al = AlertEntity(name = "t", query = "Sony WH-1000XM5")
            val ok = bf != null && bf.second == listOf(0, 1) && again && live.size == 1 && soon.size == 1 && soon[0].price == 228.0 &&
                SaleHeadsUp.matches(al, soon[0]) && !SaleHeadsUp.matches(al.copy(maxPrice = 100.0), soon[0])
            rec("39 upcoming sales calendar and announcements", ok, "bf=${bf?.second} live=${live.size} soon=${soon.size}")
        }
        // 40. A heads-up really is posted once (made-up 2099 date, then removed again)
        run {
            val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
            val al = AlertEntity(name = "selftest", query = "ssd")
            val day = java.time.LocalDate.of(2099, 11, 17)
            SaleCalendar.events(2099).forEach { SaleHeadsUp.forget(ctx, it.key) }   // repeatable: start from "never sent"
            val before = nm.activeNotifications.size
            SaleHeadsUp.pingCalendar(ctx, listOf(al), day)
            // Android posts notifications a moment after notify() returns: count once it has
            var waited = 0
            while (nm.activeNotifications.size == before && waited < 5_000) { kotlinx.coroutines.delay(100); waited += 100 }
            val after1 = nm.activeNotifications.size
            SaleHeadsUp.pingCalendar(ctx, listOf(al), day)
            kotlinx.coroutines.delay(1_000)
            val after2 = nm.activeNotifications.size
            val mine = nm.activeNotifications.filter { it.id in 70_000..70_000 + 0xFFFF }
            mine.forEach { nm.cancel(it.id) }
            SaleCalendar.events(2099).forEach { SaleHeadsUp.forget(ctx, it.key) }
            val ok = !com.dealhunter.app.work.Notifier.canPost(ctx) || (after1 == before + 1 && after2 == after1)
            rec("40 sale heads-up posted once", ok, "posted=${after1 - before} repeat=${after2 - after1} canPost=${com.dealhunter.app.work.Notifier.canPost(ctx)}")
        }
        // 41. Deal page reader: price, "was" price, stock and photos from what stores publish (JSON-LD / Open Graph)
        run {
            val html = "<html><head><meta property=\"og:image\" content=\"https://x.example/og.jpg\"><script type=\"application/ld+json\">" +
                "{\"@type\":\"Product\",\"name\":\"Widget Pro\",\"image\":\"https://x.example/1.jpg\",\"offers\":{\"@type\":\"Offer\",\"price\":\"129.99\"," +
                "\"availability\":\"https://schema.org/InStock\",\"priceSpecification\":[{\"priceType\":\"https://schema.org/StrikethroughPrice\",\"price\":199.99}]}}</script></head></html>"
            val s = ProductPage.parse(html, "https://x.example/p")
            val bad = ProductPage.parse("<script type=\"application/ld+json\">{broken", "https://x.example/p")
            rec("41 deal page reader (price, was, stock, photos)", s.price == 129.99 && s.listPrice == 199.99 && s.inStock == true &&
                s.images == listOf("https://x.example/1.jpg", "https://x.example/og.jpg") && bad.price == null, "$s")
        }
        // 42. Price history verdicts: a raise-then-discount is flagged, a genuine low is a real deal
        run {
            val day = 86_400_000L; val now = System.currentTimeMillis()
            fun pts(vararg p: Pair<Int, Double>) = p.map { (d, v) -> PriceInsight.Pt(now - d * day, v) }
            val trick = PriceInsight.analyze(pts(60 to 100.0, 45 to 101.0, 30 to 99.0, 20 to 100.0, 10 to 140.0, 5 to 140.0), emptyList(), 99.0, 165.0, now)
            val real = PriceInsight.analyze(pts(50 to 200.0, 40 to 205.0, 30 to 199.0, 20 to 202.0, 10 to 200.0), pts(30 to 210.0, 0 to 205.0), 159.0, null, now)
            val early = PriceInsight.analyze(emptyList(), emptyList(), 50.0, null, now)
            rec("42 price history verdicts", trick.verdict == PriceInsight.Verdict.SUSPICIOUS && real.verdict == PriceInsight.Verdict.REAL_DEAL &&
                early.verdict == PriceInsight.Verdict.TOO_EARLY, "trick=${trick.verdict} real=${real.verdict} early=${early.verdict}")
        }
        // 43. Up to 50 deals per alert: 90 relevant listings from 3 stores -> the best 50 are kept and shown
        run {
            val lim = app.settings.current().resultsPerAlert
            fun many(p: String) = (0 until 30).map { L("$p$it", "Sony XM5 Wireless Headphones $p model $it", 250.0 + it * 2 + p.length) }
            scenario("43 deals per alert limit", alert(), listOf(src("a", Fake { many("a") }), src("b", Fake { many("bb") }), src("c", Fake { many("ccc") }))) { c, db, id ->
                c.run(force = true)
                val n = db.listings().forAlert(id).count { it.active }
                rec("43 deals per alert limit", n == minOf(90, lim) && lim >= 10, "kept=$n limit=$lim")
            }
        }
        // 44. Price history storage: points come back oldest-first per listing, market kept separately
        run {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            try {
                val now = System.currentTimeMillis()
                listOf(3, 1, 2).forEach { db.prices().insert(PricePoint(alertId = 1, itemKey = "k", price = 100.0 + it, ts = now - it * 1000L)) }
                db.prices().insert(PricePoint(alertId = 1, itemKey = "__market__", price = 90.0, ts = now))
                val p = db.prices().points(1, "k", 0); val m = db.prices().points(1, "__market__", 0)
                rec("44 price history storage", p.map { it.price } == listOf(103.0, 102.0, 101.0) && m.size == 1, "${p.map { it.price }}")
            } finally { db.close() }
        }
        // 45. Live: a real store product page gives its current price and photos (no key, no bot check)
        run {
            val u = "https://www.microcenter.com/product/711707/samsung-990-1tb-samsung-v-nand-pcie-gen-4-x4-nvme-m2-internal-ssd"
            val r = LiveProduct.fetch(u, allowBrowser = false, force = true)
            rec("45 live product page", r.snap?.price != null && r.snap.images.isNotEmpty(), "price=${r.snap?.price} photos=${r.snap?.images?.size} err=${r.error}")
            // 46. Photos load and are shrunk to the size they are shown at
            val img = r.snap?.images?.firstOrNull()
            val bmp = img?.let { com.dealhunter.app.ui.Images.load(it, 200) }
            rec("46 product photo loads (downsampled)", bmp != null && bmp.width < 800 && bmp.height < 800, "bmp=${bmp?.width}x${bmp?.height}")
        }
        // 47. Discover ranking: interests lead, avoided words and the price limit are respected, hidden picks stay hidden
        run {
            val f = DealFeeds.feeds.first()
            val now = System.currentTimeMillis()
            fun post(t: String, p: Double, was: Double?) = DealFeeds.Post(RawListing(itemId = "https://x/$t", title = t, price = p, url = "https://x/$t"), t, was, null, 50, false, now - 3_600_000L, f)
            val posts = listOf(post("PS5 DualSense Controller", 49.0, 74.99), post("Sony WH-1000XM5 Headphones", 248.0, 399.0),
                post("Cast iron skillet subscription", 19.0, 40.0), post("Gaming laptop RTX 5070", 1299.0, 1599.0))
            val prefs = Discover.Prefs(interests = setOf("gaming", "audio", "kitchen", "tech"), avoid = listOf("subscription"), maxPrice = 500.0, showPopular = false)
            val r = Discover.rank(posts, prefs, now = now)
            val hidden = Discover.rank(posts, prefs, hidden = setOf(r.first().key), now = now)
            rec("47 Discover ranking and filters", r.map { it.post.listing.title }.toSet() == setOf("PS5 DualSense Controller", "Sony WH-1000XM5 Headphones") &&
                hidden.size == 1 && r.all { it.score in 0..100 }, r.joinToString { "${it.score} ${it.post.listing.title}" })
        }
        // 48. Live: the public feeds give Discover picks with photos (no key, no account, no bot check)
        run {
            val posts = ArrayList<DealFeeds.Post>()
            for (f in DealFeeds.general) runCatching { FeedCache.get(f)?.let { posts += DealFeeds.parsePosts(it, f) } }
            val picks = Discover.rank(posts, Discover.Prefs())
            rec("48 live Discover picks", picks.size >= 10 && picks.count { it.post.listing.imageUrl != null } >= picks.size / 2,
                "posts=${posts.size} picks=${picks.size} photos=${picks.count { it.post.listing.imageUrl != null }} was=${picks.count { it.post.wasPrice != null }}")
        }
        // 49. Discover storage: save / hide survive, caps keep the best unsaved picks and every saved one
        run {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            try {
                val now = System.currentTimeMillis()
                (1..30).forEach { i -> db.discover().upsert(DiscoverEntity(itemKey = "k$i", title = "t$i", price = 10.0, wasPrice = null, store = null, url = "u", imageUrl = null,
                    interest = null, score = i, reasons = "", source = "s", thumbs = null, postedAt = now, firstSeen = now, lastSeen = now)) }
                val all = db.discover().all()
                db.discover().setSaved(all.first { it.itemKey == "k1" }.id, true)
                db.discover().setHidden(all.first { it.itemKey == "k2" }.id, true)
                db.discover().capUnsaved(10)
                val left = db.discover().all()
                val ok = left.count { !it.saved && !it.hidden } == 10 && left.filter { !it.saved && !it.hidden }.minOf { it.score } == 21 &&
                    left.any { it.itemKey == "k1" && it.saved } && db.discover().hiddenKeys() == listOf("k2")
                rec("49 Discover picks storage and caps", ok, "left=${left.size}")
            } finally { db.close() }
        }
        // 50. Storage manager rules on a scratch database: history thinned, newest kept, deals capped, orphans removed
        run {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            try {
                val now = System.currentTimeMillis(); val day = 86_400_000L
                val aid = db.alerts().upsert(AlertEntity(name = "a", query = "q"))
                for (d in 0 until 150) for (h in 0 until 4) db.prices().insert(PricePoint(alertId = aid, itemKey = "k", price = 100.0 + (d * 3 + h) % 13, ts = now - d * day - h * 3_600_000L))
                db.prices().insert(PricePoint(alertId = 999, itemKey = "gone", price = 1.0, ts = now))
                val before = db.prices().count()
                val old = db.prices().olderThan(now - 30 * day).map { StoragePolicy.P(it.id, "${it.alertId}|${it.itemKey}", it.ts, it.price) }
                StoragePolicy.thin(old, now, 400).chunked(500).forEach { db.prices().deleteIds(it) }
                val orphans = db.prices().deleteOrphans()
                val pts = db.prices().points(aid, "k", 0)
                for (i in 0 until 50) db.listings().upsert(ListingEntity(alertId = aid, itemKey = "l$i", retailerId = "r", retailerName = "R", title = "t", price = 1.0, shipping = null,
                    listPrice = null, inStock = true, condition = "NEW", url = "u", imageUrl = null, score = i, breakdown = "", firstSeen = now, lastSeen = now))
                val capped = db.listings().capAlert(aid, 20)
                val ok = pts.size < before / 2 && pts.last().ts >= now - 1 && orphans == 1 && capped == 30 &&
                    db.listings().forAlert(aid).minOf { it.score } == 30 && pts.minOf { it.price } == 100.0 && pts.maxOf { it.price } == 112.0
                rec("50 storage manager rules", ok, "points $before -> ${pts.size}, orphans=$orphans, deals capped=$capped")
            } finally { db.close() }
        }
        // 51. The real database was upgraded to v9 (Discover, review and purchase tables; deal descriptions) without losing anything
        run {
            val v = app.db.openHelper.readableDatabase.version
            val n = runCatching { app.db.discover().count() }.getOrNull()
            val r = runCatching { app.db.reviews().count() }.getOrNull()
            val pc = runCatching { app.db.purchases().count() }.getOrNull()
            rec("51 database upgraded to v10", v == 10 && n != null && r != null && pc != null, "version=$v discoverRows=$n reviewRows=$r purchases=$pc alerts=${app.db.alerts().getAll().size}")
        }
        // 52. Storage watcher: usage is measured and within the user's limit
        run {
            // the cache is trimmed as a check would; files used in the last 10 minutes are spared (in use), so they don't count here
            DataManager.trimCache(app)
            val u = DataManager.usage(app)
            val inUse = app.cacheDir.walkTopDown().filter { it.isFile && System.currentTimeMillis() - it.lastModified() < 10 * 60_000L }.sumOf { it.length() }
            rec("52 storage within limit", u.managed - inUse in 1 until u.limitMb * 1_048_576L, "used=${StoragePolicy.size(u.managed)} (in use ${StoragePolicy.size(inUse)}) of ${u.limitMb} MB db=${StoragePolicy.size(u.dbBytes)} cache=${StoragePolicy.size(u.cacheBytes)}")
        }
        // 58. The cleaner on a scratch database with 30 alerts: what alerts show is kept; paused alerts' old deals, history of gone listings,
        //     and left-overs of deleted alerts are removed - even with the stricter "near the limit" rules
        run {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            try {
                val now = System.currentTimeMillis(); val day = 86_400_000L
                val ids = (1..30).map { db.alerts().upsert(AlertEntity(name = "a$it", query = "q$it", enabled = it != 30)) }
                fun listing(a: Long, k: String, seen: Long, active: Boolean = true) = ListingEntity(alertId = a, itemKey = k, retailerId = "r", retailerName = "R", title = "t", price = 1.0,
                    shipping = null, listPrice = null, inStock = true, condition = "NEW", url = "u", imageUrl = null, score = 50, breakdown = "", firstSeen = seen, lastSeen = seen, active = active)
                for (a in ids) for (i in 0 until 100) db.listings().upsert(listing(a, "k$i", now))            // 3,000 deals on show
                db.listings().upsert(listing(ids.last(), "old", now - 40 * day))                                 // paused alert, not seen for 40 days
                db.listings().upsert(listing(ids.first(), "gone", now - 40 * day, active = false))              // gone from the store
                db.prices().insert(PricePoint(alertId = ids.first(), itemKey = "vanished", price = 9.0, ts = now - 40 * day))   // its listing no longer exists
                db.prices().insert(PricePoint(alertId = ids.first(), itemKey = "k1", price = 9.0, ts = now - 40 * day))
                db.prices().insert(PricePoint(alertId = ids.first(), itemKey = "__market__", price = 9.0, ts = now - 40 * day))
                val sq = StoragePolicy.squeeze(StoragePolicy.caps(StoragePolicy.limitMb(0, 30), 100), 100)
                var removed = db.listings().deleteInactive(now - sq.inactiveDays * day) + db.listings().deletePaused(now - sq.pausedDays * day)
                for (a in ids) removed += db.listings().capAlert(a, sq.listingsPerAlert)
                val hist = db.prices().deleteOrphanSeries(now - sq.orphanHistoryDays * day)
                val left = db.listings().all()
                val ok = left.size == 3_000 && left.none { it.itemKey == "old" || it.itemKey == "gone" } && hist == 1 &&
                    db.prices().points(ids.first(), "k1", 0).size == 1 && db.prices().points(ids.first(), "__market__", 0).size == 1
                rec("58 cleaner keeps what alerts show", ok, "deals left=${left.size} removed=$removed history removed=$hist limit(auto, 30 alerts)=${StoragePolicy.limitMb(0, 30)} MB")
            } finally { db.close() }
        }
        // 53. Review analysis: organic reviews grade well, a review campaign (reward reviews, copies, a burst, bot wording) grades badly
        run {
            val day = 86_400_000L; val now = System.currentTimeMillis()
            val organic = listOf(
                "Installed it in my 2015 MacBook with an adapter. Boot time went from 40 seconds to about 12. Runs a bit warm but fine.",
                "Had it 6 months in my gaming PC. Load times dropped noticeably. No issues so far.",
                "Died after 3 weeks. The warranty replacement took 10 days and works so far.",
                "Good value. Not the fastest compared to my Samsung, but plenty for a games drive.",
                "Cloned my old 500GB drive in about 20 minutes. My wife's laptop is usable again.",
                "The heatsink didn't fit under my motherboard cover so I left it off. Works as described.",
                "About 3,400 MB/s read in CrystalDiskMark, a little under the box claim. Still happy.",
                "Our office bought 10. Two were dead on arrival, the rest have been reliable for 8 months.",
                "Temperatures hit 70C during long copies and it throttled. Would buy the heatsink version next time.",
                "Upgrade from a SATA SSD: boot is only a bit faster but big video copies are 3x faster.",
            ).mapIndexed { i, t -> Review(t, listOf(4, 5, 2, 4, 5, 4, 4, 3, 3, 5)[i], author = "b$i", date = now - (i * 13L + 2) * day, verified = true) }
            val burst = now - 20 * day
            val campaign = listOf("Great product! Love it! Highly recommend!", "Amazing quality, best purchase ever. Highly recommend to everyone!",
                "Perfect! Exactly what I needed. Love love love it!", "Excellent product, excellent quality, excellent price. Highly recommend this product!",
                "I received this product for free in exchange for my honest review. Great product, love it.",
                "I received this product for free in exchange for my honest review. Works perfectly, highly recommend.",
                "This SSD is a game-changer! Whether you're a gamer or a pro, it will elevate your setup. I couldn't be happier!",
                "Fast shipping, great packaging, the drive works perfectly and my computer is so much faster now. Five stars!",
                "Fast shipping, great packaging, the drive works perfectly and my computer is so much faster now. Five stars from me!",
            ).mapIndexed { i, t -> Review(t, 5, author = "u${i % 4}", date = burst + (i % 3) * day / 2, verified = i % 3 == 0) } + organic.take(3)
            val good = ReviewAnalysis.analyze(ReviewData("https://x/1", "X", "Acme 1TB SSD", 4.1, 300, listOf(20, 15, 30, 85, 150), organic, recentSample = true), now)
            val bad = ReviewAnalysis.analyze(ReviewData("https://x/2", "X", "Acme 1TB SSD", 4.8, 300, listOf(5, 1, 2, 4, 288), campaign), now)
            val ids = bad.signals.filter { it.impact < 0 }.map { it.id }.toSet()
            rec("53 review analysis grades", (good.trust ?: 0) >= 85 && (bad.trust ?: 100) < 40 && listOf("incentive", "duplicates", "burst", "too-perfect").all { it in ids } &&
                ReviewReport.decode(bad.encode()) == bad, "organic=${good.grade}${good.trust} campaign=${bad.grade}${bad.trust} signals=$ids")
        }
        // 54. Reviews pasted from a store page are split, rated, dated and labelled
        run {
            val t = "Top reviews\n\nChris P.\n5.0 out of 5 stars Fast and easy\nReviewed in the United States on March 3, 2026\nSize: 1TB Verified Purchase\nCloned in 25 minutes, boots in 9 seconds.\nHelpful\n\nSam\n1.0 out of 5 stars Dead after a month\nReviewed in the United States on February 11, 2026\nVerified Purchase\nStopped being detected after 4 weeks.\n\nVine fan\n4.0 out of 5 stars Good\nVine Customer Review of Free Product\nDecent speeds, runs a little hot."
            val d = com.dealhunter.app.net.ReviewPages.parsePasted(t)
            rec("54 pasted reviews parsed", d.reviews.map { it.rating } == listOf(5, 1, 4) && d.reviews.map { it.author } == listOf("Chris P.", "Sam", "Vine fan") &&
                d.reviews[0].verified == true && d.reviews[2].incentivized && d.reviews.all { it.text.isNotBlank() }, d.reviews.joinToString { "${it.rating}/${it.author}/${it.verified}/${it.incentivized}" })
        }
        // 55. Review checks are stored, move deal scores per the setting, and are capped
        run {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            try {
                val now = System.currentTimeMillis()
                val aid = db.alerts().upsert(AlertEntity(name = "a", query = "q"))
                val lid = db.listings().upsert(ListingEntity(alertId = aid, itemKey = "k1", retailerId = "walmart", retailerName = "Walmart", title = "t", price = 50.0, shipping = 0.0,
                    listPrice = null, inStock = true, condition = "NEW", url = "https://www.walmart.com/ip/1", imageUrl = null, score = 80, breakdown = "{\"deal\":80}", firstSeen = now, lastSeen = now))
                fun rev(i: Int, trust: Int, ts: Long) = ReviewEntity(url = "https://s/$i", itemKey = "k$i", title = "p$i", store = "S", trust = trust, grade = ReviewAnalysis.gradeOf(trust), confidence = 3,
                    rating = 4.5, adjusted = 4.0, count = 100, summary = "s", report = "{}", origin = "deal", checkedAt = ts)
                db.reviews().upsert(rev(1, 30, now))
                val l = db.listings().byId(lid)!!
                val (strong, bd) = ReviewScore.apply(80, l.breakdown, 30, "F", 3, 2)
                db.listings().setScore(lid, strong, bd)
                val (light, _) = ReviewScore.apply(ReviewScore.baseOf(bd, strong), bd, 30, "F", 3, 1)
                val (off, bdOff) = ReviewScore.apply(ReviewScore.baseOf(bd, strong), bd, 30, "F", 3, 0)
                (2..40).forEach { db.reviews().upsert(rev(it, 90, now - it * 86_400_000L * 5)) }
                val old = db.reviews().deleteOld(now - 90 * 86_400_000L)
                val capped = db.reviews().cap(10)
                val ok = strong == 57 && light == 70 && off == 80 && ReviewScore.note(bdOff)?.weight == 0 && ReviewScore.blocksNotification(30, 3, 2) &&
                    db.reviews().byKey("k1") != null && old > 0 && db.reviews().count() == 10
                rec("55 review checks stored, scored and capped", ok, "strong=$strong light=$light off=$off old=$old capped=$capped left=${db.reviews().count()}")
            } finally { db.close() }
        }
        // 56. Live: a Walmart product's reviews, with its newest-first review pages (public pages, no sign-in, no bot check)
        run {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            try {
                val u = "https://www.walmart.com/ip/SANDISK-Optimus-GX-7100-1TB-NVMe-Internal-Gaming-SSD-Solid-State-Drive-Gen4-PCIe-M-2-2280-Up-to-7-250-MB-s/18157859662"
                val o = ReviewEngine.check(db, app.settings, u, origin = "link", allowBrowser = false, force = true)
                val r = o.report
                rec("56 live review check (Walmart)", r != null && r.analysed >= 15 && r.stars != null && r.trust != null,
                    "grade=${r?.grade} trust=${r?.trust} read=${r?.analysed} sample=${r?.sample} err=${o.error}")
            } finally { db.close() }
        }
        // 57. Live: a Best Buy product's reviews from its page data (Best Buy answers only the in-app browser, as on the deal page)
        run {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            try {
                val o = ReviewEngine.check(db, app.settings, "https://www.bestbuy.com/product/pny-cs900-1tb-internal-ssd-sata/JXF2C42GFR", origin = "link", allowBrowser = true, force = true)
                val r = o.report
                rec("57 live review check (Best Buy)", r != null && r.analysed >= 3 && r.storeRating != null, "grade=${r?.grade} trust=${r?.trust} read=${r?.analysed} rating=${r?.storeRating} sample=${r?.sample} err=${o.error}")
            } finally { db.close() }
        }
        // 60. Duplicate alerts are found and merged on a scratch database: deals, history and dismissals move over, shared readings are not doubled
        run {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            try {
                val now = System.currentTimeMillis()
                val a1 = db.alerts().upsert(AlertEntity(name = "Desk Lamp", query = "Cordless LED Desk Lamp", createdAt = now - 5_000, lastCheckedAt = now - 100))
                val a2 = db.alerts().upsert(AlertEntity(name = "Desk Lamp", query = "cordless led desk lamp", createdAt = now - 1_000, enabled = false, lastCheckedAt = now))
                val a3 = db.alerts().upsert(AlertEntity(name = "Other", query = "Frosty Swirli"))
                fun l(a: Long, k: String, price: Double) = ListingEntity(alertId = a, itemKey = k, retailerId = "r", retailerName = "R", title = "t $k", price = price, shipping = 0.0,
                    listPrice = null, inStock = true, condition = "NEW", url = "https://r/$k", imageUrl = null, score = 60, breakdown = "", firstSeen = now, lastSeen = now)
                db.listings().upsert(l(a1, "k1", 30.0)); db.listings().upsert(l(a2, "k1", 30.0)); db.listings().upsert(l(a2, "k2", 25.0))
                listOf(a1, a2).forEach { a -> db.prices().insert(PricePoint(alertId = a, itemKey = "k1", price = 30.0, ts = now - 60_000)) }
                db.prices().insert(PricePoint(alertId = a2, itemKey = "k2", price = 25.0, ts = now - 60_000))
                db.dismissals().add(Dismissal(alertId = a2, itemKey = "k9", fingerprint = "f", title = "t", retailerName = "R", ts = now))
                val groups = AlertDedupe.groups(db.alerts().getAll().map { it.toDedupe() })
                val g = groups.singleOrNull()
                db.mergeAlerts(g!!.ids.first(), g.ids.drop(1))
                val left = db.alerts().getAll()
                val kept = left.firstOrNull { it.id == a1 }
                val ok = g.kind == AlertDedupe.Kind.SAME && g.ids == listOf(a1, a2) && left.size == 2 && kept != null && kept.enabled && kept.lastCheckedAt == now &&
                    db.listings().forAlert(a1).map { it.itemKey }.sorted() == listOf("k1", "k2") && db.listings().forAlert(a2).isEmpty() &&
                    db.prices().points(a1, "k1", 0).size == 1 && db.prices().points(a1, "k2", 0).size == 1 && db.dismissals().keys(a1) == listOf("k9") &&
                    left.any { it.id == a3 }
                rec("60 duplicate alerts found and merged", ok, "groups=${groups.map { it.kind.name + it.ids }} kept=${kept?.name}/${kept?.enabled} deals=${db.listings().forAlert(a1).size} points=${db.prices().points(a1, "k1", 0).size}+${db.prices().points(a1, "k2", 0).size}")
            } catch (e: Throwable) { rec("60 duplicate alerts found and merged", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") } finally { db.close() }
        }
        // 61. "I bought this" on a scratch database: a drop an alert found is noticed, pinged once per real step down, and the window closes
        run {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            try {
                val now = System.currentTimeMillis(); val day = 86_400_000L
                val aid = db.alerts().upsert(AlertEntity(name = "TV", query = "tv"))
                fun l(price: Double) = ListingEntity(alertId = aid, itemKey = "bestbuy:123", retailerId = "bestbuy", retailerName = "Best Buy", title = "TV", price = price, shipping = 0.0,
                    listPrice = null, inStock = true, condition = "NEW", url = "https://www.bestbuy.com/site/123.p", imageUrl = null, score = 60, breakdown = "", firstSeen = now, lastSeen = System.currentTimeMillis())
                val lid = db.listings().upsert(l(200.0))
                val pid = db.purchases().upsert(PurchaseWatch.newPurchase(aid, "bestbuy:123", "bestbuy", "Best Buy", "TV", "https://www.bestbuy.com/site/123.p", null, 200.0, now - 2 * day, null, now))
                val pings = ArrayList<Double>()
                val note: (PurchaseEntity, Double, PriceProtection.Kind) -> Unit = { _, price, _ -> pings += price }
                db.listings().upsert(l(180.0).copy(id = lid))
                PurchaseWatch.run(db, app.settings, true, null, note)          // $20 drop -> ping
                PurchaseWatch.run(db, app.settings, true, null, note)          // same price -> no second ping
                db.listings().upsert(l(179.0).copy(id = lid))
                PurchaseWatch.run(db, app.settings, true, null, note)          // $1 more -> not a new step
                db.listings().upsert(l(150.0).copy(id = lid))
                PurchaseWatch.run(db, app.settings, true, null, note)          // a real further drop -> ping
                val p = db.purchases().byId(pid)!!
                val st = PriceProtection.status(PriceProtection.Kind.valueOf(p.kind), p.paid, p.boughtAt, p.windowDays, p.lastPrice, p.lowest, false, System.currentTimeMillis())
                db.purchases().upsert(p.copy(boughtAt = now - 20 * day))
                val ended = PurchaseWatch.run(db, app.settings, true, null, note).ended
                val ok = pings == listOf(180.0, 150.0) && p.windowDays == 15 && p.kind == "ADJUST" && p.lowest == 150.0 && st.state == PriceProtection.State.DROPPED &&
                    ended == 1 && db.purchases().byId(pid)?.status == "ended" && db.purchases().watchingCount() == 0
                rec("61 purchase watched for a price drop", ok, "pings=$pings lowest=${p.lowest} status='${st.headline}' days=${p.windowDays} ended=$ended")
            } catch (e: Throwable) { rec("61 purchase watched for a price drop", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") } finally { db.close() }
        }
        // 62. Live: Best Buy's search page, read the way background checks read it. Its cards load their data as they scroll into view;
        //     until 1.9.0 the hidden browser never scrolled (a script error), so only the first card was read.
        run {
            val u = "https://www.bestbuy.com/site/searchpage.jsp?st=1tb+ssd"
            val t0 = System.currentTimeMillis()
            val html = WebFetcher.render(u)
            val n = if (html == null) -1 else Extract.parse(Jsoup.parse(html.take(3_000_000), u), u, null).size
            rec("62 Best Buy search reads more than its top result", n >= 8, "listings=$n in ${(System.currentTimeMillis() - t0) / 1000}s")
        }
        // 63. Live: an Amazon product page's own reviews, without any sign-in
        run {
            val u = "https://www.amazon.com/dp/B08QBJ2YMG"
            val r = LiveProduct.fetch(u, allowBrowser = true, force = true)
            val d = r.reviews
            rec("63 Amazon product page reviews (no sign-in)", d != null && d.average != null && (d.count ?: 0) > 100,
                "rating=${d?.average} count=${d?.count} reviewsOnPage=${d?.reviews?.size} themes=${d?.aspects?.size} price=${r.snap?.price} err=${r.error}")
        }
        // 64. Live: Amazon's newest-first review pages with the user's own sign-in (Settings > Reviews > Amazon account)
        run {
            if (!AmazonAccount.signedIn()) rec("64 Amazon review pages (signed in)", true, "SKIPPED - not signed in to Amazon in Price Ping")
            else {
                val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
                try {
                    val prev = app.settings.current().amazonReviews
                    if (!prev) app.settings.update { it.copy(amazonReviews = true) }
                    val o = ReviewEngine.check(db, app.settings, "https://www.amazon.com/dp/B08QBJ2YMG", origin = "link", allowBrowser = true, force = true)
                    if (!prev) app.settings.update { it.copy(amazonReviews = false) }
                    val rr = o.report
                    rec("64 Amazon review pages (signed in)", rr != null && rr.analysed >= 15 && rr.trust != null,
                        "grade=${rr?.grade} trust=${rr?.trust} read=${rr?.analysed} sample=${rr?.sample} err=${o.error}")
                } finally { db.close() }
            }
        }
        // 65. A Discover refresh that runs while the user saves / hides a pick never undoes that choice (content-only update)
        run {
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
            try {
                val now = System.currentTimeMillis()
                val id = db.discover().upsert(DiscoverEntity(itemKey = "k", title = "Old title", price = 10.0, wasPrice = 20.0, store = "S", url = "u", imageUrl = null,
                    interest = null, score = 60, reasons = "", source = "feed", thumbs = null, postedAt = now, firstSeen = now, lastSeen = now))
                val prev = db.discover().byId(id)!!                       // the refresh read the pick (unsaved)...
                db.discover().setSaved(id, true); db.discover().setHidden(id, true)   // ...the user saved and hid it meanwhile...
                db.discover().updateContent(DiscoverContent(prev.id, "New title", 9.0, 20.0, "S", "u", null, null, 70, "", "feed", null, now, now + 1, "", "", "", null, null))
                val after = db.discover().byId(id)!!
                rec("65 Discover refresh keeps a save made during it", after.saved && after.hidden && after.title == "New title" && after.score == 70,
                    "saved=${after.saved} hidden=${after.hidden} title=${after.title} score=${after.score}")
            } catch (e: Throwable) { rec("65 Discover refresh keeps a save made during it", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") } finally { db.close() }
        }
        // 66. Live: deal posts carry a short description, and promo codes are picked out of it (the user's real Discover picks)
        run {
            try {
                val picks = app.db.discover().all().filter { !it.hidden }
                val described = picks.count { it.summary.isNotBlank() }
                val codes = picks.flatMap { it.couponList }
                val bad = codes.filter { it.length < 4 || it.lowercase() in setOf("checkout", "applied", "below", "required") }
                rec("66 Discover picks have descriptions and codes", picks.isNotEmpty() && described >= picks.size / 2 && bad.isEmpty(),
                    "${picks.size} picks, $described described, codes=${codes.take(6)}")
            } catch (e: Throwable) { rec("66 Discover picks have descriptions and codes", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 67. A mistyped search ("1TD SSD") gets a one-tap fix; "1 TB" means "1TB"
        run {
            val titles = listOf("Samsung 990 EVO Plus 1TB NVMe SSD", "Crucial P3 Plus 1TB M.2 SSD", "WD_BLACK SN770 1TB NVMe SSD", "Kingston NV3 1TB SSD")
            val h = Relevance.hint("1TD SSD", titles)
            rec("67 mistyped alert search gets a fix", h?.substringAfter('|') == "1TB SSD" && Relevance.matches(titles[0], "1 TB SSD", ""), "hint=$h")
        }
        // 68. Live: "keep scrolling" on Discover reads a deeper page of deals and adds new picks after the current ones
        run {
            try {
                val before = app.db.discover().all().size
                DiscoverEngine.moreLeft.value = true
                val added = DiscoverEngine.loadMore(app)
                val after = app.db.discover().all().size
                rec("68 Discover keeps scrolling", added > 0 && after >= before + added, "added=$added picks ($before -> $after), more left=${DiscoverEngine.moreLeft.value}")
            } catch (e: Throwable) { rec("68 Discover keeps scrolling", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 69. A card price that disagrees with its page is remembered, and a store that often disagrees needs proof (2.0.0)
        run {
            try {
                val key = "selftest:price-truth"; val store = "selftest-store"; val now = System.currentTimeMillis()
                PriceTruth.put(app, key, PriceVerify.Truth(99.0, 149.0, now))
                val used = PriceVerify.remembered(99.0, PriceTruth.load(app)[key], now)
                val other = PriceVerify.remembered(89.0, PriceTruth.load(app)[key], now)
                repeat(3) { PriceStats.record(app, store, PriceVerify.Kind.CORRECTED) }; repeat(2) { PriceStats.record(app, store, PriceVerify.Kind.CONFIRMED) }
                val proof = PriceStats.needsProof(app, store)
                PriceTruth.forget(app, key); PriceStats.forget(app, store)
                rec("69 price mismatches are remembered", used == 149.0 && other == null && proof && !PriceStats.needsProof(app, store), "used=$used other=$other proof=$proof")
            } catch (e: Throwable) { rec("69 price mismatches are remembered", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 70. Requests to one site are spaced out (2.5 s or more), and a repeated search is answered from the short-lived cache
        run {
            try {
                val t0 = android.os.SystemClock.uptimeMillis()
                HostPacer.await("https://pacer-selftest.example/a"); HostPacer.await("https://pacer-selftest.example/b")
                val dt = android.os.SystemClock.uptimeMillis() - t0
                val q = SearchQuery("selftest cache", limit = 5); val k = SearchCache.key("selftest", q)
                SearchCache.put(k, listOf(RawListing(itemId = "x", title = "t", price = 5.0, url = "https://example.com/x")))
                val hit = SearchCache.get(k, 60_000) != null; val miss = SearchCache.get(SearchCache.key("selftest", SearchQuery("another search", limit = 5)), 60_000) == null
                rec("70 requests are paced and cached", dt >= 2_400 && hit && miss, "second request waited ${dt} ms, cache hit=$hit miss=$miss")
            } catch (e: Throwable) { rec("70 requests are paced and cached", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 71. Live: eBay's cheapest listings above a price floor are read (Best Match hides the bargains)
        run {
            try {
                val def = Catalog.all.first { it.id == "ebay" }
                val provider = Providers.forRetailer(def, app.settings.current())?.provider
                val list = provider?.search(SearchQuery("2tb nvme ssd", limit = 40, marketHint = 250.0)).orEmpty()
                val prices = list.map { it.price }.sorted()
                val median = prices.getOrNull(prices.size / 2) ?: 0.0
                // from the floor ($135 = 55% of $250) upwards, sorted, and far enough up to reach the deal band (80% = $200): not a page of cheap junk
                val above = prices.count { it >= 130.0 }
                rec("71 eBay cheapest-first", list.size >= 30 && above >= 25 && prices.last() >= 190.0, "${list.size} listings, from \$%.2f to \$%.2f (median \$%.2f), $above at \$130 or more".format(prices.firstOrNull() ?: 0.0, prices.lastOrNull() ?: 0.0, median))
            } catch (e: Throwable) { rec("71 eBay cheapest-first", false, "${e.javaClass.simpleName}: ${e.message}") }
        }
        // 72. The review-wording model (refitted in 2.1.0 on current AI-written reviews) and the grade: an A has to be earned
        run {
            try {
                val modern = listOf(
                    "Order arrived fast and in perfect condition, no cracks or scuffs. The metal holder feels super sturdy, and the bowl snaps in tight. Took seconds to attach to the crate, and my pup took to it immediately. Really impressed with how clean and simple the setup is right out of the box.",
                    "Honestly surprised by how solid this feels for the price. The build quality is excellent, the finish is clean, and it performs exactly as described. Setup was effortless and everything worked right away. I would happily recommend it to anyone looking for a reliable option.",
                    "This exceeded my expectations in every way. The materials feel premium, the design is sleek, and it delivers consistent performance day after day. Whether you are a beginner or an expert, it is a genuinely great choice. Highly recommended.",
                    "Fantastic value for the money. It looks sleek, feels sturdy, and works seamlessly right out of the box. I have been using it daily and it has held up beautifully. A must have for anyone who wants quality without overspending.")
                val real = listOf(
                    "Died after 3 weeks. Contacted support, the warranty replacement took 10 days. Replacement works so far.",
                    "ok i guess. fits my 2015 macbook but gets hot when copying big files, throttled to like 900MB/s",
                    "Not as fast as advertised but my son's ps5 doesn't care. installed in 5 min, the screw was missing tho",
                    "Good drive, easy install. Moved my 1.2TB steam library overnight.")
                val flaggedModern = modern.count { TextCues.suspicion(it, 5) >= TextCues.THRESHOLD }
                val flaggedReal = real.count { TextCues.suspicion(it, 4) >= TextCues.THRESHOLD }
                val day = 86_400_000L; val now = System.currentTimeMillis()
                val plain = ReviewAnalysis.analyze(ReviewData("https://x", "x", "Acme SSD", reviews = real.mapIndexed { i, t -> Review(t, 3 + i % 3, author = "p$i") }), now)
                val tpl = ReviewAnalysis.analyze(ReviewData("https://x", "x", "Acme Dog Bowl", average = 4.9, count = 90,
                    reviews = (0 until 24).map { i -> Review(modern[i % 4] + " " + listOf("Five stars.", "Thanks!", "Will order again.")[i % 3], 5, author = "b${i * 7}x", date = now - (i * 9L + 2) * day, verified = true) }), now)
                rec("72 review wording model + earned grades", flaggedModern >= 3 && flaggedReal == 0 && plain.trust!! < 85 && tpl.trust!! < 70,
                    "modern flagged $flaggedModern/4, real $flaggedReal/4, plain set ${plain.grade} ${plain.trust}, template set ${tpl.grade} ${tpl.trust}")
            } catch (e: Throwable) { rec("72 review wording model + earned grades", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 73. A store page that lists several sellers' prices cannot "correct" a card; conditional prices are not the price
        run {
            try {
                fun page(offers: String) = "<html><head><script type=\"application/ld+json\">{\"@type\":\"Product\",\"name\":\"SSD\",\"offers\":$offers}</script></head></html>"
                val many = com.dealhunter.app.net.ProductPage.parse(page("[{\"@type\":\"Offer\",\"price\":\"149.00\",\"itemCondition\":\"https://schema.org/NewCondition\"},{\"@type\":\"Offer\",\"price\":\"99.00\",\"itemCondition\":\"https://schema.org/NewCondition\"}]"), "https://www.newegg.com/p/x")
                val one = com.dealhunter.app.net.ProductPage.parse(page("{\"@type\":\"Offer\",\"price\":\"149.00\",\"itemCondition\":\"https://schema.org/NewCondition\"}"), "https://www.newegg.com/p/x")
                val cond = com.dealhunter.app.net.PriceText.read("\$99.99 After \$50.00 Mail-in Rebate Was \$149.99")
                rec("73 several-seller pages and conditional prices", many.ambiguous && many.priceFor("NEW") == null && PriceVerify.judge(149.0, many.priceFor("NEW")).kind == PriceVerify.Kind.UNKNOWN &&
                    !one.ambiguous && one.priceFor("NEW") == 149.0 && one.priceFor("USED") == null && cond.price != 99.99,
                    "several=${many.ambiguous} single=${one.price} conditionalPrice=${cond.price}")
            } catch (e: Throwable) { rec("73 several-seller pages and conditional prices", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 74. The chart's dots are coloured by deal score (the same shades as the score rings)
        run {
            val c = listOf(95, 75, 60, 20).map { com.dealhunter.app.ui.scoreColor(it) }
            rec("74 chart dot colours follow the deal score", c.distinct().size == 4 && com.dealhunter.app.ui.scoreColor(85) == c[0] && com.dealhunter.app.ui.scoreColor(70) == c[1], "colours=${c.distinct().size} distinct")
        }
        // 75. 2.1.5: a store's product pages rest after a bot check (background checks only)
        run {
            try {
                val u = "https://www.example-store.test/p/1"
                com.dealhunter.app.net.LiveProduct.clearRest()
                val before = com.dealhunter.app.net.LiveProduct.resting(u)
                com.dealhunter.app.net.LiveProduct.restHost("https://example-store.test/p/2")
                val sameHost = com.dealhunter.app.net.LiveProduct.resting(u)
                val other = com.dealhunter.app.net.LiveProduct.resting("https://www.newegg.com/p/1")
                val bg = kotlinx.coroutines.runBlocking { com.dealhunter.app.net.LiveProduct.fetch(u, false, force = true, background = true) }
                com.dealhunter.app.net.LiveProduct.clearRest()
                rec("75 product pages rest after a bot check (background only)", !before && sameHost && !other && bg.via == "rest" && bg.blocked,
                    "before=$before sameHost=$sameHost other=$other via=${bg.via}")
            } catch (e: Throwable) { rec("75 product pages rest after a bot check (background only)", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 76. Personalized Discover: activity changes the ranking on the phone, with a reason, and hiding pushes things down
        run {
            try {
                val now = System.currentTimeMillis()
                val feed = DealFeeds.feeds.first()
                fun post(t: String, price: Double, was: Double) = DealFeeds.Post(RawListing(itemId = t, title = t, price = price, url = "https://t.example/${t.hashCode()}"), t, was, null, null, false, now, feed)
                val posts = listOf(post("Men's Fleece Hoodie", 10.0, 40.0), post("Breville Espresso Machine", 200.0, 260.0), post("LEGO Orchid Set", 40.0, 50.0))
                val taste = Taste.build(listOf(Taste.Event(now, Taste.Kind.SEARCH, "espresso machine"), Taste.Event(now, Taste.Kind.HIDE, "Pullover Fleece Hoodie")), now)
                val plain = Discover.rank(posts, Discover.Prefs(), now = now)
                val mine = Discover.rank(posts, Discover.Prefs(taste = taste), now = now)
                val top = mine.firstOrNull()
                rec("76 personalized ranking", plain.first().post.listing.title.contains("Hoodie") && top?.post?.listing?.title?.contains("Espresso") == true &&
                    top.reasons.first().startsWith("Because you searched") && mine.none { it.post.listing.title.contains("Hoodie") && it.score >= top.score },
                    "plain=${plain.map { it.post.listing.title to it.score }} mine=${mine.map { it.post.listing.title to it.score }}")
            } catch (e: Throwable) { rec("76 personalized ranking", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 77. Nothing is recorded while personalization is off, and the activity file stays out of backups (the user's own data is not touched)
        run {
            try {
                val before = TasteStore.events(app).size
                TasteStore.record(app, false, Taste.Kind.SEARCH, "selftest never stored")
                TasteStore.flush()
                val after = TasteStore.events(app)
                val off = !app.settings.current().personalized
                rec("77 nothing recorded while personalization is off", after.size == before && after.none { it.text == "selftest never stored" } && (!off || before == 0),
                    "setting=${if (off) "off" else "on"} events=$before -> ${after.size}")
            } catch (e: Throwable) { rec("77 nothing recorded while personalization is off", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 78. A store that fails keeps its deals for a while; a deal that really disappeared from a store that answered is retired
        run {
            var bFails = false; var aGone = false
            scenario("78 a failing store's deals are kept", alert(), listOf(
                src("a", Fake { market("a") + if (aGone) emptyList() else listOf(L("gone", "Sony XM5 Wireless Headphones gone soon", 280.0)) }),
                src("b", Fake { if (bFails) throw ProviderException("HTTP 500") else market("b") }),
            )) { c, db, id ->
                c.run(force = true)
                fun on(ls: List<ListingEntity>, part: String) = ls.count { it.active && it.retailerId == part }
                val first = db.listings().forAlert(id)
                aGone = true; bFails = true
                kotlinx.coroutines.delay(20)
                c.run(force = true)
                val second = db.listings().forAlert(id)
                rec("78 a failing store's deals are kept", on(first, "t:b") > 0 && on(second, "t:b") == on(first, "t:b") && second.none { it.active && it.itemKey.endsWith("gone") },
                    "b ${on(first, "t:b")} -> ${on(second, "t:b")}")
            }
        }
        // 79. A new alert borrows what other alerts recorded about the same listing; a never-seen listing says its history is short
        scenario("79 history is shared and short history is labelled", alert(), listOf(
            src("a", Fake { market() + L("known", "Sony XM5 Wireless Headphones known", 250.0) }),
        )) { c, db, id ->
            c.run(force = true)
            val key = db.listings().forAlert(id).first { it.itemKey.endsWith("known") }.itemKey
            val now = System.currentTimeMillis()
            (1..4).forEach { db.prices().insert(PricePoint(alertId = 9_999, itemKey = key, price = 300.0, ts = now - it * 86_400_000L)) }
            val other = db.alerts().upsert(alert())
            c.run(force = true, onlyAlert = other)
            val seeded = db.listings().forAlert(other).first { it.itemKey == key }
            val fresh = db.listings().forAlert(other).first { it.itemKey != key }
            fun short(l: ListingEntity) = decodeBreakdown(l.breakdown).flags.any { it.startsWith("i:Short price history") }
            rec("79 history is shared and short history is labelled", !short(seeded) && short(fresh), "seeded=${short(seeded)} other=${short(fresh)}")
        }
        // 80. A half-loaded result is used, said to be partial, and does not clear the fuller result before it
        run {
            var thin = false
            val provider = object : Provider, Noted {
                override val note: String? get() = if (thin) "partial results: only 1 of 18 products loaded" else null
                override suspend fun search(q: SearchQuery): List<RawListing> = if (thin) market("p").take(1) else market("p")
            }
            scenario("80 partial results are labelled and do not replace full ones", alert(), listOf(src("a", provider))) { c, db, id ->
                c.run(force = true)
                val full = db.listings().forAlert(id).count { it.active }
                thin = true
                kotlinx.coroutines.delay(20)
                c.run(force = true)
                val after = db.listings().forAlert(id).count { it.active }
                val said = db.alerts().get(id)?.lastError.orEmpty()
                rec("80 partial results are labelled and do not replace full ones", full >= 5 && after == full && "partial results" in said, "active $full -> $after, '$said'")
            }
        }
        // 84. A scheduled check (not "Check now") takes an alert that is due and leaves one that was just checked
        scenario("84 scheduled checks take only due alerts", alert(), listOf(src("a", Fake { market() }))) { c, db, id ->
            db.alerts().markChecked(id, System.currentTimeMillis(), null)
            val soon = c.run(force = false).alertsChecked
            db.alerts().markChecked(id, System.currentTimeMillis() - 2L * 86_400_000L, null)
            val late = c.run(force = false).alertsChecked
            rec("84 scheduled checks take only due alerts", soon == 0 && late == 1, "just checked=$soon, overdue=$late")
        }
        // 85. A target price pings whatever the score; without one the same deal is held to the score
        run {
            val feed = listOf(src("a", Fake { market() + L("T", "Sony XM5 Wireless Headphones target", 240.0) + L("U", "Sony XM5 Wireless Headphones other", 262.0) }))
            var withTarget = emptyList<String>(); var without = emptyList<String>()
            scenario("85 target price", alert(thr = 100).copy(targetPrice = 250.0), feed) { c, db, id ->
                c.run(force = true); withTarget = db.listings().forAlert(id).filter { it.lastNotifiedPrice != null }.map { it.itemKey.takeLast(1) }
            }
            scenario("85 target price", alert(thr = 100), feed) { c, db, id ->
                c.run(force = true); without = db.listings().forAlert(id).filter { it.lastNotifiedPrice != null }.map { it.itemKey.takeLast(1) }
            }
            rec("85 target price pings whatever the score", withTarget == listOf("t") && without.isEmpty(), "with target=$withTarget, without=$without")
        }
        // 86. Export and import: the same alerts come back, importing twice adds nothing, and no key is in the file
        run {
            try {
                val a = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build(); val b = Room.inMemoryDatabaseBuilder(ctx, AppDb::class.java).build()
                try {
                    val id = a.alerts().upsert(alert("ssd 1tb").copy(targetPrice = 60.0, maxPrice = 90.0, retailers = "amazon"))
                    a.alerts().upsert(alert("kettle").copy(soundUri = "content://media/x/9"))
                    a.dismissals().add(Dismissal(alertId = id, itemKey = "k", fingerprint = "f", title = "t", retailerName = "r", ts = 1))
                    val text = BackupStore.export(a, AppSettings(creds = mapOf("cred_ebay_cert_id" to "SECRET-VALUE")))
                    val data = Backup.decode(text)
                    val first = if (data == null) null else BackupStore.import(b, null, data)
                    val second = if (data == null) null else BackupStore.import(b, null, data)
                    val got = b.alerts().getAll()
                    val ok = data != null && !text.contains("SECRET-VALUE") && !text.contains("cred_") && first?.alerts == 2 && second?.alerts == 0 &&
                        got.size == 2 && got.first { it.query == "ssd 1tb" }.let { it.targetPrice == 60.0 && it.maxPrice == 90.0 && it.retailers == "amazon" } &&
                        got.first { it.query == "kettle" }.soundUri == null && b.dismissals().count() == 1
                    rec("86 export and import", ok, "first=$first second=$second alerts=${got.size}")
                } finally { a.close(); b.close() }
            } catch (e: Throwable) { rec("86 export and import", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 87. Store keys are written encrypted and read back; what this phone cannot open is not guessed
        run {
            try {
                val sealed = KeyVault.seal("test-key-123")
                val ok = sealed.startsWith(KeyVault.PREFIX) && sealed != "test-key-123" && KeyVault.open(sealed) == "test-key-123" &&
                    KeyVault.open("plain-value") == "plain-value" && KeyVault.open(KeyVault.PREFIX + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA") == null
                rec("87 store keys are encrypted", ok, "sealed=${sealed.take(8)}")
            } catch (e: Throwable) { rec("87 store keys are encrypted", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 81, 82 use their own throwaway files and preferences, never the user's
        val dir = java.io.File(app.cacheDir, "selftest_files").apply { deleteRecursively(); mkdirs() }
        val sandbox = object : android.content.ContextWrapper(app) {
            override fun getNoBackupFilesDir(): java.io.File = dir
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences = baseContext.getSharedPreferences("selftest_$name", mode)
        }
        // 81. Review wording reused on another product is noticed; the same product again is not
        run {
            try {
                val text = "I have used this every morning for three weeks now and the lid still closes tightly without leaking anywhere."
                fun data(title: String) = ReviewData("https://x", "x", title, 4.4, 90, reviews = listOf(Review(text, 5, author = "a")) +
                    (1..5).map { Review("Review number $it about the $title, with a few plain words on how it went for us over time.", 4, author = "p$it") })
                ReviewMemory.clear(sandbox)
                val now = System.currentTimeMillis()
                ReviewMemory.analyze(sandbox, data("Acme Insulated Travel Mug"), now)
                val again = ReviewMemory.analyze(sandbox, data("Acme Insulated Travel Mug 16oz"), now)
                val other = ReviewMemory.analyze(sandbox, data("Zenith Cordless Garden Trimmer"), now)
                ReviewMemory.clear(sandbox)
                val cleared = ReviewMemory.analyze(sandbox, data("Orbit Wireless Desk Lamp"), now)
                fun reused(r: ReviewReport) = r.signals.any { it.id == "reused" }
                rec("81 reused review wording is noticed", !reused(again) && reused(other) && !reused(cleared), "same=${reused(again)} other=${reused(other)} cleared=${reused(cleared)}")
            } catch (e: Throwable) { rec("81 reused review wording is noticed", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 82. Quiet alerts, silent stores and the background-work tally are remembered on the phone
        run {
            try {
                PaceStore.clear(sandbox); HealthStore.clear(sandbox); WorkLog.clear(sandbox)
                repeat(Pacing.QUIET_SOME + 1) { PaceStore.record(sandbox, 1, 42, pinged = false, countsAsQuiet = true) }
                val quiet = PaceStore.quiet(sandbox, 1)
                PaceStore.record(sandbox, 1, 42, pinged = false, countsAsQuiet = false)
                val manual = PaceStore.quiet(sandbox, 1)
                PaceStore.record(sandbox, 1, 43, pinged = false, countsAsQuiet = true)
                val changed = PaceStore.quiet(sandbox, 1)
                HealthStore.record(sandbox, "s", "ssd", 20)
                listOf("ssd", "tv", "ssd", "tv").forEach { HealthStore.record(sandbox, "s", it, 0) }
                WorkLog.add(sandbox, checks = 2, seconds = 90); WorkLog.add(sandbox, renders = 3, skipped = 1)
                val w = WorkLog.week(sandbox)
                rec("82 pacing, store health and work tally", quiet == Pacing.QUIET_SOME && manual == quiet && changed == 0 && HealthStore.silent(sandbox, "s") &&
                    w.checks == 2 && w.seconds == 90 && w.renders == 3 && w.skipped == 1, "quiet=$quiet manual=$manual changed=$changed week=$w")
                PaceStore.clear(sandbox); HealthStore.clear(sandbox); WorkLog.clear(sandbox)
            } catch (e: Throwable) { rec("82 pacing, store health and work tally", false, "CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        dir.deleteRecursively()
        // 83. Live: the TechBargains feed answers and its posts read into priced deals with a store
        run {
            val tb = DealFeeds.feeds.first { it.id == "techbargains" }
            val blocker = FeedCache.refusedByBlocker(tb.url)
            val posts = try { FeedCache.get(tb)?.let { DealFeeds.parsePosts(it, tb) } } catch (e: Exception) { null }
            if (blocker) rec("83 live TechBargains feed", posts == null, "blocked by this phone's ad blocker: skipped quietly")
            else rec("83 live TechBargains feed", posts != null && posts.size >= 30 && posts.count { it.listing.seller != null } >= posts.size / 2 && posts.all { it.listing.price >= 1.0 && it.listing.url.startsWith("http") },
                "posts=${posts?.size} withStore=${posts?.count { it.listing.seller != null }}")
        }
        // (the many-store search runs last, so its burst of requests never makes a store throttle the single-page tests above)
        // 59. Live Discover search: the stores that sell it answer, results are scored, sorted and filtered (the user's last search is put back)
        run {
            val before = SearchEngine.state.value
            SearchEngine.state.value = null          // a search made earlier (by the user) must not be mistaken for this one
            val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
            SearchEngine.search(scope, app, "1TB NVMe SSD under \$200", force = true)
            val t0 = System.currentTimeMillis()
            var st = SearchEngine.state.value
            while ((st == null || st.running) && System.currentTimeMillis() - t0 < 180_000) { kotlinx.coroutines.delay(500); st = SearchEngine.state.value }
            val hits = st?.hits.orEmpty()
            val f = DealSearch.Filters(maxPrice = st?.parsed?.maxPrice)
            val low = DealSearch.apply(hits, f, DealSearch.Sort.PRICE_LOW)
            val ok = st != null && !st.running && st.parsed.text == "1TB NVMe SSD" && st.parsed.maxPrice == 200.0 && hits.size >= 10 &&
                st.stores.count { it.state == SearchEngine.DONE } >= 3 && low.isNotEmpty() && low.all { it.landed <= 200.0 } && low.zipWithNext().all { (x, y) -> x.landed <= y.landed }
            rec("59 live Discover search", ok, "hits=${hits.size} under200=${low.size} stores=${st?.stores?.joinToString { it.name + ":" + it.state + "/" + it.count }} in ${(System.currentTimeMillis() - t0) / 1000}s")
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            SearchEngine.state.value = before
        }
        Log.i("SelfTest", "SUMMARY ${out.count { it.ok }}/${out.size} passed" + out.filter { !it.ok }.joinToString("") { " | FAILED " + it.name })
        out
    }
}
