import com.dealhunter.app.engine.TextCues
import java.io.File

/** Measures the model shipped in TextCues on every corpus: the share of each corpus it flags, and the AUC against the real reviews. */
object ReviewBase {
    fun run(args: Array<String>) {
        val all = ReviewData2.loadAll(File(System.getenv("PP_REVIEW_ROOT") ?: args[1]))
        val rnd = java.util.Random(3)
        val bySrc = all.groupBy { it.src }
        val score = HashMap<String, DoubleArray>()
        for ((s, l) in bySrc) {
            val pick = l.shuffled(rnd).take(4000)
            score[s] = pick.map { TextCues.suspicion(it.text, it.rating) }.toDoubleArray()
        }
        val real = (score["salminen"] ?: DoubleArray(0))
        for ((s, p) in score.toSortedMap()) {
            val flagged = p.count { it >= TextCues.THRESHOLD } * 100.0 / p.size
            val auc = if (s.endsWith("real") || s == "salminen") Double.NaN else ReviewTrain.auc(real + p, IntArray(real.size) + IntArray(p.size) { 1 })
            println("%-18s n=%5d flagged=%5.1f%%  AUC vs salminen-real=%s".format(s, p.size, flagged, if (auc.isNaN()) "-" else "%.3f".format(auc)))
        }
        // what a different threshold would do for each corpus (used to pick the per-category thresholds)
        val steps = listOf(TextCues.THRESHOLD, 0.68, 0.71, 0.74, 0.77, 0.80, 0.84)
        println("share flagged at threshold   " + steps.joinToString("  ") { "%.3f".format(it) })
        for ((s, p) in score.toSortedMap()) println("%-28s ".format(s) + steps.joinToString("  ") { t -> "%5.1f".format(p.count { it >= t } * 100.0 / p.size) })
    }
}
