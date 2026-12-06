package com.dealhunter.app.engine

import com.dealhunter.app.data.*

/** Moves what the user set up between the app and an export file (format and checks: [Backup]). Store keys are never written. */
object BackupStore {
    data class Added(val alerts: Int, val sites: Int, val purchases: Int, val picks: Int) {
        fun text() = if (alerts + sites + purchases + picks == 0) "Everything in that file is already here"
        else listOf(alerts to "alert", sites to "own site", purchases to "purchase", picks to "saved pick")
            .filter { it.first > 0 }.joinToString(", ", "Added ") { "${it.first} ${it.second}${if (it.first == 1) "" else "s"}" }
    }

    private fun alertOf(a: AlertEntity) = Backup.Alert(a.id, a.name, a.query, a.excludeTerms, a.minPrice, a.maxPrice, a.condition, a.retailers,
        a.sensitivity, a.minScore, a.enabled, a.createdAt, a.soundUri, a.targetPrice)

    suspend fun export(db: AppDb, s: AppSettings): String = Backup.encode(Backup.Data(
        alerts = db.alerts().getAll().map(::alertOf),
        sites = db.sites().getAll().map { Backup.Site(it.name, it.searchUrl, it.mode, it.itemSelector, it.titleSelector, it.priceSelector, it.linkSelector, it.imageSelector, it.enabled, it.useBrowser) },
        purchases = db.purchases().all().map { Backup.Purchase(it.alertId, it.itemKey, it.retailerId, it.retailerName, it.title, it.url, it.imageUrl, it.paid, it.boughtAt, it.windowDays, it.kind, it.status) },
        picks = db.discover().all().filter { it.saved }.map { Backup.Pick(it.itemKey, it.title, it.price, it.wasPrice, it.store, it.url, it.imageUrl, it.interest, it.score, it.reasons, it.source, it.postedAt, it.summary) },
        dismissed = db.alerts().getAll().flatMap { a -> db.dismissals().all(a.id) }.map { Backup.Dismissed(it.alertId, it.itemKey, it.fingerprint, it.title, it.retailerName, it.ts) },
        settings = settingsOf(s),
    ))

    /** Adds what the file holds and this phone does not; nothing already here is changed or removed (preferences are replaced). */
    suspend fun import(db: AppDb, repo: SettingsRepo?, d: Backup.Data, now: Long = System.currentTimeMillis()): Added {
        var alerts = 0; var sites = 0; var purchases = 0; var picks = 0
        val have = db.alerts().getAll().map(::alertOf).toMutableList()
        val ids = HashMap<Long, Long>()            // the file's alert -> this phone's
        for (a in d.alerts) {
            val same = have.firstOrNull { Backup.sameAlert(it, a) }
            if (same != null) { ids[a.ref] = same.ref; continue }
            val id = db.alerts().upsert(AlertEntity(name = a.name, query = a.query, excludeTerms = a.exclude, minPrice = a.minPrice, maxPrice = a.maxPrice,
                condition = a.condition, retailers = a.retailers, sensitivity = a.sensitivity, minScore = a.minScore, enabled = a.enabled,
                createdAt = a.createdAt.takeIf { it > 0 } ?: now, soundUri = a.sound, targetPrice = a.targetPrice))
            ids[a.ref] = id; have += a.copy(ref = id); alerts++
        }
        // own sites get new ids: alerts that picked one by its old number fall back to the stores they name that still exist
        val urls = db.sites().getAll().map { it.searchUrl }.toMutableSet()
        for (x in d.sites) if (urls.add(x.searchUrl)) {
            db.sites().upsert(CustomSiteEntity(name = x.name, searchUrl = x.searchUrl, mode = x.mode, itemSelector = x.item, titleSelector = x.title,
                priceSelector = x.price, linkSelector = x.link, imageSelector = x.image, enabled = x.enabled, useBrowser = x.useBrowser))
            sites++
        }
        val bought = db.purchases().all().map { it.url to it.boughtAt }.toMutableSet()
        for (p in d.purchases) if (bought.add(p.url to p.boughtAt)) {
            db.purchases().upsert(PurchaseEntity(alertId = p.alertRef?.let { ids[it] }, itemKey = p.itemKey, retailerId = p.retailerId, retailerName = p.retailerName,
                title = p.title, url = p.url, imageUrl = p.imageUrl, paid = p.paid, boughtAt = p.boughtAt, windowDays = p.windowDays, kind = p.kind, status = p.status))
            purchases++
        }
        for (p in d.picks) {
            val cur = db.discover().find(p.itemKey)
            if (cur?.saved == true) continue
            if (cur != null) db.discover().setSaved(cur.id, true)
            else db.discover().upsert(DiscoverEntity(itemKey = p.itemKey, title = p.title, price = p.price, wasPrice = p.wasPrice, store = p.store, url = p.url,
                imageUrl = p.imageUrl, interest = p.interest, score = p.score, reasons = p.reasons, source = p.source, thumbs = null,
                postedAt = p.postedAt, firstSeen = now, lastSeen = now, saved = true, summary = p.summary))
            picks++
        }
        for (x in d.dismissed) ids[x.alertRef]?.let { db.dismissals().add(Dismissal(alertId = it, itemKey = x.itemKey, fingerprint = x.fingerprint, title = x.title, retailerName = x.retailerName, ts = x.ts)) }
        if (d.settings.isNotEmpty()) repo?.update { apply(it, d.settings) }
        return Added(alerts, sites, purchases, picks)
    }

