package com.dealhunter.app.engine

/**
 * Is a store's search still being read properly? Pure (no Android) for the desktop lab.
 *  - [partial]: the page showed product boxes that never filled in (Best Buy does this when asked too often): what was read is real,
 *    but it is not everything, so it must not replace a fuller result.
 *  - [silent]: a store that used to return listings has answered several different searches with nothing at all and no error - the
 *    usual sign that its page layout changed.
 */
object StoreHealth {
    /** [boxes]: product boxes on the page; [read]: how many gave a listing. A few unreadable boxes (ads) are normal. */
    fun partial(boxes: Int, read: Int): Boolean = boxes >= 6 && read < boxes * 0.6

    /** One successful read of a store's search (errors and pauses are not recorded: they already explain themselves). */
    data class Read(val queryHash: Int, val count: Int)

    /** How the message of a store that never shows its results to apps begins. */
    const val REFUSES = "site won't show results to the app"

    /** Nothing the user can do and nothing that changed: not worth a red line on every alert (Stores still says it). */
    private fun permanent(message: String) =
        (message.startsWith(REFUSES) && "Google lookup:" !in message) ||
            // this phone's DNS or ad blocker does not let the store's name resolve: only the user can change that
            message.contains("Unable to resolve host", true)

    /**
     * The error line for an alert's card, from the stores that had one ([errors]: store name to message) out of [asked] stores.
     * Stores that simply refuse apps are left out, unless they are all the alert asked: then silence would look like "no deals".
     */
    fun cardError(errors: List<Pair<String, String>>, asked: Int): String? {
        val worth = errors.filterNot { permanent(it.second) }
        val show = if (worth.isEmpty() && errors.size >= asked) errors else worth
        return show.takeIf { it.isNotEmpty() }?.joinToString("; ") { "${it.first}: ${it.second}" }
    }

    const val KEEP = 8
    const val SILENT_AFTER = 4

    fun add(history: List<Read>, read: Read): List<Read> = (history + read).takeLast(KEEP)

    /** True when the last [SILENT_AFTER] reads were all empty, covered at least two different searches, and the store has worked before. */
    fun silent(history: List<Read>, everWorked: Boolean): Boolean {
        val last = history.takeLast(SILENT_AFTER)
        return everWorked && last.size >= SILENT_AFTER && last.all { it.count == 0 } && last.map { it.queryHash }.distinct().size >= 2
    }

    fun encode(history: List<Read>): String = history.joinToString(",") { "${it.queryHash}:${it.count}" }
    fun decode(s: String): List<Read> = s.split(',').mapNotNull { e ->
        val p = e.split(':')
        if (p.size != 2) null else Read(p[0].toIntOrNull() ?: return@mapNotNull null, p[1].toIntOrNull() ?: return@mapNotNull null)
    }
}
