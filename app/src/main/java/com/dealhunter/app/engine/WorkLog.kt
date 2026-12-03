package com.dealhunter.app.engine

import android.content.Context

/**
 * What Price Ping's background work has amounted to, per day, for the last week (Settings > Checking & battery). Android does not
 * let an app read its own battery use, so this counts the things that cost it: checks, time working, hidden-browser page loads.
 */
object WorkLog {
    data class Day(val epochDay: Long, val checks: Int = 0, val skipped: Int = 0, val seconds: Int = 0, val renders: Int = 0)
    data class Week(val checks: Int, val skipped: Int, val seconds: Int, val renders: Int, val days: Int)

    private fun p(ctx: Context) = ctx.getSharedPreferences("work_log", Context.MODE_PRIVATE)
    private fun today() = java.time.LocalDate.now().toEpochDay()

    private fun read(ctx: Context, day: Long): Day {
        val f = p(ctx).getString("d_$day", null)?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return Day(day)
        return if (f.size < 4) Day(day) else Day(day, f[0], f[1], f[2], f[3])
    }

    @Synchronized
    fun add(ctx: Context, checks: Int = 0, skipped: Int = 0, seconds: Int = 0, renders: Int = 0) {
        val d = today()
        val c = read(ctx, d)
        val e = p(ctx).edit().putString("d_$d", "${c.checks + checks},${c.skipped + skipped},${c.seconds + seconds},${c.renders + renders}")
        p(ctx).all.keys.filter { it.startsWith("d_") && (it.drop(2).toLongOrNull() ?: 0) < d - 6 }.forEach { e.remove(it) }
        e.apply()
    }

    fun week(ctx: Context): Week {
        val now = today()
        val days = (0..6).map { read(ctx, now - it) }.filter { it.checks + it.skipped + it.renders > 0 }
        return Week(days.sumOf { it.checks }, days.sumOf { it.skipped }, days.sumOf { it.seconds }, days.sumOf { it.renders }, days.size)
    }

    fun clear(ctx: Context) { p(ctx).edit().clear().apply() }
}
