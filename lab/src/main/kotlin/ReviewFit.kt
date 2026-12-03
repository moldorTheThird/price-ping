import com.dealhunter.app.engine.TextCues
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Fits the review-wording model (TextCues + TextModel) on the corpora in [ReviewData2] and writes TextModel.kt.
 *   PP_REVIEW_ROOT=<datasets dir> [PP_TEXTMODEL_OUT=<path to TextModel.kt>] gradlew :lab:run --args=reviewfit
 * Nothing here ships in the app. The report it prints goes in docs/PRICING-ANALYSIS-2.1.0.md.
 */
object ReviewFit {
    class Doc(val dense: DoubleArray, val ids: IntArray, val y: Int, val src: String, val split: Int) { var w = 1.0 }
    class Model(val bias: Double, val dense: DoubleArray, val lexKeys: List<String>, val lexW: DoubleArray, val lexIndex: Map<Int, Int>)

    // how much each corpus counts: real reviews and fake reviews each make half of the training weight
    private val realShare = mapOf("salminen" to 0.50, "gesis-real" to 0.30, "ott-real" to 0.20)
    private val fakeShare = mapOf("salminen-fake" to 0.14, "deepseek" to 0.30, "glm" to 0.22, "gesis-llm" to 0.12, "gesis-human-fake" to 0.13, "ott-human-fake" to 0.09)
    private const val CAP = 14000
    private const val TARGET_FP = 0.05   // share of real reviews (Amazon 60%, phones 25%, hotels 15%) the threshold flags
    private fun sig(z: Double) = 1.0 / (1.0 + exp(-z))

