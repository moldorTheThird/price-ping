package com.dealhunter.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dealhunter.app.data.AlertEntity
import com.dealhunter.app.data.ListingEntity
import com.dealhunter.app.data.PurchaseEntity
import com.dealhunter.app.engine.AlertDedupe
import com.dealhunter.app.engine.BuyAdvice
import com.dealhunter.app.engine.OtherStores
import com.dealhunter.app.engine.PriceProtection

private val Green = Color(0xFF16A34A)
private val Amber = Color(0xFFD97706)

private fun kindOf(p: PurchaseEntity) = runCatching { PriceProtection.Kind.valueOf(p.kind) }.getOrDefault(PriceProtection.Kind.RETURN)
private fun statusOf(p: PurchaseEntity, now: Long = System.currentTimeMillis()) =
    PriceProtection.status(kindOf(p), p.paid, p.boughtAt, p.windowDays, p.lastPrice, p.lowest, p.status == "claimed", now)
private fun stateColor(s: PriceProtection.State): Color = when (s) {
    PriceProtection.State.DROPPED -> Green
    PriceProtection.State.WATCHING -> Color(0xFF2563EB)
    PriceProtection.State.CLAIMED -> Green
    PriceProtection.State.ENDED -> Color(0xFF64748B)
}

// ───────────────────────────── duplicate alerts ─────────────────────────────

/** "These alerts watch the same thing": merge them into one (deals and price history kept) or put it off. */
@Composable
fun DuplicateAlertsCard(vm: AppViewModel, groups: List<AlertDedupe.Group>, alerts: List<AlertEntity>) {
    var merging by remember { mutableStateOf<AlertDedupe.Group?>(null) }
    val h = rememberHaptics()
    groups.take(3).forEach { g ->
        val members = g.ids.mapNotNull { id -> alerts.firstOrNull { it.id == id } }
        if (members.size < 2) return@forEach
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CopyAll, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                    Spacer(Modifier.width(8.dp))
                    Text(if (g.kind == AlertDedupe.Kind.SAME) "Duplicate alerts" else "Alerts watching the same thing",
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                }
                Text(
                    if (g.kind == AlertDedupe.Kind.SAME) "\"${members.first().name}\" is set up ${members.size} times with the same settings. Each copy checks the stores and pings you separately."
                    else "${members.size} alerts search for \"${members.first().query}\" with different settings (${g.differences.joinToString("; ")}).",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { h.tap(); merging = g }) { Text("Merge into one") }
                    TextButton(onClick = { h.tick(); vm.notNowDuplicates(g) }) { Text("Not now") }
                }
            }
        }
    }
    merging?.let { g -> MergeDialog(vm, g, alerts.filter { it.id in g.ids }.sortedBy { g.ids.indexOf(it.id) }) { merging = null } }
}

@Composable
private fun MergeDialog(vm: AppViewModel, g: AlertDedupe.Group, members: List<AlertEntity>, onDismiss: () -> Unit) {
    // the oldest alert has the longest price history, so it is the default to keep
    var keep by remember { mutableLongStateOf(g.ids.first()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Merge ${members.size} alerts?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (g.kind == AlertDedupe.Kind.SAME) "One alert stays. The found deals, price history and dismissed deals of all of them are kept."
                    else "Pick the settings to keep. The found deals, price history and dismissed deals of all of them are kept.",
                    style = MaterialTheme.typography.bodyMedium)
                members.forEach { a ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).selectable(keep == a.id) { keep = a.id }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = keep == a.id, onClick = { keep = a.id })
                        Column(Modifier.weight(1f)) {
                            Text(a.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(AlertDedupe.describe(a.toDedupe()) + " - since " + java.text.SimpleDateFormat("MMM d", java.util.Locale.US).format(java.util.Date(a.createdAt)),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.mergeAlerts(g, keep); onDismiss() }) { Text("Merge") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ───────────────────────────── purchases ─────────────────────────────

/** Alerts tab: what the user bought and Price Ping is still watching (and recently finished ones). */
@Composable
fun BoughtCard(vm: AppViewModel, purchases: List<PurchaseEntity>) {
    val now = remember(purchases) { System.currentTimeMillis() }
    val shown = purchases.filter { it.status == "watching" || now - it.boughtAt < 45L * 86_400_000 }.take(6)
    if (shown.isEmpty()) return
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.ShoppingBag, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("Bought", style = MaterialTheme.typography.titleSmall)
                    Text("Watched for a price drop while you can still claim it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            shown.forEach { p ->
                val st = statusOf(p, now)
                Row(Modifier.fillMaxWidth().clickable { vm.purchaseOpen.value = p }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    NetImage(p.imageUrl, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)), maxPx = 160, description = p.title)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${money(p.paid)} at ${p.retailerName}" + (if (st.state == PriceProtection.State.WATCHING || st.state == PriceProtection.State.DROPPED) " - ${st.daysLeft} day${if (st.daysLeft == 1) "" else "s"} left" else ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(st.headline, style = MaterialTheme.typography.labelMedium, color = stateColor(st.state), fontWeight = if (st.state == PriceProtection.State.DROPPED) FontWeight.SemiBold else null,
                        maxLines = 2, modifier = Modifier.widthIn(max = 130.dp))
                }
            }
        }
    }
}