    /** Preferences only: not store keys, not the Amazon sign-in choice, nothing about this particular phone. */
    fun settingsOf(s: AppSettings): Map<String, Any> = mapOf(
        "themeMode" to s.themeMode, "amoled" to s.amoled, "dynamicColor" to s.dynamicColor, "accent" to s.accent,
        "intervalMin" to s.intervalMin, "wifiOnly" to s.wifiOnly, "chargingOnly" to s.chargingOnly, "pauseOnBatterySaver" to s.pauseOnBatterySaver,
        "allowBrowserFallback" to s.allowBrowserFallback, "adaptiveChecks" to s.adaptiveChecks, "quietEnabled" to s.quietEnabled,
        "quietStart" to s.quietStart, "quietEnd" to s.quietEnd, "maxNotifsPerRun" to s.maxNotifsPerRun, "saleHeadsUp" to s.saleHeadsUp,
        "resultsPerAlert" to s.resultsPerAlert, "discoverSetupDone" to s.discoverSetupDone, "discoverInterests" to s.discoverInterests.toList(),
        "discoverKeywords" to s.discoverKeywords, "discoverAvoid" to s.discoverAvoid, "discoverMaxPrice" to s.discoverMaxPrice,
        "discoverStyles" to s.discoverStyles.toList(), "discoverRefurb" to s.discoverRefurb, "discoverPopular" to s.discoverPopular,
        "discoverRefreshMin" to s.discoverRefreshMin, "discoverNotify" to s.discoverNotify, "discoverNotifyMin" to s.discoverNotifyMin,
        "discoverPerDay" to s.discoverPerDay, "haptics" to s.haptics, "animations" to s.animations, "storageLimitMb" to s.storageLimitMb,
        "reviewChecks" to s.reviewChecks, "reviewWeight" to s.reviewWeight, "reviewAuto" to s.reviewAuto, "defaultThreshold" to s.defaultThreshold,
        "wMarket" to s.wMarket, "wHistory" to s.wHistory, "wEase" to s.wEase, "wMomentum" to s.wMomentum,
        "disabledRetailers" to s.disabledRetailers.toList(),
    )

    fun apply(s: AppSettings, m: Map<String, Any>): AppSettings {
        fun b(k: String, d: Boolean) = m[k] as? Boolean ?: d
        fun i(k: String, d: Int, r: IntRange) = (m[k] as? Int)?.coerceIn(r.first, r.last) ?: d
        fun t(k: String, d: String) = m[k] as? String ?: d
        fun set(k: String, d: Set<String>) = (m[k] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: d
        return s.copy(
            themeMode = i("themeMode", s.themeMode, 0..2), amoled = b("amoled", s.amoled), dynamicColor = b("dynamicColor", s.dynamicColor), accent = i("accent", s.accent, 0..20),
            intervalMin = i("intervalMin", s.intervalMin, 15..1440), wifiOnly = b("wifiOnly", s.wifiOnly), chargingOnly = b("chargingOnly", s.chargingOnly),
            pauseOnBatterySaver = b("pauseOnBatterySaver", s.pauseOnBatterySaver), allowBrowserFallback = b("allowBrowserFallback", s.allowBrowserFallback),
            adaptiveChecks = b("adaptiveChecks", s.adaptiveChecks), quietEnabled = b("quietEnabled", s.quietEnabled),
            quietStart = i("quietStart", s.quietStart, 0..1439), quietEnd = i("quietEnd", s.quietEnd, 0..1439),
            maxNotifsPerRun = i("maxNotifsPerRun", s.maxNotifsPerRun, 1..20), saleHeadsUp = b("saleHeadsUp", s.saleHeadsUp),
            resultsPerAlert = i("resultsPerAlert", s.resultsPerAlert, 10..100), discoverSetupDone = b("discoverSetupDone", s.discoverSetupDone),
            discoverInterests = set("discoverInterests", s.discoverInterests), discoverKeywords = t("discoverKeywords", s.discoverKeywords),
            discoverAvoid = t("discoverAvoid", s.discoverAvoid), discoverMaxPrice = i("discoverMaxPrice", s.discoverMaxPrice, 0..1_000_000),
            discoverStyles = set("discoverStyles", s.discoverStyles), discoverRefurb = b("discoverRefurb", s.discoverRefurb),
            discoverPopular = b("discoverPopular", s.discoverPopular), discoverRefreshMin = i("discoverRefreshMin", s.discoverRefreshMin, 0..1440),
            discoverNotify = b("discoverNotify", s.discoverNotify), discoverNotifyMin = i("discoverNotifyMin", s.discoverNotifyMin, 0..100),
            discoverPerDay = i("discoverPerDay", s.discoverPerDay, 0..20), haptics = b("haptics", s.haptics), animations = b("animations", s.animations),
            storageLimitMb = i("storageLimitMb", s.storageLimitMb, 0..500), reviewChecks = b("reviewChecks", s.reviewChecks),
            reviewWeight = i("reviewWeight", s.reviewWeight, 0..2), reviewAuto = b("reviewAuto", s.reviewAuto),
            defaultThreshold = i("defaultThreshold", s.defaultThreshold, 0..100), wMarket = i("wMarket", s.wMarket, 0..100),
            wHistory = i("wHistory", s.wHistory, 0..100), wEase = i("wEase", s.wEase, 0..100), wMomentum = i("wMomentum", s.wMomentum, 0..100),
            disabledRetailers = set("disabledRetailers", s.disabledRetailers),
        )
    }
}
