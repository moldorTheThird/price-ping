package com.dealhunter.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dealhunter.app.data.AppSettings
import com.dealhunter.app.data.DiscoverEntity
import com.dealhunter.app.engine.DealSearch
import com.dealhunter.app.engine.Discover
import com.dealhunter.app.engine.SearchEngine
import com.dealhunter.app.engine.SearchEngine.toListing

private fun price0(v: Double) = if (v == Math.floor(v)) "$%,.0f".format(v) else money(v)

/** The search bar at the top of the Discover feed: tapping it turns the feed into search. */
@Composable
fun SearchPill(lastQuery: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val h = rememberHaptics()
    Surface(
        modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp)).clickable { h.tap(); onClick() },
        shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text(lastQuery?.let { "Back to \"$it\"" } ?: "Search any product for deals",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.Tune, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * Discover in search mode. Before a search: recent searches, ideas from the user's interests, and instant matches from the feed.
 * After: matching picks from the feed, then store deals as they stream in, with sort and filters; any result opens the usual deal page.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiscoverSearch(vm: AppViewModel, s: AppSettings, picks: List<DiscoverEntity>, onExit: () -> Unit) {
    val st by vm.search.collectAsState()
    val filters by vm.searchFilters.collectAsState()
    val sort by vm.searchSort.collectAsState()
    val recent by vm.recentSearches.collectAsState()
    val alerts by vm.alerts.collectAsState()
    var text by rememberSaveable { mutableStateOf(st?.raw ?: "") }
    val focus = remember { FocusRequester() }
    val fm = LocalFocusManager.current
    val h = rememberHaptics()
    val list = rememberLazyListState()
    val showingResults = st != null && text.trim() == st!!.raw.trim()
    LaunchedEffect(Unit) { if (st == null) runCatching { focus.requestFocus() } }
    androidx.activity.compose.BackHandler(onBack = onExit)
    fun submit(t: String = text) {
        if (t.isBlank()) return
        text = t; fm.clearFocus(); h.tap(); vm.runSearch(t)
    }

    Column(Modifier.fillMaxSize()) {
        // the search field takes the place of the Discover header
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { h.tap(); onExit() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Discover") }
            OutlinedTextField(
                text, { text = it }, Modifier.weight(1f).focusRequester(focus), singleLine = true,
                placeholder = { Text("Search any product", maxLines = 1) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { if (text.isNotEmpty()) IconButton(onClick = { text = ""; runCatching { focus.requestFocus() } }) { Icon(Icons.Rounded.Close, "Clear") } },
                shape = RoundedCornerShape(26.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
            )
        }
        AnimatedContent(showingResults, label = "search", transitionSpec = { fadeIn(tween(Motion.ms(220))) togetherWith fadeOut(tween(Motion.ms(120))) }) { results ->
            if (!results) Suggestions(vm, s, picks, text, recent, onSearch = { submit(it) })
            else st?.let { state -> Results(vm, state, filters, sort, picks, alerts, list) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Suggestions(vm: AppViewModel, s: AppSettings, picks: List<DiscoverEntity>, text: String, recent: List<String>, onSearch: (String) -> Unit) {
    val instant = remember(text, picks) { if (text.trim().length < 2) emptyList() else picks.filter { DealSearch.matches(it.title, DealSearch.parse(text).text) }.take(4) }
    val ideas = remember(s.discoverKeywords, s.discoverInterests, recent) {
        val mine = Discover.splitWords(s.discoverKeywords) + Discover.interests.filter { it.id in s.discoverInterests }.mapNotNull { it.keywords.firstOrNull() }
        val seen = recent.map { it.lowercase() }.toSet()
        (mine + listOf("4K TV", "AirPods", "air fryer", "SSD 1TB", "robot vacuum", "LEGO", "monitor under $200", "refurbished iPad", "gaming headset", "electric toothbrush"))
            .distinctBy { it.lowercase() }.filter { it.lowercase() !in seen }.take(10)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (text.isNotBlank()) item {
            val p = DealSearch.parse(text)
            Card(Modifier.fillMaxWidth().clip(CardDefaults.shape).clickable { onSearch(text) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.TravelExplore, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Find deals on \"${p.text.ifBlank { text }}\"", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        val bits = listOfNotNull(
                            when { p.minPrice != null && p.maxPrice != null -> "${price0(p.minPrice)}-${price0(p.maxPrice)}"; p.maxPrice != null -> "under ${price0(p.maxPrice)}"; p.minPrice != null -> "over ${price0(p.minPrice)}"; else -> null },
                            when (p.condition) { "USED" -> "used"; "REFURB" -> "refurbished"; "NEW" -> "new"; else -> null },
                        )
                        Text(if (bits.isEmpty()) "Checks every store that sells it and scores each result" else "Filters: " + bits.joinToString(", "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Icon(Icons.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        }
        if (instant.isNotEmpty()) {
            item { Text("Already in your Discover feed", style = MaterialTheme.typography.titleSmall) }
            items(instant, key = { "i${it.id}" }) { d -> PickCard(d) { vm.openDiscover(d) } }
        }
        if (recent.isNotEmpty()) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Recent", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.forgetRecentSearches() }) { Text("Clear") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                recent.forEach { r -> AssistChip(onClick = { onSearch(r) }, label = { Text(r, maxLines = 1) }, leadingIcon = { Icon(Icons.Rounded.History, null, Modifier.size(16.dp)) }) }
            }
        }
        item {
            Text("Ideas", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ideas.forEach { r -> SuggestionChip(onClick = { onSearch(r) }, label = { Text(r, maxLines = 1) }) }
            }
        }
        item {
            Text(
                "Type a product the way you'd say it. Add \"under \$200\", \"\$50-\$100\", \"used\" or \"refurbished\" and they become filters. " +
                    "Price Ping asks the stores that sell that kind of product, scores every result the same way as your alerts, and puts the best deals first.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun Results(
    vm: AppViewModel, st: SearchEngine.State, f: DealSearch.Filters, sort: DealSearch.Sort, picks: List<DiscoverEntity>,
    alerts: List<com.dealhunter.app.data.AlertEntity>, list: androidx.compose.foundation.lazy.LazyListState,
) {
    val h = rememberHaptics()
    val shown = remember(st.hits, f, sort) { DealSearch.apply(st.hits, f, sort) }
    val cards = remember(shown) { shown.map { it to it.toListing() } }
    val fromFeed = remember(st.parsed.text, picks) { picks.filter { DealSearch.matches(it.title, st.parsed.text) }.take(8) }
    val watching = vm.watchingQuery(st.parsed.text, alerts)
    var sheet by remember { mutableStateOf<String?>(null) }   // "price" | "stores"
    // a new sort or filter starts from the top
    LaunchedEffect(f, sort) { if (list.firstVisibleItemIndex > 2) list.animateScrollToItem(0) }

    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        stickyHeader { FilterBar(vm, st, f, sort) { sheet = it } }
        item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val total = st.stores.size
                    val storesWith = st.stores.count { it.state == SearchEngine.DONE }
                    Text(
                        when {
                            st.error != null -> st.error
                            st.running && st.hits.isEmpty() -> "Asking $total store${if (total == 1) "" else "s"}..."
                            shown.size != st.hits.size -> "${shown.size} of ${st.hits.size} deals match your filters"
                            else -> "${st.hits.size} deal${if (st.hits.size == 1) "" else "s"} from $storesWith store${if (storesWith == 1) "" else "s"}"
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (st.running) {
                        val frac by androidx.compose.animation.core.animateFloatAsState(if (total == 0) 0f else st.done.toFloat() / total, tween(Motion.ms(400)), label = "progress")
                        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(3.dp)))
                        Text(if (st.stores.none { it.waiting }) "Finishing up..." else "Still waiting for " + st.stores.filter { it.waiting }.take(4).joinToString { it.name } + (if (st.stores.count { it.waiting } > 4) " and more" else ""),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else if (st.error == null) Text("Searched ${ago(st.at)} - " + (if (sort == DealSearch.Sort.BEST) "best deals first" else "sorted by ${sort.label.lowercase()}") + ". Tap a deal for its live price, history and review check.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (watching != null) FilledTonalButton(onClick = { h.tap(); vm.openWatched() }) { Icon(Icons.Rounded.NotificationsActive, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Watching") }
                        else OutlinedButton(onClick = { h.confirm(); vm.watchSearch(st.parsed.text, f) }, enabled = st.parsed.text.length >= 2) {
                            Icon(Icons.Rounded.NotificationAdd, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Watch this search")
                        }
                        TextButton(onClick = { h.tick(); vm.runSearch(st.raw, force = true) }, enabled = !st.running) { Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Search again") }
                    }
                }
            }
        }
        if (fromFeed.isNotEmpty() && !f.storesOnly) {
            item { FeedLabel("In your Discover feed", "deal posts that match") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(fromFeed, key = { "f${it.id}" }) { d -> HeroCard(d, Modifier.width(260.dp)) { vm.openDiscover(d) } }
                }
            }
        }
        if (cards.isNotEmpty()) item { FeedLabel(if (sort == DealSearch.Sort.BEST) "Best deals" else sort.label, "from the stores, scored like your alerts") }
        items(cards, key = { "h" + it.first.key + it.first.storeId }) { (hit, l) ->
            // a saving is only worth highlighting on a listing the engine trusts (a "suspiciously low" price is not a saving)
            val note = hit.savingPct?.takeIf { it >= 5 && hit.trust >= 50 }?.let { p -> if (hit.listPrice != null && hit.listPrice > hit.price) "$p% off" else "$p% below the usual price" }
            Box(Modifier.animateItemPlacement().padding(horizontal = 16.dp)) {
                DealCard(l, alertName = null, highlight = false, note = (if (hit.community) "Community deal post" + (note?.let { " - $it" } ?: "") else note)) { vm.openHit(hit) }
            }
        }
        if (st.running && cards.isEmpty()) items(3) { Box(Modifier.padding(horizontal = 16.dp)) { SkeletonCard() } }
        if (!st.running && st.error == null && shown.isEmpty()) item {
            EmptyState(Icons.Rounded.SearchOff,
                if (st.hits.isEmpty()) "No deals found" else "Nothing matches these filters",
                if (st.hits.isEmpty()) "Try fewer or more general words (a brand and product type usually work best), or check the store list below."
                else "${st.hits.size} deals were found - loosen a filter to see them.") {
                if (st.hits.isNotEmpty()) OutlinedButton(onClick = { vm.searchFilters.value = DealSearch.Filters() }) { Text("Clear filters") }
            }
        }
        val skipped = st.stores.filter { it.state == SearchEngine.ERROR }
        val partial = st.stores.filter { it.state == SearchEngine.DONE && it.note?.startsWith("partial results") == true }
        if (!st.running && st.stores.isNotEmpty()) item {
            Text(
                "Asked ${st.stores.size} stores that sell this kind of product" +
                    (st.stores.filter { it.state == SearchEngine.EMPTY }.takeIf { it.isNotEmpty() }?.let { e -> ". No results at " + e.joinToString { it.name } } ?: "") +
                    (if (partial.isNotEmpty()) ". Only part of the results loaded from " + partial.joinToString { it.name } else "") +
                    (if (skipped.isNotEmpty()) ". Not available: " + skipped.joinToString("; ") { "${it.name} (${it.note?.substringBefore(" - ")?.take(60)})" } else "") + ".",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
    }
    when (sheet) {
        "price" -> PriceSheet(f, st.hits, onApply = { lo, hi -> vm.searchFilters.value = f.copy(minPrice = lo, maxPrice = hi) }, onDismiss = { sheet = null })
        "stores" -> StoresSheet(f, st.hits, onApply = { ids -> vm.searchFilters.value = f.copy(stores = ids) }, onDismiss = { sheet = null })
    }
}

@Composable
private fun FeedLabel(title: String, sub: String?) {
    Row(Modifier.padding(start = 20.dp, end = 16.dp, top = 6.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        sub?.let { Spacer(Modifier.width(8.dp)); Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 2.dp)) }
    }
}

/** Sort and filters, pinned above the results. */
@Composable
private fun FilterBar(vm: AppViewModel, st: SearchEngine.State, f: DealSearch.Filters, sort: DealSearch.Sort, openSheet: (String) -> Unit) {
    val h = rememberHaptics()
    var sortMenu by remember { mutableStateOf(false) }
    var condMenu by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.background) {
        LazyRow(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Box {
                    FilterChip(sort != DealSearch.Sort.BEST, { sortMenu = true }, label = { Text(sort.label) },
                        leadingIcon = { Icon(Icons.Rounded.SwapVert, null, Modifier.size(18.dp)) }, trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null) })
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        DealSearch.Sort.entries.forEach { o ->
                            DropdownMenuItem(text = { Text(o.label) }, onClick = { h.tick(); vm.searchSort.value = o; sortMenu = false },
                                trailingIcon = { if (o == sort) Icon(Icons.Rounded.Check, null) })
                        }
                    }
                }
            }
            item {
                val label = when {
                    f.minPrice != null && f.maxPrice != null -> "${price0(f.minPrice)}-${price0(f.maxPrice)}"
                    f.maxPrice != null -> "Under ${price0(f.maxPrice)}"; f.minPrice != null -> "Over ${price0(f.minPrice)}"; else -> "Price"
                }
                FilterChip(f.minPrice != null || f.maxPrice != null, { openSheet("price") }, label = { Text(label) }, trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null) })
            }
            item {
                Box {
                    FilterChip(f.condition != "ANY", { condMenu = true }, label = { Text(when (f.condition) { "NEW" -> "New"; "USED" -> "Used"; "REFURB" -> "Refurbished"; else -> "Condition" }) },
                        trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null) })
                    DropdownMenu(condMenu, { condMenu = false }) {
                        listOf("ANY" to "Any condition", "NEW" to "New", "REFURB" to "Refurbished / open box", "USED" to "Used").forEach { (c, l) ->
                            DropdownMenuItem(text = { Text(l) }, onClick = { h.tick(); vm.searchFilters.value = f.copy(condition = c); condMenu = false },
                                trailingIcon = { if (c == f.condition) Icon(Icons.Rounded.Check, null) })
                        }
                    }
                }
            }
            item {
                FilterChip(f.stores.isNotEmpty(), { openSheet("stores") }, label = { Text(if (f.stores.isEmpty()) "Stores" else "${f.stores.size} store${if (f.stores.size == 1) "" else "s"}") },
                    trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null) })
            }
            item { FilterChip(f.inStockOnly, { vm.searchFilters.value = f.copy(inStockOnly = !f.inStockOnly) }, label = { Text("In stock") }) }
            item { FilterChip(f.freeShippingOnly, { vm.searchFilters.value = f.copy(freeShippingOnly = !f.freeShippingOnly) }, label = { Text("Free shipping") }) }
            if (st.hits.any { it.community }) item { FilterChip(f.storesOnly, { vm.searchFilters.value = f.copy(storesOnly = !f.storesOnly) }, label = { Text("Store listings only") }) }
            if (f.active > 0) item {
                AssistChip(onClick = { h.reject(); vm.searchFilters.value = DealSearch.Filters() }, label = { Text("Clear (${f.active})") }, leadingIcon = { Icon(Icons.Rounded.FilterAltOff, null, Modifier.size(18.dp)) })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PriceSheet(f: DealSearch.Filters, hits: List<DealSearch.Hit>, onApply: (Double?, Double?) -> Unit, onDismiss: () -> Unit) {
    var lo by remember { mutableStateOf(f.minPrice?.let { "%.0f".format(it) } ?: "") }
    var hi by remember { mutableStateOf(f.maxPrice?.let { "%.0f".format(it) } ?: "") }
    val prices = hits.map { it.landed }.sorted()
    // quick ranges from the results themselves (roughly thirds), plus round numbers
    val presets = remember(prices) {
        val round = listOf(25.0, 50.0, 100.0, 200.0, 300.0, 500.0, 1000.0, 2000.0)
        val top = prices.lastOrNull() ?: 0.0
        round.filter { it < top }.takeLast(4)
    }
    val h = rememberHaptics()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Price (with shipping)", style = MaterialTheme.typography.titleMedium)
            if (prices.isNotEmpty()) Text("Results range from ${money(prices.first())} to ${money(prices.last())}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(lo, { lo = it.filter { c -> c.isDigit() || c == '.' } }, Modifier.weight(1f), label = { Text("Min") }, prefix = { Text("$") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Text("to")
                OutlinedTextField(hi, { hi = it.filter { c -> c.isDigit() || c == '.' } }, Modifier.weight(1f), label = { Text("Max") }, prefix = { Text("$") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
            if (presets.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.forEach { p -> SuggestionChip(onClick = { h.tick(); lo = ""; hi = "%.0f".format(p) }, label = { Text("Under ${price0(p)}") }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { onApply(null, null); onDismiss() }, modifier = Modifier.weight(1f)) { Text("Any price") }
                Button(onClick = { h.confirm(); onApply(lo.toDoubleOrNull(), hi.toDoubleOrNull()); onDismiss() }, modifier = Modifier.weight(1f)) { Text("Apply") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StoresSheet(f: DealSearch.Filters, hits: List<DealSearch.Hit>, onApply: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    val counts = remember(hits) { DealSearch.storeCounts(hits) }
    val all = remember(counts) { counts.map { it.first }.toSet() }
    // no filter = every store ticked
    var picked by remember { mutableStateOf(f.stores.ifEmpty { all }) }
    val h = rememberHaptics()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        // scrolls, so the buttons stay reachable however many stores answered
        Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
            Text("Stores", style = MaterialTheme.typography.titleMedium)
            Text("Only stores that returned results for this search", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            counts.forEach { (id, name, n) ->
                fun toggle() { h.tick(); picked = if (id in picked) picked - id else picked + id }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { toggle() }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(id in picked, { toggle() })
                    Text(name, Modifier.weight(1f))
                    Text("$n", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { onApply(emptySet()); onDismiss() }, modifier = Modifier.weight(1f)) { Text("All stores") }
                Button(onClick = { h.confirm(); onApply(if (picked.containsAll(all) || picked.isEmpty()) emptySet() else picked); onDismiss() }, modifier = Modifier.weight(1f)) { Text("Apply") }
            }
        }
    }
}
