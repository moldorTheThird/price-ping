package com.dealhunter.app.engine

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Reads ONE review's wording for signs it was written by a bot, a template or someone who never used the product.
 *
 * 2.1.0: the 2.0.0 model (fitted on GPT-2 era text) flagged under 1% of reviews written by today's models, and ranked them as MORE
 * genuine than real reviews (AUC 0.26-0.34). It is refitted by the desktop lab (`reviewtrain`) on both older and current corpora:
 * Salminen et al. 2022 (GPT-2), Flowerly 2026 (DeepSeek-v4-pro, GLM-5.2: fakes length- and rating-matched to real reviews),
 * Netze et al. 2026 (GPT-4 / WizardLM in 8 prompting strategies, and paid human fakes), Ott et al. 2011 (paid human fakes).
 * What it uses: 27 structural cues (below) plus a word / two-word lexicon (see [TextModel], generated). Honest limit: people tell
 * modern fake reviews from real ones about as often as a coin flip, so one review's wording is weak evidence - the store-level checks
 * (copies, bursts, rewards, star spread...) matter more, and [ReviewAnalysis] only counts the wording when many reviews show it.
 */
object TextCues {
    val NAMES = listOf("length", "one-liner", "specifics", "time used", "generic praise", "first person", "exclamations", "capitals",
        "criticism", "repetition", "stars vs words", "sales voice", "sentence length", "comparison", "people & context", "word length", "commas", "AI phrasing",
        "lowercase start", "no end punctuation", "sentence capitals", "contractions", "word variety", "questions", "ellipsis", "brackets", "em dash")
    const val N = 27
    /** Cues whose weight is set by hand (not fitted): the list of AI stock phrases, and the em dash (phones turn "--" into one, so it is weak). */
    val FIXED: Map<Int, Double> = mapOf(17 to 2.5, 26 to 0.5)

    private val wordRx = Regex("[a-z0-9]+(?:'[a-z]+)?")
    private val units = setOf("gb", "tb", "mb", "inch", "inches", "lb", "lbs", "oz", "mph", "watt", "watts", "hours", "hour", "hrs", "minutes", "mins",
        "days", "weeks", "months", "years", "mm", "cm", "ft", "feet", "volt", "volts", "amp", "amps", "mah", "fps", "hz", "rpm", "degrees", "pounds", "ounces", "gallons", "liters", "quarts", "cups", "miles")
    private val usageRx = Regex("""\b(?:after|for|over|about|nearly|almost|within)\s+(?:a|an|one|two|three|four|five|six|several|a few|a couple of|\d+)\s+(?:day|week|month|year|hour)s?\b|\b(?:been|have been|i've been|we've been)\s+using\b|\bevery ?day\b|\bdaily\b|\bso far\b|\bupdate\b|\bedit:|\bsince (?:i|we)\b|\b(?:returned|replaced|exchanged|warranty|install(?:ed|ing)?|set ?up|plugged|charged|washed|assembled)\b""")
    private val generic = setOf("great", "love", "loved", "loves", "amazing", "awesome", "perfect", "perfectly", "excellent", "best", "good", "nice", "fantastic",
        "wonderful", "recommend", "recommended", "highly", "happy", "satisfied", "incredible", "outstanding", "superb", "quality", "product", "item", "must", "beautiful", "super")
    private val first = setOf("i", "me", "my", "mine", "myself", "i'm", "i've", "i'd", "i'll")
    private val you = setOf("you", "your", "you'll", "you're", "yours", "you've")
    private val compareRx = Regex("""\b(?:than|compared|comparison|previous|my old|the old|other brands?|last one|older one|replaced my|upgrade from|vs\.?)\b""")
    private val contextRx = Regex("""\b(?:my (?:husband|wife|son|daughter|kids?|family|mom|dad|mother|father|friend|boss|grandson|granddaughter|partner|girlfriend|boyfriend|dog|cat)|we|our|us|for work|for school|at work|in my (?:car|kitchen|office|garage|room|house))\b""")
    private val contrastRx = Regex("""\b(?:but|however|although|though|except|unfortunately|downside|downsides|cons|complaint|issue|issues|problem|problems|wish|only thing|minor|drawback)\b""")
    private val pos = setOf("great", "love", "loved", "amazing", "awesome", "perfect", "excellent", "best", "good", "nice", "fantastic", "wonderful", "recommend", "happy",
        "works", "worked", "fast", "easy", "sturdy", "comfortable", "beautiful", "pleased", "reliable", "solid", "impressed", "worth")
    private val neg = setOf("broke", "broken", "junk", "garbage", "terrible", "awful", "worst", "useless", "returned", "return", "refund", "defective", "stopped",
        "failed", "fail", "fails", "died", "dead", "waste", "cheap", "poor", "disappointed", "disappointing", "horrible", "doesn't", "didn't", "not", "never", "flimsy", "scam", "fake")
    /** Stock phrases of large language models writing reviews ("As an AI...", "game-changer", "Whether you're...", "delve", "testament"). Weighted by hand. */
    private val aiRx = Regex("""\bas an ai\b|\blanguage model\b|\bgame[- ]?chang(?:er|ing)\b|\bexceeded (?:all )?my expectations\b|\bi must say\b|\bwhether you(?:'re| are)\b|\bin conclusion\b|\boverall,? i (?:highly )?recommend\b|\btake (?:your|my) .{1,20} to the next level\b|\belevate (?:your|my)\b|\bseamless(?:ly)?\b|\bhassle[- ]free\b|\bi couldn't be happier\b|\ba must[- ]have for\b|\bdon't hesitate\b|\bhighly recommend this product to anyone\b|\bboasts?\b|\bsleek design\b|\bdelve[sd]?\b|\btestament to\b|\btapestry\b|\bbang for (?:your|the|my) buck\b|\bworth every penny\b|\blook no further\b|\bstands? out\b|\bbreath of fresh air\b|\bplethora\b|\btop-notch\b|\bi was (?:initially )?skeptical\b|\bi recently (?:purchased|bought|got)\b|\bminor (?:gripe|nitpick|quibble)\b|\bcrisp and clear\b|\bintuitive\b|\brobust\b""")

