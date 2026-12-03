package com.dealhunter.app.engine

import kotlin.math.pow

/**
 * Personalized Discover (opt-in): a small "taste profile" worked out on the device from what the user does in the app
 * (searches, alerts, purchases, picks opened / saved / hidden...). Nothing is sent anywhere. Pure: no Android, so the lab tests it.
 *
 * The profile is a weighted bag of topics (words and word pairs from titles and searches), categories (the Discover interests)
 * and stores. Recent actions count more: an action loses half its weight every [HALF_LIFE_DAYS] days. Alerts, saved picks and
 * purchases are "standing" signals: they count in full for as long as they exist.
 */
object Taste {
    const val HALF_LIFE_DAYS = 30.0
    const val MAX_EVENTS = 600
    const val MAX_AGE_DAYS = 120

    /** What the user did, and how much it says about what they like. */
    enum class Kind(val weight: Double) {
        OPEN(1.0), DEAL_OPEN(1.0), REVIEW(1.5), SHARE(2.0), SEARCH(3.0), SAVE(3.0), VISIT(3.0), WATCH(4.0),
        ALERT(5.0), PURCHASE(4.0), SAVED(3.0),
        UNSAVE(-3.0), UNHIDE(3.0), DISMISS(-0.5), HIDE(-3.0),
    }

    data class Event(val ts: Long, val kind: Kind, val text: String, val interest: String? = null, val store: String? = null)

    // ---------------------------------------------------------------- words

    private val stop = (
        "the and for with without off sale deal deals price new set pack packs count free shipping men mens women womens kids adult adults " +
        "black white gray grey blue red green pink purple silver gold size sizes inch inches one two three piece pieces pcs code coupon " +
        "amazon walmart target ebay newegg bestbuy costco from more only clip prime member members refurb refurbished used open box edition " +
        "series model version plus pro max mini ultra your you our its this that these those all any each per get buy bundle select " +
        "various color colors styles style assorted large small medium extra premium original classic portable wireless smart digital " +
        "home use compatible includes including via save savings extra today limited time store online pickup order orders item items " +
        "up to of in on at by or an is it be as w x"
        ).split(' ').toSet()

    private val shortWords = setOf("tv", "pc", "4k", "8k", "vr", "ps5", "ps4", "ssd", "usb", "hp", "lg", "gpu", "cpu", "ram", "nas", "rtx")
    private val spec = Regex("""\d+(\.\d+)?(tb|gb|mb|in|hz|w|v|ah|mah|oz|qt|ft|mm|cm|k)?""")
    private val unit = Regex("""(\d)\s+(tb|gb|mah|hz|qt|oz)\b""")

