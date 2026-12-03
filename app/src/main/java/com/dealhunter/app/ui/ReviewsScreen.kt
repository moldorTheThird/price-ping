package com.dealhunter.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dealhunter.app.data.AppSettings
import com.dealhunter.app.data.ListingEntity
import com.dealhunter.app.data.ReviewEntity
import com.dealhunter.app.engine.ReviewReport
import com.dealhunter.app.engine.ReviewScore
import com.dealhunter.app.engine.Signal
import com.dealhunter.app.net.ReviewPages

fun gradeColor(grade: String): Color = when (grade) {
    "A" -> Color(0xFF16A34A); "B" -> Color(0xFF65A30D); "C" -> Color(0xFFD97706); "D" -> Color(0xFFEA580C); "F" -> Color(0xFFDC2626)
    else -> Color(0xFF64748B)
}

/** The grade letter inside a ring that fills to the trust score. */
@Composable
fun GradeBadge(grade: String, trust: Int?, size: Dp = 56.dp, stroke: Dp = 5.dp) {
    val c = gradeColor(grade)
    val track = MaterialTheme.colorScheme.outlineVariant
    val target = (trust ?: 0).toFloat()
    val sweep = remember { Animatable(if (Motion.on) 0f else target) }
    LaunchedEffect(target) { if (Motion.on) sweep.animateTo(target, tween(700, easing = FastOutSlowInEasing)) else sweep.snapTo(target) }
    val textSize = with(androidx.compose.ui.platform.LocalDensity.current) { (size * 0.42f).toSp() }
    val spoken = if (trust == null) "No review grade" else "Review grade $grade, trust $trust out of 100"
    Box(Modifier.size(size).clearAndSetSemantics { contentDescription = spoken }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val sw = stroke.toPx(); val inset = sw / 2
            val arc = Size(this.size.width - sw, this.size.height - sw)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(sw))
            if (trust != null) drawArc(c, -90f, 360f * sweep.value / 100f, false, Offset(inset, inset), arc, style = Stroke(sw, cap = StrokeCap.Round))
        }
        Text(grade, fontWeight = FontWeight.Black, fontSize = textSize, maxLines = 1, color = c)
    }
}

private fun originLabel(o: String) = when (o) { "deal" -> "from a deal"; "search" -> "from a search"; "auto" -> "checked automatically"; "pasted" -> "pasted reviews"; else -> "link" }

private fun stars(x: Double) = "%.1f★".format(x)

// ======================================================================= the Reviews tab

