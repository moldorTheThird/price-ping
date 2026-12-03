package com.dealhunter.app.engine

/**
 * Doing less when there is nothing to learn. Pure (no Android) for the desktop lab.
 *  - [dueAfterMin]: an alert whose results have not changed for a while is checked less often (never more than [CAP_MIN] apart, and
 *    never less often than the user's own interval would already be).
 *  - [renderWorthIt]: the hidden browser is skipped for a store where, several times in a row, it found nothing the plain page had not.
 */
object Pacing {
    const val CAP_MIN = 180
    const val QUIET_SOME = 8
    const val QUIET_LONG = 24

    /** [quiet]: checks in a row with no new listing, no price change and no ping. */
    fun factor(quiet: Int): Int = when { quiet >= QUIET_LONG -> 3; quiet >= QUIET_SOME -> 2; else -> 1 }

    /** Minutes that must pass before the next background check of an alert. */
    fun dueAfterMin(intervalMin: Int, quiet: Int, saleOn: Boolean = false): Int =
        if (saleOn) intervalMin else maxOf(intervalMin, minOf(intervalMin * factor(quiet), CAP_MIN))

    /**
     * What the last check showed, as one number: the cheapest listings and their prices (to the dollar). The same number again means
     * nothing worth a faster check happened.
     */
    fun signature(listings: List<Pair<String, Double>>): Int =
        listings.sortedWith(compareBy({ it.second }, { it.first })).take(10).joinToString("|") { "${it.first}@${Math.round(it.second)}" }.hashCode()

    /** The new count of quiet checks after a check that produced [signature]. */
    fun nextQuiet(quiet: Int, previousSignature: Int?, signature: Int, pinged: Boolean): Int =
        if (!pinged && previousSignature == signature) (quiet + 1).coerceAtMost(QUIET_LONG) else 0

    const val RENDER_STRIKES = 4
    private const val RENDER_REST_MS = 24 * 3_600_000L

    /** [useless]: renders in a row that added nothing; [lastAt]: when the last one ran. After a day it gets another chance. */
    fun renderWorthIt(useless: Int, lastAt: Long, now: Long): Boolean = useless < RENDER_STRIKES || now - lastAt >= RENDER_REST_MS
}
