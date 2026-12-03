package com.dealhunter.app.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dealhunter.app.data.AppSettings
import com.dealhunter.app.engine.Discover
import com.dealhunter.app.work.Scheduler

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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: AppViewModel, s: AppSettings, onDiscoverSetup: () -> Unit = {}, onStorage: () -> Unit = {}, onAmazonSignIn: () -> Unit = {}) {
    val ctx = LocalContext.current
    var timeEdit by remember { mutableStateOf<String?>(null) } // "start" | "end"
    var confirmClear by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    val h = rememberHaptics()
    val perDay = 1440 / s.intervalMin

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        ScreenHeader("Settings")

        SectionTitle("Appearance")
        SettingsCard {
            ThemePickers(vm, s)
            if (Build.VERSION.SDK_INT >= 31) SettingRow("Material You colors", "Use your wallpaper's palette", trailing = { Switch(s.dynamicColor, { c -> vm.updateSettings { it.copy(dynamicColor = c) } }) })
            SettingRow("Pure black (AMOLED)", "Saves battery on OLED screens in dark mode", trailing = { Switch(s.amoled, { c -> vm.updateSettings { it.copy(amoled = c) } }) })
        }

        SectionTitle("Interface")
        SettingsCard {
            SettingRow("Haptic feedback", "Gentle clicks on taps, switches, sliders and swipes (follows your phone's touch-feedback setting)", trailing = { Switch(s.haptics, { c -> Haptics.on = true; vm.updateSettings { it.copy(haptics = c) } }) })
            SettingRow("Smooth animations", "Screen transitions, card and score animations. Off = instant", trailing = { Switch(s.animations, { c -> vm.updateSettings { it.copy(animations = c) } }) })
        }

        SectionTitle("Discover")
        SettingsCard {
            val names = Discover.interests.filter { it.id in s.discoverInterests }.map { it.label }
            val kw = Discover.splitWords(s.discoverKeywords)
            SettingRow("Interests & preferences",
                if (!s.hasDiscoverPrefs) "Not set - Discover shows top deals for everyone" else (names.take(3).joinToString(", ") + (if (names.size > 3) " +${names.size - 3}" else "") + (if (kw.isNotEmpty()) (if (names.isEmpty()) "" else " - ") + "${kw.size} keyword${if (kw.size == 1) "" else "s"}" else "")),
                Modifier.clickable { h.tap(); onDiscoverSetup() }, trailing = { Icon(Icons.Rounded.ChevronRight, null) })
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
            SettingRow("Delete my preferences", "Erase your interests, keywords, deal styles, what Discover learned from your taps, and all saved and hidden picks",
                Modifier.clickable { h.tap(); confirmForget = true }, trailing = { Icon(Icons.Rounded.DeleteForever, null, tint = MaterialTheme.colorScheme.error) })
        }

        SectionTitle("Reviews")
        SettingsCard {
            SettingRow("Check reviews when I open a deal", "Reads the product page's reviews and grades them for fake, paid and bot-written reviews", trailing = { Switch(s.reviewChecks, { c -> vm.updateSettings { it.copy(reviewChecks = c) } }) })
            SettingRow("Check the best new deals too", "In the background, at most 2 per check, only stores whose reviews can be read without a browser", trailing = { Switch(s.reviewAuto, { c -> vm.updateSettings { it.copy(reviewAuto = c) } }) })
            val amazonIn = remember(s.amazonReviews) { com.dealhunter.app.net.AmazonAccount.signedIn() }
            SettingRow("Amazon account (optional)",
                if (s.amazonReviews && amazonIn) "Signed in: Amazon's full reviews are read when you check an Amazon product (up to 3 pages, never in the background). Tap to sign out."
                else "Amazon shows full reviews only to signed-in shoppers. Sign in with your own account on Amazon's page; Price Ping never sees your password. Light use, but automated reading is against Amazon's terms - use at your own discretion.",
                Modifier.clickable { h.tap(); if (s.amazonReviews && amazonIn) vm.amazonSignOut() else onAmazonSignIn() },
                trailing = { if (s.amazonReviews && amazonIn) Icon(Icons.Rounded.Logout, "Sign out") else Icon(Icons.Rounded.Login, "Sign in") })
            Text("Reviews in deal scores", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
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
            SettingRow("Wi-Fi only", "Never use mobile data", trailing = { Switch(s.wifiOnly, { c -> vm.updateSettings(true) { it.copy(wifiOnly = c) } }) })
            SettingRow("Only while charging", "Zero battery impact from checks", trailing = { Switch(s.chargingOnly, { c -> vm.updateSettings(true) { it.copy(chargingOnly = c) } }) })
            SettingRow("Pause in Battery Saver", "Skip checks while Android's Battery Saver is on", trailing = { Switch(s.pauseOnBatterySaver, { c -> vm.updateSettings { it.copy(pauseOnBatterySaver = c) } }) })
            SettingRow("Browser-engine fallback", "If a page is built with JavaScript, load it in a hidden browser. Uses more battery, only when needed", trailing = { Switch(s.allowBrowserFallback, { c -> vm.updateSettings { it.copy(allowBrowserFallback = c) } }) })
            SettingRow("Upcoming-sale heads-ups", "Ping a few days before big sales (Black Friday, Presidents' Day...) that cover what you watch, and when deal sites announce one", trailing = { Switch(s.saleHeadsUp, { c -> vm.updateSettings { it.copy(saleHeadsUp = c) } }) })
            SettingRow("Quiet hours", if (s.quietEnabled) "No checks ${clock(s.quietStart)} - ${clock(s.quietEnd)}" else "Don't check overnight", trailing = { Switch(s.quietEnabled, { c -> vm.updateSettings { it.copy(quietEnabled = c) } }) })
            if (s.quietEnabled) Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { timeEdit = "start" }) { Text("From ${clock(s.quietStart)}") }
                OutlinedButton(onClick = { timeEdit = "end" }) { Text("Until ${clock(s.quietEnd)}") }
            }
            SettingRow("Battery optimization", "Open Android's exemption screen (optional)", Modifier.clickable {
                ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            })
        }

        SectionTitle("Notifications")
        SettingsCard {
            Column(Modifier.padding(16.dp)) {
                Row { Text("Deals kept per alert", Modifier.weight(1f)); Text("${s.resultsPerAlert}", color = MaterialTheme.colorScheme.primary) }
                Text("How many scored listings each alert keeps and shows (best first). More means a fuller Deals list; checks take the same time.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(s.resultsPerAlert.toFloat(), { v -> vm.updateSettings { it.copy(resultsPerAlert = (v / 10).toInt() * 10) } }, valueRange = 10f..100f, steps = 8)
                Row { Text("Max alerts per check", Modifier.weight(1f)); Text("${s.maxNotifsPerRun}", color = MaterialTheme.colorScheme.primary) }
                Slider(s.maxNotifsPerRun.toFloat(), { v -> vm.updateSettings { it.copy(maxNotifsPerRun = v.toInt()) } }, valueRange = 1f..10f, steps = 8)
            }
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Row { Text("Default threshold for new alerts", Modifier.weight(1f)); Text("${s.defaultThreshold}", color = scoreColor(s.defaultThreshold)) }
                Slider(s.defaultThreshold.toFloat(), { v -> vm.updateSettings { it.copy(defaultThreshold = v.toInt()) } }, valueRange = 30f..100f)
            }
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

        SectionTitle("Data & setup")
        SettingsCard {
            SettingRow("Storage & data", "What Price Ping keeps, its size limit (" + (if (s.storageLimitMb == 0) "auto" else "${s.storageLimitMb} MB") + ") and the daily cleaner", Modifier.clickable { h.tap(); onStorage() }, trailing = { Icon(Icons.Rounded.ChevronRight, null) })
            SettingRow("Run setup again", "Permissions and first-run guide", Modifier.clickable { vm.updateSettings { it.copy(onboarded = false) } })
            SettingRow("Run self-test", "Simulates stores, captchas and bad data to check the engine", Modifier.clickable { vm.runSelfTest() })
            SettingRow("Run background job now", "Queues the real background worker once (same constraints as scheduled checks)", Modifier.clickable { vm.runBackgroundJobNow() })
            val dismissedN by vm.dismissedCount.collectAsState(initial = 0)
            SettingRow("Restore dismissed deals", if (dismissedN == 0) "Nothing dismissed" else "$dismissedN dismissed deal(s) stay hidden until you restore them",
                if (dismissedN == 0) Modifier else Modifier.clickable { vm.restoreDismissed() })
            SettingRow("Clear deals & price history", "Scores start fresh and re-learn trends", Modifier.clickable { confirmClear = true })
        }
        var verTaps by remember { mutableIntStateOf(0) }
        Text(
            "Price Ping 2.1.6" + if (com.dealhunter.app.net.Dev.enabled) "  (developer mode)" else "",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 16.dp, start = 4.dp).clickable {
                verTaps++
                if (verTaps >= 7) {
                    verTaps = 0
                    com.dealhunter.app.net.Dev.enabled = !com.dealhunter.app.net.Dev.enabled
                    vm.message.tryEmit(if (com.dealhunter.app.net.Dev.enabled) "Developer mode on" else "Developer mode off")
                }
            },
        )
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

    if (confirmForget) AlertDialog(
        onDismissRequest = { confirmForget = false }, icon = { Icon(Icons.Rounded.DeleteForever, null) },
        title = { Text("Delete your preferences?") },
        text = { Text("Removes your Discover interests, hobbies and keywords, deal styles, price limit, what Discover learned from what you opened, saved and hid, and all Discover picks. Alerts, deals and other settings stay.") },
        confirmButton = { TextButton(onClick = { h.reject(); vm.deleteDiscoverPrefs(); confirmForget = false }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
    )

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false }, title = { Text("Clear all history?") },
        text = { Text("Removes found deals and the price history used for trend scoring. Your alerts and settings stay.") },
        confirmButton = { TextButton(onClick = { vm.clearHistory(); confirmClear = false }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
    )

    timeEdit?.let { which ->
        val init = if (which == "start") s.quietStart else s.quietEnd
        val st = rememberTimePickerState(init / 60, init % 60, false)
        AlertDialog(
            onDismissRequest = { timeEdit = null },
            title = { Text(if (which == "start") "Quiet hours start" else "Quiet hours end") },
            text = { TimePicker(st) },
            confirmButton = { TextButton(onClick = {
                val m = st.hour * 60 + st.minute
                vm.updateSettings { it.copy(quietStart = if (which == "start") m else it.quietStart, quietEnd = if (which == "end") m else it.quietEnd) }
                timeEdit = null
            }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { timeEdit = null }) { Text("Cancel") } },
        )
    }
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

