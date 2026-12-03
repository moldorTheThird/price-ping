import com.dealhunter.app.engine.*
import com.dealhunter.app.net.*
import org.jsoup.Jsoup
import java.io.File

/**
 * Price lab: runs the app's real extraction + scoring pipeline over page snapshots saved from a phone.
 *   gradlew :lab:run --args="<snapshotDir> <query_with_underscores> [summary|verify|raw|top]"
 */
val reliability = mapOf(
    "ebay" to 0.7, "bestbuy" to 0.9, "walmart" to 0.85, "amazon" to 0.9, "newegg" to 0.8, "target" to 0.9,
    "bhphoto" to 0.9, "microcenter" to 0.85, "costco" to 0.9, "samsclub" to 0.85, "homedepot" to 0.9, "lowes" to 0.9,
    "feeds" to 0.6, "officedepot" to 0.8, "staples" to 0.8, "adorama" to 0.85, "gamestop" to 0.8, "dell" to 0.85,
)
val membershipStores = setOf("costco", "samsclub")

fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)

fun storeOf(host: String) = when {
    host.contains("ebay") -> "ebay"; host.contains("amazon") -> "amazon"; host.contains("newegg") -> "newegg"
    host.contains("walmart") -> "walmart"; host.contains("bestbuy") -> "bestbuy"; host.contains("target") -> "target"
    host.contains("bhphoto") -> "bhphoto"; host.contains("microcenter") -> "microcenter"; host.contains("costco") -> "costco"
    host.contains("samsclub") -> "samsclub"; host.contains("homedepot") -> "homedepot"; host.contains("lowes") -> "lowes"
    host.contains("officedepot") -> "officedepot"; host.contains("staples") -> "staples"; host.contains("adorama") -> "adorama"
    host.contains("gamestop") -> "gamestop"; host.contains("dell.com") -> "dell"; else -> host
}

fun loadCandidates(dir: File, query: String): Pair<List<Candidate>, Map<String, Int>> {
    val sl = slug(query)
    val files = dir.listFiles { f -> f.name.contains("__${sl}__") }.orEmpty().sortedBy { it.name }
    val cands = ArrayList<Candidate>(); val counts = LinkedHashMap<String, Int>()
    val byStore = files.groupBy { storeOf(it.name.substringBefore("__")) }
    for ((store, fs) in byStore) {
        var best: List<RawListing> = emptyList()
        for (f in fs) {
            val host = f.name.substringBefore("__")
            val url = "https://$host/search"
            val list = Extract.parse(Jsoup.parse(f.readText(), url), url, null).take(40)   // the app asks each store for up to 40
            if (list.size >= best.size) best = list
        }
        counts[store] = best.size
        best.forEach { cands += Candidate(store, store, reliability[store] ?: 0.6, it, store in membershipStores) }
    }
    return cands to counts
}

fun money(v: Double?) = v?.let { "%.2f".format(it) } ?: "-"

fun main(args: Array<String>) {
    if (args.firstOrNull() == "reviewtrain") { ReviewTrain.run(args); return }
    if (args.firstOrNull() == "reviewbase") { ReviewBase.run(args); return }
    if (args.firstOrNull() == "reviewfit") { ReviewFit.run(args); return }
    val dir = File(args.getOrElse(0) { "." })
    val query = args.getOrElse(1) { "1TB_NVME_SSD" }.replace('_', ' ').replace("~", "\"")
    val mode = args.getOrElse(2) { "summary" }
    val (cands, counts) = loadCandidates(dir, query)
    println("=== $query    parsed per store: $counts")

    if (mode == "verify") {
        // parsed values next to the raw card text, to check by eye
        cands.groupBy { it.sourceId }.forEach { (store, list) ->
            println("\n--- $store (showing ${minOf(7, list.size)} of ${list.size})")
            list.take(7).forEach { c ->
                val r = c.raw
                println("  PARSED  price=${money(r.price)}${r.priceMax?.let { "..${money(it)}" } ?: ""} ship=${money(r.shipping)} list=${money(r.listPrice)} coupon=${money(r.couponPrice)} typ=${money(r.typicalPrice)} cond=${r.condition} stock=${r.inStock} rate=${r.itemRating}/${r.ratingCount} sold=${r.soldCount} loc=${r.location} mkt=${r.marketplace}")
                println("  TITLE   ${r.title.take(100)}")
                println("  CARD    ${r.blurb.take(230)}")
            }
        }
        return
    }

    if (mode == "urls") {
        cands.groupBy { it.sourceId }.forEach { (st, l) -> l.filter { it.raw.url.startsWith("http") }.take(2).forEach { println("$st ${it.raw.url} ${it.raw.price}") } }
        return
    }
    if (mode == "photos") {
        cands.groupBy { it.sourceId }.forEach { (st, l) -> println("  $st: ${l.count { it.raw.imageUrl != null }}/${l.size} with photo  e.g. ${l.firstOrNull { it.raw.imageUrl != null }?.raw?.imageUrl?.take(90)}") }
        return
    }
    if (mode == "drops") {
        // every parsed title the relevance filter rejects, so false negatives can be spotted by eye
        cands.filter { !Relevance.matches(it.raw.title, query, "") }.forEach { println("  DROP [${Relevance.why(it.raw.title, query, "")}] ${it.sourceId} ${money(it.raw.price)} | ${it.raw.title.take(110)}") }
        cands.filter { Relevance.matches(it.raw.title, query, "") }.forEach { println("  KEEP ${it.sourceId} ${money(it.raw.price)} | ${it.raw.title.take(110)}") }
        return
    }
    val res = Pipeline.evaluate(cands, PipelineInput(query = query))
    println("dropped: ${res.dropped}   market median(eff)=${money(res.marketMedian)}")
    val ev = res.evaluated.sortedByDescending { it.finalScore }
    println("--- per store (kept): " + ev.groupBy { it.cand.sourceId }.map { (s, l) -> "$s=${l.size} median ${money(DealScorer.median(l.map { it.raw.price }))}" }.joinToString(" | "))
    val top = if (mode == "top") 12 else 14
    println("--- TOP $top by final score (trust-adjusted); x = not notifiable")
    ev.take(top).forEach { e ->
        println("%3d (deal %3d trust %3d%s) %-8s $%7.2f +%-5s %-6s ref=%-7s peers=%-2d | %s".format(
            e.finalScore, e.deal.score, e.trust.score, if (e.notifiable) " " else "x", e.cand.sourceId, e.raw.price, e.raw.shipping?.let { "%.2f".format(it) } ?: "?",
            e.raw.condition, money(e.reference), e.peerCount, e.raw.title.take(64)))
        if (e.flags.isNotEmpty()) println("        ! " + e.flags.joinToString("; ").take(200))
    }
    val risky = ev.filter { it.trust.score < 60 }
    println("--- LOW TRUST (<60): ${risky.size}")
    risky.take(10).forEach { e ->
        println("%3d trust %3d %-8s $%7.2f ref=%-7s | %s".format(e.finalScore, e.trust.score, e.cand.sourceId, e.raw.price, money(e.reference), e.raw.title.take(64)))
        println("        ! " + e.flags.joinToString("; ").take(220))
    }
    if (mode == "raw") ev.forEach { e -> println("   ${e.cand.sourceId} ${money(e.raw.price)} | ${e.raw.title.take(80)}") }
}
