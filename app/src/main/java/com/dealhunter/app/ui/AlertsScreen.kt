package com.dealhunter.app.ui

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
fun ScreenHeader(title: String, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 0.dp, top = 16.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        actions()
    }
}

@Composable
fun AlertsScreen(vm: AppViewModel, s: AppSettings, onEdit: (Long) -> Unit) {
    val alerts by vm.alerts.collectAsState()
    val deals by vm.deals.collectAsState()
    val checking by vm.checking.collectAsState()
    val dups by vm.duplicateGroups.collectAsState()
    val bought by vm.purchases.collectAsState()
    var confirmDelete by remember { mutableStateOf<AlertEntity?>(null) }
    val enabled = alerts.count { it.enabled }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ScreenHeader("Price Ping", if (alerts.isEmpty()) "Set up your first alert" else "$enabled of ${alerts.size} alerts active") {
                    FilledTonalIconButton(onClick = { vm.runNow() }, enabled = !checking && enabled > 0) {
                        if (checking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Rounded.Refresh, "Check now")
                    }
                }
            }
            item { StatusCard(s, alerts) }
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
                AlertCard(
                    a, best = deals.filter { it.alertId == a.id }.maxOfOrNull { it.score },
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

@Composable
private fun StatusCard(s: AppSettings, alerts: List<AlertEntity>) {
    val last = alerts.maxOfOrNull { it.lastCheckedAt } ?: 0L
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Bolt, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Checking every ${intervalLabel(s.intervalMin)}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                val extras = listOfNotNull(
                    if (s.wifiOnly) "Wi-Fi only" else null,
                    if (s.chargingOnly) "charging only" else null,
                    if (s.quietEnabled) "quiet hours on" else null,
                ).joinToString(" - ")
                Text(
                    "Last check ${ago(last)}" + if (extras.isNotEmpty()) " - $extras" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlertCard(
    a: AlertEntity, best: Int?, onToggle: (Boolean) -> Unit, onThreshold: (Int) -> Unit,
    onEdit: () -> Unit, onDelete: () -> Unit, onCheck: () -> Unit, onFixQuery: (String) -> Unit,
) {
    var threshold by remember(a.id, a.minScore) { mutableFloatStateOf(a.minScore.toFloat()) }
    var menu by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onEdit),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("\"${a.query}\"", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (best != null) { ScoreRing(best, 44.dp, 5.dp); Spacer(Modifier.width(8.dp)) }
                Switch(checked = a.enabled, onCheckedChange = onToggle)
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) }, onClick = { menu = false; onEdit() })
                        DropdownMenuItem(text = { Text("Check now") }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) }, onClick = { menu = false; onCheck() })
                        DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) }, onClick = { menu = false; onDelete() })
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
                a.maxPrice?.let { SuggestionChip(onClick = onEdit, label = { Text("<= ${money(it)}") }) }
                if (a.condition != "ANY") SuggestionChip(onClick = onEdit, label = { Text(a.condition.lowercase().replaceFirstChar { it.uppercase() }) })
                SuggestionChip(onClick = onEdit, label = { Text(sensitivityName(a.sensitivity)) })
                if (!a.soundUri.isNullOrBlank()) SuggestionChip(onClick = onEdit, label = { Text(if (a.soundUri == com.dealhunter.app.work.Notifier.SILENT) "Silent" else "Custom sound") })
                SuggestionChip(onClick = onEdit, label = { Text(if (a.retailerIds.isEmpty()) "All stores" else "${a.retailerIds.size} store(s)") })
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Notify me at score", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text("${threshold.toInt()}+", style = MaterialTheme.typography.titleSmall, color = scoreColor(threshold.toInt()))
            }
            Slider(
                value = threshold, onValueChange = { threshold = it },
                onValueChangeFinished = { onThreshold(threshold.toInt()) },
                valueRange = 30f..100f,
            )
            a.hint?.takeIf { '|' in it }?.let { hint ->
                val msg = hint.substringBefore('|'); val fix = hint.substringAfter('|')
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.tertiaryContainer).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    TextButton(onClick = { onFixQuery(fix) }) { Text("Use it") }
                }
            }
            Text(
                if (a.lastError != null) "Last check: ${a.lastError}" else if (best == null && a.lastCheckedAt > 0) "Checked ${ago(a.lastCheckedAt)} - no matching listings yet (try loosening filters)" else "Checked ${ago(a.lastCheckedAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = if (a.lastError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
