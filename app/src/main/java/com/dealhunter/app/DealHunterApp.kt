package com.dealhunter.app

import android.app.Application
import com.dealhunter.app.engine.DealValue
import com.dealhunter.app.engine.ReviewAnalysis
import com.dealhunter.app.engine.ReviewReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.dealhunter.app.data.AppDb
import com.dealhunter.app.data.SettingsRepo
import com.dealhunter.app.engine.DealChecker
import com.dealhunter.app.work.Notifier

class DealHunterApp : Application() {
    val db: AppDb by lazy { AppDb.create(this) }
    val settings: SettingsRepo by lazy { SettingsRepo(this) }
    val checker: DealChecker by lazy { DealChecker(this, db, settings) }

    override fun onCreate() {
        super.onCreate()
        com.dealhunter.app.net.Ctx.app = this
        Notifier.ensureChannel(this)
        runCatching { com.dealhunter.app.work.Scheduler.syncCleaner(this) }
        // Bot-check pauses were decided by an older version's detection: start fresh after an update.
        val code = runCatching { packageManager.getPackageInfo(packageName, 0).longVersionCode.toInt() }.getOrDefault(0)
        val prefs = getSharedPreferences("app_state", MODE_PRIVATE)
        if (prefs.getInt("seen_version", 0) != code) {
            com.dealhunter.app.net.Cooldown.clearAll()
            prefs.edit().putInt("seen_version", code).apply()
        }
        if (!prefs.getBoolean("names_removed", false)) removeSavedNames(prefs)
        CoroutineScope(Dispatchers.IO).launch { runCatching { settings.sealPlainKeys() } }      // store keys saved by older versions: encrypt them
        if (!prefs.getBoolean("picks_rescored", false)) rescorePicks(prefs)
    }

    /** Once, after updating: Discover picks stored with the old scoring are held to what their price shows. */
    private fun rescorePicks(prefs: android.content.SharedPreferences) {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                for (d in db.discover().all()) {
                    val ceiling = DealValue.ceiling(d.price, d.wasPrice, d.thumbs, "Editors' pick" in d.reasons, d.title + " " + d.summary, false)
                    val score = DealValue.hold(d.score, ceiling)
                    if (score != d.score) db.discover().setScore(d.id, score)
                }
                prefs.edit().putBoolean("picks_rescored", true).apply()
            }
        }
    }

    /** Once, after updating: takes names out of review reports saved earlier, and deletes old captures of pages that name people. */
    private fun removeSavedNames(prefs: android.content.SharedPreferences) {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                com.dealhunter.app.net.Dev.removePeopleCaptures()
                for (e in db.reviews().since(0)) {
                    val report = ReviewReport.decode(e.report) ?: continue
                    val clean = ReviewAnalysis.anonymized(report)
                    if (clean != report) db.reviews().upsert(e.copy(report = clean.encode()))
                }
                prefs.edit().putBoolean("names_removed", true).apply()      // not set on failure: tried again next start
            }
        }
    }

    /** Android is short of memory: drop decoded photos (they reload from the web when needed). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level >= TRIM_MEMORY_BACKGROUND) com.dealhunter.app.ui.Images.trim(all = true)
        else if (level >= TRIM_MEMORY_RUNNING_LOW) com.dealhunter.app.ui.Images.trim(all = false)
    }
}
