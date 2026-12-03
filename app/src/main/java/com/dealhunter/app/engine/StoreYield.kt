package com.dealhunter.app.engine

import android.content.Context

/**
 * Power saver: a store that keeps coming back with nothing relevant for an alert (e.g. a hardware store asked about a
 * rare gadget) is asked less often - after 3 empty checks in a row it sits out 1, 2, 4, then at most 8 checks, and is
 * re-tried as soon as it sits out its turns. One useful result resets it. Never applied to forced / manual checks.
 */
object StoreYield {
    fun skipRuns(misses: Int): Int = if (misses < 3) 0 else minOf(1 shl (misses - 3), 8)

    private fun p(ctx: Context) = ctx.getSharedPreferences("store_yield", Context.MODE_PRIVATE)

    /** True when this store should sit this check out (and counts the skipped turn). */
    fun shouldSkip(ctx: Context, alertId: Long, storeId: String): Boolean {
        val sp = p(ctx)
        val misses = sp.getInt("m_${alertId}_$storeId", 0)
        val need = skipRuns(misses)
        if (need == 0) return false
        val done = sp.getInt("k_${alertId}_$storeId", 0) + 1
        return if (done <= need) { sp.edit().putInt("k_${alertId}_$storeId", done).apply(); true }
        else { sp.edit().putInt("k_${alertId}_$storeId", 0).apply(); false }
    }

    fun record(ctx: Context, alertId: Long, storeId: String, useful: Boolean) {
        val sp = p(ctx); val k = "m_${alertId}_$storeId"
        sp.edit().putInt(k, if (useful) 0 else minOf(sp.getInt(k, 0) + 1, 12)).apply()
    }

    fun forget(ctx: Context, alertId: Long) {
        val sp = p(ctx); val e = sp.edit()
        sp.all.keys.filter { it.contains("_${alertId}_") }.forEach { e.remove(it) }
        e.apply()
    }
}
