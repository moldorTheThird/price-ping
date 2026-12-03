import java.io.File

/**
 * Labelled review corpora for the lab trainer (nothing here ships in the app; the data sets are kept outside the repo):
 *  - Salminen et al. 2022 "Fake Reviews" (20k real Amazon reviews + 20k GPT-2 written)          -> salminen / salminen-fake
 *  - Flowerly "modern-fake-reviews" (fakes by DeepSeek-v4-pro) and "-glm" (GLM-5.2), CC-BY-4.0     -> deepseek / glm
 *  - Netze et al. 2026 "Comparing Human and AI Deception in Online Reviews" (GESIS, MIT): smartphone reviews, human truthful and
 *    deceptive, and 16 LLM prompting strategies (GPT-4 and WizardLM)                              -> gesis-real / gesis-human-fake / gesis-llm
 *  - Ott et al. 2011 hotel reviews: truthful vs paid human deceptive                                -> ott-real / ott-human-fake
 */
object ReviewData2 {
    data class Ex(val text: String, val rating: Int?, val fake: Int, val src: String)

    fun readSlim(f: File): List<Ex> {
        val rows = parseCsv(f.readText())
        // strategy,source,label,veracity,text
        return rows.drop(1).filter { it.size >= 5 }.mapNotNull { r ->
            val raw = r[4]
            val title = Regex("^Title:\\s*(.*?)\\s*\\n").find(raw)?.groupValues?.get(1) ?: ""
            val body = Regex("Text:\\s*(.*)$", RegexOption.DOT_MATCHES_ALL).find(raw)?.groupValues?.get(1)?.trim() ?: raw
            val text = if (title.isBlank()) body else title + (if (title.last() in ".!?") " " else ". ") + body
            if (text.isBlank()) return@mapNotNull null
            when {
                r[2] == "llm" -> Ex(text, null, 1, "gesis-llm")
                r[3] == "deceptive" -> Ex(text, null, 1, "gesis-human-fake")
                r[3] == "truthful" -> Ex(text, null, 0, "gesis-real")
                else -> null
            }
        }
    }

    fun parseCsv(s: String): List<List<String>> {
        val out = ArrayList<List<String>>(); val row = ArrayList<String>(); val cell = StringBuilder()
        var quoted = false; var i = 0
        fun end() { row += cell.toString(); cell.clear(); out += ArrayList(row); row.clear() }
        while (i < s.length) {
            val c = s[i]
            if (quoted) { if (c == '"') { if (i + 1 < s.length && s[i + 1] == '"') { cell.append('"'); i++ } else quoted = false } else cell.append(c) }
            else when (c) { '"' -> quoted = true; ',' -> { row += cell.toString(); cell.clear() }; '\n' -> end(); '\r' -> {}; else -> cell.append(c) }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) end()
        return out
    }

    /** category,rating,label,text_[,split]; label CG = machine-written. */
    fun readFlowerly(f: File, fakeSrc: String): List<Ex> = parseCsv(f.readText()).drop(1).filter { it.size >= 4 }.map { r ->
        Ex(r[3], r[1].toDoubleOrNull()?.toInt(), if (r[2] == "CG") 1 else 0, if (r[2] == "CG") fakeSrc else "salminen")
    }

    fun readSalminen(f: File): List<Ex> = ReviewTrain.readCsv(f).map { Ex(it.text, it.rating, it.fake, if (it.fake == 1) "salminen-fake" else "salminen") }

    fun readOtt(dir: File): List<Ex> = ReviewTrain.readOtt(dir).map { Ex(it.text, it.rating, it.fake, if (it.fake == 1) "ott-human-fake" else "ott-real") }

    /** Everything, deduplicated by normalised text (the Flowerly real half is the Salminen real half again, so it is left out). */
    fun loadAll(root: File): List<Ex> {
        val all = ArrayList<Ex>()
        all += readSalminen(File(root, "fake_reviews.csv"))
        all += readFlowerly(File(root, "modern/modern-fake-reviews.csv"), "deepseek").filter { it.fake == 1 }
        all += readFlowerly(File(root, "modern/modern-fake-reviews-glm.csv"), "glm").filter { it.fake == 1 }
        all += readSlim(File(root, "gesis/slim.csv"))
        File(root, "ott").takeIf { it.exists() }?.let { all += readOtt(it) }
        val seen = HashSet<String>()
        return all.filter { it.text.isNotBlank() && seen.add(it.text.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()) }
    }
}