/** One purchase: where the price is now, how long is left, and exactly how to claim. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PurchaseSheet(vm: AppViewModel, p0: PurchaseEntity, onClose: () -> Unit) {
    val all by vm.purchases.collectAsState()
    val p = all.firstOrNull { it.id == p0.id } ?: p0
    val ctx = LocalContext.current
    val h = rememberHaptics()
    val checking by vm.purchaseChecking.collectAsState()
    val pol = remember(p.retailerId) { PriceProtection.policyFor(p.retailerId, p.retailerName) }
    val st = statusOf(p)
    var editDays by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NetImage(p.imageUrl, Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)), maxPx = 240, description = p.title)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text("Bought at ${p.retailerName} on ${java.text.SimpleDateFormat("MMM d", java.util.Locale.US).format(java.util.Date(p.boughtAt))} for ${money(p.paid)}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = stateColor(st.state).copy(alpha = 0.12f)), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(st.headline, style = MaterialTheme.typography.titleMedium, color = stateColor(st.state))
                    Text(st.detail, style = MaterialTheme.typography.bodyMedium)
                    if (checking) Text("Checking ${p.retailerName} now...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else if (p.lastCheckedAt > 0) Text("Last checked ${ago(p.lastCheckedAt)}" + (p.lastPrice?.let { ": ${money(it)}" } ?: "") + (p.lowest?.takeIf { it < p.paid - 0.005 }?.let { " - lowest seen ${money(it)}" } ?: ""),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    p.lastError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            }
            Text(if (pol.kind == PriceProtection.Kind.ADJUST) "How to get the difference back" else "How to get the lower price", style = MaterialTheme.typography.titleSmall)
            Text(pol.howTo, style = MaterialTheme.typography.bodyMedium)
            Text(pol.summary + " Store rules change: check ${p.retailerName}'s terms before you rely on the window.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (p.status == "watching") Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Watching for ${p.windowDays} days after purchase", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { editDays = true }) { Text("Change") }
            }
            FlowRowButtons {
                Button(onClick = { h.tap(); runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) {
                    Icon(Icons.Rounded.Public, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Open ${p.retailerName.take(16)}")
                }
                if (p.status == "watching") OutlinedButton(onClick = { h.tick(); vm.checkPurchase(p) }, enabled = !checking) {
                    if (checking) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Check now")
                }
                if (st.state == PriceProtection.State.DROPPED) FilledTonalButton(onClick = { h.confirm(); vm.claimPurchase(p) }) { Text("I claimed it") }
                TextButton(onClick = { confirmDelete = true }) { Text(if (p.status == "watching") "Stop watching" else "Remove") }
            }
        }
    }
    if (editDays) {
        var t by remember { mutableStateOf(p.windowDays.toString()) }
        AlertDialog(onDismissRequest = { editDays = false }, title = { Text("Days to watch") },
            text = {
                Column {
                    Text("How many days after buying ${p.retailerName} adjusts prices or takes returns for you (members often get longer).", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(t, { t = it.filter(Char::isDigit).take(3) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton(onClick = { t.toIntOrNull()?.takeIf { it in 1..365 }?.let { vm.updatePurchase(p.copy(windowDays = it)) }; editDays = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editDays = false }) { Text("Cancel") } })
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text(if (p.status == "watching") "Stop watching this purchase?" else "Remove this purchase?") },
        text = { Text("Price Ping won't tell you if ${p.retailerName} drops the price.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deletePurchase(p) }) { Text(if (p.status == "watching") "Stop watching" else "Remove") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowButtons(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }

/** Deal page: "Bought it?" -> watch for a drop while the store's window is open; or the purchase's status when already bought. */
@Composable
fun DealBoughtCard(vm: AppViewModel, d: ListingEntity) {
    val bought by remember(d.itemKey, d.url) { vm.purchaseFor(d) }.collectAsState(initial = null)
    var asking by remember { mutableStateOf(false) }
    val h = rememberHaptics()
    val pol = remember(d.retailerId) { PriceProtection.policyFor(d.retailerId, d.retailerName) }
    val p = bought
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ShoppingBag, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                if (p != null) {
                    val st = statusOf(p)
                    Text("You bought this for ${money(p.paid)}", style = MaterialTheme.typography.titleSmall)
                    Text(st.headline + if (st.state == PriceProtection.State.WATCHING || st.state == PriceProtection.State.DROPPED) " - ${st.daysLeft} day${if (st.daysLeft == 1) "" else "s"} left" else "",
                        style = MaterialTheme.typography.bodySmall, color = stateColor(st.state))
                } else {
                    Text("Bought it?", style = MaterialTheme.typography.titleSmall)
                    Text(if (pol.kind == PriceProtection.Kind.ADJUST) "Price Ping watches for a drop for ${pol.days} days, while ${d.retailerName} usually refunds the difference."
                        else "Price Ping watches for a big drop for ${pol.days} days, while you could still return it and buy it again.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(8.dp))
            if (p != null) TextButton(onClick = { h.tick(); vm.purchaseOpen.value = p }) { Text("Details") }
            else FilledTonalButton(onClick = { h.tap(); asking = true }) { Text("I bought this") }
        }
    }
    if (asking) BoughtDialog(vm, d, pol) { asking = false }
}

