package com.dealhunter.app.engine

import android.content.Context
import com.dealhunter.app.data.AlertEntity
import com.dealhunter.app.net.DealFeeds
import com.dealhunter.app.work.Notifier
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/**
 * Pings you BEFORE a sale starts: (1) the big yearly events (Black Friday, Presidents' Day...) when one that usually covers what you
 * watch is a few days away, and (2) sale announcements found in the public deal feeds ("starts 12/3") that match an alert.
 * Each heads-up is sent once. No network use of its own: it only reads what the normal check already fetched.
 */
object SaleHeadsUp {
    private const val DAY = 86_400_000L
    private fun sp(ctx: Context) = ctx.getSharedPreferences("sale_heads_up", Context.MODE_PRIVATE)

    /** "key@time" entries so old ones can be dropped. */
    private fun sent(ctx: Context, now: Long): Set<String> =
        (sp(ctx).getStringSet("sent", emptySet()) ?: emptySet()).filter { (it.substringAfterLast('@').toLongOrNull() ?: 0L) > now - 400 * DAY }.toSet()
    private fun mark(ctx: Context, key: String, now: Long) {
        val keep = (sp(ctx).getStringSet("sent", emptySet()) ?: emptySet()).filter { (it.substringAfterLast('@').toLongOrNull() ?: 0L) > now - 400 * DAY }.toMutableSet()
        keep += "$key@$now"
        sp(ctx).edit().putStringSet("sent", keep).apply()
    }
    /** Self-test cleanup: forget heads-ups whose key starts with [prefix] (e.g. a made-up 2099 event). */
    fun forget(ctx: Context, prefix: String) {
        val all = sp(ctx).getStringSet("sent", emptySet()) ?: emptySet()
        sp(ctx).edit().putStringSet("sent", all.filterNot { it.startsWith(prefix) }.toSet()).apply()
    }

    private fun keys(ctx: Context, now: Long) = sent(ctx, now).map { it.substringBeforeLast('@') }.toSet()

    /** Yearly events. Safe to call on every check: it does nothing unless an event is newly within 3 days. */
    fun pingCalendar(ctx: Context, alerts: List<AlertEntity>, today: LocalDate = LocalDate.now(), now: Long = System.currentTimeMillis()) {
        if (alerts.isEmpty() || !Notifier.canPost(ctx)) return
        val done = keys(ctx, now)
        for ((e, idx) in SaleCalendar.dueHeadsUps(today, alerts.map { it.query }, done)) {
            val names = idx.map { alerts[it].name }.distinct()
            val d = e.daysUntilStart(today)
            val whenText = when { d <= 0L -> "is on now"; d == 1L -> "starts tomorrow"; else -> "starts ${SaleCalendar.dateText(e.start)}" }
            val title = "${e.name} $whenText"
            val body = e.note + (if (e.estimated) " (Dates are the usual ones, not yet confirmed.)" else "") +
                " Price Ping is watching: " + names.take(3).joinToString(", ") + (if (names.size > 3) " +${names.size - 3} more" else "") + "."
            Notifier.notifyInfo(ctx, 70_000 + (e.key.hashCode() and 0xFFFF), title, body, null)
            mark(ctx, e.key, now)
        }
    }

    /** Sale announcements from the feeds that match this alert and start within a week. */
    fun pingPosts(ctx: Context, alert: AlertEntity, posts: List<DealFeeds.UpcomingPost>, now: Long = System.currentTimeMillis()) {
        if (posts.isEmpty() || !Notifier.canPost(ctx)) return
        val done = keys(ctx, now)
        for (p in posts) {
            if (p.startsAt <= now || p.startsAt > now + 7 * DAY) continue
            val key = "post:${alert.id}:${p.url.hashCode()}"
            val any = "url:${p.url.hashCode()}"          // another alert matching the same announcement stays quiet too
            if (key in done || any in done || any in keys(ctx, now)) continue
            if (!matches(alert, p)) continue
            val day = SaleCalendar.dateText(java.time.Instant.ofEpochMilli(p.startsAt).atZone(ZoneId.systemDefault()).toLocalDate())
            val price = p.price?.let { " for about $%,.2f".format(it) } ?: ""
            Notifier.notifyInfo(ctx, 80_000 + (key.hashCode() and 0xFFFF), "Coming $day: ${alert.name}",
                "${p.title}$price" + (p.store?.let { " at $it" } ?: "") + ". Community-reported - confirm at the store when it starts.", p.url)
            mark(ctx, key, now); mark(ctx, any, now)
        }
    }

    fun matches(alert: AlertEntity, p: DealFeeds.UpcomingPost): Boolean {
        if (!Relevance.matches(p.title, alert.query, alert.excludeTerms) || Relevance.isAccessory(p.title, alert.query)) return false
        val price = p.price ?: return true
        return (alert.minPrice == null || price >= alert.minPrice) && (alert.maxPrice == null || price <= alert.maxPrice)
    }

    /** Remember what the feeds announced so the Alerts screen can list it between checks. */
    fun saveUpcoming(ctx: Context, posts: List<DealFeeds.UpcomingPost>, now: Long = System.currentTimeMillis()) {
        if (posts.isEmpty()) return
        val arr = JSONArray()
        posts.filter { it.startsAt > now }.sortedBy { it.startsAt }.take(60).forEach {
            arr.put(JSONObject().put("t", it.title).put("p", it.price ?: JSONObject.NULL).put("s", it.store ?: JSONObject.NULL).put("a", it.startsAt).put("u", it.url).put("f", it.feed))
        }
        sp(ctx).edit().putString("posts", arr.toString()).apply()
    }

    fun savedUpcoming(ctx: Context, now: Long = System.currentTimeMillis()): List<DealFeeds.UpcomingPost> = try {
        val arr = JSONArray(sp(ctx).getString("posts", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            DealFeeds.UpcomingPost(it.getString("t"), if (it.isNull("p")) null else it.getDouble("p"), if (it.isNull("s")) null else it.getString("s"), it.getLong("a"), it.getString("u"), it.optString("f"))
        }.filter { it.startsAt > now }
    } catch (e: Exception) { emptyList() }
}
