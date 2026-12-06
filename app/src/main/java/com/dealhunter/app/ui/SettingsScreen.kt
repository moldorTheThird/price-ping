package com.dealhunter.app.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dealhunter.app.data.AppSettings
import com.dealhunter.app.data.Catalog
import com.dealhunter.app.engine.Discover

val Intervals = listOf(15, 30, 60, 120, 240, 360, 720, 1440)

fun clock(min: Int): String {
    val h = min / 60; val m = min % 60
    return "%d:%02d %s".format(if (h % 12 == 0) 12 else h % 12, m, if (h < 12) "AM" else "PM")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThemePickers(vm: AppViewModel, s: AppSettings) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        listOf("System", "Light", "Dark").forEachIndexed { i, l ->
            FilterChip(s.themeMode == i, { vm.updateSettings { it.copy(themeMode = i) } }, label = { Text(l) },
                leadingIcon = { Icon(when (i) { 1 -> Icons.Rounded.LightMode; 2 -> Icons.Rounded.DarkMode; else -> Icons.Rounded.Palette }, null, Modifier.size(18.dp)) })
        }
    }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Accents.forEachIndexed { i, a ->
            Box(
                Modifier.size(32.dp).clip(CircleShape).background(a.color).clickable { vm.updateSettings { it.copy(accent = i, dynamicColor = false) } },
                contentAlignment = Alignment.Center,
            ) { if (s.accent == i && !s.dynamicColor) Icon(Icons.Rounded.Check, null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(20.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IntervalPicker(vm: AppViewModel, s: AppSettings) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Intervals.forEach { m ->
            FilterChip(s.intervalMin == m, { vm.updateSettings(reschedule = true) { it.copy(intervalMin = m) } }, label = { Text(intervalLabel(m)) })
        }
    }
}

/** The pages under Settings. [id] is the navigation route part. */
enum class SettingsPage(val id: String, val title: String) {
    DISCOVER("discover", "Discover"),
    LEARNED("learned", "What Discover has learned"),
    ALERTS("alerts", "Alerts & scoring"),
    CHECKING("checking", "Checking & battery"),
    REVIEWS("reviews", "Reviews"),
    LOOK("look", "Appearance"),
    DATA("data", "Data & setup"),
}

/** A row of the Settings home: icon, what is inside, and a one-line summary of how it is set. */
@Composable
private fun HubRow(icon: ImageVector, title: String, summary: String, badge: Boolean = false, onClick: () -> Unit) {
    val h = rememberHaptics()
    Row(Modifier.fillMaxWidth().clickable { h.tap(); onClick() }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = if (badge) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (badge) { Badge(); Spacer(Modifier.width(8.dp)) }
        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PageColumn(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ScreenHeader(title, onBack = onBack)
        content()
    }
}

private fun count(n: Int, word: String) = "$n $word${if (n == 1) "" else "s"}"

/** The Settings home: one short list; each row opens its own page. Stores lives here too. */
@Composable
fun SettingsScreen(vm: AppViewModel, s: AppSettings, onBack: () -> Unit, onPage: (SettingsPage) -> Unit, onStores: () -> Unit) {
    val shell = LocalShell.current
    var verTaps by remember { mutableIntStateOf(0) }
    val ctx = LocalContext.current
    // read from the installed package, so it can never go out of date
    val appVersion = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty() }
    PageColumn("Settings", onBack) {
        val storesOn = Catalog.all.count { it.id !in s.disabledRetailers }
        val waiting = shell.storesNeedingCheck
        SettingsCard {
            HubRow(Icons.Rounded.Storefront, "Stores", if (waiting > 0) "${count(waiting, "store")} waiting for a quick check" else "${count(storesOn, "store")} on, plus your own sites", badge = waiting > 0, onClick = onStores)
        }
        SettingsCard {
            HubRow(Icons.Rounded.AutoAwesome, "Discover", (if (s.personalized) "Personalized" else "Personalization off") + " - " +
                (if (s.hasDiscoverPrefs) count(s.discoverInterests.size, "interest") + " chosen" else "no interests chosen")) { onPage(SettingsPage.DISCOVER) }
            HubRow(Icons.Rounded.NotificationsActive, "Alerts & scoring", "Notifications, thresholds and how deals are scored") { onPage(SettingsPage.ALERTS) }
            HubRow(Icons.Rounded.BatteryChargingFull, "Checking & battery", "Every ${intervalLabel(s.intervalMin)}" + (if (s.wifiOnly) ", Wi-Fi only" else "") + (if (s.quietEnabled) ", quiet hours" else "")) { onPage(SettingsPage.CHECKING) }
            HubRow(Icons.Rounded.RateReview, "Reviews", if (s.reviewChecks) "Checked when you open a deal" else "Only when you ask") { onPage(SettingsPage.REVIEWS) }
        }
        SettingsCard {
            HubRow(Icons.Rounded.Palette, "Appearance", listOf("Follows system", "Light", "Dark")[s.themeMode.coerceIn(0, 2)] + (if (s.haptics) ", haptics on" else "")) { onPage(SettingsPage.LOOK) }
            HubRow(Icons.Rounded.Storage, "Data & setup", "Storage, export and import, self-test") { onPage(SettingsPage.DATA) }
        }
        Text(
            "Price Ping " + appVersion + if (com.dealhunter.app.net.Dev.enabled) "  (developer mode)" else "",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp).clickable {
                verTaps++
                if (verTaps >= 7) {
                    verTaps = 0
                    com.dealhunter.app.net.Dev.enabled = !com.dealhunter.app.net.Dev.enabled
                    vm.message.tryEmit(if (com.dealhunter.app.net.Dev.enabled) "Developer mode on" else "Developer mode off")
                }
            },
        )
    }
}

@Composable
fun SettingsSubScreen(
    vm: AppViewModel, s: AppSettings, page: SettingsPage, onBack: () -> Unit,
    onPage: (SettingsPage) -> Unit, onDiscoverSetup: () -> Unit, onStorage: () -> Unit, onAmazonSignIn: () -> Unit,
) {
    when (page) {
        SettingsPage.DISCOVER -> DiscoverPage(vm, s, onBack, onPage, onDiscoverSetup)
        SettingsPage.LEARNED -> LearnedPage(vm, s, onBack)
        SettingsPage.ALERTS -> AlertsPage(vm, s, onBack)
        SettingsPage.CHECKING -> CheckingPage(vm, s, onBack)
        SettingsPage.REVIEWS -> ReviewsPage(vm, s, onBack, onAmazonSignIn)
        SettingsPage.LOOK -> LookPage(vm, s, onBack)
        SettingsPage.DATA -> DataPage(vm, s, onBack, onStorage)
    }
}

@Composable
private fun LookPage(vm: AppViewModel, s: AppSettings, onBack: () -> Unit) = PageColumn(SettingsPage.LOOK.title, onBack) {
    SettingsCard {
        ThemePickers(vm, s)
        if (Build.VERSION.SDK_INT >= 31) SettingRow("Material You colors", "Use your wallpaper's palette", trailing = { Switch(s.dynamicColor, { c -> vm.updateSettings { it.copy(dynamicColor = c) } }) })
        SettingRow("Pure black (AMOLED)", "Saves battery on OLED screens in dark mode", trailing = { Switch(s.amoled, { c -> vm.updateSettings { it.copy(amoled = c) } }) })
    }
    SettingsCard {
        SettingRow("Haptic feedback", "Gentle clicks on taps, switches, sliders and swipes (follows your phone's touch-feedback setting)", trailing = { Switch(s.haptics, { c -> Haptics.on = true; vm.updateSettings { it.copy(haptics = c) } }) })
        SettingRow("Smooth animations", "Screen transitions, card and score animations. Off = instant", trailing = { Switch(s.animations, { c -> vm.updateSettings { it.copy(animations = c) } }) })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiscoverPage(vm: AppViewModel, s: AppSettings, onBack: () -> Unit, onPage: (SettingsPage) -> Unit, onDiscoverSetup: () -> Unit) {
    val h = rememberHaptics()
    var confirmForget by remember { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    PageColumn(SettingsPage.DISCOVER.title, onBack) {
        SectionTitle("Personalization")
        SettingsCard {
            SettingRow("Personalized Discover",
                "Learns from your searches, alerts, purchases and the deals you open, save or hide, then ranks Discover around them. " +
                    "It stays on this phone and is never sent anywhere. Turning it off deletes what was recorded.",
                trailing = { Switch(s.personalized, { on -> if (on) vm.setPersonalized(true) else confirmOff = true }) })
            if (s.personalized) SettingRow(SettingsPage.LEARNED.title, "See your topics, remove any that are wrong, or start over",
                Modifier.clickable { h.tap(); onPage(SettingsPage.LEARNED) }, trailing = { Icon(Icons.Rounded.ChevronRight, null) })
        }
        SectionTitle("Your choices")
        SettingsCard {
            val names = Discover.interests.filter { it.id in s.discoverInterests }.map { it.label }
            val kw = Discover.splitWords(s.discoverKeywords)
            SettingRow("Interests & preferences",
                if (!s.hasDiscoverPrefs) (if (s.personalized) "None chosen - Discover goes by your activity" else "Not set - Discover shows top deals for everyone")
                else (names.take(3).joinToString(", ") + (if (names.size > 3) " +${names.size - 3}" else "") + (if (kw.isNotEmpty()) (if (names.isEmpty()) "" else " - ") + count(kw.size, "keyword") else "")),
                Modifier.clickable { h.tap(); onDiscoverSetup() }, trailing = { Icon(Icons.Rounded.ChevronRight, null) })
        }
        SectionTitle("Updates")
        SettingsCard {
            Text("Refresh in the background", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                listOf(0 to "Only when opened", 60 to "1 hour", 180 to "3 hours", 360 to "6 hours", 720 to "12 hours").forEach { (m, l) ->
                    FilterChip(s.discoverRefreshMin == m, { vm.updateSettings(reschedule = true) { it.copy(discoverRefreshMin = m) } }, label = { Text(l) })
                }
            }
            SettingRow("Ping me about standouts", "A notification when a new pick scores ${s.discoverNotifyMin}+ (never more than ${s.discoverPerDay} a day)", trailing = { Switch(s.discoverNotify, { c -> vm.updateSettings { it.copy(discoverNotify = c) } }) })
            if (s.discoverNotify) Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
                Row { Text("Standout score", Modifier.weight(1f)); Text("${s.discoverNotifyMin}", color = scoreColor(s.discoverNotifyMin)) }
                Slider(s.discoverNotifyMin.toFloat(), { v -> vm.updateSettings { it.copy(discoverNotifyMin = (v / 5).toInt() * 5) } }, valueRange = 60f..95f, steps = 6)
                Row { Text("Discover pings per day", Modifier.weight(1f)); Text("${s.discoverPerDay}", color = MaterialTheme.colorScheme.primary) }
                Slider(s.discoverPerDay.toFloat(), { v -> vm.updateSettings { it.copy(discoverPerDay = v.toInt()) } }, valueRange = 1f..6f, steps = 4)
            }
        }
        SettingsCard {
            SettingRow("Delete my preferences", "Erase your interests, keywords, deal styles, everything Discover learned, and all saved and hidden picks",
                Modifier.clickable { h.tap(); confirmForget = true }, trailing = { Icon(Icons.Rounded.DeleteForever, null, tint = MaterialTheme.colorScheme.error) })
        }
    }
    if (confirmOff) AlertDialog(
        onDismissRequest = { confirmOff = false },
        title = { Text("Turn off personalization?") },
        text = { Text("Discover goes back to your chosen interests, and the activity it recorded is deleted. Alerts, saved picks and purchases stay.") },
        confirmButton = { TextButton(onClick = { h.reject(); confirmOff = false; vm.setPersonalized(false) }) { Text("Turn off") } },
        dismissButton = { TextButton(onClick = { confirmOff = false }) { Text("Cancel") } },
    )
    if (confirmForget) AlertDialog(
        onDismissRequest = { confirmForget = false }, icon = { Icon(Icons.Rounded.DeleteForever, null) },
        title = { Text("Delete your preferences?") },
        text = { Text("Removes your Discover interests, hobbies and keywords, deal styles, price limit, everything Discover learned (personalization is turned off), and all Discover picks. Alerts, deals and other settings stay.") },
        confirmButton = { TextButton(onClick = { h.reject(); vm.deleteDiscoverPrefs(); confirmForget = false }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
    )
}

/** Everything personalization is going on, in plain words, with a way to remove any of it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LearnedPage(vm: AppViewModel, s: AppSettings, onBack: () -> Unit) {
    val h = rememberHaptics()
    val profile by vm.tasteProfile.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(s.personalized) { if (s.personalized) vm.loadTaste() }
    PageColumn(SettingsPage.LEARNED.title, onBack) {
        val p = profile
        when {
            !s.personalized -> Text("Personalization is off, so nothing is being recorded.", style = MaterialTheme.typography.bodyMedium)
            p == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            p.isEmpty -> Text("Nothing yet. Search for something, create an alert, or open and save a few deals.", style = MaterialTheme.typography.bodyMedium)
            else -> {
                Text("Worked out on this phone from ${count(p.signals, "action")}. Recent ones count more. Tap a topic to remove it.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val topics = p.topTopics(16)
                if (topics.isNotEmpty()) {
                    SectionTitle("Topics")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        topics.forEach { t ->
                            InputChip(selected = false, onClick = { h.reject(); vm.muteTopic(t.term) }, label = { Text(t.term) },
                                trailingIcon = { Icon(Icons.Rounded.Close, "Remove ${t.term}", Modifier.size(16.dp)) })
                        }
                    }
                }
                val cats = p.categories.entries.filter { it.value >= 1.0 }.sortedByDescending { it.value }.take(5)
                if (cats.isNotEmpty()) {
                    SectionTitle("Categories")
                    SettingsCard {
                        val top = cats.first().value
                        cats.forEach { (id, w) ->
                            val i = Discover.interest(id) ?: return@forEach
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Text("${i.emoji} ${i.label}", style = MaterialTheme.typography.bodyLarge)
                                LinearProgressIndicator(progress = { (w / top).toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp).clip(CircleShape),
                                    trackColor = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        }
        if (s.personalized) {
            OutlinedButton(onClick = { confirm = true }) { Text("Clear recorded activity") }
            Text("Your alerts, saved picks, purchases and recent searches also count while you keep them.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Clear recorded activity?") },
        text = { Text("Forgets what you opened, hid, searched and tapped, and restores removed topics. Learning starts again from now.") },
        confirmButton = { TextButton(onClick = { h.reject(); confirm = false; vm.clearActivity() }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}

@Composable
private fun AlertsPage(vm: AppViewModel, s: AppSettings, onBack: () -> Unit) {
    val ctx = LocalContext.current
    PageColumn(SettingsPage.ALERTS.title, onBack) {
        SectionTitle("Notifications")
        SettingsCard {
            Column(Modifier.padding(16.dp)) {
                Row { Text("Max alerts per check", Modifier.weight(1f)); Text("${s.maxNotifsPerRun}", color = MaterialTheme.colorScheme.primary) }
                Slider(s.maxNotifsPerRun.toFloat(), { v -> vm.updateSettings { it.copy(maxNotifsPerRun = v.toInt()) } }, valueRange = 1f..10f, steps = 8)
                Row { Text("Default threshold for new alerts", Modifier.weight(1f)); Text("${s.defaultThreshold}", color = scoreColor(s.defaultThreshold)) }
                Slider(s.defaultThreshold.toFloat(), { v -> vm.updateSettings { it.copy(defaultThreshold = v.toInt()) } }, valueRange = 30f..100f)
                Row { Text("Deals kept per alert", Modifier.weight(1f)); Text("${s.resultsPerAlert}", color = MaterialTheme.colorScheme.primary) }
                Text("How many scored listings each alert keeps and shows (best first). Checks take the same time.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(s.resultsPerAlert.toFloat(), { v -> vm.updateSettings { it.copy(resultsPerAlert = (v / 10).toInt() * 10) } }, valueRange = 10f..100f, steps = 8)
            }
            SettingRow("Upcoming-sale heads-ups", "Ping a few days before big sales (Black Friday, Presidents' Day...) that cover what you watch, and when deal sites announce one", trailing = { Switch(s.saleHeadsUp, { c -> vm.updateSettings { it.copy(saleHeadsUp = c) } }) })
            SettingRow("Sound, vibration & lock screen", "Android notification settings", Modifier.clickable {
                ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            })
        }
        SectionTitle("Scoring weights")
        SettingsCard {
            WeightSlider("Market price", "vs. other stores right now", s.wMarket) { v -> vm.updateSettings { it.copy(wMarket = v) } }
            WeightSlider("Price history", "vs. its own past prices", s.wHistory) { v -> vm.updateSettings { it.copy(wHistory = v) } }
            WeightSlider("Ease of purchase", "stock, shipping, condition, trust", s.wEase) { v -> vm.updateSettings { it.copy(wEase = v) } }
            WeightSlider("Recent price move", "drop since last check", s.wMomentum) { v -> vm.updateSettings { it.copy(wMomentum = v) } }
            TextButton(onClick = { vm.updateSettings { it.copy(wMarket = 40, wHistory = 30, wEase = 20, wMomentum = 10) } }, modifier = Modifier.padding(start = 8.dp)) { Text("Reset to defaults") }
        }
    }
}

@Composable
private fun CheckingPage(vm: AppViewModel, s: AppSettings, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var timeEdit by remember { mutableStateOf<String?>(null) } // "start" | "end"
    val perDay = 1440 / s.intervalMin
    PageColumn(SettingsPage.CHECKING.title, onBack) {
        SectionTitle("Check frequency")
        SettingsCard {
            IntervalPicker(vm, s)
            Text(
                "About $perDay check${if (perDay == 1) "" else "s"} per day. Android may batch runs with other apps to save power, so timing is approximate. 15 min is the system minimum.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        SectionTitle("Battery & data")
        SettingsCard {
            SettingRow("Slow down quiet alerts", "An alert whose results have not changed for a while is checked less often (at most every 3 hours). Any change, edit or big sale brings it back; Check now always checks at once.",
                trailing = { Switch(s.adaptiveChecks, { c -> vm.updateSettings { it.copy(adaptiveChecks = c) } }) })
            SettingRow("Wi-Fi only", "Never use mobile data", trailing = { Switch(s.wifiOnly, { c -> vm.updateSettings(true) { it.copy(wifiOnly = c) } }) })
            SettingRow("Only while charging", "Zero battery impact from checks", trailing = { Switch(s.chargingOnly, { c -> vm.updateSettings(true) { it.copy(chargingOnly = c) } }) })
            SettingRow("Pause in Battery Saver", "Skip checks while Android's Battery Saver is on", trailing = { Switch(s.pauseOnBatterySaver, { c -> vm.updateSettings { it.copy(pauseOnBatterySaver = c) } }) })
            SettingRow("Browser-engine fallback", "If a page is built with JavaScript, load it in a hidden browser. Uses more battery, only when needed", trailing = { Switch(s.allowBrowserFallback, { c -> vm.updateSettings { it.copy(allowBrowserFallback = c) } }) })
            SettingRow("Quiet hours", if (s.quietEnabled) "No checks ${clock(s.quietStart)} - ${clock(s.quietEnd)}" else "Don't check overnight", trailing = { Switch(s.quietEnabled, { c -> vm.updateSettings { it.copy(quietEnabled = c) } }) })
            if (s.quietEnabled) Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { timeEdit = "start" }) { Text("From ${clock(s.quietStart)}") }
                OutlinedButton(onClick = { timeEdit = "end" }) { Text("Until ${clock(s.quietEnd)}") }
            }
            SettingRow("Battery optimization", "Open Android's exemption screen (optional)", Modifier.clickable {
                ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            })
            SettingRow("Run background job now", "Queues the real background worker once (same constraints as scheduled checks)", Modifier.clickable { vm.runBackgroundJobNow() })
        }
        SectionTitle("Background work, last 7 days")
        SettingsCard {
            val w = remember { com.dealhunter.app.engine.WorkLog.week(ctx) }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (w.checks + w.renders + w.skipped == 0) Text("Nothing recorded yet.", style = MaterialTheme.typography.bodyMedium)
                else {
                    Text(if (w.checks == 0) "No background alert checks yet" else "${count(w.checks, "alert check")} in the background, " +
                        (if (w.seconds < 60) "under a minute of work" else "about ${count(Math.round(w.seconds / 60f), "minute")} of work"), style = MaterialTheme.typography.bodyMedium)
                    Text("${count(w.renders, "page")} loaded in the hidden browser (the costly kind, including ones you asked for)", style = MaterialTheme.typography.bodyMedium)
                    if (w.skipped > 0) Text("${count(w.skipped, "check")} skipped because the alert was quiet", style = MaterialTheme.typography.bodyMedium)
                }
                Text("Android does not let an app read its own battery use; the system's figure is one tap below.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SettingRow("Price Ping's battery use", "Open Android's page for this app", Modifier.clickable {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            })
        }
    }
    timeEdit?.let { which -> QuietTimeDialog(vm, s, which) { timeEdit = null } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuietTimeDialog(vm: AppViewModel, s: AppSettings, which: String, onClose: () -> Unit) {
    val init = if (which == "start") s.quietStart else s.quietEnd
    val st = rememberTimePickerState(init / 60, init % 60, false)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (which == "start") "Quiet hours start" else "Quiet hours end") },
        text = { TimePicker(st) },
        confirmButton = { TextButton(onClick = {
            val m = st.hour * 60 + st.minute
            vm.updateSettings { it.copy(quietStart = if (which == "start") m else it.quietStart, quietEnd = if (which == "end") m else it.quietEnd) }
            onClose()
        }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewsPage(vm: AppViewModel, s: AppSettings, onBack: () -> Unit, onAmazonSignIn: () -> Unit) {
    val h = rememberHaptics()
    PageColumn(SettingsPage.REVIEWS.title, onBack) {
        SettingsCard {
            SettingRow("Check reviews when I open a deal", "Reads the product page's reviews and grades them for fake, paid and bot-written reviews", trailing = { Switch(s.reviewChecks, { c -> vm.updateSettings { it.copy(reviewChecks = c) } }) })
            SettingRow("Check the best new deals too", "In the background, at most 2 per check, only stores whose reviews can be read without a browser", trailing = { Switch(s.reviewAuto, { c -> vm.updateSettings { it.copy(reviewAuto = c) } }) })
            val amazonIn = remember(s.amazonReviews) { com.dealhunter.app.net.AmazonAccount.signedIn() }
            SettingRow("Amazon account (optional)",
                if (s.amazonReviews && amazonIn) "Signed in: Amazon's full reviews are read when you check an Amazon product (up to 3 pages, never in the background). Tap to sign out."
                else "Amazon shows full reviews only to signed-in shoppers. Sign in with your own account on Amazon's page; Price Ping never sees your password. Light use, but automated reading is against Amazon's terms - use at your own discretion.",
                Modifier.clickable { h.tap(); if (s.amazonReviews && amazonIn) vm.amazonSignOut() else onAmazonSignIn() },
                trailing = { if (s.amazonReviews && amazonIn) Icon(Icons.Rounded.Logout, "Sign out") else Icon(Icons.Rounded.Login, "Sign in") })
        }
        SectionTitle("Reviews in deal scores")
        SettingsCard {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                listOf(0 to "Off", 1 to "Light", 2 to "Strong").forEach { (w, l) -> FilterChip(s.reviewWeight == w, { vm.setReviewWeight(w) }, label = { Text(l) }) }
            }
            Text(
                when (s.reviewWeight) {
                    0 -> "Review grades are shown but never change a deal's score."
                    1 -> "Untrustworthy reviews lower a deal's score by up to 15% (less when the check had few reviews to go on). Grade A reviews add up to 3%."
                    else -> "Untrustworthy reviews lower a deal's score by up to 35%, and a deal whose reviews look unreliable is never pushed as a notification."
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }
    }
}

@Composable
private fun DataPage(vm: AppViewModel, s: AppSettings, onBack: () -> Unit, onStorage: () -> Unit) {
    val h = rememberHaptics()
    var confirmClear by remember { mutableStateOf(false) }
    var confirmImport by remember { mutableStateOf<android.net.Uri?>(null) }
    var confirmCookies by remember { mutableStateOf(false) }
    val export = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let(vm::exportData) }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri -> confirmImport = uri }
    PageColumn(SettingsPage.DATA.title, onBack) {
        SettingsCard {
            SettingRow("Storage & data", "What Price Ping keeps, its size limit (" + (if (s.storageLimitMb == 0) "auto" else "${s.storageLimitMb} MB") + ") and the daily cleaner", Modifier.clickable { h.tap(); onStorage() }, trailing = { Icon(Icons.Rounded.ChevronRight, null) })
            val dismissedN by vm.dismissedCount.collectAsState(initial = 0)
            SettingRow("Restore dismissed deals", if (dismissedN == 0) "Nothing dismissed" else "$dismissedN dismissed deal(s) stay hidden until you restore them",
                if (dismissedN == 0) Modifier else Modifier.clickable { vm.restoreDismissed() })
            SettingRow("Clear deals & price history", "Scores start fresh and re-learn trends", Modifier.clickable { confirmClear = true })
        }
        SettingsCard {
            SettingRow("Export alerts and settings", "Save a file with your alerts, own sites, saved picks, purchases and preferences. No store keys or sign-ins.",
                Modifier.clickable { h.tap(); export.launch("price-ping-export.json") })
            SettingRow("Import from a file", "Add what an export holds, for a new phone or a reinstall", Modifier.clickable { h.tap(); pick.launch(arrayOf("*/*")) })
            SettingRow("Clear store cookies", "Stores see a new visitor again. Also signs out of Amazon here.", Modifier.clickable { h.tap(); confirmCookies = true })
        }
        SettingsCard {
            SettingRow("Run setup again", "Permissions and first-run guide", Modifier.clickable { vm.updateSettings { it.copy(onboarded = false) } })
            SettingRow("Run self-test", "Simulates stores, captchas and bad data to check the engine", Modifier.clickable { vm.runSelfTest() })
        }
    }

    val testRes by vm.testResults.collectAsState()
    val testRun by vm.testRunning.collectAsState()
    // the self-test takes a few minutes: keep the screen on, so the phone does not lock (and pause the app) half-way
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(testRun) { view.keepScreenOn = testRun; onDispose { view.keepScreenOn = false } }
    if (testRun) AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text("Running self-test...") }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) })
    testRes?.let { res ->
        AlertDialog(
            onDismissRequest = { vm.testResults.value = null },
            title = { Text("Self-test: ${res.count { it.ok }}/${res.size} passed") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                res.forEach { Text((if (it.ok) "PASS  " else "FAIL  ") + it.name + if (!it.ok) " - ${it.detail}" else "", style = MaterialTheme.typography.bodySmall, color = if (it.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error) }
            } },
            confirmButton = { TextButton(onClick = { vm.testResults.value = null }) { Text("Close") } },
        )
    }

    confirmImport?.let { uri ->
        AlertDialog(
            onDismissRequest = { confirmImport = null }, title = { Text("Import this file?") },
            text = { Text("Alerts, own sites, purchases and saved picks you do not have yet are added. Your preferences are replaced by the file's. Only import a file you exported yourself.") },
            confirmButton = { TextButton(onClick = { vm.importData(uri); confirmImport = null }) { Text("Import") } },
            dismissButton = { TextButton(onClick = { confirmImport = null }) { Text("Cancel") } },
        )
    }
    if (confirmCookies) AlertDialog(
        onDismissRequest = { confirmCookies = false }, title = { Text("Clear store cookies?") },
        text = { Text("Stores that asked you to complete a check may ask again, and Amazon in Price Ping is signed out.") },
        confirmButton = { TextButton(onClick = { vm.clearStoreCookies(); confirmCookies = false }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmCookies = false }) { Text("Cancel") } },
    )

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false }, title = { Text("Clear all history?") },
        text = { Text("Removes found deals, the price history used for trend scoring, and what the app has learned about the stores and its checks. Your alerts and settings stay.") },
        confirmButton = { TextButton(onClick = { vm.clearHistory(); confirmClear = false }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
    )
}

@Composable
private fun WeightSlider(title: String, sub: String, value: Int, onChange: (Int) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("${v.toInt()}", color = MaterialTheme.colorScheme.primary)
        }
        Slider(v, { v = it }, onValueChangeFinished = { onChange(v.toInt()) }, valueRange = 0f..100f)
    }
}