    /** Phones and word processors write curly quotes and dashes; the corpora were normalised differently, so cues must not depend on them. */
    fun normalize(s: String): String = s.replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"')
        .replace('–', '-').replace('—', '-').replace("…", "...").replace(' ', ' ')

    fun words(text: String): List<String> = wordRx.findAll(normalize(text).lowercase()).map { it.value }.toList()

    /** The single words and two-word phrases the lexicon looks up ("great", "great_product"). */
    fun grams(w: List<String>): Set<String> {
        val out = HashSet<String>(w.size * 2)
        for (i in w.indices) { out += w[i]; if (i + 1 < w.size) out += w[i] + "_" + w[i + 1] }
        return out
    }

    /** The cue values (roughly 0..1). Order = [NAMES]. */
    fun features(text: String, rating: Int?): DoubleArray {
        val norm = normalize(text)
        val t = norm.lowercase()
        val w = wordRx.findAll(t).map { it.value }.toList()
        val n = max(1, w.size)
        val parts = Regex("(?<=[.!?])\\s+").split(norm.trim()).filter { it.isNotBlank() }
        val sentences = max(1, Regex("[.!?]+(?:\\s|$)").findAll(norm).count())
        val specifics = w.count { tok -> tok.any(Char::isDigit) || tok in units }
        val contentWords = w.filter { it.length > 3 }
        val repeat = if (contentWords.size >= 12) 1.0 - contentWords.toSet().size.toDouble() / contentWords.size else 0.0
        val p = w.count { it in pos }; val ng = w.count { it in neg }
        val mismatch = when {
            rating == null -> 0.0
            rating >= 4 && ng >= p + 2 -> 1.0
            rating <= 2 && p >= ng + 2 && !contrastRx.containsMatchIn(t) -> 1.0
            else -> 0.0
        }
        val letters = Regex("\\b[A-Z]{3,}\\b").findAll(norm).count { it.value !in setOf("USB", "SSD", "HDD", "LED", "USA", "TV", "HDMI", "NVME", "SATA", "RAM", "CPU", "GPU", "PC", "MAC", "OLED", "LCD", "AMD", "DIY") }
        val firstLetter = norm.firstOrNull { it.isLetter() }
        val starts = parts.mapNotNull { s -> s.firstOrNull { it.isLetter() } }
        return doubleArrayOf(
            ln(1.0 + w.size) / 5.0,
            if (w.size < 12) 1.0 else 0.0,
            min(1.0, specifics / (w.size / 25.0 + 1.0)),
            min(1.0, usageRx.findAll(t).count() / 2.0),
            min(1.0, w.count { it in generic } * 3.0 / n),
            min(1.0, w.count { it in first } * 5.0 / n),
            min(1.0, norm.count { it == '!' }.toDouble() / sentences),
            min(1.0, letters * 10.0 / n),
            if (contrastRx.containsMatchIn(t)) 1.0 else 0.0,
            min(1.0, repeat * 2.0),
            mismatch,
            min(1.0, w.count { it in you } * 10.0 / n),
            min(1.5, w.size.toDouble() / sentences / 20.0),
            if (compareRx.containsMatchIn(t)) 1.0 else 0.0,
            if (contextRx.containsMatchIn(t)) 1.0 else 0.0,
            min(1.5, w.sumOf { it.length }.toDouble() / n / 6.0),
            min(1.0, norm.count { it == ',' }.toDouble() / sentences / 2.0),
            min(1.0, aiRx.findAll(t).count() / 2.0),
            if (firstLetter != null && firstLetter.isLowerCase()) 1.0 else 0.0,
            norm.trimEnd().lastOrNull()?.let { if (it in ".!?\")'") 0.0 else 1.0 } ?: 0.0,
            if (starts.isEmpty()) 1.0 else starts.count { it.isUpperCase() }.toDouble() / starts.size,
            min(1.0, w.count { '\'' in it } * 12.0 / n),
            if (w.size >= 8) w.toSet().size.toDouble() / w.size else 1.0,
            min(1.0, norm.count { it == '?' }.toDouble() / sentences),
            min(1.0, Regex("\\.\\.+").findAll(norm).count() / 2.0),
            min(1.0, norm.count { it == '(' } / 2.0),
            min(1.0, text.count { it == '—' } / 2.0),
        )
    }

