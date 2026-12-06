package com.dealhunter.app.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import com.dealhunter.app.DealHunterApp
import com.dealhunter.app.R
import com.dealhunter.app.data.*
import com.dealhunter.app.engine.decodeBreakdown
import com.dealhunter.app.ui.MainActivity
import java.time.LocalTime
import java.util.concurrent.TimeUnit

object Notifier {
    const val DEFAULT_CHANNEL = "deals_v2"
    const val SILENT = "silent"
    private const val GROUP = "deal_group"

    private val attrs = android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    fun defaultSoundUri(ctx: Context): Uri = Uri.parse("android.resource://${ctx.packageName}/${R.raw.notif_sound_effect}")

    /** null/blank -> bundled default; "silent" -> no sound; otherwise the stored URI. */
    fun soundFor(ctx: Context, stored: String?): Uri? = when {
        stored.isNullOrBlank() -> defaultSoundUri(ctx)
        stored == SILENT -> null
        else -> Uri.parse(stored)
    }

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("deals") // old silent-default channel (sound can't be changed after creation)
        channelFor(ctx, null)
    }

    /** Stable channel id per sound (Android fixes a channel's sound at creation, so each distinct sound gets its own channel). */
    fun channelIdFor(stored: String?): String = when {
        stored.isNullOrBlank() -> DEFAULT_CHANNEL
        stored == SILENT -> "deals_silent"
        else -> "deals_c_" + Integer.toHexString(stored.hashCode())
    }

    fun channelFor(ctx: Context, stored: String?): String {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val id = channelIdFor(stored)
        if (nm.getNotificationChannel(id) == null) {
            val name = when { stored.isNullOrBlank() -> "Deal alerts"; stored == SILENT -> "Deal alerts (silent)"; else -> "Deal alerts (custom sound)" }
            try {
                nm.createNotificationChannel(NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Push alerts when a listing beats your score threshold"
                    setSound(soundFor(ctx, stored), attrs)
                })
            } catch (e: Exception) {
                // Newer Android versions can refuse a sound address the app isn't allowed to read.
                // Never lose the notification over it: fall back to the default sound channel.
                android.util.Log.w("Notifier", "sound rejected (${e.javaClass.simpleName}), using default channel")
                return if (stored.isNullOrBlank()) DEFAULT_CHANNEL else channelFor(ctx, null)
            }
        }
        return id
    }

    fun sendTest(ctx: Context, stored: String?) {
        if (!canPost(ctx)) return
        val n = NotificationCompat.Builder(ctx, channelFor(ctx, stored))
            .setSmallIcon(R.drawable.ic_stat_deal).setContentTitle("Test notification")
            .setContentText("This is how this alert will sound.").setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH).build()
        NotificationManagerCompat.from(ctx).notify(9999, n)
    }

    fun canPost(ctx: Context): Boolean =
        android.os.Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun money(v: Double) = "$%,.2f".format(v)

    /** A plain heads-up (upcoming sale): tapping opens the sale link if there is one, otherwise the app. */
    fun notifyInfo(ctx: Context, id: Int, title: String, text: String, url: String?) {
        if (!canPost(ctx)) return
        val intent = if (url != null) Intent(Intent.ACTION_VIEW, Uri.parse(url))
        else Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, channelFor(ctx, null))
            .setSmallIcon(R.drawable.ic_stat_deal).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_DEFAULT).build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }

    private const val PURCHASE_CHANNEL = "price_drops_after_buying"

    /** Something the user bought got cheaper while the store's window is open: how much, how many days are left, and what to do. */
    fun notifyPurchase(ctx: Context, p: PurchaseEntity, now: Double, kind: com.dealhunter.app.engine.PriceProtection.Kind) {
        if (!canPost(ctx)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(PURCHASE_CHANNEL) == null) nm.createNotificationChannel(
            NotificationChannel(PURCHASE_CHANNEL, "Price drops after you buy", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Something you bought got cheaper while you can still claim the difference or return it"
                setSound(defaultSoundUri(ctx), attrs)
            })
        val id = 900_000 + p.id.toInt()
        val open = PendingIntent.getActivity(ctx, id,
            Intent(ctx, MainActivity::class.java).putExtra("purchaseId", p.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val site = PendingIntent.getActivity(ctx, id + 50_000, Intent(Intent.ACTION_VIEW, Uri.parse(p.url)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val left = com.dealhunter.app.engine.PriceProtection.daysLeft(p.boughtAt, p.windowDays, System.currentTimeMillis())
        val drop = p.paid - now
        val title = if (kind == com.dealhunter.app.engine.PriceProtection.Kind.ADJUST) "${money(drop)} back? ${p.retailerName} dropped the price" else "${money(drop)} cheaper since you bought it"
        val text = "${p.title}: now ${money(now)}, you paid ${money(p.paid)}. $left day${if (left == 1) "" else "s"} left to " +
            (if (kind == com.dealhunter.app.engine.PriceProtection.Kind.ADJUST) "ask ${p.retailerName} for the difference." else "return it and buy it again.")
        val n = NotificationCompat.Builder(ctx, PURCHASE_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_deal).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open).addAction(0, "Open ${p.retailerName.take(16)}", site)
            .setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }

    private const val DISCOVER_CHANNEL = "discover_picks"

    /** A standout Discover pick: tapping opens it in Price Ping, the button goes straight to the deal. */
    fun notifyDiscover(ctx: Context, d: DiscoverEntity) {
        if (!canPost(ctx)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(DISCOVER_CHANNEL) == null) nm.createNotificationChannel(
            NotificationChannel(DISCOVER_CHANNEL, "Discover picks", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Standout deals that match your interests (Settings > Discover)"
            })
        val open = PendingIntent.getActivity(
            ctx, 700_000 + d.id.toInt(),
            Intent(ctx, MainActivity::class.java).putExtra("discoverId", d.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val site = PendingIntent.getActivity(ctx, 800_000 + d.id.toInt(), Intent(Intent.ACTION_VIEW, Uri.parse(d.url)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val price = money(d.price) + (d.store?.let { " at $it" } ?: "") + (d.discountPct?.let { " - $it% off" } ?: "")
        val why = d.reasons.lineSequence().firstOrNull().orEmpty()
        val n = NotificationCompat.Builder(ctx, DISCOVER_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_deal)
            .setContentTitle("Picked for you: ${d.title}")
            .setContentText(price)
            .setStyle(NotificationCompat.BigTextStyle().bigText("${d.title}\n$price\n$why"))
            .setContentIntent(open).addAction(0, "Open deal", site)
            .setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_DEFAULT).build()
        NotificationManagerCompat.from(ctx).notify(700_000 + d.id.toInt(), n)
    }

    fun notifyDeals(ctx: Context, alert: AlertEntity, deals: List<ListingEntity>) {
        if (!canPost(ctx)) return
        val nm = NotificationManagerCompat.from(ctx)
        deals.forEach { d ->
            // Tapping the notification opens Price Ping on this deal (with a popup offering the store page)...
            val open = PendingIntent.getActivity(
                ctx, d.id.toInt(),
                Intent(ctx, MainActivity::class.java).putExtra("dealId", d.id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            // ...and the action button goes straight to the store.
            val site = PendingIntent.getActivity(
                ctx, d.id.toInt() + 500_000,
                Intent(Intent.ACTION_VIEW, Uri.parse(d.url.ifBlank { "https://www.google.com/search?q=${Uri.encode(d.title)}" })),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val text = "${money(d.price)} at ${d.retailerName}" + (d.listPrice?.takeIf { it > d.price }?.let { " (was ${money(it)})" } ?: "") + " - trust ${d.credibility}/100"
            // why it is worth a ping, and whether its price was read on the store's page just now
            val notes = decodeBreakdown(d.breakdown).flags
            val why = notes.firstOrNull { it.startsWith("i:Worth a ping: ") }?.removePrefix("i:Worth a ping: ")
            val confirmed = notes.any { it.startsWith("i:Price confirmed") || it.startsWith("i:The search card said") }
            val checked = when {
                confirmed -> "Price checked on the store's page"
                d.retailerId == "feeds" -> "Community-reported price: confirm it at the store"
                d.retailerId == "demo" -> null
                else -> "Price not checked on the store's page"
            }
            val more = listOfNotNull(why?.let { "Why: $it" }, checked).joinToString("\n")
            val n = NotificationCompat.Builder(ctx, channelFor(ctx, alert.soundUri))
                .setSmallIcon(R.drawable.ic_stat_deal)
                .setContentTitle(
                    alert.targetPrice?.takeIf { com.dealhunter.app.engine.TargetPrice.met(d.landed, it) }
                        ?.let { "At your price (${com.dealhunter.app.engine.TargetPrice.money(d.landed)}) - ${alert.name}" } ?: "Deal ${d.score}/100 - ${alert.name}",
                )
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText("${d.title}\n$text" + (if (more.isNotEmpty()) "\n$more" else "")))
                .setContentIntent(open)
                .addAction(0, "Open site", site)
                .setGroup(GROUP)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            nm.notify(d.id.toInt() + 1000, n)
        }
    }
}

object Scheduler {
    /** Diagnostic: run the real CheckWorker once, now, under the same constraints as the periodic job. */
    fun runOnce(ctx: Context, s: AppSettings) {
        val req = OneTimeWorkRequestBuilder<CheckWorker>()
            .setConstraints(Constraints.Builder()
                .setRequiredNetworkType(if (s.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true).setRequiresCharging(s.chargingOnly).build())
            .setInputData(workDataOf("force" to true)).build()
        WorkManager.getInstance(ctx).enqueue(req)
    }

    private const val NAME = "deal_check"
    private const val CLEANER = "cleaner"

    /** The daily cleaner (kept if already scheduled). Idle + battery-not-low, so it never competes with the user. */
    fun syncCleaner(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<CleanupWorker>(24, TimeUnit.HOURS, 8, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresDeviceIdle(true).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(CLEANER, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** (Re)configures the single periodic job. With no enabled alerts nothing is scheduled => zero background cost. */
    suspend fun sync(ctx: Context) {
        val app = ctx.applicationContext as DealHunterApp
        val s = app.settings.current()
        val wm = WorkManager.getInstance(ctx)
        val alerts = app.db.alerts().enabledCount()
        val discover = s.discoverRefreshMin > 0 && (s.hasDiscoverPrefs || s.personalized)
        val bought = app.db.purchases().watchingCount() > 0
        if (!s.onboarded || (alerts == 0 && !discover && !bought)) { wm.cancelUniqueWork(NAME); return }
        // alerts set the pace; with only Discover to refresh (or only purchases to watch, every 6 hours), the slower interval is used
        val interval = (if (alerts > 0) s.intervalMin else if (discover) minOf(s.discoverRefreshMin, 360) else 360).toLong().coerceAtLeast(15)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (s.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(s.chargingOnly)
            .build()
        // A wide flex window lets the OS batch our run with other apps' work instead of waking the radio on its own.
        val flex = (interval / 3).coerceAtLeast(5)
        val req = PeriodicWorkRequestBuilder<CheckWorker>(interval, TimeUnit.MINUTES, flex, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}

/**
 * The cleaner: once a day, while the phone is idle and the battery isn't low, removes data that stopped being useful
 * (DataManager.cleanup). Runs whether or not any alert is enabled, so a phone with paused alerts still tidies up.
 */
class CleanupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as DealHunterApp
        return try {
            val r = com.dealhunter.app.engine.DataManager.cleanup(app)
            android.util.Log.i("Cleaner", "rows=${r.rows} bytes=${r.bytes}")
            Result.success()
        } catch (e: Exception) { if (runAttemptCount < 2) Result.retry() else Result.success() }
    }
}

class CheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as DealHunterApp
        val s = app.settings.current()
        val now = LocalTime.now()
        // Skip cheaply (no network, no wakelock) when the user asked us to stay quiet.
        android.util.Log.i("DealWorker", "worker started (attempt $runAttemptCount)")
        if (inQuietHours(s, now.hour * 60 + now.minute)) return Result.success()
        val pm = applicationContext.getSystemService(PowerManager::class.java)
        if (s.pauseOnBatterySaver && pm.isPowerSaveMode) return Result.success()
        val started = System.currentTimeMillis()
        return try {
            val r = app.checker.run(force = inputData.getBoolean("force", false))
            android.util.Log.i("DealWorker", "background run: alerts=${r.alertsChecked} listings=${r.listings} notified=${r.notified} errors=${r.errors.size}")
            // Discover picks (when due), purchases being watched and the daily storage clean-up ride along on the same wake-up
            runCatching { com.dealhunter.app.engine.PurchaseWatch.run(app) }.onFailure { android.util.Log.w("DealWorker", "purchases: ${it.message}") }
            runCatching { com.dealhunter.app.engine.DiscoverEngine.maybeRefresh(app) }.onFailure { android.util.Log.w("DealWorker", "discover: ${it.message}") }
            runCatching { com.dealhunter.app.engine.DataManager.maybeRun(app) }.onFailure { android.util.Log.w("DealWorker", "storage: ${it.message}") }
            com.dealhunter.app.engine.WorkLog.add(app, checks = r.alertsChecked, seconds = ((System.currentTimeMillis() - started) / 1000).toInt())
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }
}
