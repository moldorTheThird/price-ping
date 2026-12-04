package com.dealhunter.app.engine

import com.dealhunter.app.net.DealFeeds
import kotlin.math.roundToInt

/**
 * Discover: the best deals across the public deal feeds, picked for what the user is into (interests, hobbies, keywords) and
 * how they like to shop (big discounts, cheap finds, popular picks...). Pure: no Android, so the desktop lab tests it.
 *
 * Score (0-100) = 45% how well it matches the user + 40% how good the deal is (discount the post states, community thumbs-up,
 * editor picks) + 15% how fresh it is, then nudged by what the user opened / saved / hid before (affinity) and their deal styles.
 */
object Discover {
    /** [feedCat]: the DealNews category feed worth reading for this interest (see [DealFeeds.byCategory]). */
    data class Interest(val id: String, val label: String, val emoji: String, val feedCat: String?, val keywords: List<String>, val categories: List<String> = emptyList())

    val interests = listOf(
        Interest("tech", "Computers & laptops", "💻", "computers", listOf("laptop", "notebook pc", "chromebook", "macbook", "desktop pc", "gaming pc", "monitor", "ssd", "nvme", "hard drive", "ram", "ddr4", "ddr5", "graphics card", "gpu", "rtx", "radeon", "ryzen", "intel core", "mechanical keyboard", "keyboard", "mouse", "router", "mesh wi-fi", "wifi 7", "nas", "usb-c hub", "docking station", "external drive", "flash drive", "microsd", "webcam"), listOf("computers", "laptops", "monitors", "storage", "networking", "computer")),
        Interest("gaming", "Video games", "🎮", "gaming", listOf("ps5", "ps4", "playstation", "xbox", "nintendo", "switch 2", "steam deck", "video game", "gaming", "controller", "game pass", "dualsense", "meta quest", "vr headset"), listOf("video games", "gaming")),
        Interest("phones", "Phones & tablets", "📱", "electronics", listOf("iphone", "galaxy", "pixel", "smartphone", "unlocked phone", "ipad", "tablet", "kindle", "fire hd", "airtag", "phone case", "charger", "power bank", "magsafe", "smartwatch", "apple watch", "galaxy watch"), listOf("cell phones", "tablets", "wearables")),
        Interest("audio", "Headphones & audio", "🎧", "electronics", listOf("headphones", "headphone", "earbuds", "airpods", "speaker", "soundbar", "turntable", "receiver", "subwoofer", "bose", "jbl", "sonos", "beats", "sennheiser"), listOf("headphones", "audio", "speakers")),
        Interest("tv", "TVs & home theater", "📺", "electronics", listOf("tv", "oled", "qled", "television", "projector", "streaming stick", "roku", "fire tv", "chromecast", "apple tv", "soundbar"), listOf("tvs", "home theater")),
        Interest("smarthome", "Smart home", "🏠", "electronics", listOf("smart plug", "smart bulb", "alexa", "echo dot", "echo show", "google nest", "nest", "ring doorbell", "ring camera", "video doorbell", "security camera", "wyze", "eufy", "arlo", "thermostat", "robot vacuum", "roomba", "smart lock"), listOf("smart home")),
        Interest("kitchen", "Kitchen & cooking", "🍳", "home", listOf("air fryer", "instant pot", "pressure cooker", "blender", "ninja", "kitchenaid", "cookware", "skillet", "cast iron", "knife set", "chef's knife", "coffee maker", "espresso", "keurig", "nespresso", "toaster", "stand mixer", "dutch oven", "microwave", "food processor", "rice cooker", "sous vide"), listOf("kitchen", "small appliances", "cookware")),
        Interest("home", "Home & furniture", "🛋", "home", listOf("mattress", "bedding", "sheet set", "pillow", "towel", "furniture", "desk", "office chair", "sofa", "rug", "lamp", "vacuum", "dyson", "shark", "air purifier", "humidifier", "storage bins", "organizer", "curtains"), listOf("home", "furniture", "bedding", "vacuums")),
        Interest("tools", "Tools & DIY", "🛠", "home", listOf("drill", "impact driver", "dewalt", "milwaukee", "ryobi", "makita", "craftsman", "tool set", "socket set", "wrench", "circular saw", "miter saw", "sander", "toolbox", "ladder", "multimeter", "pressure washer", "workbench", "woodworking"), listOf("tools", "power tools", "hand tools", "home improvement")),
        Interest("outdoors", "Outdoors & camping", "🏕", null, listOf("tent", "sleeping bag", "camping", "hiking", "backpack", "cooler", "yeti", "kayak", "fishing", "grill", "smoker", "traeger", "flashlight", "headlamp", "bike", "bicycle", "e-bike", "patio", "lawn mower", "leaf blower", "garden hose", "generator"), listOf("outdoors", "camping", "patio", "lawn & garden", "sports & outdoors")),
        Interest("fitness", "Fitness & sports", "🏋", null, listOf("dumbbell", "treadmill", "exercise bike", "rowing machine", "yoga", "fitness", "kettlebell", "resistance band", "running shoes", "protein", "whey", "peloton", "fitbit", "garmin", "golf"), listOf("fitness", "exercise", "sports")),
        Interest("fashion", "Clothing & shoes", "👟", null, listOf("shoes", "sneakers", "boots", "jacket", "hoodie", "jeans", "shirt", "t-shirt", "dress", "socks", "coat", "nike", "adidas", "under armour", "levi's", "columbia", "north face", "apparel", "sweater", "fleece"), listOf("clothing", "shoes", "men's", "women's", "apparel")),
        Interest("toys", "Toys & LEGO", "🧸", "gaming", listOf("lego", "toy", "toys", "board game", "puzzle", "nerf", "barbie", "hot wheels", "plush", "playset", "kids"), listOf("toys", "lego")),
        Interest("photo", "Cameras & drones", "📷", "electronics", listOf("camera", "mirrorless", "dslr", "lens", "gopro", "dji", "drone", "tripod", "sd card", "canon", "nikon", "fujifilm", "instax"), listOf("cameras", "photography", "drones")),
        Interest("office", "Office & school", "🖊", "office", listOf("office chair", "standing desk", "printer", "ink", "toner", "pens", "calculator", "label maker", "shredder", "notebooks", "school supplies"), listOf("office", "school supplies")),
        Interest("auto", "Car & auto", "🚗", null, listOf("car", "tire", "tires", "dash cam", "jump starter", "motor oil", "wiper", "obd2", "car seat", "tire inflator", "car charger"), listOf("automotive", "auto")),
        Interest("pets", "Pets", "🐾", null, listOf("dog", "cat", "pet", "litter", "dog food", "cat food", "aquarium", "leash", "chew"), listOf("pets", "pet supplies")),
        Interest("beauty", "Beauty & personal care", "💄", null, listOf("skincare", "skin care", "shaver", "razor", "trimmer", "toothbrush", "sonicare", "oral-b", "hair dryer", "makeup", "perfume", "fragrance", "cologne", "moisturizer", "serum", "shampoo"), listOf("beauty", "skin care", "personal care", "health & beauty")),
        Interest("media", "Books, movies & music", "📚", null, listOf("book", "books", "ebook", "audiobook", "blu-ray", "4k uhd", "vinyl", "movie", "comic", "manga"), listOf("books", "movies", "music")),
        Interest("grocery", "Groceries & household", "🛒", null, listOf("paper towels", "toilet paper", "detergent", "tide", "laundry", "snacks", "coffee", "k-cup", "trash bags", "dish soap", "cleaning", "batteries"), listOf("grocery", "household", "food")),
    )
    fun interest(id: String?): Interest? = interests.firstOrNull { it.id == id }