    fun run(args: Array<String>) {
        val root = File(System.getenv("PP_REVIEW_ROOT") ?: error("set PP_REVIEW_ROOT"))
        val rnd = java.util.Random(2026)
        val all = ReviewData2.loadAll(root).groupBy { it.src }.flatMap { (_, l) -> l.shuffled(rnd).take(CAP) }
        println("corpora: " + all.groupBy { it.src }.toSortedMap().map { "${it.key}=${it.value.size}" }.joinToString("  "))

        // ---- vocabulary: single words in 25+ reviews, and two-word phrases of those words in 25+ reviews
        val wordLists = all.map { TextCues.words(it.text) }
        val uniDf = HashMap<String, Int>()
        wordLists.forEach { w -> w.toSet().forEach { uniDf.merge(it, 1, Int::plus) } }
        val freq = uniDf.filter { it.value >= 25 }.keys
        val biDf = HashMap<String, Int>()
        wordLists.forEach { w -> val s = HashSet<String>(); for (i in 0 until w.size - 1) if (w[i] in freq && w[i + 1] in freq) s += w[i] + "_" + w[i + 1]; s.forEach { biDf.merge(it, 1, Int::plus) } }
        val cands = (freq.toList() + biDf.filter { it.value >= 25 }.keys).distinct()
        val candId = HashMap<String, Int>(); cands.forEachIndexed { i, k -> candId[k] = i }
        println("candidate words/phrases: ${cands.size}")

        // ---- documents (deterministic split: 65% train, 15% validation, 20% test, per corpus)
        val docs = all.indices.map { i ->
            val e = all[i]
            val g = HashSet<Int>()
            val w = wordLists[i]
            for (k in w.indices) { candId[w[k]]?.let { g += it }; if (k + 1 < w.size) candId[w[k] + "_" + w[k + 1]]?.let { g += it } }
            val h = (e.text.hashCode().toLong() and 0x7fffffff) % 100
            Doc(TextCues.features(e.text, e.rating), g.toIntArray(), e.fake, e.src, if (h < 65) 0 else if (h < 80) 1 else 2)
        }
        for (split in 0..2) {
            for ((share, y) in listOf(realShare to 0, fakeShare to 1)) {
                for ((src, sh) in share) {
                    val d = docs.filter { it.src == src && it.split == split }
                    d.forEach { it.w = sh / maxOf(1, d.size) * 1000.0 }
                }
            }
        }

        fun fit(exclude: Set<String>, lexN: Int = 1100): Model {
            val tr = docs.filter { it.split == 0 && it.src !in exclude }
            // words and phrases are chosen from the corpora whose real and fake reviews cover the same products (a smartphone-only fake set
            // would make "oppo" and "pixel" look like fake-review words); the structural cues learn from all of them
            val lexSrc = setOf("salminen", "salminen-fake", "deepseek", "glm")
            val trl = tr.filter { it.src in lexSrc }
            val rs = trl.filter { it.y == 0 }.sumOf { it.w }; val fs = trl.filter { it.y == 1 }.sumOf { it.w }
            val cntR = DoubleArray(cands.size); val cntF = DoubleArray(cands.size); val df = IntArray(cands.size)
            for (d in trl) for (id in d.ids) { if (d.y == 0) cntR[id] += d.w / rs else cntF[id] += d.w / fs; df[id]++ }
            val ranked = cands.indices.filter { df[it] >= 25 }.map { it to ln((cntF[it] + 1e-4) / (cntR[it] + 1e-4)) }
                .filter { abs(it.second) >= 0.30 }.sortedByDescending { abs(it.second) * ln(1.0 + df[it.first]) }
            val picked = ranked.take(lexN).map { it.first }
            val idx = HashMap<Int, Int>(); picked.forEachIndexed { j, c -> idx[c] = j }
            val V = picked.size; val K = TextCues.N
            var b = 0.0; val wd = DoubleArray(K); val wl = DoubleArray(V)
            val mb = DoubleArray(1); val vb = DoubleArray(1); val md = DoubleArray(K); val vd = DoubleArray(K); val ml = DoubleArray(V); val vl = DoubleArray(V)
            val lex = tr.map { d -> d.ids.toList().mapNotNull { idx[it] }.toIntArray() }
            val off = tr.map { TextCues.fixedPart(it.dense) }
            val tw = tr.sumOf { it.w }
            val lr = 0.04; val l2d = 2e-4; val l2l = 6e-4
            for (iter in 1..420) {
                var gb = 0.0; val gd = DoubleArray(K); val gl = DoubleArray(V)
                for (i in tr.indices) {
                    val d = tr[i]
                    var z = b + off[i]
                    for (k in 0 until K) if (k !in TextCues.FIXED) z += wd[k] * d.dense[k]
                    for (j in lex[i]) z += wl[j]
                    val e = d.w / tw * (sig(z) - d.y)
                    gb += e
                    for (k in 0 until K) if (k !in TextCues.FIXED) gd[k] += e * d.dense[k]
                    for (j in lex[i]) gl[j] += e
                }
                val t = iter.toDouble()
                fun step(p: Double, g0: Double, m: DoubleArray, v: DoubleArray, i: Int, l2: Double): Double {
                    val g = g0 + l2 * p
                    m[i] = 0.9 * m[i] + 0.1 * g; v[i] = 0.999 * v[i] + 0.001 * g * g
                    return p - lr * (m[i] / (1 - Math.pow(0.9, t))) / (sqrt(v[i] / (1 - Math.pow(0.999, t))) + 1e-8)
                }
                b = step(b, gb, mb, vb, 0, 0.0)
                for (k in 0 until K) if (k !in TextCues.FIXED) wd[k] = step(wd[k], gd[k], md, vd, k, l2d)
                for (j in 0 until V) wl[j] = step(wl[j], gl[j], ml, vl, j, l2l)
            }
            return Model(b, wd, picked.map { cands[it] }, wl, idx)
        }

        fun score(m: Model, d: Doc): Double {
            var z = m.bias + TextCues.fixedPart(d.dense)
            for (k in 0 until TextCues.N) if (k !in TextCues.FIXED) z += m.dense[k] * d.dense[k]
            for (id in d.ids) m.lexIndex[id]?.let { z += m.lexW[it] }
            return sig(z)
        }

        fun report(title: String, m: Model, thresholdFrom: Int = 1): Double {
            fun of(split: Int, src: String) = docs.filter { it.split == split && it.src == src }
            // the threshold: 3% of the held-out validation real reviews (Amazon) are flagged
            // (real reviews of phones and hotels count with their weight too, so the threshold is not set on Amazon wording alone)
            val mix = listOf("salminen" to 0.6, "gesis-real" to 0.25, "ott-real" to 0.15)
            val valReal = mix.flatMap { (src, share) -> val l = of(thresholdFrom, src); l.map { score(m, it) to share / maxOf(1, l.size) } }.sortedBy { it.first }
            val totalW = valReal.sumOf { it.second }
            var acc = 0.0; var thr = valReal.last().first
            for ((s, w) in valReal) { acc += w; if (acc >= totalW * (1.0 - TARGET_FP)) { thr = s; break } }
            println("\n=== $title   threshold=%.3f".format(thr))
            val realTest = of(2, "salminen").map { score(m, it) }.toDoubleArray()
            for (src in (realShare.keys + fakeShare.keys)) {
                val s = of(2, src).map { score(m, it) }.toDoubleArray()
                if (s.isEmpty()) continue
                val flagged = s.count { it >= thr } * 100.0 / s.size
                val auc = if (src in realShare) Double.NaN else ReviewTrain.auc(realTest + s, IntArray(realTest.size) + IntArray(s.size) { 1 })
                println("   %-18s n=%5d flagged=%5.1f%%  AUC=%s".format(src, s.size, flagged, if (auc.isNaN()) "-" else "%.3f".format(auc)))
            }
            return thr
        }

        val full = fit(emptySet())
        val thr = report("all corpora in training", full)
        // generalisation: leave a generator out of training, look at how it scores anyway
        for (leave in listOf("deepseek", "gesis-llm", "glm")) report("generator '$leave' NOT in training", fit(setOf(leave)))
        println("\nweights of the structural cues:")
        TextCues.NAMES.forEachIndexed { i, n -> println("   %-22s %s".format(n, if (i in TextCues.FIXED) "fixed ${TextCues.FIXED[i]}" else "%+.3f".format(full.dense[i]))) }
        val order = full.lexKeys.indices.sortedByDescending { abs(full.lexW[it]) }
        println("strongest lexicon entries: " + order.take(40).joinToString { "${full.lexKeys[it]}(%+.2f)".format(full.lexW[it]) })

        // the share of real reviews flagged = what a handful of flags in a product's reviews means
        fun flaggedShare(srcs: Collection<String>) = docs.filter { it.split == 2 && it.src in srcs }.let { l -> l.count { score(full, it) >= thr } * 1.0 / l.size }
        val baseline = 0.6 * flaggedShare(listOf("salminen")) + 0.4 * flaggedShare(listOf("gesis-real", "ott-real"))
        println("real reviews flagged at the threshold (Amazon %.3f, phones+hotels %.3f) -> BASELINE %.3f".format(flaggedShare(listOf("salminen")), flaggedShare(listOf("gesis-real", "ott-real")), baseline))

        System.getenv("PP_TEXTMODEL_OUT")?.let { path ->
            fun fmt(keys: List<String>, w: DoubleArray, pick: (String) -> Boolean) = keys.indices.filter { pick(keys[it]) }.joinToString(" ") { "${keys[it]}:%.3f".format(java.util.Locale.US, w[it]) }
            val src = buildString {
                appendLine("package com.dealhunter.app.engine"); appendLine()
                appendLine("/** Generated by the desktop lab (`reviewtrain` / `reviewfit`, see docs/PRICING-ANALYSIS-2.1.0.md); do not edit by hand. */")
                appendLine("object TextModel {")
                appendLine("    const val BIAS = ${"%.4f".format(java.util.Locale.US, full.bias)}")
                appendLine("    val WEIGHTS = doubleArrayOf(" + full.dense.joinToString(", ") { "%.4f".format(java.util.Locale.US, it) } + ")")
                appendLine("    const val THRESHOLD = ${"%.3f".format(java.util.Locale.US, thr)}")
                appendLine("    const val BASELINE = ${"%.3f".format(java.util.Locale.US, maxOf(0.03, baseline))}")
                appendLine("    private const val UNI = \"" + fmt(full.lexKeys, full.lexW) { '_' !in it } + "\"")
                appendLine("    private const val BI = \"" + fmt(full.lexKeys, full.lexW) { '_' in it } + "\"")
                appendLine("    val lex: Map<String, Double> by lazy { HashMap<String, Double>().also { m -> for (s in listOf(UNI, BI)) for (e in s.split(' ')) { val i = e.lastIndexOf(':'); if (i > 0) m[e.substring(0, i)] = e.substring(i + 1).toDouble() } } }")
                appendLine("}")
            }
            File(path).writeText(src); println("wrote $path (${src.length} chars)")
        }
    }
}