    /** What the hand-weighted cues contribute. */
    fun fixedPart(f: DoubleArray): Double { var z = 0.0; for ((i, wt) in FIXED) z += wt * f[i]; return z }

    /** The fitted lexicon's contribution: the sum of the weights of the words and phrases the text contains. */
    fun lexicon(grams: Set<String>): Double { var z = 0.0; for (g in grams) TextModel.lex[g]?.let { z += it }; return z }

    /** Probability-like 0..1 that the wording is template / machine-like. */
    fun suspicion(text: String, rating: Int?): Double {
        val f = features(text, rating)
        var z = TextModel.BIAS + fixedPart(f)
        for (i in f.indices) if (i !in FIXED) z += TextModel.WEIGHTS[i] * f[i]
        z += lexicon(grams(words(text)))
        return 1.0 / (1.0 + exp(-z))
    }

    /** At or above this a review counts as "reads like a bot / template". Chosen in the lab (share of real reviews flagged = [BASELINE]). */
    val THRESHOLD get() = TextModel.THRESHOLD
    /** Share of genuine reviews that still cross [THRESHOLD] (measured in the lab), so a few flags mean nothing. */
    val BASELINE get() = TextModel.BASELINE

    /**
     * Genuine phone reviews (long, spec-heavy, often written in a second language) cross the general line far more often than other
     * genuine reviews: 8.7% against about 4% on the lab corpora. Their own line brings that to 4.3%; the price is that fewer machine
     * written phone reviews are caught (66% -> 57% on the phone corpus).
     */
    const val PHONE_THRESHOLD = 0.71
    private val phoneRx = Regex("""\b(?:iphone|smart ?phone|android phone|cell ?phone|mobile phone|galaxy (?:s|a|z|note)\s?\d+|pixel\s?\d+a?(?: pro)?|oneplus\s?\d+|moto ?[ge]\b|redmi|xiaomi \d+|unlocked phone)""", RegexOption.IGNORE_CASE)
    private val phoneAccessoryRx = Regex("""\b(?:case|cover|charger|charging|cable|protector|mount|holder|stand|adapter|battery pack|power bank|earbuds|headphones|headset|speaker|strap|wallet|lens|tripod|gimbal|dock)\b""", RegexOption.IGNORE_CASE)
    fun isPhone(productTitle: String?): Boolean = productTitle != null && phoneRx.containsMatchIn(productTitle) && !phoneAccessoryRx.containsMatchIn(productTitle)
    fun thresholdFor(productTitle: String?): Double = if (isPhone(productTitle)) maxOf(THRESHOLD, PHONE_THRESHOLD) else THRESHOLD

    /** Plain-language reasons for one review, strongest first. */
    fun reasons(text: String, rating: Int?): List<String> {
        val f = features(text, rating)
        val out = ArrayList<Pair<Double, String>>()
        fun add(score: Double, why: String) { if (score > 0.05) out += score to why }
        add(f[4] * 1.3, "generic praise")
        add(if (f[2] < 0.05 && f[3] < 0.05 && words(text).size >= 8) 0.6 else 0.0, "no concrete details about using it")
        add(f[9] * 1.9, "repeats itself")
        add(f[10] * 2.2, "words contradict the stars")
        add(f[17] * 2.5, "stock AI phrasing")
        add(f[7] * 0.6, "shouting capitals")
        add(if (f[1] > 0 && f[4] > 0.3) 0.5 else 0.0, "one-liner")
        add(f[26] * 0.7, "em dashes, common in AI writing")
        val lex = lexicon(grams(words(text)))
        add(if (lex > 1.0) min(2.0, lex / 2.0) else 0.0, "wording typical of machine-written reviews")
        add(if (f[18] == 0.0 && f[19] == 0.0 && f[20] >= 1.0 && f[21] == 0.0 && words(text).size >= 20) 0.5 else 0.0, "unusually polished: no slips, no contractions")
        return out.sortedByDescending { it.first }.map { it.second }.take(3)
    }
}