    /** How the user likes to shop. */
    enum class Style(val label: String, val hint: String) {
        BIG_OFF("Big discounts", "30% off or more"),
        CHEAP("Cheap finds", "under \$25"),
        POPULAR("Crowd favourites", "lots of thumbs-up / editor picks"),
        BIG_TICKET("Big-ticket savings", "\$100+ off"),
    }

    data class Prefs(
        val interests: Set<String> = emptySet(),
        /** Hobbies or exact things the user is looking for ("woodworking", "espresso machine"): matched as whole phrases. */
        val keywords: List<String> = emptyList(),
        val avoid: List<String> = emptyList(),
        val maxPrice: Double? = null,
        val styles: Set<Style> = emptySet(),
        val allowRefurb: Boolean = true,
        /** Show strong deals outside the user's interests too (as "Trending"). */
        val showPopular: Boolean = true,
        /** What the user did with past picks, per interest id (or "custom"): opened/saved count up, hidden counts down. */
        val affinity: Map<String, Int> = emptyMap(),
        /** Personalized Discover (opt-in): what the user's activity says they like; null when the setting is off. */
        val taste: Taste.Profile? = null,
    ) {
        val isEmpty get() = interests.isEmpty() && keywords.isEmpty()
    }

    data class Pick(
        val key: String, val post: DealFeeds.Post, val score: Int,
        /** Interest id matched, "custom" for the user's own keywords, null for a trending deal outside their interests. */
        val interest: String?,
        val reasons: List<String>,
        val discountPct: Int?,
    )