@Composable
private fun BoughtDialog(vm: AppViewModel, d: ListingEntity, pol: PriceProtection.Policy, onDismiss: () -> Unit) {
    var paid by remember { mutableStateOf("%.2f".format(d.price)) }
    var daysAgo by remember { mutableIntStateOf(0) }
    var days by remember { mutableStateOf(pol.days.toString()) }
    var pause by remember { mutableStateOf(false) }
    val paidV = paid.replace(",", "").replace("$", "").toDoubleOrNull()
    val daysV = days.toIntOrNull()
    val ok = paidV != null && paidV > 0 && daysV != null && daysV in 1..365
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("I bought this") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(d.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(paid, { paid = it.take(10) }, label = { Text("Price paid (before tax and shipping)") }, singleLine = true, prefix = { Text("$") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = paidV == null || paidV <= 0)
                Text("When", style = MaterialTheme.typography.labelLarge)
                FlowRowButtons {
                    listOf(0 to "Today", 1 to "Yesterday", 3 to "3 days ago", 7 to "A week ago").forEach { (n, l) ->
                        FilterChip(daysAgo == n, { daysAgo = n }, label = { Text(l, maxLines = 1) })
                    }
                }
                OutlinedTextField(days, { days = it.filter(Char::isDigit).take(3) }, label = { Text("Days to watch") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = daysV == null || daysV !in 1..365,
                    supportingText = { Text(pol.summary) })
                if (d.alertId > 0) Row(Modifier.fillMaxWidth().clickable { pause = !pause }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(pause, { pause = it })
                    Text("Pause this alert (you don't need deal pings for it any more)", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(enabled = ok, onClick = { vm.bought(d, paidV!!, daysAgo, daysV!!, pause); onDismiss() }) { Text("Watch for a drop") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ───────────────────────────── buy now or wait ─────────────────────────────

@Composable
fun BuyAdviceCard(a: BuyAdvice.Advice, canWatch: Boolean, onWatch: () -> Unit) {
    val c = when (a.call) { BuyAdvice.Call.BUY -> Green; BuyAdvice.Call.WAIT -> Amber; BuyAdvice.Call.EITHER -> Color(0xFF64748B) }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = c.copy(alpha = 0.12f)), border = BorderStroke(1.dp, c.copy(alpha = 0.4f))) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(when (a.call) { BuyAdvice.Call.BUY -> Icons.Rounded.ShoppingCartCheckout; BuyAdvice.Call.WAIT -> Icons.Rounded.HourglassTop; BuyAdvice.Call.EITHER -> Icons.Rounded.Balance }, null, tint = c)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("Buy now or wait?", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(a.headline, style = MaterialTheme.typography.titleSmall, color = c)
                }
            }
            a.reasons.forEach { Text("- $it", style = MaterialTheme.typography.bodySmall) }
            if (a.call == BuyAdvice.Call.WAIT && canWatch) TextButton(onClick = onWatch, contentPadding = PaddingValues(0.dp)) { Text("Watch the price and ping me") }
        }
    }
}

// ───────────────────────────── same product, other stores ─────────────────────────────

@Composable
fun OtherStoresCard(vm: AppViewModel, d: ListingEntity, r: OtherStores.Result) {
    if (r.offers.isEmpty()) return
    val h = rememberHaptics()
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                Text("Also at other stores", style = MaterialTheme.typography.titleSmall)
                val cheapest = r.cheapest
                Text(
                    if (cheapest != null) "${money(r.saving)} less at ${cheapest.store} (with shipping)"
                    else "${d.retailerName} has the lowest price Price Ping found for this",
                    style = MaterialTheme.typography.bodySmall, color = if (cheapest != null) Green else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (cheapest != null) FontWeight.SemiBold else null,
                )
            }
            r.offers.forEach { o ->
                val diff = o.landed - d.landed
                Row(Modifier.fillMaxWidth().clickable { h.tap(); vm.openOffer(o) }.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(o.store + if (o.community) " (community post)" else "", style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        Text(o.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Trust ${trustLabel(o.trust)} - seen ${ago(o.seenAt)}" + if (!o.inStock) " - out of stock" else "",
                            style = MaterialTheme.typography.labelSmall, color = if (!o.inStock) MaterialTheme.colorScheme.error else trustColor(o.trust))
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(money(o.landed), style = MaterialTheme.typography.titleSmall)
                        Text(when { kotlin.math.abs(diff) < 0.5 -> "same"; diff < 0 -> "-${money(-diff)}"; else -> "+${money(diff)}" },
                            style = MaterialTheme.typography.labelSmall, color = if (diff < -0.5) Green else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Text("Prices with shipping, from what your alerts and searches found recently. Tap one for its page.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
        }
    }
}
