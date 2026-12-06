package com.dealhunter.app.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("settings")

data class AppSettings(
    val onboarded: Boolean = false,
    // appearance
    val themeMode: Int = 0,          // 0 system, 1 light, 2 dark
    val amoled: Boolean = false,     // pure-black dark theme (saves power on OLED)
    val dynamicColor: Boolean = false,
    val accent: Int = 0,
    // checking / power
    val intervalMin: Int = 60,
    val wifiOnly: Boolean = false,
    val chargingOnly: Boolean = false,
    val pauseOnBatterySaver: Boolean = true,
    val allowBrowserFallback: Boolean = true,
    /** Alerts whose results have not changed for a while are checked less often. */
    val adaptiveChecks: Boolean = true,
    val quietEnabled: Boolean = false,
    val quietStart: Int = 22 * 60,   // minutes from midnight
    val quietEnd: Int = 7 * 60,
    // notifications
    val maxNotifsPerRun: Int = 3,
    val saleHeadsUp: Boolean = true,   // ping before big sales start
    val resultsPerAlert: Int = 50,     // deals kept (and shown) per alert
    // discover (the user's interests; "Delete my preferences" resets these)
    val discoverSetupDone: Boolean = false,
    val discoverInterests: Set<String> = emptySet(),
    val discoverKeywords: String = "",   // hobbies / things they look for, comma separated
    val discoverAvoid: String = "",      // words they never want to see
    val discoverMaxPrice: Int = 0,       // 0 = no limit
    val discoverStyles: Set<String> = emptySet(),
    val discoverRefurb: Boolean = true,
    val discoverPopular: Boolean = true, // also show strong deals outside their interests
    val discoverRefreshMin: Int = 180,   // background refresh; 0 = only when the tab is opened
    val discoverNotify: Boolean = true,
    val discoverNotifyMin: Int = 85,
    val discoverPerDay: Int = 3,
    /** Personalized Discover: learn from searches, alerts, purchases and picks, on this phone only. Off until the user turns it on. */
    val personalized: Boolean = false,
    /** The "make Discover yours" card was answered (turned on or closed). */
    val personalizeOffered: Boolean = false,
    // interface
    val haptics: Boolean = true,
    val animations: Boolean = true,
    // storage
    /** 0 = Auto (grows with the number of alerts), else 100 / 250 / 500 MB. */
    val storageLimitMb: Int = 0,
    // review analysis
    /** Check the reviews when a deal is opened. */
    val reviewChecks: Boolean = true,
    /** How much review trust moves deal scores: 0 off, 1 light, 2 strong. */
    val reviewWeight: Int = 1,
    /** Check the reviews of the best new deals in the background (at most 2 per check, readable stores only). */
    val reviewAuto: Boolean = true,
    /** Read Amazon's review pages with the user's own Amazon sign-in (opt-in; only when the user checks a product). */
    val amazonReviews: Boolean = false,
    // scoring
    val defaultThreshold: Int = 70,
    val wMarket: Int = 40,
    val wHistory: Int = 30,
    val wEase: Int = 20,
    val wMomentum: Int = 10,
    // retailers
    val disabledRetailers: Set<String> = emptySet(),
    val apiEnabled: Set<String> = emptySet(),   // stores that use their official API (needs keys); others use page reader / Google lookup
    val creds: Map<String, String> = emptyMap(),
) {
    fun cred(retailer: String, field: String): String = creds["cred_${retailer}_$field"].orEmpty()

    /** The Discover preferences in the form the pure ranking engine takes. */
    fun discoverPrefs(affinity: Map<String, Int>) = com.dealhunter.app.engine.Discover.Prefs(
        interests = discoverInterests,
        keywords = com.dealhunter.app.engine.Discover.splitWords(discoverKeywords),
        avoid = com.dealhunter.app.engine.Discover.splitWords(discoverAvoid),
        maxPrice = discoverMaxPrice.takeIf { it > 0 }?.toDouble(),
        styles = discoverStyles.mapNotNull { n -> com.dealhunter.app.engine.Discover.Style.entries.firstOrNull { it.name == n } }.toSet(),
        allowRefurb = discoverRefurb, showPopular = discoverPopular, affinity = affinity,
    )
    val hasDiscoverPrefs get() = discoverInterests.isNotEmpty() || discoverKeywords.isNotBlank()

    /** The settings with every Discover preference back at its default ("Delete my preferences"). */
    fun withoutDiscoverPrefs() = copy(
        discoverSetupDone = false, discoverInterests = emptySet(), discoverKeywords = "", discoverAvoid = "", discoverMaxPrice = 0,
        discoverStyles = emptySet(), discoverRefurb = true, discoverPopular = true, personalized = false, personalizeOffered = false,
    )
}

