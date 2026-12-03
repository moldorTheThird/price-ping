import com.dealhunter.app.engine.TextCues
import java.io.File
import kotlin.math.exp
import kotlin.math.ln

/**
 * Fits and measures the review-wording model (TextCues) on public labelled data sets. Nothing here ships in the app:
 * it prints the weights to paste into TextCues and the accuracy to put in the docs.
 *   gradlew :lab:run --args="reviewtrain <fake reviews dataset.csv> [<op_spam_v1.4 dir>]"
 * Data: Salminen et al. 2022 (20k GPT-2-written + 20k real Amazon reviews, https://osf.io/tyue9/);
 *       Ott et al. 2011/2013 (800 deceptive + 800 truthful hotel reviews, https://myleott.com/op_spam/).
 */
object ReviewTrain {
    data class Ex(val text: String, val rating: Int?, val fake: Int)

    fun readCsv(f: File): List<Ex> {
        val out = ArrayList<Ex>()
        val s = f.readText()
        var i = 0
        val row = ArrayList<String>(); val cell = StringBuilder()
        var quoted = false
        var header = true
        fun endRow() {
            row += cell.toString(); cell.clear()
            if (header) header = false
            else if (row.size >= 4) out += Ex(row[3], row[1].toDoubleOrNull()?.toInt(), if (row[2] == "CG") 1 else 0)
            row.clear()
        }
        while (i < s.length) {
            val c = s[i]
            if (quoted) {
                if (c == '"') { if (i + 1 < s.length && s[i + 1] == '"') { cell.append('"'); i++ } else quoted = false } else cell.append(c)
            } else when (c) {
                '"' -> quoted = true
                ',' -> { row += cell.toString(); cell.clear() }
                '\n' -> endRow()
                '\r' -> {}
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) endRow()
        return out
    }

    fun readOtt(dir: File): List<Ex> = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".txt") && it.name.matches(Regex("[dt]_.*")) }.map { f ->
        val p = f.path.replace('\\', '/')
        Ex(f.readText().trim(), if ("positive_polarity" in p) 5 else 1, if ("/deceptive" in p) 1 else 0)
    }.toList()

    private fun sig(z: Double) = 1.0 / (1.0 + exp(-z))
    private const val K = 17 // trained features; the 18th (AI phrasing) is set by hand

    fun fit(x: List<DoubleArray>, y: IntArray, iters: Int = 600, lr: Double = 0.8, l2: Double = 1e-3): Pair<DoubleArray, Double> {
        val w = DoubleArray(K); var b = 0.0
        val n = x.size
        repeat(iters) {
            val g = DoubleArray(K); var gb = 0.0
            for (i in 0 until n) {
                var z = b; for (k in 0 until K) z += w[k] * x[i][k]
                val e = sig(z) - y[i]
                for (k in 0 until K) g[k] += e * x[i][k]
                gb += e
            }
            for (k in 0 until K) w[k] -= lr * (g[k] / n + l2 * w[k])
            b -= lr * gb / n
        }
        return w to b
    }

    fun auc(p: DoubleArray, y: IntArray): Double {
        val idx = p.indices.sortedBy { p[it] }
        var rankSum = 0.0; var pos = 0
        idx.forEachIndexed { r, i -> if (y[i] == 1) { rankSum += r + 1; pos++ } }
        val neg = y.size - pos
        return (rankSum - pos * (pos + 1) / 2.0) / (pos.toDouble() * neg)
    }

    fun report(name: String, p: DoubleArray, y: IntArray, thr: Double) {
        fun at(t: Double): String {
            var tp = 0; var fp = 0; var tn = 0; var fn = 0
            for (i in p.indices) { val f = p[i] >= t; if (f && y[i] == 1) tp++ else if (f) fp++ else if (y[i] == 1) fn++ else tn++ }
            val acc = (tp + tn).toDouble() / p.size
            val prec = if (tp + fp > 0) tp.toDouble() / (tp + fp) else 0.0
            val rec = tp.toDouble() / maxOf(1, tp + fn)
            val fpr = fp.toDouble() / maxOf(1, fp + tn)
            return "t=%.2f acc=%.3f precision=%.3f recall=%.3f falsePositiveRate=%.3f".format(t, acc, prec, rec, fpr)
        }
        println(name + ": n=" + p.size + " AUC=" + "%.3f".format(auc(p, y)))
        println("   ${at(0.5)}")
        println("   ${at(thr)}")
    }

    fun run(args: Array<String>) {
        val csv = File(args[1])
        val all = readCsv(csv).filter { it.text.isNotBlank() }.shuffled(java.util.Random(42))
        println("Salminen: ${all.size} reviews (${all.count { it.fake == 1 }} computer-generated)")
        val cut = (all.size * 0.7).toInt()
        val train = all.subList(0, cut); val test = all.subList(cut, all.size)
        // Ott's human-written deceptive reviews: half join the training (repeated so they count), half are held out
        val ott = if (args.size > 2) readOtt(File(args[2])).shuffled(java.util.Random(43)) else emptyList()
        val ottTrain = ott.take(ott.size / 2); val ottTest = ott.drop(ott.size / 2)
        val mix = train + (1..6).flatMap { ottTrain }
        val xtr = mix.map { TextCues.features(it.text, it.rating) }; val ytr = mix.map { it.fake }.toIntArray()
        val (w, b) = fit(xtr, ytr)
        println("weights (paste into TextCues.WEIGHTS, AI phrasing last):")
        println("    val WEIGHTS = doubleArrayOf(" + w.joinToString { "%.4f".format(it) } + ", 2.5)")
        println("    var BIAS = %.4f".format(b))
        TextCues.NAMES.take(K).forEachIndexed { i, nme -> println("   %-16s %+.3f".format(nme, w[i])) }
        fun predict(e: Ex): Double { val f = TextCues.features(e.text, e.rating); var z = b; for (k in 0 until K) z += w[k] * f[k]; return sig(z) }
        val pt = test.map { predict(it) }.toDoubleArray(); val yt = test.map { it.fake }.toIntArray()
        report("Salminen held-out 30%", pt, yt, TextCues.THRESHOLD)
        // per-category check: does it hold across product types?
        if (ottTest.isNotEmpty()) {
            val po = ottTest.map { predict(it) }.toDoubleArray(); val yo = ottTest.map { it.fake }.toIntArray()
            report("Ott hotel reviews held-out half (human-written fakes)", po, yo, TextCues.THRESHOLD)
            val ps2 = ottTest.map { TextCues.suspicion(it.text, it.rating) }.toDoubleArray()
            report("Shipped TextCues on Ott held-out", ps2, yo, TextCues.THRESHOLD)
        }
        // the shipped model (with whatever weights are in TextCues now) on the same held-out set
        val ps = test.map { TextCues.suspicion(it.text, it.rating) }.toDoubleArray()
        report("Shipped TextCues on held-out", ps, yt, TextCues.THRESHOLD)
        // how the share of flagged reviews looks on genuine vs fake review sets of 20 (what the product-level signal sees)
        val rnd = java.util.Random(7)
        val real = test.filter { it.fake == 0 }; val fake = test.filter { it.fake == 1 }
        fun setShare(pool: List<Ex>, mixFake: Double): Double {
            var s = 0.0
            repeat(400) {
                val set = (0 until 20).map { if (rnd.nextDouble() < mixFake) fake[rnd.nextInt(fake.size)] else real[rnd.nextInt(real.size)] }
                s += set.count { TextCues.suspicion(it.text, it.rating) >= TextCues.THRESHOLD } / 20.0
            }
            return s / 400
        }
        println("flagged share in sets of 20: genuine=%.2f  30%% fake=%.2f  60%% fake=%.2f  all fake=%.2f".format(setShare(real, 0.0), setShare(real, 0.3), setShare(real, 0.6), setShare(real, 1.0)))
    }
}
