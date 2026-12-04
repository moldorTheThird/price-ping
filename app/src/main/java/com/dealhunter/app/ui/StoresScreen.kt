package com.dealhunter.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.dealhunter.app.data.*
import com.dealhunter.app.net.Providers
import com.dealhunter.app.net.Cooldown
import java.net.URLEncoder
import com.dealhunter.app.net.Quota
import kotlinx.coroutines.launch

/** The store's real search-results page (where bot checks actually appear), using one of the user's alert searches. */
fun verifyUrl(template: String, alerts: List<AlertEntity>): String {
    val q = alerts.firstOrNull { it.enabled && it.query.isNotBlank() }?.query ?: "laptop"
    return template.replace("{query}", URLEncoder.encode(q.take(100), "UTF-8"))
}

@Composable
fun StoresScreen(vm: AppViewModel, s: AppSettings, onBack: () -> Unit, onSite: (Long) -> Unit, onVerify: (String, String) -> Unit) {
    val blocked by vm.blocked.collectAsState()
    val keyState by com.dealhunter.app.net.ApiKeys.accepted.collectAsState()
    val alertList by vm.alerts.collectAsState()
    LaunchedEffect(Unit) { vm.refreshBlocked() }
    val sites by vm.sites.collectAsState()
    var credFor by remember { mutableStateOf<RetailerDef?>(null) }
    var openStore by rememberSaveable { mutableStateOf<String?>(null) }
    val h = rememberHaptics()
    val context = androidx.compose.ui.platform.LocalContext.current
    // stores waiting for a check come first, the simulated Demo Store last
    val ordered = remember(blocked) { Catalog.all.sortedBy { if (it.id in blocked) 0 else if (it.kind == Kind.DEMO) 2 else 1 } }

    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenHeader("Stores", "Where Price Ping looks - tap a store for details", onBack = onBack) }
        items(ordered, key = { it.id }) { r ->
            val on = r.id !in s.disabledRetailers
            val src = Providers.forRetailer(r, s)
            val apiOn = r.kind == Kind.API && r.id in s.apiEnabled
            val ready = src != null
            val viaGoogle = src != null && src.provider == null
            val paused = on && Cooldown.blocked(r.id)
            val needsV = on && r.id in blocked
            Card(
                Modifier.fillMaxWidth().clickable { h.tap(); openStore = if (openStore == r.id) null else r.id },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                val expanded = openStore == r.id
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp).animateContentSize(tween(Motion.ms(220)))) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Dot(Color(r.brandColor), 14.dp); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    paused && Cooldown.unreadable(r.id) -> "Site won't show results to the app - nothing to verify. Retrying ${Cooldown.untilText(r.id)}" + (if (com.dealhunter.app.net.cseFor(r.domain, s) != null) " (Google lookup active)" else "; set up the Google lookup to cover it")
                                    paused -> "Paused after a bot check until ${Cooldown.untilText(r.id)}"
                                    needsV -> "Needs a quick human check - tap Verify in browser"
                                    r.kind == Kind.DEMO -> "Simulated data"
                                    r.id == "feeds" -> "Public deal feeds - no setup"
                                    viaGoogle -> "Using Google price lookup"
                                    r.kind == Kind.WEB || r.searchUrl != null && !apiOn -> "Web page reader (+ Google lookup if set up)"
                                    apiOn && ready -> when (keyState[r.id]) {
                                        true -> "Official API connected"
                                        false -> "${r.name} rejected these keys - tap, then Edit keys"
                                        null -> "Official API on - keys saved, not tried yet"
                                    }
                                    apiOn -> "API key needed"
                                    else -> "Not available"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (apiOn && (!ready || keyState[r.id] == false)) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(on, modifier = Modifier.semantics { contentDescription = "Check ${r.name}" }, onCheckedChange = { c -> vm.updateSettings { it.copy(disabledRetailers = if (c) it.disabledRetailers - r.id else it.disabledRetailers + r.id) } })
                    }
                    // answering, but with nothing, search after search: say so instead of looking fine
                    if (on && !paused && r.kind != Kind.DEMO && remember(r.id) { com.dealhunter.app.engine.HealthStore.silent(context, r.id) }) Text(
                        "No listings from the last few searches, though it used to work: its page layout may have changed.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp),
                    )
                    if (expanded) Text(r.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    if (expanded && r.kind == Kind.API) {
                        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Use official API", style = MaterialTheme.typography.bodyLarge)
                                Text("Needs your own free keys. Off = page reader + Google lookup.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(apiOn, { c -> vm.updateSettings { it.copy(apiEnabled = if (c) it.apiEnabled + r.id else it.apiEnabled - r.id) } })
                        }
                    }
                    if (r.searchUrl != null && !apiOn && needsV) {
                        Text("Complete the check on the page, then press Done. Price Ping re-checks your alerts straight away.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                        OutlinedButton(onClick = { onVerify(verifyUrl(r.searchUrl, alertList), r.id) }, modifier = Modifier.padding(top = 8.dp)) {
                            Icon(Icons.Rounded.Public, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Verify in browser")
                        }
                    }
                    if (expanded && r.fields.isNotEmpty() && (r.kind != Kind.API || apiOn)) {
                        OutlinedButton(onClick = { credFor = r }, modifier = Modifier.padding(top = 8.dp)) {
                            Icon(Icons.Rounded.Link, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(if (ready) "Edit keys" else "Add keys")
                        }
                    }
                }
            }
        }
        item {
            val gOk = s.cred("google", "api_key").isNotBlank() && s.cred("google", "cx").isNotBlank()
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Google price lookup (free backup)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (gOk) "Connected - ${Quota.used()}/95 lookups used today. Used automatically when a store can't be read directly, and it lets stores without API keys work at all."
                        else "When a store blocks the page reader or has no key, this asks Google (official free API, 100/day) for that store's price instead.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                    )
                    OutlinedButton(onClick = { credFor = Catalog.google }, modifier = Modifier.padding(top = 8.dp)) { Text(if (gOk) "Edit keys" else "Set up") }
                }
            }
        }
        item {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Custom sites", Modifier.weight(1f))
                FilledTonalButton(onClick = { onSite(-1) }) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Add site")
                }
            }
        }
        if (sites.isEmpty()) item {
            Text(
                "Add any shop that has a search page. A short guided setup walks you through it and tests the result.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        items(sites, key = { "site${it.id}" }) { site ->
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(site.name, style = MaterialTheme.typography.titleMedium)
                        Text(site.searchUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        if ("site:${site.id}" in blocked) Text("Needs a quick human check - tap the globe", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                    Switch(site.enabled, { vm.setSiteEnabled(site.id, it) })
                    if ("site:${site.id}" in blocked) IconButton(onClick = { onVerify(verifyUrl(site.searchUrl, alertList), "site:${site.id}") }) { Icon(Icons.Rounded.Public, "Verify in browser") }
                    IconButton(onClick = { onSite(site.id) }) { Icon(Icons.Rounded.Edit, "Edit") }
                    IconButton(onClick = { vm.deleteSite(site.id) }) { Icon(Icons.Rounded.Delete, "Delete") }
                }
            }
        }
    }

    credFor?.let { r -> CredsDialog(r, s, onDismiss = { credFor = null }) { values ->
        if (r.id == "google") com.dealhunter.app.net.Cooldown.clear("google")
        vm.updateSettings { st -> st.copy(creds = st.creds.filterKeys { !it.startsWith("cred_${r.id}_") } + values.mapKeys { "cred_${r.id}_${it.key}" }) }
        vm.checkKeys(r.id, values)
        credFor = null
    } }
}

@Composable
private fun CredsDialog(r: RetailerDef, s: AppSettings, onDismiss: () -> Unit, onSave: (Map<String, String>) -> Unit) {
    val values = remember { mutableStateMapOf<String, String>().apply { r.fields.forEach { put(it.key, s.cred(r.id, it.key)) } } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${r.name} API keys") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(r.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                r.fields.forEach { f ->
                    OutlinedTextField(
                        values[f.key].orEmpty(), { values[f.key] = it.trim() }, label = { Text(f.label) },
                        singleLine = !f.multiline, minLines = if (f.multiline) 4 else 1,
                        visualTransformation = if (f.secret && !f.multiline) PasswordVisualTransformation() else VisualTransformation.None,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(values.toMap()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

