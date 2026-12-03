package com.dealhunter.app.engine

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * Big shopping events that come round every year, worked out from the calendar (no network, no battery).
 * Dates follow the usual pattern for each event; events a store announces late (Prime Day, spring and fall sales) are marked
 * "usually", because the real dates are only confirmed a few weeks ahead. [cats] are the kinds of product that event is known for;
 * empty means almost everything.
 */
data class SaleEvent(val id: String, val name: String, val start: LocalDate, val end: LocalDate, val cats: Set<String>, val estimated: Boolean, val note: String) {
    /** Unique per year so a heads-up is sent once per event per year. */
    val key: String get() = "$id-${start.year}"
    fun daysUntilStart(today: LocalDate): Long = ChronoUnit.DAYS.between(today, start)
    fun runningOn(today: LocalDate) = !today.isBefore(start) && !today.isAfter(end)
}

object SaleCalendar {
    private fun nth(y: Int, m: Int, dow: DayOfWeek, n: Int) = LocalDate.of(y, m, 1).with(TemporalAdjusters.dayOfWeekInMonth(n, dow))
    private fun last(y: Int, m: Int, dow: DayOfWeek) = LocalDate.of(y, m, 1).with(TemporalAdjusters.lastInMonth(dow))

    fun events(year: Int): List<SaleEvent> {
        val thanksgiving = nth(year, 11, DayOfWeek.THURSDAY, 4)
        val blackFriday = thanksgiving.plusDays(1)
        val superBowl = nth(year, 2, DayOfWeek.SUNDAY, 2)
        val presidents = nth(year, 2, DayOfWeek.MONDAY, 3)
        val memorial = last(year, 5, DayOfWeek.MONDAY)
        val fathers = nth(year, 6, DayOfWeek.SUNDAY, 3)
        val labor = nth(year, 9, DayOfWeek.MONDAY, 1)
        return listOf(
            SaleEvent("afterxmas", "After-Christmas clearance", LocalDate.of(year, 12, 26), LocalDate.of(year + 1, 1, 3), emptySet(), false,
                "Gift-season leftovers, TVs, and gadgets are often marked down."),
            SaleEvent("superbowl", "Super Bowl TV sales", superBowl.minusDays(14), superBowl, setOf("electronics", "audio", "gaming"), false,
                "TVs, soundbars and gaming gear are discounted before the game."),
            SaleEvent("presidents", "Presidents' Day sales", presidents.minusDays(3), presidents, setOf("home", "appliances", "tools", "electronics"), false,
                "Appliances, mattresses, tools and TVs."),
            SaleEvent("springsale", "Spring sales (usually late March)", LocalDate.of(year, 3, 24), LocalDate.of(year, 3, 31), emptySet(), true,
                "Amazon and others run a spring sale; the exact dates are announced a couple of weeks ahead."),
            SaleEvent("memorial", "Memorial Day sales", memorial.minusDays(4), memorial, setOf("home", "appliances", "tools", "electronics"), false,
                "Appliances, tools and outdoor gear."),
            SaleEvent("fathersday", "Father's Day sales", fathers.minusDays(10), fathers, setOf("tools", "electronics", "camera", "audio", "gaming"), false,
                "Tools, headphones, cameras and gadgets."),
            SaleEvent("primeday", "Prime Day (usually mid-July)", LocalDate.of(year, 7, 8), LocalDate.of(year, 7, 17), emptySet(), true,
                "Amazon announces the dates 2-3 weeks ahead; Target, Walmart and Best Buy run rival sales."),
            SaleEvent("backtoschool", "Back-to-school sales", LocalDate.of(year, 7, 20), LocalDate.of(year, 9, 5), setOf("computers", "office", "electronics"), false,
                "Laptops, monitors, printers and school gear."),
            SaleEvent("labor", "Labor Day sales", labor.minusDays(4), labor, setOf("home", "appliances", "tools", "electronics"), false,
                "Appliances, mattresses and tools."),
            SaleEvent("fallprime", "Fall deal days (usually early October)", LocalDate.of(year, 10, 6), LocalDate.of(year, 10, 16), emptySet(), true,
                "Amazon's fall event and rival sales; dates are announced a few weeks ahead."),
            SaleEvent("blackfriday", "Black Friday - Cyber Monday", thanksgiving.minusDays(7), blackFriday.plusDays(3), emptySet(), false,
                "The biggest sale of the year; many stores start the week before."),
        )
    }

    /** Events that are running now or start within [withinDays], soonest first. */
    fun upcoming(today: LocalDate, withinDays: Int = 21): List<SaleEvent> =
        ((today.year - 1)..(today.year + 1)).flatMap { events(it) }
            .filter { it.runningOn(today) || (it.daysUntilStart(today) in 0..withinDays.toLong()) }
            .sortedBy { it.start }

    /** Does this event usually cover this kind of product? Searches we cannot classify are treated as relevant to everything. */
    fun relevant(e: SaleEvent, query: String): Boolean {
        if (e.cats.isEmpty()) return true
        val q = QueryCategory.classify(query)
        if (q.isEmpty()) return true
        val tech = setOf("computers", "gaming", "audio", "camera", "office")
        val related = q + (if (q.any { it in tech }) setOf("electronics") else emptySet()) + (if ("appliances" in q || "tools" in q) setOf("home") else emptySet())
        return e.cats.any { it in related }
    }

    /**
     * Which events deserve a heads-up today: they start within [leadDays] (or began yesterday and nobody was told), have not been
     * announced yet, and match at least one alert. Returns each event with the indexes of the matching alerts.
     */
    fun dueHeadsUps(today: LocalDate, queries: List<String>, alreadySent: Set<String>, leadDays: Int = 3): List<Pair<SaleEvent, List<Int>>> =
        upcoming(today, leadDays)
            .filter { it.key !in alreadySent && it.daysUntilStart(today) in -1..leadDays.toLong() }
            .mapNotNull { e -> queries.indices.filter { relevant(e, queries[it]) }.takeIf { it.isNotEmpty() }?.let { e to it } }

    fun dateText(d: LocalDate) = "${d.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} ${d.monthValue}/${d.dayOfMonth}"
}
