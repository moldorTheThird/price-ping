package com.dealhunter.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.dealhunter.app.data.AppSettings
import com.dealhunter.app.engine.StoragePolicy
import com.dealhunter.app.engine.StoragePolicy.size

/** What Price Ping stores on the phone, the limit it keeps to, and a clean-up button. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StorageScreen(vm: AppViewModel, s: AppSettings, onBack: () -> Unit) {
    val u by vm.storage.collectAsState()
    val busy by vm.storageRunning.collectAsState()
    val h = rememberHaptics()
    LaunchedEffect(Unit) { vm.loadStorage() }
    LaunchedEffect(busy) { if (!busy) vm.loadStorage() }
    val last = remember(busy, u) { vm.lastCleanup() }
    val alerts by vm.alerts.collectAsState()
    val limit = StoragePolicy.limitMb(s.storageLimitMb, alerts.size)
    val caps = remember(limit, s.resultsPerAlert) { StoragePolicy.caps(limit, s.resultsPerAlert) }
    androidx.activity.compose.BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { h.tap(); onBack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Storage & data", style = MaterialTheme.typography.titleLarge)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val usage = u
                    if (usage == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else {
                        val frac by animateFloatAsState(usage.fraction.toFloat().coerceIn(0f, 1f), tween(Motion.ms(700)), label = "usage")
                        Text("${size(usage.managed)} of ${usage.limitMb} MB" + if (s.storageLimitMb == StoragePolicy.AUTO) " (auto)" else "", style = MaterialTheme.typography.headlineSmall)
                        LinearProgressIndicator(
                            progress = { frac }, modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)),
                            color = if (usage.fraction > 0.8) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        )
                        Text(
                            if (usage.fraction > 0.9) "Near the limit: the next clean-up removes old data sooner (never what your alerts are showing)."
                            else "Well within the limit. The cleaner tidies up once a day while the phone is idle.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            u?.let { usage ->
                SectionTitle("What's stored")
                SettingsCard {
                    Line("Database", size(usage.dbBytes), usage.rows.entries.joinToString(" - ") { "${it.value} ${it.key.lowercase()}" })
                    Line("Cache", size(usage.cacheBytes), "Store pages and scripts the hidden browser loaded; trimmed to ${size(caps.cacheBytes)} after every check and when you leave the app")
                    Line("Settings & files", size(usage.filesBytes + usage.prefsBytes), "Your settings, alerts' state and store pauses")
                    if (usage.devBytes > 0) Line("Developer captures", size(usage.devBytes), "Saved store pages (developer mode); capped at ${size(caps.devFilesBytes)}")
                    Line("Photos in memory", size(usage.imageMemBytes), "Not stored: freed when Android needs memory")
                    Line("Browser sign-ins", size(usage.webBytes), "Cookies from \"Verify in browser\" - not counted or trimmed, so stores stay verified")
                }
            }
            SectionTitle("Storage limit")
            SettingsCard {
                FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StoragePolicy.LIMITS_MB.forEach { mb ->
                        FilterChip(s.storageLimitMb == mb, { vm.updateSettings { it.copy(storageLimitMb = mb) } },
                            label = { Text(if (mb == StoragePolicy.AUTO) "Auto (${StoragePolicy.limitMb(0, alerts.size)} MB)" else "$mb MB") })
                    }
                }
                Text(
                    "Auto grows with your alerts (60 MB + 10 MB per alert). The limit only decides how soon OLD data goes: what your alerts are showing, " +
                        "the last 30 days of price history, saved picks, alerts and settings are never removed to save space.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp),
                )
            }
            SectionTitle("What the cleaner removes")
            SettingsCard {
                Text(
                    "Once a day, while the phone is idle:\n" +
                        "- deals no store has shown for ${caps.inactiveDays} days, and paused alerts' deals not seen for ${caps.pausedDays} days\n" +
                        "- price history of listings that no longer exist (after ${caps.orphanHistoryDays} days); older history is thinned to each day's, then each week's, low and high, and nothing is older than ${caps.priceDays} days\n" +
                        "- everything left by deleted alerts\n" +
                        "- Discover posts gone from the feeds for ${caps.discoverDays} days (saved picks stay), \"not interested\" after ${caps.hiddenDays} days\n" +
                        "- review checks after ${caps.reviewDays} days, or ${caps.orphanReviewDays} days after their deal is gone\n" +
                        "- purchases you're done with (claimed, or window closed) after 180 days; ones still being watched are never removed\n" +
                        "Per alert: up to ${caps.listingsPerAlert} deals and ${"%,d".format(caps.dismissalsPerAlert)} dismissals remembered.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
                )
            }
            SectionTitle("Clean-up")
            SettingsCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        last?.let { r ->
                            "Last clean-up ${ago(r.at)}: " + (if (r.rows == 0 && r.bytes < 1024) "nothing to remove." else "${r.rows} rows, ${size(r.bytes)} freed" + (if (r.notes.isNotEmpty()) " (${r.notes.joinToString(", ")})" else "") + ".")
                        } ?: "No clean-up yet - one runs after the first background check of the day.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(onClick = { h.confirm(); vm.cleanUpNow() }, enabled = !busy) {
                        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Icon(Icons.Rounded.CleaningServices, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp)); Text(if (busy) "Cleaning up..." else "Clean up now")
                    }
                }
            }
        }
    }
}

@Composable
private fun Line(title: String, value: String, sub: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}
