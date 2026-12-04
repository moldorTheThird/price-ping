package com.dealhunter.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dealhunter.app.data.ListingEntity
import com.dealhunter.app.engine.PriceInsight
import com.dealhunter.app.engine.decodeBreakdown
import com.dealhunter.app.net.LiveProduct
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

private enum class Sort(val label: String) { SCORE("Best deal"), PRICE("Lowest price"), TRUST("Most trusted"), NEW("Newest") }

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun DealsScreen(vm: AppViewModel) {
    val deals by vm.deals.collectAsState()
    val alerts by vm.alerts.collectAsState()
    var filter by rememberSaveable { mutableLongStateOf(-1L) }
    var sort by rememberSaveable { mutableStateOf(Sort.SCORE) }
    LaunchedEffect(alerts, filter) { if (filter != -1L && alerts.isNotEmpty() && (alerts.size < 2 || alerts.none { it.id == filter })) filter = -1L }
    val focusId by vm.focusId.collectAsState()
    LaunchedEffect(focusId) { if (focusId != null) filter = -1L }
    // the order changes with new results, the sort, the filter and on coming back from a deal; a card found sold out while you are
    // looking at the list says so where it is, so cards don't move under your thumb
    val detailOpen = vm.detail.collectAsState().value != null
    val orderKey = remember(deals) { deals.map { it.id to it.lastSeen } }
    val order = remember(orderKey, filter, sort, detailOpen) {
        deals.filter { filter == -1L || it.alertId == filter }.let { l ->
            when (sort) {
                Sort.SCORE -> l.sortedWith(compareByDescending<ListingEntity> { com.dealhunter.app.engine.Stock.shownScore(it.score, it.inStock) }.thenBy { it.landed })
                Sort.PRICE -> l.sortedBy { it.landed }
                Sort.TRUST -> l.sortedWith(compareByDescending<ListingEntity> { it.credibility }.thenByDescending { it.score })
                Sort.NEW -> l.sortedByDescending { it.firstSeen }
            }
        }.map { it.id }
    }
    val shown = remember(deals, order) { deals.associateBy { it.id }.let { byId -> order.mapNotNull { byId[it] } } }
    val listState = rememberLazyListState()
    LaunchedEffect(focusId, shown.size) {
        val idx = shown.indexOfFirst { it.id == focusId }
        if (idx >= 0) listState.animateScrollToItem(idx + 2)
    }

    // the cards that have been resting on screen for a moment get their store page checked for "sold out"
    val onScreenIds = remember(shown) { shown.map { it.id } }
    LaunchedEffect(onScreenIds) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Long } }
            .distinctUntilChanged()
            .collectLatest { ids -> kotlinx.coroutines.delay(800); vm.checkStock(ids) }
    }

    LazyColumn(state = listState, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ScreenHeader("Deals", if (shown.size == 1) "1 listing from your alerts" else "${shown.size} listings from your alerts") { SettingsGear() } }
        // one row: how to sort, then which alert
        if (deals.isNotEmpty()) item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    var open by remember { mutableStateOf(false) }
                    Box {
                        AssistChip(onClick = { open = true }, label = { Text(sort.label) },
                            leadingIcon = { Icon(Icons.Rounded.SwapVert, "Sort", Modifier.size(18.dp)) },
                            trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(18.dp)) })
                        DropdownMenu(open, { open = false }) {
                            Sort.entries.forEach { s -> DropdownMenuItem(text = { Text(s.label) }, onClick = { sort = s; open = false },
                                leadingIcon = { if (sort == s) Icon(Icons.Rounded.Check, null) else Spacer(Modifier.size(24.dp)) }) }
                        }
                    }
                }
                if (alerts.size > 1) {
                    item { FilterChip(filter == -1L, { filter = -1L }, label = { Text("All") }) }
                    items(alerts, key = { it.id }) { a -> FilterChip(filter == a.id, { filter = a.id }, label = { Text(a.name) }) }
                }
            }
        }
        if (shown.isEmpty()) item {
            EmptyState(Icons.Rounded.Sell, "Nothing yet", "Create an alert and run a check - scored listings show up here, even the ones below your notification threshold.")
        }
        items(shown, key = { it.id }) { d ->
            DealCard(modifier = Modifier.animateItemPlacement(), d = d, alertName = if (alerts.size > 1) alerts.firstOrNull { it.id == d.alertId }?.name else null, highlight = d.id == focusId) { vm.openDetail(d) }
        }
    }
}