class SettingsRepo(private val ctx: Context) {
    private object K {
        val onboarded = booleanPreferencesKey("onboarded")
        val themeMode = intPreferencesKey("themeMode")
        val amoled = booleanPreferencesKey("amoled")
        val dynamic = booleanPreferencesKey("dynamic")
        val accent = intPreferencesKey("accent")
        val interval = intPreferencesKey("interval")
        val wifiOnly = booleanPreferencesKey("wifiOnly")
        val chargingOnly = booleanPreferencesKey("chargingOnly")
        val pauseSaver = booleanPreferencesKey("pauseSaver")
        val browserFb = booleanPreferencesKey("browserFb")
        val adaptive = booleanPreferencesKey("adaptive")
        val quietOn = booleanPreferencesKey("quietOn")
        val quietStart = intPreferencesKey("quietStart")
        val quietEnd = intPreferencesKey("quietEnd")
        val maxNotifs = intPreferencesKey("maxNotifs")
        val saleHeadsUp = booleanPreferencesKey("saleHeadsUp")
        val resultsPerAlert = intPreferencesKey("resultsPerAlert")
        val dSetup = booleanPreferencesKey("dSetup")
        val dInterests = stringSetPreferencesKey("dInterests")
        val dKeywords = stringPreferencesKey("dKeywords")
        val dAvoid = stringPreferencesKey("dAvoid")
        val dMax = intPreferencesKey("dMax")
        val dStyles = stringSetPreferencesKey("dStyles")
        val dRefurb = booleanPreferencesKey("dRefurb")
        val dPopular = booleanPreferencesKey("dPopular")
        val dRefresh = intPreferencesKey("dRefresh")
        val dNotify = booleanPreferencesKey("dNotify")
        val dNotifyMin = intPreferencesKey("dNotifyMin")
        val dPerDay = intPreferencesKey("dPerDay")
        val personal = booleanPreferencesKey("personal")
        val personalAsked = booleanPreferencesKey("personalAsked")
        val haptics = booleanPreferencesKey("haptics")
        val animations = booleanPreferencesKey("animations")
        val storageMb = intPreferencesKey("storageMb")
        val revChecks = booleanPreferencesKey("revChecks")
        val revWeight = intPreferencesKey("revWeight")
        val revAuto = booleanPreferencesKey("revAuto")
        val amzRev = booleanPreferencesKey("amzRev")
        val threshold = intPreferencesKey("threshold")
        val wMarket = intPreferencesKey("wMarket")
        val wHistory = intPreferencesKey("wHistory")
        val wEase = intPreferencesKey("wEase")
        val wMomentum = intPreferencesKey("wMomentum")
        val disabled = stringSetPreferencesKey("disabledRetailers")
        val apiOn = stringSetPreferencesKey("apiEnabled")
    }

    val flow: Flow<AppSettings> = ctx.store.data.map { read(it) }

    private fun read(p: Preferences): AppSettings {
        val d = AppSettings()
        return AppSettings(
            onboarded = p[K.onboarded] ?: d.onboarded,
            themeMode = p[K.themeMode] ?: d.themeMode,
            amoled = p[K.amoled] ?: d.amoled,
            dynamicColor = p[K.dynamic] ?: d.dynamicColor,
            accent = p[K.accent] ?: d.accent,
            intervalMin = p[K.interval] ?: d.intervalMin,
            wifiOnly = p[K.wifiOnly] ?: d.wifiOnly,
            chargingOnly = p[K.chargingOnly] ?: d.chargingOnly,
            pauseOnBatterySaver = p[K.pauseSaver] ?: d.pauseOnBatterySaver,
            allowBrowserFallback = p[K.browserFb] ?: d.allowBrowserFallback,
            adaptiveChecks = p[K.adaptive] ?: d.adaptiveChecks,
            quietEnabled = p[K.quietOn] ?: d.quietEnabled,
            quietStart = p[K.quietStart] ?: d.quietStart,
            quietEnd = p[K.quietEnd] ?: d.quietEnd,
            maxNotifsPerRun = p[K.maxNotifs] ?: d.maxNotifsPerRun,
            saleHeadsUp = p[K.saleHeadsUp] ?: d.saleHeadsUp,
            resultsPerAlert = p[K.resultsPerAlert] ?: d.resultsPerAlert,
            discoverSetupDone = p[K.dSetup] ?: d.discoverSetupDone,
            discoverInterests = p[K.dInterests] ?: d.discoverInterests,
            discoverKeywords = p[K.dKeywords] ?: d.discoverKeywords,
            discoverAvoid = p[K.dAvoid] ?: d.discoverAvoid,
            discoverMaxPrice = p[K.dMax] ?: d.discoverMaxPrice,
            discoverStyles = p[K.dStyles] ?: d.discoverStyles,
            discoverRefurb = p[K.dRefurb] ?: d.discoverRefurb,
            discoverPopular = p[K.dPopular] ?: d.discoverPopular,
            discoverRefreshMin = p[K.dRefresh] ?: d.discoverRefreshMin,
            discoverNotify = p[K.dNotify] ?: d.discoverNotify,
            discoverNotifyMin = p[K.dNotifyMin] ?: d.discoverNotifyMin,
            discoverPerDay = p[K.dPerDay] ?: d.discoverPerDay,
            personalized = p[K.personal] ?: d.personalized,
            personalizeOffered = p[K.personalAsked] ?: d.personalizeOffered,
            haptics = p[K.haptics] ?: d.haptics,
            animations = p[K.animations] ?: d.animations,
            storageLimitMb = (p[K.storageMb] ?: d.storageLimitMb).let { if (it in 1..99) 0 else it },   // the old 25/50 MB choices become Auto
            reviewChecks = p[K.revChecks] ?: d.reviewChecks,
            reviewWeight = p[K.revWeight] ?: d.reviewWeight,
            reviewAuto = p[K.revAuto] ?: d.reviewAuto,
            amazonReviews = p[K.amzRev] ?: d.amazonReviews,
            defaultThreshold = p[K.threshold] ?: d.defaultThreshold,
            wMarket = p[K.wMarket] ?: d.wMarket,
            wHistory = p[K.wHistory] ?: d.wHistory,
            wEase = p[K.wEase] ?: d.wEase,
            wMomentum = p[K.wMomentum] ?: d.wMomentum,
            disabledRetailers = p[K.disabled] ?: d.disabledRetailers,
            apiEnabled = p[K.apiOn] ?: d.apiEnabled,
            creds = p.asMap().filter { it.key.name.startsWith("cred_") }
                .mapKeys { it.key.name }.mapNotNull { (k, v) -> KeyVault.open(v.toString())?.let { k to it } }.toMap(),
        )
    }

