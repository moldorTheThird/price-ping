package com.dealhunter.app

import android.app.Application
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
    }

    /** Android is short of memory: drop decoded photos (they reload from the web when needed). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level >= TRIM_MEMORY_BACKGROUND) com.dealhunter.app.ui.Images.trim(all = true)
        else if (level >= TRIM_MEMORY_RUNNING_LOW) com.dealhunter.app.ui.Images.trim(all = false)
    }
}