/** One deal in the list: photo, price, store, trust and the score at a glance. Tap for the full page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DealCard(d: ListingEntity, alertName: String?, highlight: Boolean, modifier: Modifier = Modifier, note: String? = null, onOpen: () -> Unit) {
    val bd = remember(d.breakdown) { decodeBreakdown(d.breakdown) }
    val soldOut = !d.inStock
    val inStoreOnly = soldOut && com.dealhunter.app.engine.Stock.IN_STORE_FLAG in bd.flags
    val score = com.dealhunter.app.engine.Stock.shownScore(d.score, d.inStock)
    // what the badge already says is not repeated as a warning
    val warning = bd.flags.firstOrNull { !it.startsWith("i:") && it != "Out of stock" && it != com.dealhunter.app.engine.Stock.IN_STORE_FLAG }
    Card(
        modifier.fillMaxWidth().pressFx(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(if (highlight) 2.dp else 1.dp, if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(84.dp).clip(RoundedCornerShape(12.dp))) {
                NetImage(d.imageUrl, Modifier.fillMaxSize().alpha(if (soldOut) 0.35f else 1f), maxPx = 240, description = d.title)
                if (soldOut) Text(if (inStoreOnly) "IN STORE" else "SOLD OUT", Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(MaterialTheme.colorScheme.error).padding(vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onError, textAlign = TextAlign.Center, maxLines = 1)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(d.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(money(d.price), Modifier.alignByBaseline(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    d.listPrice?.takeIf { it > d.price }?.let {
                        Text(money(it), Modifier.alignByBaseline(), style = MaterialTheme.typography.bodySmall, textDecoration = TextDecoration.LineThrough, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    if (d.shipping == 0.0) Text("free ship", Modifier.alignByBaseline(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                Text(
                    d.retailerName + (if (d.condition != "NEW" && d.condition != "UNKNOWN") " \u00b7 ${d.condition.lowercase()}" else "") + (alertName?.let { " \u00b7 $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Color(0xFF16A34A), fontWeight = FontWeight.Medium, maxLines = 1) }
                if (soldOut) Text(if (inStoreOnly) "In store only - can't order" else "Sold out", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error, maxLines = 1)
                // high trust is the normal case and says nothing: only doubts are spelled out
                if (d.credibility < 80) Text("Trust ${trustLabel(d.credibility)} (${d.credibility})", style = MaterialTheme.typography.labelSmall, color = trustColor(d.credibility))
                if (bd.flags.any { it.startsWith("i:Short price history") }) Text("Little price history yet", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                warning?.let { Text("! $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ScoreRing(score, 46.dp, 5.dp)
                if (roomForRingLabels()) Text(if (inStoreOnly) "In store" else if (soldOut) "Sold out" else scoreLabel(score), style = MaterialTheme.typography.labelSmall, color = if (soldOut) MaterialTheme.colorScheme.error else scoreColor(score), maxLines = 1)
            }
        }
    }
}

private fun verdictColor(v: PriceInsight.Verdict): Color = when (v) {
    PriceInsight.Verdict.REAL_DEAL -> Color(0xFF16A34A)
    PriceInsight.Verdict.GOOD_PRICE -> Color(0xFF65A30D)
    PriceInsight.Verdict.TYPICAL -> Color(0xFF64748B)
    PriceInsight.Verdict.ABOVE_USUAL -> Color(0xFFD97706)
    PriceInsight.Verdict.SUSPICIOUS -> Color(0xFFDC2626)
    PriceInsight.Verdict.TOO_EARLY -> Color(0xFF64748B)
}

/**
 * The full page for one deal: photos and the price straight from the store's page, the price history chart against the market,
 * a plain-language verdict (real deal / typical / pricing trick), and why it scored what it did.
 */