    suspend fun current(): AppSettings = flow.first()

    /** Keys saved by earlier versions were plain text: write them again, encrypted. */
    suspend fun sealPlainKeys() {
        val plain = ctx.store.data.first().asMap().any { (k, v) -> k.name.startsWith("cred_") && !v.toString().startsWith(KeyVault.PREFIX) }
        if (plain) update { it }
    }

    suspend fun update(block: (AppSettings) -> AppSettings) {
        ctx.store.edit { p ->
            val n = block(read(p))
            p[K.onboarded] = n.onboarded
            p[K.themeMode] = n.themeMode
            p[K.amoled] = n.amoled
            p[K.dynamic] = n.dynamicColor
            p[K.accent] = n.accent
            p[K.interval] = n.intervalMin
            p[K.wifiOnly] = n.wifiOnly
            p[K.chargingOnly] = n.chargingOnly
            p[K.pauseSaver] = n.pauseOnBatterySaver
            p[K.browserFb] = n.allowBrowserFallback
            p[K.adaptive] = n.adaptiveChecks
            p[K.quietOn] = n.quietEnabled
            p[K.quietStart] = n.quietStart
            p[K.quietEnd] = n.quietEnd
            p[K.maxNotifs] = n.maxNotifsPerRun
            p[K.saleHeadsUp] = n.saleHeadsUp
            p[K.resultsPerAlert] = n.resultsPerAlert
            p[K.dSetup] = n.discoverSetupDone
            p[K.dInterests] = n.discoverInterests
            p[K.dKeywords] = n.discoverKeywords
            p[K.dAvoid] = n.discoverAvoid
            p[K.dMax] = n.discoverMaxPrice
            p[K.dStyles] = n.discoverStyles
            p[K.dRefurb] = n.discoverRefurb
            p[K.dPopular] = n.discoverPopular
            p[K.dRefresh] = n.discoverRefreshMin
            p[K.dNotify] = n.discoverNotify
            p[K.dNotifyMin] = n.discoverNotifyMin
            p[K.dPerDay] = n.discoverPerDay
            p[K.personal] = n.personalized
            p[K.personalAsked] = n.personalizeOffered
            p[K.haptics] = n.haptics
            p[K.animations] = n.animations
            p[K.storageMb] = n.storageLimitMb
            p[K.revChecks] = n.reviewChecks
            p[K.revWeight] = n.reviewWeight
            p[K.revAuto] = n.reviewAuto
            p[K.amzRev] = n.amazonReviews
            p[K.threshold] = n.defaultThreshold
            p[K.wMarket] = n.wMarket
            p[K.wHistory] = n.wHistory
            p[K.wEase] = n.wEase
            p[K.wMomentum] = n.wMomentum
            p[K.disabled] = n.disabledRetailers
            p[K.apiOn] = n.apiEnabled
            // credentials: rewrite the cred_* set, encrypted. One this phone could not open just now is left as it is, not thrown away.
            p.asMap().entries.filter { (k, v) -> k.name.startsWith("cred_") && (k.name in n.creds || KeyVault.open(v.toString()) != null) }
                .map { it.key }.forEach { p.remove(it) }
            n.creds.forEach { (k, v) -> if (v.isNotBlank()) p[stringPreferencesKey(k)] = KeyVault.seal(v) }
        }
    }
}