    private fun singular(w: String) = if (w.length > 3 && w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us")) w.dropLast(1) else w

    /** The meaningful words of a title or search, in order (null marks a skipped word, so pairs never bridge it). */
    private fun words(text: String): List<String?> =
        text.lowercase().replace(unit, "$1$2").replace("'s", "").split(Regex("""[^a-z0-9.+]+""")).map { raw ->
            val w = raw.trim('.', '+')
            when {
                w.isEmpty() -> null
                w in shortWords -> w
                w.length < 3 || w in stop || singular(w) in stop -> null
                w.all { it.isDigit() || it == '.' } -> null
                else -> singular(w)
            }
        }

    /** Topics in a text: single words plus adjacent pairs ("espresso", "machine", "espresso machine"). */
    fun topics(text: String): Set<String> {
        val w = words(text)
        val out = LinkedHashSet<String>()
        w.filterNotNull().filter { !isSpec(it) }.forEach { out += it }
        for (i in 0 until w.size - 1) {
            val a = w[i] ?: continue; val b = w[i + 1] ?: continue
            if (a != b && !(isSpec(a) && isSpec(b))) out += "$a $b"
        }
        return out
    }

    /** Sizes and measures ("1tb", "65in"): only meaningful next to a word. */
    private fun isSpec(w: String) = w !in shortWords && spec.matches(w)

    /** The Discover interest a text is about, if any. */
    fun categoryOf(text: String): String? =
        Discover.interests.map { i -> i.id to i.keywords.count { Discover.has(text, it) } }.filter { it.second > 0 }.maxByOrNull { it.second }?.first

    // ---------------------------------------------------------------- profile

    data class Topic(val term: String, val weight: Double, val why: Kind, val from: String)

    data class Profile(
        val topics: Map<String, Topic> = emptyMap(),
        val categories: Map<String, Double> = emptyMap(),
        val stores: Map<String, Double> = emptyMap(),
        val signals: Int = 0,
    ) {
        val isEmpty get() = topics.values.none { it.weight > 0 } && categories.values.none { it > 0 }

        /** The topics shown in "What Discover has learned": strongest first, pairs preferred over the words inside them. */
        fun topTopics(n: Int = 12): List<Topic> {
            val sorted = topics.values.filter { it.weight >= 1.0 }.sortedWith(compareByDescending<Topic> { it.weight * (if (' ' in it.term) 1.15 else 1.0) }.thenBy { it.term })
            val picked = ArrayList<Topic>()
            for (t in sorted) {
                if (picked.any { p -> p.term.split(' ').containsAll(t.term.split(' ')) || t.term.split(' ').containsAll(p.term.split(' ')) }) continue
                picked += t
                if (picked.size == n) break
            }
            return picked
        }

        fun topCategories(n: Int = 3): List<String> = categories.entries.filter { it.value >= 2.0 }.sortedByDescending { it.value }.take(n).map { it.key }
    }

    private fun decay(kind: Kind, ageDays: Double) =
        if (kind == Kind.ALERT || kind == Kind.PURCHASE || kind == Kind.SAVED) 1.0 else 0.5.pow(ageDays / HALF_LIFE_DAYS)

    /** [muted] = topics the user removed from "What Discover has learned". */
    fun build(events: List<Event>, now: Long, muted: Set<String> = emptySet()): Profile {
        class Acc { var w = 0.0; var best = 0.0; var why = Kind.OPEN; var from = "" }
        val terms = HashMap<String, Acc>()
        val cats = HashMap<String, Double>()
        val stores = HashMap<String, Double>()
        val seen = HashSet<String>()
        var signals = 0
        for (e in events.sortedByDescending { it.ts }) {
            val age = (now - e.ts).coerceAtLeast(0) / 86_400_000.0
            if (age > MAX_AGE_DAYS && e.kind != Kind.ALERT && e.kind != Kind.PURCHASE && e.kind != Kind.SAVED) continue
            // opening the same thing again and again is one signal a day, not twenty
            if (!seen.add("${e.kind}|${e.text.lowercase()}|${age.toInt()}")) continue
            signals++
            val w = e.kind.weight * decay(e.kind, age)
            val t = topics(e.text)
            // a long product title spreads its weight over its words; a short search keeps all of it
            val share = (4.0 / t.size.coerceAtLeast(4)).pow(0.5)
            for (term in t) {
                if (term in muted) continue
                val a = terms.getOrPut(term) { Acc() }
                a.w += w * share
                if (w > a.best) { a.best = w; a.why = e.kind; a.from = e.text }
            }
            (e.interest?.takeIf { Discover.interest(it) != null } ?: categoryOf(e.text))?.let { cats[it] = (cats[it] ?: 0.0) + w }
            e.store?.lowercase()?.takeIf { it.isNotBlank() }?.let { stores[it] = (stores[it] ?: 0.0) + w }
        }
        return Profile(terms.mapValues { (k, a) -> Topic(k, a.w, a.why, a.from) }, cats, stores, signals)
    }

    // ---------------------------------------------------------------- matching

    /** [score] 0..1 = how much this looks like the user; [dislike] 0..1 = how much it looks like what they hide. */
    data class Match(val score: Double, val dislike: Double, val topic: Topic?, val category: String?, val reason: String?) {
        val isMatch get() = score >= MATCH && score > dislike
    }

    const val MATCH = 0.3
    private val withPart = Regex("""\s(?:w/|with|includes|including|\+)\s""", RegexOption.IGNORE_CASE)

    /**
     * How rare each topic is among the current posts: a word that is in a fifth of all deals says little about any one of them.
     */
    fun rarity(titles: List<String>): (String) -> Double {
        val df = HashMap<String, Int>()
        titles.forEach { t -> topics(t).forEach { df[it] = (df[it] ?: 0) + 1 } }
        val n = titles.size.coerceAtLeast(1)
        return { term ->
            val f = (df[term] ?: 0).toDouble() / n
            if (n < 20 || f <= 0.03) 1.0 else (1.0 - (f - 0.03) / 0.17 * 0.8).coerceIn(0.2, 1.0)
        }
    }

    fun match(p: Profile, title: String, store: String?, interest: String?, rare: (String) -> Double = { 1.0 }): Match {
        val t = topics(title)
        val hits = t.mapNotNull { p.topics[it] }
        // "Desktop PC w/ Keyboard" is a PC: words that only describe what comes with it count for much less
        val head = topics(title.split(withPart)[0])
        // each hit saturates (w / (w + 3)), so one heavily repeated word cannot outweigh two different ones
        val liked = hits.filter { it.weight > 0 }.map { h ->
            val strength = h.weight / (h.weight + 3.0)
            h to strength * rare(h.term) * (if (' ' in h.term) 1.0 else 0.7) * (if (h.term in head) 1.0 else 0.2)
        }.sortedByDescending { it.second }
        var miss = 1.0
        liked.take(3).forEachIndexed { i, (_, c) -> miss *= 1.0 - c * (if (i == 0) 1.0 else 0.5) }
        val fromTopics = 1.0 - miss
        val cat = interest?.takeIf { Discover.interest(it) != null } ?: categoryOf(title)
        val maxCat = p.categories.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val catWeight = cat?.let { p.categories[it] } ?: 0.0
        // a category counts by its share of the user's attention, and only fully once there is real evidence for it
        val fromCat = if (catWeight > 0) 0.45 * (catWeight / maxCat) * (catWeight / (catWeight + 3.0)) else 0.0
        val fromStore = store?.lowercase()?.let { p.stores[it] }?.takeIf { it > 0 }?.let { 0.05 * it / (it + 5.0) } ?: 0.0
        val score = (1.0 - (1.0 - fromTopics) * (1.0 - fromCat) + fromStore).coerceIn(0.0, 1.0)

        var neg = hits.filter { it.weight < 0 }.sumOf { -it.weight * (if (' ' in it.term) 1.0 else 0.6) * rare(it.term) }
        if (catWeight < 0) neg += -catWeight * 0.4
        val dislike = neg / (neg + 4.0)

        val best = liked.firstOrNull()?.first
        val reason = when {
            score < MATCH -> null
            best != null && fromTopics >= fromCat -> reasonFor(best)
            cat != null -> "More in ${Discover.interest(cat)?.label?.lowercase() ?: cat}"
            else -> null
        }
        return Match(score, dislike, best, cat, reason)
    }

    private fun short(s: String) = s.trim().let { if (it.length <= 32) it else it.take(30).trimEnd() + "..." }

    private fun reasonFor(t: Topic): String = when (t.why) {
        Kind.SEARCH -> "Because you searched for \"${short(t.from)}\""
        Kind.ALERT, Kind.WATCH -> "Because you're watching \"${short(t.from)}\""
        Kind.PURCHASE -> "Goes with something you bought (${t.term})"
        Kind.SAVE, Kind.SAVED, Kind.UNHIDE -> "Like deals you've saved (${t.term})"
        Kind.REVIEW -> "Because you checked reviews for ${t.term}"
        else -> "Like deals you've opened (${t.term})"
    }

    // ---------------------------------------------------------------- storage format (one event per line)

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    fun encode(e: Event): String = listOf(e.ts.toString(), e.kind.name, clean(e.text).take(160), e.interest.orEmpty(), clean(e.store.orEmpty())).joinToString("\t")

    fun decode(line: String): Event? {
        val f = line.split('\t')
        if (f.size < 5) return null
        val ts = f[0].toLongOrNull() ?: return null
        val kind = Kind.entries.firstOrNull { it.name == f[1] } ?: return null
        return Event(ts, kind, f[2], f[3].ifBlank { null }, f[4].ifBlank { null })
    }

    /** Drops what is too old or beyond the cap (newest kept). */
    fun trim(events: List<Event>, now: Long): List<Event> =
        events.filter { now - it.ts <= MAX_AGE_DAYS * 86_400_000L }.sortedBy { it.ts }.takeLast(MAX_EVENTS)
}
