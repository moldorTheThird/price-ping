package com.dealhunter.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dealhunter.app.data.*
import com.dealhunter.app.net.Providers
import com.dealhunter.app.engine.Relevance

private data class Preset(val title: String, val desc: String, val sens: Int, val thr: Int)

private val Presets = listOf(
    Preset("Only the best deals", "Rare, big discounts. Expect only a few notifications.", 15, 85),
    Preset("Good deals (recommended)", "A solid balance: real savings without constant pings.", 50, 70),
    Preset("Show me anything decent", "More notifications, including smaller savings.", 80, 55),
)

fun sensitivityName(v: Int) = when { v < 25 -> "Strict"; v < 50 -> "Selective"; v < 75 -> "Balanced"; else -> "Eager" }

private const val REVIEW = 5

/** Collapse whitespace/newlines so a pasted query is one tidy line. */
fun cleanQuery(q: String): String = q.trim().replace(Regex("\\s+"), " ")

/** Keep only digits and the first decimal point ("$1,000.50" -> "1000.50"), max 9 chars. */
fun cleanPrice(s: String): String {
    var dot = false
    return s.filter { c -> if (c == '.' && !dot) { dot = true; true } else c.isDigit() }.take(9)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlertWizardScreen(vm: AppViewModel, s: AppSettings, id: Long, onDone: () -> Unit) {
    val alerts by vm.alerts.collectAsState()
    val sites by vm.sites.collectAsState()
    val existing = remember(alerts, id) { alerts.firstOrNull { it.id == id } }
    val isNew = id == -1L

    var step by rememberSaveable { mutableIntStateOf(0) }
    var loaded by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var exclude by rememberSaveable { mutableStateOf("") }
    var minP by rememberSaveable { mutableStateOf("") }
    var maxP by rememberSaveable { mutableStateOf("") }
    var targetP by rememberSaveable { mutableStateOf("") }
    var cond by rememberSaveable { mutableStateOf("ANY") }
    var picked by rememberSaveable { mutableStateOf(setOf<String>()) }
    var onlyMode by rememberSaveable { mutableStateOf(false) }   // "only the stores I choose" (stays on even if all are unticked)
    var sens by rememberSaveable { mutableIntStateOf(50) }
    var thr by rememberSaveable { mutableIntStateOf(s.defaultThreshold) }
    var enabled by rememberSaveable { mutableStateOf(true) }
    var fine by rememberSaveable { mutableStateOf(false) }
    var sound by remember { mutableStateOf<String?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current

    LaunchedEffect(existing, isNew) {
        if (!loaded && (isNew || existing != null)) {
            existing?.let {
                name = it.name; query = it.query; exclude = it.excludeTerms
                minP = it.minPrice?.let { v -> "%.2f".format(v) } ?: ""; maxP = it.maxPrice?.let { v -> "%.2f".format(v) } ?: ""
                targetP = it.targetPrice?.let { v -> "%.2f".format(v) } ?: ""
                cond = it.condition; picked = it.retailerIds.toSet(); onlyMode = it.retailerIds.isNotEmpty(); sens = it.sensitivity; thr = it.minScore; enabled = it.enabled; sound = it.soundUri
                step = REVIEW
            } ?: run { sens = 50 }
            loaded = true
        }
    }

    val minV = minP.toDoubleOrNull(); val maxV = maxP.toDoubleOrNull()
    val targetV = targetP.toDoubleOrNull()?.takeIf { it > 0 }
    val rangeBad = minV != null && maxV != null && minV > maxV
    val canNext = when (step) { 0 -> Relevance.tokens(query).isNotEmpty(); 1 -> !rangeBad; 2 -> !onlyMode || picked.isNotEmpty(); else -> true }

    fun save() {
        vm.saveAlert(
            AlertEntity(
                id = if (isNew) 0 else id,
                name = name.trim().ifBlank { cleanQuery(query) }.take(80), query = cleanQuery(query), excludeTerms = exclude.trim(),
                minPrice = minV, maxPrice = maxV, condition = cond,
                retailers = if (onlyMode) picked.joinToString(",") else "", sensitivity = sens, minScore = thr, enabled = enabled, soundUri = sound,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(), targetPrice = targetV,
            ),
        )
        onDone()
    }

    WizardScaffold(
        title = if (isNew) "New alert" else "Edit alert", step = step, steps = 6,
        onClose = onDone, onBack = { if (step > 0) step-- else onDone() },
        onNext = { if (step == REVIEW) save() else step++ },
        nextLabel = if (step == REVIEW) (if (isNew) "Create alert" else "Save changes") else "Next",
        nextEnabled = canNext && cleanQuery(query).isNotBlank(),
        extraAction = if (!isNew && step != REVIEW) ({ TextButton(onClick = { step = REVIEW }) { Text("Review") } }) else null,
    ) {
        when (step) {
            0 -> {
                StepHeading("What are you hunting for?", "Type the product the way you'd search for it in a store.")
                OutlinedTextField(query, { query = it.take(200) }, label = { Text("Product") }, placeholder = { Text("e.g. Sony WH-1000XM5") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Try an example:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Sony WH-1000XM5", "Dyson V15", "Nintendo Switch OLED", "Kindle Paperwhite").forEach { ex ->
                        AssistChip(onClick = { query = ex }, label = { Text(ex) })
                    }
                }
                Explain("Be specific. Including the model number (like \"XM5\") keeps accessories and older models out of your results, so the deal scores stay accurate.")
            }
            1 -> {
                StepHeading("Narrow it down", "Everything here is optional. Skip it if you're not sure.")
                Text("Words to leave out", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(exclude, { exclude = it }, placeholder = { Text("case, refurbished, for parts") }, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("case", "cover", "refurbished", "open box", "for parts", "bundle").forEach { w ->
                        val has = exclude.split(',').map { it.trim().lowercase() }.contains(w)
                        FilterChip(selected = has, onClick = {
                            val items = exclude.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                            exclude = (if (has) items.filter { !it.equals(w, true) } else items + w).joinToString(", ")
                        }, label = { Text(w) })
                    }
                }
                Explain("Any listing whose title contains one of these words is ignored. Great for hiding accessories and junk listings.")
                Text("Price range", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(minP, { minP = cleanPrice(it) }, label = { Text("Lowest") }, prefix = { Text("$") }, singleLine = true, isError = rangeBad, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                    OutlinedTextField(maxP, { maxP = cleanPrice(it) }, label = { Text("Highest") }, prefix = { Text("$") }, singleLine = true, isError = rangeBad, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                }
                if (rangeBad) Text("The lowest price is higher than the highest.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Explain("\"Highest\" is your budget - nothing above it is shown. \"Lowest\" hides too-good-to-be-true prices, which are often the wrong item or a scam.")
                Text("Condition", style = MaterialTheme.typography.titleSmall)
                ChoiceCard(cond == "ANY", "Any condition", "New, refurbished and used. Prices are compared fairly across conditions.") { cond = "ANY" }
                ChoiceCard(cond == "NEW", "New only", "Hide used listings.") { cond = "NEW" }
                ChoiceCard(cond == "USED", "Used only", "Only second-hand listings.") { cond = "USED" }
            }
            2 -> {
                StepHeading("Where should I look?", "Pick the stores to search for this product.")
                val storeRows = Catalog.all.filter { it.id !in s.disabledRetailers }.map { r ->
                    Triple(r.id, r.name, Providers.forRetailer(r, s) != null)
                } + sites.filter { it.enabled }.map { Triple("site:${it.id}", it.name, true) }
                ChoiceCard(!onlyMode, "All my ready stores (recommended)", "Searches every store that's set up. New stores you add later are included automatically.") { onlyMode = false; picked = emptySet() }
                ChoiceCard(onlyMode, "Only the stores I choose", "Pick below.") { onlyMode = true; if (picked.isEmpty()) picked = storeRows.filter { it.third }.take(1).map { it.first }.toSet() }
                if (onlyMode) storeRows.forEach { (sid, label, ready) ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(sid in picked, { c -> picked = if (c) picked + sid else picked - sid }, enabled = ready)
                        Column {
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                            if (!ready) Text("Not set up yet - add it in Settings > Stores", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (onlyMode && picked.isEmpty()) Text("Pick at least one store to continue.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Explain("More stores means a better picture of the real market price, which makes deal scores more accurate. You can add more stores or your own sites in Settings > Stores.")
            }
            3 -> {
                StepHeading("How picky should I be?", "Every listing gets a deal score from 0 to 100. Choose when you want a notification.")
                Presets.forEach { p ->
                    ChoiceCard(!fine && sens == p.sens && thr == p.thr, p.title, p.desc) { sens = p.sens; thr = p.thr; fine = false }
                }
                ChoiceCard(fine || Presets.none { it.sens == sens && it.thr == thr }, "Fine-tune myself", "Set both values exactly.") { fine = true }
                if (fine || Presets.none { it.sens == sens && it.thr == thr }) {
                    Text("Notify me at a score of ${thr}+", style = MaterialTheme.typography.titleSmall)
                    Slider(thr.toFloat(), { thr = it.toInt() }, valueRange = 30f..100f)
                    Text("85+ great - 70+ good - 55+ fair. Higher means fewer notifications.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Sensitivity: ${sensitivityName(sens)}", style = MaterialTheme.typography.titleSmall)
                    Slider(sens.toFloat(), { sens = it.toInt() }, valueRange = 0f..100f)
                    Text(
                        "About ${(40 - 0.30 * sens).toInt()}% below the usual price earns a top mark. Lower = demanding, higher = generous.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("Your price (optional)", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(targetP, { targetP = cleanPrice(it) }, label = { Text("Tell me at or under") }, prefix = { Text("$") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                Text("You are also pinged when the price with shipping gets this low, whatever the score. Wrong items and sold-out listings are still left out.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (targetV != null && ((maxV != null && targetV > maxV) || (minV != null && targetV < minV)))
                    Text("This is outside your price range, so check the two.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Explain("The score weighs the price against other stores, the item's own price history, how easy it is to buy (stock, shipping, condition, seller) and any recent price drop. You can change this alert's bar any time from its card.")
            }
            4 -> SoundStep(sound) { sound = it }
            else -> {
                StepHeading(if (isNew) "Ready to go" else "Review", "Check the details, then save. Price Ping will run a first check right away.")
                OutlinedTextField(name, { name = it }, label = { Text("Alert name (optional)") }, placeholder = { Text(query) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        SummaryRow("Looking for", query.ifBlank { "-" }) { step = 0 }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SummaryRow("Filters", buildString {
                            append(when (cond) { "NEW" -> "New only"; "USED" -> "Used only"; else -> "Any condition" })
                            if (minV != null || maxV != null) append(" - ${minV?.let { money(it) } ?: "any"} to ${maxV?.let { money(it) } ?: "any"}")
                            if (exclude.isNotBlank()) append(" - without: $exclude")
                        }) { step = 1 }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SummaryRow("Stores", if (!onlyMode || picked.isEmpty()) "All my ready stores" else "${picked.size} selected") { step = 2 }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SummaryRow("Notify me when", "Score ${thr}+ (${sensitivityName(sens).lowercase()})" + (targetV?.let { ", or at or under ${money(it)}" } ?: "")) { step = 3 }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SummaryRow("Sound", Sounds.label(ctx, sound)) { step = 4 }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Alert is on", style = MaterialTheme.typography.bodyLarge)
                        Text("Checks every ${intervalLabel(s.intervalMin)} (change in Settings)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(enabled, { enabled = it })
                }
            }
        }
    }
}
