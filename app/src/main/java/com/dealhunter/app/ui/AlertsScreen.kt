package com.dealhunter.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import com.dealhunter.app.data.*
import com.dealhunter.app.engine.SaleCalendar
import com.dealhunter.app.engine.SaleHeadsUp
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun AlertsScreen(vm: AppViewModel, s: AppSettings, onEdit: (Long) -> Unit) {
    val alerts by vm.alerts.collectAsState()
    val deals by vm.deals.collectAsState()
    val checking by vm.checking.collectAsState()
    val dups by vm.duplicateGroups.collectAsState()
    val bought by vm.purchases.collectAsState()
    var confirmDelete by remember { mutableStateOf<AlertEntity?>(null) }
    val enabled = alerts.count { it.enabled }
    val shell = LocalShell.current
    val context = LocalContext.current

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ScreenHeader("Alerts", if (alerts.isEmpty()) "Set up your first alert" else checkingLine(s, alerts)) {
                    IconButton(onClick = { vm.runNow() }, enabled = !checking && enabled > 0) {
                        if (checking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Rounded.Refresh, "Check now")
                    }
                    SettingsGear()
                }
            }
            if (shell.storesNeedingCheck > 0) item { StoreCheckCard(shell) }
            if (dups.isNotEmpty()) item { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { DuplicateAlertsCard(vm, dups, alerts) } }
            if (bought.isNotEmpty()) item { BoughtCard(vm, bought) }
            if (s.saleHeadsUp && alerts.isNotEmpty()) item { UpcomingCard(alerts) }
            if (alerts.isEmpty()) item {
                EmptyState(
                    Icons.Rounded.NotificationsActive, "No alerts yet",
                    "Tell Price Ping what to watch. It will score every listing and ping you only when a real deal shows up.",
                ) { Button(onClick = { onEdit(-1) }) { Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(8.dp)); Text("Create alert") } }
            }
            items(alerts, key = { it.id }) { a ->
                val quietWait = if (s.adaptiveChecks && a.enabled) remember(a.id, a.lastCheckedAt, s.intervalMin) {
                    com.dealhunter.app.engine.Pacing.dueAfterMin(s.intervalMin, com.dealhunter.app.engine.PaceStore.quiet(context, a.id))
                } else s.intervalMin
                AlertCard(
                    a, slowedTo = quietWait.takeIf { it > s.intervalMin }, best = deals.filter { it.alertId == a.id && it.inStock }.maxOfOrNull { it.score },
                    noneOrderable = deals.filter { it.alertId == a.id }.let { l -> l.isNotEmpty() && l.none { it.inStock } },
                    onToggle = { vm.setAlertEnabled(a.id, it) },
                    onThreshold = { vm.setThreshold(a.id, it) },
                    onEdit = { onEdit(a.id) }, onDelete = { confirmDelete = a },
                    onCheck = { vm.runNow(a.id) },
                    onFixQuery = { vm.fixAlertQuery(a, it) },
                )
            }
        }
        ExtendedFloatingActionButton(
            onClick = { onEdit(-1) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
            icon = { Icon(Icons.Rounded.Add, null) }, text = { Text("New alert") },
        )
    }

    confirmDelete?.let { a ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete \"${a.name}\"?") },
            text = { Text("Its found deals and price history will be removed too.") },
            confirmButton = { TextButton(onClick = { vm.deleteAlert(a.id); confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

/** "Coming up": big yearly sales that cover what is being watched, plus sale announcements found in the deal feeds. */
@Composable
private fun UpcomingCard(alerts: List<AlertEntity>) {
    val ctx = LocalContext.current
    val uri = LocalUriHandler.current
    val today = remember { LocalDate.now() }
    val events = remember(alerts) { SaleCalendar.upcoming(today, 30).filter { e -> alerts.any { SaleCalendar.relevant(e, it.query) } }.take(3) }
    val posts = remember(alerts) { SaleHeadsUp.savedUpcoming(ctx).filter { p -> alerts.any { SaleHeadsUp.matches(it, p) } }.take(3) }
    if (events.isEmpty() && posts.isEmpty()) return
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Event, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Spacer(Modifier.width(8.dp))
                Text("Coming up", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            events.forEach { e ->
                val d = e.daysUntilStart(today)
                val whenText = if (e.runningOn(today)) "on now, until ${SaleCalendar.dateText(e.end)}" else if (d == 1L) "starts tomorrow" else "starts ${SaleCalendar.dateText(e.start)} (in $d days)"
                Text(e.name + " - " + whenText + if (e.estimated) " (usual dates)" else "", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            posts.forEach { p ->
                val day = SaleCalendar.dateText(java.time.Instant.ofEpochMilli(p.startsAt).atZone(ZoneId.systemDefault()).toLocalDate())
                Text(
                    "$day - ${p.title}" + (p.price?.let { " ~$%,.0f".format(it) } ?: "") + (p.store?.let { " at $it" } ?: "") + " (community-reported)",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.clickable { runCatching { uri.openUri(p.url) } },
                )
            }
        }
    }
}

/** "1 of 1 on - every 1 hour - checked 5m ago": the checking status in one line under the title. */
private fun checkingLine(s: AppSettings, alerts: List<AlertEntity>): String {
    val last = alerts.maxOfOrNull { it.lastCheckedAt } ?: 0L
    return listOfNotNull(
        "${alerts.count { it.enabled }} of ${alerts.size} on",
        "every ${intervalLabel(s.intervalMin)}",
        "checked ${ago(last)}",
        if (s.wifiOnly) "Wi-Fi only" else null,
        if (s.chargingOnly) "charging only" else null,
        if (s.quietEnabled) "quiet hours" else null,
    ).joinToString(" \u00b7 ")
}

@Composable
private fun StoreCheckCard(shell: Shell) {
    val h = rememberHaptics()
    Card(
        Modifier.fillMaxWidth().clickable { h.tap(); shell.openStores() },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Public, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Spacer(Modifier.width(12.dp))
            Text(
                if (shell.storesNeedingCheck == 1) "A store is waiting for a quick human check" else "${shell.storesNeedingCheck} stores are waiting for a quick human check",
                Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
        }
    }
}

/**
 * One alert at a glance: name, what it filters, its best score and on/off. The notify-at slider is tucked behind its own
 * button so a list of alerts stays short.
 */
@Composable
private fun AlertCard(
    a: AlertEntity, slowedTo: Int?, best: Int?, noneOrderable: Boolean, onToggle: (Boolean) -> Unit, onThreshold: (Int) -> Unit,
    onEdit: () -> Unit, onDelete: () -> Unit, onCheck: () -> Unit, onFixQuery: (String) -> Unit,
) {
    var threshold by remember(a.id, a.minScore) { mutableFloatStateOf(a.minScore.toFloat()) }
    var menu by remember { mutableStateOf(false) }
    var tune by remember(a.id) { mutableStateOf(false) }
    val h = rememberHaptics()
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onEdit),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp).animateContentSize(tween(Motion.ms(220)))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val filters = listOfNotNull(
                        a.query.takeIf { !it.equals(a.name, true) }?.let { "\"$it\"" },
                        a.maxPrice?.let { "up to ${money(it)}" },
                        a.targetPrice?.let { "tell me at ${money(it)}" },
                        if (a.condition != "ANY") a.condition.lowercase().replaceFirstChar { it.uppercase() } else null,
                        if (a.retailerIds.isEmpty()) "All stores" else "${a.retailerIds.size} store(s)",
                        sensitivityName(a.sensitivity),
                        if (a.soundUri.isNullOrBlank()) null else if (a.soundUri == com.dealhunter.app.work.Notifier.SILENT) "Silent" else "Custom sound",
                    ).joinToString(" \u00b7 ")
                    Text(filters, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                if (best != null) { ScoreRing(best, 44.dp, 5.dp); Spacer(Modifier.width(12.dp)) }
                Switch(checked = a.enabled, onCheckedChange = onToggle)
                Spacer(Modifier.width(8.dp))
            }
            a.hint?.takeIf { '|' in it }?.let { hint ->
                val msg = hint.substringBefore('|'); val fix = hint.substringAfter('|')
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 8.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.tertiaryContainer).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    TextButton(onClick = { onFixQuery(fix) }) { Text("Use it") }
                }
            }
            slowedTo?.let {
                Text("Nothing has changed lately, so it is checked every ${intervalLabel(it)} for now.", Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (a.lastError != null) "Last check: ${a.lastError}" else if (noneOrderable) "Checked ${ago(a.lastCheckedAt)} - nothing you can order right now" else if (best == null && a.lastCheckedAt > 0) "Checked ${ago(a.lastCheckedAt)} - nothing matched yet (try loosening filters)" else "Checked ${ago(a.lastCheckedAt)}",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (a.lastError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = { h.tap(); tune = !tune }) {
                    Text("Notify at ${threshold.toInt()}+", color = scoreColor(threshold.toInt()))
                    Icon(if (tune) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = scoreColor(threshold.toInt()))
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) }, onClick = { menu = false; onEdit() })
                        DropdownMenuItem(text = { Text("Check now") }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) }, onClick = { menu = false; onCheck() })
                        DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) }, onClick = { menu = false; onDelete() })
                    }
                }
            }
            if (tune) Slider(
                value = threshold, onValueChange = { threshold = it },
                onValueChangeFinished = { onThreshold(threshold.toInt()) },
                valueRange = 30f..100f, modifier = Modifier.padding(end = 8.dp),
            )
        }
    }
}