    /** Free-text list typed by the user ("coffee, woodworking; kayak") -> clean phrases. */
    fun splitWords(s: String): List<String> =
        s.split(',', ';', '\n').map { it.trim().lowercase().replace(Regex("""\s+"""), " ") }.filter { it.length >= 2 }.distinct().take(30)

    private val cache = HashMap<String, Regex>()
    private fun phrase(p: String): Regex = synchronized(cache) {
        cache.getOrPut(p) { Regex("""(?<![\p{L}\d])${Regex.escape(p)}(?:s|es)?(?![\p{L}\d])""", RegexOption.IGNORE_CASE) }
    }
    fun has(text: String, p: String) = phrase(p).containsMatchIn(text)

    /** A stable key for the same deal posted on several feeds: the store + the first words of its title + the price. */
    fun keyOf(p: DealFeeds.Post): String {
        val words = p.listing.title.lowercase().replace(Regex("""[^a-z0-9 ]"""), " ").split(' ').filter { it.length > 1 }.take(7).joinToString(" ")
        return "${p.listing.seller?.lowercase()?.take(20) ?: ""}|$words|${p.listing.price.roundToInt()}"
    }

    const val MAX_AGE_DAYS = 7

    fun rank(
        posts: List<DealFeeds.Post>, prefs: Prefs, hidden: Set<String> = emptySet(), now: Long = System.currentTimeMillis(),
        /** Picks the user hid, as deals: another site's wording of one of them stays hidden too. */
        hiddenDeals: List<DealMatch.Ref> = emptyList(),
    ): List<Pick> {
        val avoid = prefs.avoid
        val hiddenIndex = DealMatch.Index<Boolean>().also { ix -> hiddenDeals.forEach { ix.add(it, true) } }
        val chosen = interests.filter { it.id in prefs.interests }
        val out = LinkedHashMap<String, Pick>()
        val taste = prefs.taste?.takeIf { !it.isEmpty }
        val rare = taste?.let { Taste.rarity(posts.map { p -> p.listing.title }) }
        val topicOf = HashMap<String, String>()          // pick key -> the topic it matched, to keep the list varied
        for (post in posts) {
            val l = post.listing
            val key = keyOf(post)
            if (key in hidden || l.url in hidden) continue
            if (hiddenDeals.isNotEmpty() && hiddenIndex.find(DealMatch.Ref(l.title, l.seller, l.price)) != null) continue
            val text = l.title + " " + post.rawTitle
            val catText = post.category.orEmpty()
            // hard filters: words the user never wants, their price cap, refurbished/used if they said no
            if (avoid.any { has(text, it) }) continue
            if (prefs.maxPrice != null && l.price > prefs.maxPrice) continue
            if (!prefs.allowRefurb && (l.condition == "REFURB" || l.condition == "USED")) continue
            val posted = post.postedAt ?: now
            val ageH = (now - posted).coerceAtLeast(0) / 3_600_000.0
            if (ageH > MAX_AGE_DAYS * 24) continue

            // 1) match with the user
            var rel = 0.0; var interest: String? = null
            val reasons = mutableListOf<String>()
            val customHit = prefs.keywords.filter { has(text, it) }
            if (customHit.isNotEmpty()) {
                rel = 1.0; interest = "custom"; reasons += "Matches \"${customHit.first()}\""
            } else {
                var best = 0.0
                for (i in chosen) {
                    val hits = i.keywords.count { has(text, it) }
                    val catHit = catText.isNotBlank() && i.categories.any { catText.contains(it, true) }
                    if (hits == 0 && !catHit) continue
                    val r = (if (hits > 0) 0.8 else 0.65) + 0.05 * (hits - 1).coerceIn(0, 3) + (if (catHit && hits > 0) 0.1 else 0.0)
                    if (r > best) { best = r; interest = i.id }
                }
                rel = best.coerceAtMost(1.0)
                interest?.let { id -> interest(id)?.let { reasons += "${it.emoji} ${it.label}" } }
            }
            // 2) how good the deal is
            val was = post.wasPrice
            val disc = was?.let { (it - l.price) / it }?.takeIf { it > 0 }
            val pop = when {
                post.thumbs != null -> (post.thumbs / 120.0).coerceIn(0.0, 1.0)
                else -> 0.0
            }.let { if (post.staffPick) maxOf(it, 0.7) else it }
            val quality = if (disc != null) 0.65 * (disc / 0.5).coerceIn(0.0, 1.0) + 0.35 * pop else 0.2 + 0.6 * pop
            disc?.let { reasons += "${(it * 100).roundToInt()}% off (was ${"$%,.2f".format(was)})" }
            post.thumbs?.takeIf { it >= 20 }?.let { reasons += "+$it thumbs-up on ${post.feed.name}" }
            if (post.staffPick) reasons += "Editors' pick on ${post.feed.name}"
            // 3) how fresh
            val fresh = if (ageH <= 6) 1.0 else (1.0 - (ageH - 6) / (MAX_AGE_DAYS * 24 - 6) * 0.7).coerceIn(0.3, 1.0)

            // what the user's own activity says (personalized Discover)
            val m = if (taste != null) Taste.match(taste, l.title, l.seller, interest, rare!!) else null
            if (m != null && m.isMatch) {
                rel = maxOf(rel, 0.6 + 0.4 * m.score)
                if (interest == null) interest = m.category ?: "you"
                m.reason?.let { reasons.add(0, it) }
            }
            // "known" = there is something to go on: chosen interests / keywords, or learned activity
            val known = !prefs.isEmpty || taste != null
            if (rel == 0.0) {
                // outside the user's interests: only a genuinely strong deal makes it, as "Trending"
                // (with learned activity only, nothing is dropped: the rest of the feed just ranks below the matches)
                if (!prefs.isEmpty && (!prefs.showPopular || quality < 0.55)) continue
                rel = if (taste != null) 0.1 else if (known) 0.2 else 0.5
                if (known && quality >= 0.55) reasons.add(0, "Trending deal")
            }
            // with learned activity, being relevant counts for more than being a big discount
            var s = if (taste != null) 0.52 * rel + 0.34 * quality + 0.14 * fresh else 0.45 * rel + 0.40 * quality + 0.15 * fresh
            if (m != null) { s *= 1 - 0.55 * m.dislike; m.topic?.takeIf { m.isMatch }?.let { topicOf[key] = it.term.substringBefore(' ') } }
            // learned taste: each net open/save adds 4%, each net hide takes 4% (capped at +-20%)
            val aff = (prefs.affinity[interest ?: "trending"] ?: 0).coerceIn(-5, 5)
            s *= 1 + 0.04 * aff
            for (st in prefs.styles) s += when (st) {
                Style.BIG_OFF -> if ((disc ?: 0.0) >= 0.30) 0.08 else 0.0
                Style.CHEAP -> if (l.price <= 25) 0.08 else 0.0
                Style.POPULAR -> if (pop >= 0.5) 0.08 else 0.0
                Style.BIG_TICKET -> if (was != null && was - l.price >= 100) 0.08 else 0.0
            }
            if ("needs-membership" in l.badges) { s -= 0.05; reasons += "Needs a store membership" }
            if ("needs-coupon" in l.badges) reasons += "Needs a coupon / promo code"
            if ("needs-prime" in l.badges) reasons += "Prime price"
            if (l.priceMax != null) s -= 0.05
            // whatever the match and the freshness, the score never claims more than the price shows
            val ceiling = DealValue.ceiling(l.price, was, post.thumbs, post.staffPick, post.rawTitle + " " + post.summary, l.priceMax != null)
            val score = DealValue.hold((s * 100).roundToInt().coerceIn(0, 100), ceiling)
            if (ceiling <= DealValue.NO_SAVING) reasons += "No saving shown - check what it usually costs"
            val pick = Pick(key, post, score, interest, reasons, disc?.let { (it * 100).roundToInt() })
            val prev = out[key]
            // the same deal on two feeds: keep the higher-scoring copy (more details: thumbs-up, editor's pick, "was" price)
            if (prev == null || pick.score > prev.score) out[key] = pick
        }
        val order = compareByDescending<Pick> { it.score }.thenByDescending { it.post.postedAt ?: 0L }
        val unique = merged(out.values.sortedWith(order))
        val all = if (taste != null) varied(unique.sortedWith(order), topicOf) else unique
        if (prefs.isEmpty) return all.sortedWith(order)
        // trending deals season the list, they don't take it over: about a third as many as the user's own matches (4..12)
        val (mine, trending) = all.partition { it.interest != null }
        return (mine + trending.sortedWith(order).take((mine.size / 3).coerceIn(4, 12))).sortedWith(order)
    }

