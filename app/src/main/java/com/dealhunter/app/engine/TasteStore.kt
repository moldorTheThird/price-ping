package com.dealhunter.app.engine

import android.content.Context
import com.dealhunter.app.DealHunterApp
import java.io.File
import java.util.concurrent.Executors

/**
 * Where the activity behind Personalized Discover is kept: one small text file in the app's no-backup folder, so it never leaves
 * the phone (not even in Android's own cloud backup). Written only while the setting is on; turning it off deletes it.
 * Alerts, saved picks, purchases and recent searches are read where they already live, at ranking time.
 */
object TasteStore {
    private val writer = Executors.newSingleThreadExecutor()
    private fun file(ctx: Context) = File(ctx.noBackupFilesDir, "taste_events.tsv")
    private fun mutedPrefs(ctx: Context) = ctx.getSharedPreferences("taste", Context.MODE_PRIVATE)

    @Synchronized
    fun events(ctx: Context): List<Taste.Event> =
        runCatching { file(ctx).takeIf { it.exists() }?.readLines()?.mapNotNull { Taste.decode(it) } }.getOrNull().orEmpty()

    @Synchronized
    private fun append(ctx: Context, e: Taste.Event) {
        runCatching {
            val f = file(ctx)
            f.appendText(Taste.encode(e) + "\n")
            // keep the file small: rewrite it once it has grown well past the cap
            if (f.length() > 90_000) f.writeText(Taste.trim(events(ctx), System.currentTimeMillis()).joinToString("") { Taste.encode(it) + "\n" })
        }
    }

    /** Remember one action. [enabled] is the user's setting: nothing at all is written while it is off. */
    fun record(ctx: Context, enabled: Boolean, kind: Taste.Kind, text: String, interest: String? = null, store: String? = null) {
        if (!enabled || text.isBlank()) return
        val app = ctx.applicationContext
        val e = Taste.Event(System.currentTimeMillis(), kind, text, interest, store)
        writer.execute { append(app, e) }
    }

    /** Waits for pending writes (tests, and before ranking so the latest action counts). */
    fun flush() { runCatching { writer.submit {}.get() } }

    fun muted(ctx: Context): Set<String> = mutedPrefs(ctx).getStringSet("muted", emptySet()).orEmpty()
    fun mute(ctx: Context, term: String) { mutedPrefs(ctx).edit().putStringSet("muted", muted(ctx) + term).apply() }

    /** Forget everything learned: the activity file and the removed topics. */
    @Synchronized
    fun clear(ctx: Context) {
        flush()
        file(ctx).delete()
        mutedPrefs(ctx).edit().clear().apply()
    }

    /** The profile now: recorded activity plus what the user is watching, keeping, has bought and searched for. */
    suspend fun profile(app: DealHunterApp): Taste.Profile {
        flush()
        val now = System.currentTimeMillis()
        val events = ArrayList(events(app))
        app.db.alerts().getAll().forEach { a -> events += Taste.Event(now, Taste.Kind.ALERT, a.query) }
        app.db.discover().all().filter { it.saved }.forEach { d -> events += Taste.Event(d.lastSeen, Taste.Kind.SAVED, d.title, d.interest, d.store) }
        app.db.purchases().all().forEach { p -> events += Taste.Event(p.boughtAt, Taste.Kind.PURCHASE, p.title, null, p.retailerName) }
        app.getSharedPreferences("search", Context.MODE_PRIVATE).getString("recent", "").orEmpty().split('\n').filter { it.isNotBlank() }
            .forEach { q -> if (events.none { it.kind == Taste.Kind.SEARCH && it.text.equals(q, true) }) events += Taste.Event(now - 7L * 86_400_000, Taste.Kind.SEARCH, q) }
        return Taste.build(events, now, muted(app))
    }
}
