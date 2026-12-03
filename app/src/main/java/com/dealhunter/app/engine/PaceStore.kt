package com.dealhunter.app.engine

import android.content.Context

/** How long each alert has been quiet (see [Pacing]). */
object PaceStore {
    private fun p(ctx: Context) = ctx.getSharedPreferences("pacing", Context.MODE_PRIVATE)

    fun quiet(ctx: Context, alertId: Long): Int = p(ctx).getInt("q_$alertId", 0)

    /** [countsAsQuiet]: only scheduled checks add to the quiet count; any check that finds a change resets it. */
    fun record(ctx: Context, alertId: Long, signature: Int, pinged: Boolean, countsAsQuiet: Boolean) {
        val prev = if (p(ctx).contains("s_$alertId")) p(ctx).getInt("s_$alertId", 0) else null
        val q = quiet(ctx, alertId)
        val next = Pacing.nextQuiet(q, prev, signature, pinged)
        p(ctx).edit().putInt("s_$alertId", signature).putInt("q_$alertId", if (next > q && !countsAsQuiet) q else next).apply()
    }

    /** The alert was edited, or removed: start over. */
    fun forget(ctx: Context, alertId: Long) { p(ctx).edit().remove("s_$alertId").remove("q_$alertId").apply() }
    fun clear(ctx: Context) { p(ctx).edit().clear().apply() }
}