@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ReviewsScreen(vm: AppViewModel, s: AppSettings) {
    val checks by vm.reviewChecks.collectAsState()
    val busy by vm.reviewBusy.collectAsState()
    val error by vm.reviewError.collectAsState()
    val incoming by vm.reviewIncoming.collectAsState()
    var paste by rememberSaveable { mutableStateOf(false) }
    var link by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    val clip = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    val h = rememberHaptics()
    var confirmClear by remember { mutableStateOf(false) }

    // a link shared to Price Ping, or handed over by a deal page
    LaunchedEffect(incoming) {
        val inc = incoming ?: return@LaunchedEffect
        vm.reviewIncoming.value = null
        val (t, pasteMode) = inc
        if (pasteMode && ReviewPages.cleanUrl(t) != null && t.length < 400) { paste = true; link = ReviewPages.cleanUrl(t)!! }
        else if (pasteMode) { paste = true; text = t; link = ReviewPages.cleanUrl(t)?.takeIf { t.length < 400 } ?: "" }
        else { paste = false; link = ReviewPages.cleanUrl(t) ?: t; vm.checkLink(t) }
    }
    fun run() {
        focus.clearFocus(); h.tap()
        if (paste) vm.checkPasted(text, link) else vm.checkLink(link)
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenHeader("Reviews", "Spot fake, paid and bot-written reviews") { SettingsGear() } }
        item {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!paste, { paste = false }, label = { Text("Product link") }, leadingIcon = { Icon(Icons.Rounded.Link, null, Modifier.size(18.dp)) })
                        FilterChip(paste, { paste = true }, label = { Text("Paste reviews") }, leadingIcon = { Icon(Icons.Rounded.ContentPaste, null, Modifier.size(18.dp)) })
                    }
                    AnimatedContent(paste, label = "mode", transitionSpec = { fadeIn(tween(Motion.ms(200))) togetherWith fadeOut(tween(Motion.ms(120))) }) { pm ->
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!pm) {
                                OutlinedTextField(
                                    link, { link = it }, Modifier.fillMaxWidth(), singleLine = true,
                                    label = { Text("Link to a product page") }, placeholder = { Text("https://www.walmart.com/ip/...") },
                                    leadingIcon = { Icon(Icons.Rounded.Public, null) },
                                    trailingIcon = {
                                        if (link.isBlank()) IconButton(onClick = { h.tap(); clip.getText()?.text?.let { t -> link = ReviewPages.cleanUrl(t) ?: t } }) { Icon(Icons.Rounded.ContentPaste, "Paste") }
                                        else IconButton(onClick = { link = "" }) { Icon(Icons.Rounded.Close, "Clear") }
                                    },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                                    keyboardActions = KeyboardActions(onGo = { if (ReviewPages.cleanUrl(link) != null) run() }),
                                )
                                Text("Reads the store's own reviews (Walmart, Best Buy, B&H, Micro Center, Newegg and any shop that publishes reviews for search engines). Tip: in a store's app, tap Share and pick Price Ping.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                OutlinedTextField(
                                    text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 280.dp),
                                    label = { Text("Reviews copied from any site or app") },
                                    placeholder = { Text("Select the reviews on the page (stars, dates and all), copy, and paste here") },
                                    trailingIcon = { if (text.isBlank()) IconButton(onClick = { h.tap(); clip.getText()?.text?.let { text = it } }) { Icon(Icons.Rounded.ContentPaste, "Paste") } else IconButton(onClick = { text = "" }) { Icon(Icons.Rounded.Close, "Clear") } },
                                )
                                OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Product link (optional)") }, leadingIcon = { Icon(Icons.Rounded.Public, null) })
                                Text("For stores that only show reviews to signed-in shoppers, like Amazon. Copy at least 5-10 reviews; star lines, dates and \"Verified Purchase\" are read when present.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    val ready = if (paste) text.length >= 40 else ReviewPages.cleanUrl(link) != null
                    Button(onClick = { run() }, enabled = ready && !busy, modifier = Modifier.fillMaxWidth()) {
                        if (busy) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary); Spacer(Modifier.width(10.dp)); Text("Reading the reviews...") }
                        else { Icon(Icons.Rounded.FactCheck, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(if (paste) "Analyze these reviews" else "Check reviews") }
                    }
                    AnimatedVisibility(error != null) {
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.errorContainer).padding(10.dp), verticalAlignment = Alignment.Top) {
                            Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        item { HowItWorksCard() }
        if (checks.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recent checks", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { confirmClear = true }) { Text("Clear all") }
            }
        }
        items(checks, key = { it.id }) { e ->
            ReviewRow(e, Modifier.animateItemPlacement(), onOpen = { h.tap(); vm.openReview(e) }, onDelete = { h.reject(); vm.deleteReview(e) })
        }
        if (checks.isEmpty()) item {
            EmptyState(Icons.Rounded.RateReview, "No checks yet", "Paste a product link above. Deals you open are checked automatically and show up here too.")
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear all review checks?") },
        text = { Text("Removes every saved review analysis. Deal scores go back to ignoring reviews until they are checked again.") },
        confirmButton = { TextButton(onClick = { confirmClear = false; vm.clearReviews() }) { Text("Clear all") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
    )
}

@Composable
private fun HowItWorksCard() {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth().clip(CardDefaults.outlinedShape).clickable { open = !open }) {
        Column(Modifier.padding(14.dp).animateContentSize(tween(Motion.ms(250)))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("How the check works", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            if (open) {
                Spacer(Modifier.height(8.dp))
                listOf(
                    "Reviews for a reward" to "free products, discounts, prizes or promotions - labelled by the store or admitted in the text; and reviews that mention a refund, gift card or payment for the review, or a seller asking for it",
                    "Copy-paste and scripts" to "near-identical reviews, the same unusual phrase in several reviews, and many reviews that open the same way",
                    "Bot-like wording" to "generic praise with no detail about using the product, repetition, stars that contradict the words, and the smooth, polished style of today's AI-written reviews",
                    "Timing" to "bursts of reviews within a few days, and newest reviews much worse than the overall rating",
                    "Ratings shape" to "a wall of 5-star ratings with no middle, or love-it-or-hate-it splits",
                    "Reviewers" to "unverified purchases (and whether unverified reviewers rate it much higher), the same name several times, reviews of a different product (merged listings), and wording you have already seen on another product (only a fingerprint of each review is kept, on this phone)",
                ).forEach { (t, d) ->
                    Text(t, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                    Text(d, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("A product starts at a plain B: finding nothing wrong is not proof. Warnings lower the score and real evidence (verified buyers, specific first-hand detail, honest complaints, steady dates) raises it, so an A has to be earned. The wording check was refitted (2.1.0, tuned in 2.1.5) on public data sets of genuine reviews and of fakes written by older and current AI models and by paid people: on those it flags about 8 in 10 reviews written by today's AI models while flagging about 5 in 100 genuine ones (phone reviews are held to a stricter line, because genuine ones were flagged more often). People can't reliably tell these apart either, so wording counts most when many reviews trip it, next to copies, timing and ratings. A grade is a guide, not proof.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
            }
        }
    }
}

@Composable
private fun ReviewRow(e: ReviewEntity, modifier: Modifier, onOpen: () -> Unit, onDelete: () -> Unit) {
    Card(modifier.fillMaxWidth().pressFx(CardDefaults.shape, onClick = onOpen), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            GradeBadge(e.grade, e.trust, 48.dp, 4.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(e.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(e.store, e.rating?.let { stars(it) + (e.count?.let { c -> " ($c)" } ?: "") }, originLabel(e.origin), ago(e.checkedAt)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onDelete) { Icon(Icons.Rounded.DeleteOutline, "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

// ======================================================================= the full report

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReviewReportView(vm: AppViewModel, e: ReviewEntity, onClose: () -> Unit) {
    val rep = remember(e.report) { ReviewReport.decode(e.report) }
    val ctx = LocalContext.current
    val h = rememberHaptics()
    val busy by vm.reviewBusy.collectAsState()
    androidx.activity.compose.BackHandler(onBack = onClose)
    Surface(Modifier.fillMaxSize().clickable(enabled = false) {}, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { h.tap(); onClose() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text("Review check", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (e.url.startsWith("http")) IconButton(onClick = { h.tick(); vm.recheckReview(e) }, enabled = !busy) {
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Rounded.Refresh, "Check again")
                }
                IconButton(onClick = {
                    runCatching {
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, "${e.title}\nReview check: ${rep?.summary ?: e.summary}" + (if (e.url.startsWith("http")) "\n${e.url}" else "")), "Share review check").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }) { Icon(Icons.Rounded.Share, "Share") }
            }
            if (rep == null) { Text("This report couldn't be read.", Modifier.padding(16.dp)); return@Column }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(e.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text("${rep.store} · ${originLabel(e.origin)} · checked ${ago(e.checkedAt)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                // verdict
                val gc = gradeColor(rep.grade)
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = gc.copy(alpha = 0.10f))) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            GradeBadge(rep.grade, rep.trust, 84.dp, 7.dp)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(rep.verdict, style = MaterialTheme.typography.titleLarge, color = gc, fontWeight = FontWeight.SemiBold)
                                Text(rep.trust?.let { "Trust $it/100" } ?: "No grade", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(4.dp))
                                AssistChip(onClick = {}, label = { Text("${rep.confidenceLabel.removeSuffix(" confidence")} confidence · ${rep.analysed} read", maxLines = 1) },
                                    leadingIcon = { Icon(when (rep.confidence) { 3 -> Icons.Rounded.SignalCellular4Bar; 2 -> Icons.Rounded.NetworkCell; else -> Icons.Rounded.SignalCellular0Bar }, null, Modifier.size(16.dp)) })
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(rep.summary, style = MaterialTheme.typography.bodyMedium)
                    }
                }

                // ratings
                if (rep.storeRating != null || rep.stars != null) OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Store rating", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(rep.storeRating?.let { stars(it) } ?: "-", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                                rep.ratingCount?.let { Text("%,d ratings".format(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            if (rep.adjustedRating != null && rep.storeRating != null && kotlin.math.abs(rep.adjustedRating - rep.storeRating) >= 0.1) {
                                Icon(Icons.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Without suspect reviews", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(stars(rep.adjustedRating), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = gc)
                                    Text("estimate", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        rep.stars?.takeIf { it.size == 5 && it.sum() > 0 }?.let { st -> StarBars(st) }
                    }
                }

                // why
                val bad = rep.signals.filter { it.impact < 0 }
                val good = rep.signals.filter { it.impact > 0 }
                if (bad.isNotEmpty()) {
                    Text("Warning signs", style = MaterialTheme.typography.titleMedium)
                    bad.forEach { SignalRow(it) }
                }
                if (good.isNotEmpty() || rep.passed.isNotEmpty()) {
                    Text("In its favour", style = MaterialTheme.typography.titleMedium)
                    good.forEach { SignalRow(it) }
                    rep.passed.forEach { p ->
                        Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(horizontal = 4.dp)) {
                            Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF16A34A), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(p, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (rep.flagged.isNotEmpty()) {
                    var all by rememberSaveable(e.id) { mutableStateOf(false) }
                    Text("Reviews that raised flags", style = MaterialTheme.typography.titleMedium)
                    Text("Each shows why it was flagged, so you can judge for yourself. A flag is not proof.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    rep.flagged.take(if (all) rep.flagged.size else 5).forEach { f ->
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    f.rating?.let { Text("★".repeat(it) + "☆".repeat(5 - it), color = Color(0xFFF59E0B), style = MaterialTheme.typography.bodyMedium); Spacer(Modifier.width(8.dp)) }
                                }
                                Text("\"${f.excerpt}\"", style = MaterialTheme.typography.bodySmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    f.reasons.forEach { r ->
                                        Text(r, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)).padding(horizontal = 8.dp, vertical = 3.dp))
                                    }
                                }
                            }
                        }
                    }
                    if (!all && rep.flagged.size > 5) TextButton(onClick = { h.tap(); all = true }) { Text("Show all ${rep.flagged.size}") }
                }
                if (rep.aspects.isNotEmpty()) {
                    Text("What reviewers mention", style = MaterialTheme.typography.titleMedium)
                    Text("${rep.store}'s own summary of all its reviews", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        rep.aspects.forEach { a ->
                            val c = if (a.positive) Color(0xFF16A34A) else MaterialTheme.colorScheme.error
                            Text("${if (a.positive) "+" else "-"} ${a.label} · ${a.mentions}", style = MaterialTheme.typography.labelMedium, color = c,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.12f)).padding(horizontal = 10.dp, vertical = 5.dp))
                        }
                    }
                }
                rep.notes.forEach { n ->
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(n, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text("Read: ${rep.sample}. The grade weighs each warning sign by how strongly it points to fake or paid reviews; it is a guide, not proof.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
            }
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (e.url.startsWith("http")) Button(onClick = { h.tap(); runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Public, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Open product page")
                }
                OutlinedButton(onClick = { h.reject(); vm.deleteReview(e) }) { Text("Delete") }
            }
        }
    }
}

@Composable
private fun StarBars(st: List<Int>) {
    val total = st.sum().toFloat()
    var shown by remember { mutableStateOf(!Motion.on) }
    LaunchedEffect(Unit) { shown = true }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (i in 4 downTo 0) {
            val frac by animateFloatAsState(if (shown) st[i] / total else 0f, tween(Motion.ms(600), delayMillis = Motion.ms((4 - i) * 60)), label = "bar")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}★", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(28.dp))
                Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(frac).clip(RoundedCornerShape(4.dp)).background(Color(0xFFF59E0B)))
                }
                Text("${(st[i] * 100 / total).toInt()}%", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(40.dp).padding(start = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SignalRow(sg: Signal) {
    var open by remember { mutableStateOf(false) }
    val bad = sg.impact < 0
    val c = if (bad) (if (sg.impact <= -12) MaterialTheme.colorScheme.error else Color(0xFFD97706)) else Color(0xFF16A34A)
    Card(Modifier.fillMaxWidth().clip(CardDefaults.shape).clickable(enabled = sg.examples.isNotEmpty()) { open = !open },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(12.dp).animateContentSize(tween(Motion.ms(220)))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text((if (sg.impact > 0) "+" else "") + sg.impact, style = MaterialTheme.typography.labelLarge, color = c, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(c.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp))
                Spacer(Modifier.width(10.dp))
                Text(sg.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (sg.examples.isNotEmpty()) Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(sg.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            if (open) sg.examples.forEach { ex ->
                Text(ex, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)).padding(8.dp))
            }
        }
    }
}

// ======================================================================= on the deal page

/** The deal page's review card: checks the product's reviews when the deal is opened (if enabled) and summarises the result. */
@Composable
fun DealReviewCard(vm: AppViewModel, d: ListingEntity, pageLoaded: Boolean) {
    val s by vm.settings.collectAsState()
    val rev by remember(d.id) { vm.reviewFor(d) }.collectAsState(null)
    var checking by remember(d.id) { mutableStateOf(false) }
    var error by remember(d.id) { mutableStateOf<String?>(null) }
    var ask by remember(d.id) { mutableIntStateOf(0) }
    val h = rememberHaptics()
    // a community post is checked through the store page it links to; without one there is nothing to read
    val community = d.retailerId == "feeds" && d.productUrl == null
    LaunchedEffect(d.id, pageLoaded, ask) {
        val st = s ?: return@LaunchedEffect
        if (community || !pageLoaded) return@LaunchedEffect
        val stale = rev?.let { System.currentTimeMillis() - it.checkedAt > 24 * 3_600_000L } ?: true
        if (ask > 0 || (st.reviewChecks && stale)) {
            checking = true; error = null
            val o = vm.dealReview(d, force = ask > 1)
            error = o.error; checking = false
        }
    }
    OutlinedCard(Modifier.fillMaxWidth().clip(CardDefaults.outlinedShape).clickable(enabled = rev != null) { h.tap(); rev?.let { vm.openReview(it) } }) {
        Column(Modifier.padding(12.dp).animateContentSize(tween(Motion.ms(250)))) {
            val r = rev
            when {
                community -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.RateReview, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(10.dp))
                    Text("Community posts link to a deal site, not a store page: open the store's product page and share it to Price Ping to check its reviews.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                r != null -> {
                    val textsRead = remember(r.report) { runCatching { com.dealhunter.app.engine.ReviewReport.decode(r.report)?.analysed }.getOrNull() ?: 99 }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GradeBadge(r.grade, r.trust, 52.dp, 5.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(com.dealhunter.app.engine.ReviewAnalysis.verdictOf(r.grade), style = MaterialTheme.typography.titleSmall, color = gradeColor(r.grade))
                            Text(r.summary, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            if (r.confidence in 1..1) Text(if (textsRead < 3) "Low confidence: judged from the rating, without the review texts" else "Low confidence: the store page showed only a few reviews",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (checking) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Amazon shows review texts only to signed-in shoppers: offer the one step that turns a rating-only grade into a real one
                    if (textsRead < 3 && (vm.reviewUrl(d) ?: "").contains("amazon.") && !vm.amazonSignedInNow()) Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Amazon shows its review texts only when you're signed in.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton(onClick = { vm.askAmazonSignIn() }) { Text("Sign in to Amazon") }
                    }
                    ReviewScore.note(d.breakdown)?.takeIf { it.weight > 0 && it.base != d.score }?.let { n ->
                        Text("Reviews moved this deal's score from ${n.base} to ${d.score}.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp))
                    Text("Reading the reviews...", style = MaterialTheme.typography.bodyMedium)
                }
                error != null -> Column {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.RateReview, null, tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(10.dp))
                        Text(error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(Modifier.padding(top = 4.dp)) {
                        TextButton(onClick = { h.tap(); ask++ }) { Text("Try again") }
                        TextButton(onClick = { h.tap(); vm.pasteReviewsFor(d.url) }) { Text("Paste reviews") }
                    }
                }
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.RateReview, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(10.dp))
                    Text("Are the reviews genuine?", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { h.tap(); ask++ }, enabled = pageLoaded) { Text("Check reviews") }
                }
            }
        }
    }
}