@Composable
fun DealDetail(vm: AppViewModel, d0: ListingEntity, alertName: String?, onClose: () -> Unit) {
    // follow the stored row, so a score changed while the page is open (review check, live price) shows straight away
    val all by vm.deals.collectAsState()
    val d = all.firstOrNull { it.id == d0.id } ?: d0
    val alertsNow by vm.alerts.collectAsState()
    val ctx = LocalContext.current
    val h = rememberHaptics()
    val bd = remember(d.breakdown) { decodeBreakdown(d.breakdown) }
    var live by remember(d.id) { mutableStateOf(LiveProduct.cached(d.url)) }
    var loading by remember(d.id) { mutableStateOf(live == null) }
    var refresh by remember(d.id) { mutableIntStateOf(0) }
    LaunchedEffect(d.id, refresh) {
        if (live == null || refresh > 0) { loading = true; live = vm.liveCheck(d, force = refresh > 0); loading = false }
    }
    var hist by remember(d.id) { mutableStateOf<Pair<List<PriceInsight.Pt>, List<PriceInsight.Pt>>?>(null) }
    LaunchedEffect(d.id, live) { hist = vm.history(d) }
    var range by remember { mutableIntStateOf(90) }
    var chartOpen by remember(d.id) { mutableStateOf(false) }
    var showWhy by remember { mutableStateOf(false) }
    val now = remember(hist) { System.currentTimeMillis() }
    val insight = remember(hist) { hist?.let { PriceInsight.analyze(it.first, it.second, d.landed, d.listPrice, now) } }
    fun open(url: String) = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    androidx.activity.compose.BackHandler(onBack = onClose)
    run {
        Surface(Modifier.fillMaxSize().clickable(enabled = false) {}, color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { h.tap(); onClose() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    Text(d.retailerName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = {
                        runCatching {
                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, "${d.title}\n${money(d.price)} at ${d.retailerName}\n${d.url}"), "Share deal").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }) { Icon(Icons.Rounded.Share, "Share") }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // photos: the one from the search page first, then the store page's own gallery
                    val photos = (listOfNotNull(d.imageUrl) + (live?.snap?.images ?: emptyList())).distinct().take(8)
                    if (photos.isEmpty()) {
                        Box(Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                            NetImage(null, Modifier.fillMaxSize())
                            if (loading) CircularProgressIndicator(Modifier.size(28.dp))
                        }
                    } else LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(photos) { u ->
                            NetImage(u, Modifier.fillParentMaxWidth(if (photos.size == 1) 1f else 0.82f).height(240.dp).clip(RoundedCornerShape(16.dp)),
                                maxPx = 900, contentScale = ContentScale.Fit, description = d.title)
                        }
                    }

                    Text(d.title, style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(money(d.price), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                                d.listPrice?.takeIf { it > d.price }?.let {
                                    Spacer(Modifier.width(8.dp))
                                    Text(money(it), style = MaterialTheme.typography.bodyMedium, textDecoration = TextDecoration.LineThrough, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Text(
                                (d.shipping?.let { if (it == 0.0) "Free shipping" else "+ ${money(it)} shipping" } ?: "Shipping not shown") +
                                    " - ${d.condition.lowercase().replace("unknown", "condition not stated")}" + (alertName?.let { " - alert: $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text("First seen ${ago(d.firstSeen)} - checked ${ago(d.lastSeen)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            val shownScore = com.dealhunter.app.engine.Stock.shownScore(d.score, d.inStock)
                            ScoreRing(shownScore, 60.dp, 6.dp)
                            Text(if (d.inStock) scoreLabel(shownScore) else if (com.dealhunter.app.engine.Stock.IN_STORE_FLAG in bd.flags) "In store only" else "Sold out", style = MaterialTheme.typography.labelMedium, color = if (d.inStock) scoreColor(shownScore) else MaterialTheme.colorScheme.error)
                        }
                    }

                    // live price from the store page
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Storefront, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                val r = live
                                val p = r?.snap?.takeIf { !it.ambiguous }?.price
                                when {
                                    loading -> Text("Checking the store page...", style = MaterialTheme.typography.bodyMedium)
                                    p != null -> {
                                        Text("Store page now: ${money(p)}" + (r.snap.listPrice?.let { " (was ${money(it)})" } ?: ""), style = MaterialTheme.typography.titleSmall)
                                        val diff = p - d.price
                                        Text(
                                            when {
                                                kotlin.math.abs(diff) < 0.01 -> "Same as when Price Ping found it"
                                                diff < 0 -> "${money(-diff)} cheaper than when Price Ping found it"
                                                else -> "${money(diff)} more than when Price Ping found it - the deal may have ended"
                                            } + (r.snap.inStock?.let { if (it) " - in stock" else if (com.dealhunter.app.engine.Stock.IN_STORE_FLAG in bd.flags) " - can't be ordered online" else " - OUT OF STOCK" } ?: "") + " - checked ${ago(r.at)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (diff > 0.01 || r.snap.inStock == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    r?.snap?.ambiguous == true -> Text(
                                        "The store's page lists several prices (from ${money(r.snap.price ?: 0.0)}), so Price Ping can't tell which one you would pay. Check the page before buying.",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                                    )
                                    else -> Text(r?.error ?: "Not checked", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            IconButton(onClick = { h.tick(); refresh++ }, enabled = !loading) { Icon(Icons.Rounded.Refresh, "Check again") }
                        }
                    }

                    // buy now or wait? (price history + the sale calendar + last year's sale price)
                    val advice = remember(hist, insight, live) {
                        hist?.let { com.dealhunter.app.engine.BuyAdvice.advise(d.title, d.landed, insight, it.first, java.time.LocalDate.now(), live?.snap?.inStock ?: d.inStock, dealScore = d.score, trust = d.credibility) }
                    }
                    advice?.takeIf { d.inStock || com.dealhunter.app.engine.Stock.IN_STORE_FLAG !in bd.flags }?.let { a ->
                        val watched = d.alertId > 0 || vm.watchingQuery(com.dealhunter.app.engine.Discover.watchQuery(d.title), alertsNow) != null
                        BuyAdviceCard(a, canWatch = !watched) { h.confirm(); vm.watchListing(d) }
                    }

                    // the same product at other stores (from what alerts and searches already found)
                    val searchState by vm.search.collectAsState()
                    val others = remember(d.id, d.price, all, searchState) { vm.otherStores(d) }
                    OtherStoresCard(vm, d, others)

                    // bought it? watch for a drop while the store's window is open
                    DealBoughtCard(vm, d)

                    // are the reviews genuine? (reads the same product page download as the live price)
                    DealReviewCard(vm, d, pageLoaded = !loading)

                    // verdict from the price history
                    insight?.let { ins ->
                        val c = verdictColor(ins.verdict)
                        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = c.copy(alpha = 0.12f))) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        when (ins.verdict) {
                                            PriceInsight.Verdict.SUSPICIOUS -> Icons.Rounded.Warning
                                            PriceInsight.Verdict.REAL_DEAL, PriceInsight.Verdict.GOOD_PRICE -> Icons.Rounded.Verified
                                            PriceInsight.Verdict.TOO_EARLY -> Icons.Rounded.HourglassTop
                                            else -> Icons.Rounded.Insights
                                        }, null, tint = c,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(ins.verdict.label, style = MaterialTheme.typography.titleSmall, color = c)
                                }
                                Text(ins.headline, style = MaterialTheme.typography.bodyMedium)
                                Text(PriceInsight.confidence(ins.points, ins.days), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                ins.findings.forEach { f ->
                                    Text(
                                        (when (f.bad) { true -> "! "; false -> "+ "; null -> "- " }) + f.text,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = when (f.bad) { true -> MaterialTheme.colorScheme.error; false -> Color(0xFF16A34A); null -> MaterialTheme.colorScheme.onSurfaceVariant },
                                    )
                                }
                            }
                        }
                    }

                    // price history chart
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Price history", style = MaterialTheme.typography.titleSmall, modifier = Modifier.align(Alignment.CenterVertically))
                                Row {
                                    listOf(30 to "30d", 90 to "90d", 365 to "All").forEach { (days, l) ->
                                        FilterChip(range == days, { range = days }, label = { Text(l) }, modifier = Modifier.padding(start = 4.dp))
                                    }
                                }
                            }
                            val hs = hist
                            if (hs == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 24.dp))
                            else {
                                val since = now - range * 86_400_000L
                                val item = hs.first.filter { it.ts >= since } + PriceInsight.Pt(now, d.landed)
                                val market = hs.second.filter { it.ts >= since }
                                val dots = remember(d.id, all) { vm.chartDots(d) }
                                PriceChart(item, market, d.listPrice, Modifier.padding(top = 8.dp), dots = dots, onExpand = { h.tap(); chartOpen = true })
                                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.OpenInFull, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (dots.isEmpty()) "Tap the chart to expand it" else "${dots.size} listing${if (dots.size == 1) "" else "s"} at other retailers shown as dots - tap the chart to expand it and explore",
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (chartOpen) PriceChartExpanded(
                                    d.title, hs.first, hs.second, d.listPrice, dots, d.landed, range, now,
                                    onOpenDot = { chartOpen = false; vm.openChartItem(it) }, onOpenStore = { open(it) }, onClose = { chartOpen = false },
                                )
                                insight?.let { ins ->
                                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Stat("Lowest", ins.low); Stat("Usual", ins.usual); Stat("Highest", ins.high); Stat("Market", ins.marketNow)
                                    }
                                    Text(
                                        "${ins.points} price reading${if (ins.points == 1) "" else "s"} " + (if (ins.days == 0) "so far today" else "over ${ins.days} day${if (ins.days == 1) "" else "s"}") +
                                            " (prices include shipping). History grows with every check.",
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                                    )
                                }
                            }
                        }
                    }

                    // trust + notes
                    Text("Trust ${d.credibility}/100 - ${trustLabel(d.credibility)}", style = MaterialTheme.typography.titleSmall, color = trustColor(d.credibility))
                    bd.flags.forEach {
                        val info = it.startsWith("i:")
                        Text(if (info) "- ${it.drop(2)}" else "! $it", style = MaterialTheme.typography.bodySmall,
                            color = if (info) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                    }

                    // the score explained (collapsed by default)
                    TextButton(onClick = { showWhy = !showWhy }) {
                        Text(if (showWhy) "Hide how this was scored" else "How this was scored")
                        Icon(if (showWhy) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                    }
                    if (showWhy) {
                        bd.parts.forEach { p ->
                            Column(Modifier.padding(vertical = 2.dp)) {
                                Row {
                                    Text(p.name, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    Text("${(p.value * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                LinearProgressIndicator(
                                    progress = { p.value.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                    color = scoreColor((p.value * 100).toInt()), trackColor = MaterialTheme.colorScheme.outlineVariant,
                                )
                                Text(p.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        bd.trustParts.forEach { p ->
                            Row(Modifier.padding(vertical = 2.dp)) {
                                Text("${p.name}: ${p.note}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                Text("${(p.value * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        val rn = com.dealhunter.app.engine.ReviewScore.note(d.breakdown)
                        bd.dealScore?.let { Text("Deal score $it x trust ${d.credibility} = ${rn?.base ?: d.score}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        rn?.let { n ->
                            Text(
                                if (n.weight == 0) "Reviews: grade ${n.grade} (${n.trust}/100) - not counted (Settings > Reviews)"
                                else "Reviews: grade ${n.grade} (${n.trust}/100) x %.2f = final ${d.score}".format(n.factor),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { h.tap(); vm.noteDeal(com.dealhunter.app.engine.Taste.Kind.VISIT, d); open(d.url.ifBlank { "https://www.google.com/search?q=" + Uri.encode(d.title) }) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Public, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Open at ${d.retailerName.take(18)}", maxLines = 1)
                    }
                    if (d.alertId < 0) {
                        // a search result: offer to watch it instead (one alert per product, as on Discover picks)
                        val watching = vm.watchingQuery(com.dealhunter.app.engine.Discover.watchQuery(d.title), alertsNow)
                        if (watching != null) FilledTonalButton(onClick = { h.tap(); vm.openWatched() }) { Text("Watching") }
                        else OutlinedButton(onClick = { h.confirm(); vm.watchListing(d) }) { Text("Watch price") }
                    } else OutlinedButton(onClick = { h.reject(); vm.dismissDeal(d.id); onClose() }) { Text("Dismiss") }
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, v: Double?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(v?.let { money(it) } ?: "-", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
    }
}