    /**
     * The same deal worded differently by two sites: keep the better-scored copy, say where else it is posted, and keep any promo code
     * only the other one mentions. [sorted]: best first.
     */
    private fun merged(sorted: List<Pick>): List<Pick> {
        val index = DealMatch.Index<Int>()
        val keep = ArrayList<Pick>(sorted.size)
        for (p in sorted) {
            val ref = DealMatch.Ref(p.post.listing.title, p.post.listing.seller, p.post.listing.price)
            val at = index.find(ref)
            if (at == null) { index.add(ref, keep.size); keep += p; continue }
            val kept = keep[at]
            // one site posting two near-identical deals means two deals (two colours, say); exact repeats were dropped by key already
            if (p.post.feed.name == kept.post.feed.name) { keep += p; continue }
            val also = "Also posted on ${p.post.feed.name}"
            val codes = (kept.post.coupons + p.post.coupons).distinct().take(3)
            keep[at] = kept.copy(
                post = if (codes == kept.post.coupons) kept.post else kept.post.copy(coupons = codes),
                reasons = if (also in kept.reasons) kept.reasons else kept.reasons + also,
            )
        }
        return keep
    }

    /** Five SSDs in a row is not a personal feed: each further pick on the same topic ranks a little lower. */
    private fun varied(sorted: List<Pick>, topicOf: Map<String, String>): List<Pick> {
        val used = HashMap<String, Int>()
        return sorted.map { p ->
            val t = topicOf[p.key] ?: return@map p
            val n = used[t] ?: 0
            used[t] = n + 1
            if (n < 2) p else p.copy(score = (p.score - 4 * (n - 1).coerceAtMost(5)).coerceAtLeast(0))
        }
    }

    /** A short search for "Watch price" made from a deal title: no bracketed notes, sizes/colours kept, at most 7 words. */
    fun watchQuery(title: String): String {
        val t = title.replace(Regex("""\([^)]*\)|\[[^\]]*]"""), " ")
            .replace(Regex("""\s(?:w/|via|\+)\s.*$""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""[^\p{L}\d.'"\- ]"""), " ").replace(Regex("""\s+"""), " ").trim()
        return t.split(' ').take(7).joinToString(" ").ifBlank { title.take(40) }
    }

    /** Feeds to read for these interests: the general ones plus each matching category feed (no duplicates). */
    fun feedsFor(prefs: Prefs): List<DealFeeds.Feed> {
        val ids = prefs.interests + prefs.taste?.topCategories().orEmpty()     // learned categories bring their own feed too
        return DealFeeds.general + interests.filter { it.id in ids }.mapNotNull { it.feedCat }.distinct().mapNotNull { DealFeeds.byCategory[it] }
    }
}
