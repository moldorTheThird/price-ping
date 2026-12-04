package com.dealhunter.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dealhunter.app.data.AppSettings
import com.dealhunter.app.data.DiscoverEntity
import com.dealhunter.app.data.ListingEntity
import com.dealhunter.app.engine.Discover
import com.dealhunter.app.engine.DiscoverFresh
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt

private val personalReasons = listOf("Because you", "Like deals you", "Goes with something", "More in ")
private const val SAVED = "__saved__"
private const val TRENDING = "__trending__"
private const val NEWEST = "__newest__"
private const val DISCOUNT = "__discount__"
private const val CODES = "__codes__"

/**
 * "Hot right now": community votes earned per hour since the post, plus a bit for a big discount. Posts without votes (DealNews,
 * Ben's Bargains) count as a modest 15 so a fresh editor's pick still ranks near fresh community favourites.
 */
internal fun hotness(d: DiscoverEntity, now: Long): Double {
    val ageH = ((now - d.postedAt).coerceAtLeast(0) / 3_600_000.0)
    val votes = (d.thumbs ?: 15).coerceAtLeast(0).toDouble()
    return votes / Math.pow(ageH + 2.0, 0.7) + (d.discountPct ?: 0) / 25.0
}

/**
 * The home tab: the best deals from the public deal feeds, picked for the user's interests and deal style, best first.
 * Pull down to refresh; swipe a pick right to save it or left to hide it; tap it for the full story.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun DiscoverScreen(vm: AppViewModel, s: AppSettings, onSetup: () -> Unit, onOpenDeal: (ListingEntity) -> Unit) {
    val picks by vm.discover.collectAsState()
    val running by vm.discoverRunning.collectAsState()
    val error by vm.discoverError.collectAsState()
    val deals by vm.deals.collectAsState()
    val h = rememberHaptics()
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val lastSearch by vm.search.collectAsState()
    LaunchedEffect(s.hasDiscoverPrefs, s.discoverSetupDone, s.personalized) { if (s.hasDiscoverPrefs || s.discoverSetupDone || s.personalized) vm.discoverOpened() }
    // something to rank by: chosen interests, or learned activity
    val tailored = s.hasDiscoverPrefs || s.personalized

    val pull = rememberPullToRefreshState()
    val passed by vm.discoverPassed.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(Unit) { com.dealhunter.app.engine.DiscoverEngine.loadPassed(context) }
    val feedList = androidx.compose.foundation.lazy.rememberLazyListState()
    val topRow = androidx.compose.foundation.lazy.rememberLazyListState()
    var headline by remember { mutableStateOf(emptyList<DiscoverEntity>()) }
    val needsSetup = !s.hasDiscoverPrefs && !s.discoverSetupDone && !s.personalized
    val loadingMore by vm.discoverLoadingMore.collectAsState()
    val moreLeft by vm.discoverMoreLeft.collectAsState()
    val visible = remember(picks, filter, passed) {
        val now = System.currentTimeMillis()
        val refreshedAt = vm.discoverLast()
        // after a pull, what was already looked at moves down; the sort is stable, so each view keeps its own order otherwise
        fun tier(d: DiscoverEntity) = DiscoverFresh.tier(passed.has(d.itemKey, d.title, d.store, d.price), passed.isEmpty, d.score, d.firstSeen == refreshedAt)
        fun looked(d: DiscoverEntity) = passed.has(d.itemKey, d.title, d.store, d.price)
        when (filter) {
            SAVED -> picks.filter { it.saved }
            TRENDING -> picks.sortedByDescending { hotness(it, now) }.sortedBy { looked(it) }
            NEWEST -> picks.sortedByDescending { it.postedAt }
            DISCOUNT -> (picks.filter { (it.discountPct ?: 0) >= 5 }.sortedByDescending { it.discountPct } + picks.filter { (it.discountPct ?: 0) < 5 }.sortedByDescending { it.score }).sortedBy { looked(it) }
            CODES -> picks.filter { it.couponList.isNotEmpty() || it.clipCoupon != null || "needs-coupon" in it.flags }.sortedByDescending { it.score }.sortedBy { looked(it) }
            // best first; picks read while scrolling ("keep scrolling" pages) come after the ones from the last refresh, so the list only grows at the end
            null -> picks.sortedWith(compareBy<DiscoverEntity> { if (it.firstSeen > refreshedAt) 1 else 0 }.thenBy { tier(it) }.thenByDescending { it.score })
            else -> picks.filter { it.interest == filter }.sortedBy { tier(it) }
        }
    }
    // the carousel: the best picks that match the user (only in "For you" and interest views; the other views are plain ranked lists)
    val top = remember(visible, filter) {
        if (filter == SAVED || filter == TRENDING || filter == NEWEST || filter == DISCOUNT || filter == CODES) emptyList()
        else {
            val allGood = visible.filter { it.score >= DiscoverFresh.GOOD }
            // the headline row only repeats a deal already looked at when there is nothing else good
            val good = allGood.filterNot { passed.has(it.itemKey, it.title, it.store, it.price) }.ifEmpty { allGood }
            val mine = good.filter { it.interest != null || !tailored }
            (mine.take(6) + if (mine.size < 3) (good - mine.toSet()).take(3 - mine.size) else emptyList())
        }
    }
    val rest = remember(visible, top) { visible - top.toSet() }
    SideEffect { headline = top }
    // a new best deal is shown, not left off to the side: the row otherwise stays on the card it was showing
    var firstShown by rememberSaveable { mutableStateOf(-1L) }
    LaunchedEffect(top.firstOrNull()?.id) {
        val id = top.firstOrNull()?.id ?: return@LaunchedEffect
        if (id != firstShown) { firstShown = id; topRow.scrollToItem(0) }
    }
    val fromAlerts = remember(deals) { deals.filter { it.inStock && it.score >= 75 }.sortedByDescending { it.score }.take(3) }
    val tabs = remember(picks) { picks.mapNotNull { it.interest }.distinct().filter { it != "custom" }.mapNotNull { Discover.interest(it) } }

    // remember which picks have been on screen, for the next pull
    LaunchedEffect(feedList) {
        snapshotFlow { feedList.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Long } }.distinctUntilChanged().collect { vm.sawPicks(it) }
    }
    if (pull.isRefreshing) LaunchedEffect(true) {
        h.tick()
        val r = vm.pullDiscover(headline)
        // show the new ones from the top (a list otherwise stays on whatever it was showing)
        feedList.scrollToItem(0)
        pull.endRefresh()
        if (r.error == null) h.confirm()
    }
    // search lives inside Discover: the feed slides away under the search field and comes back where it was
    // tapping the Discover tab while on it: out of search, else back to the top (where the search bar is)
    LaunchedEffect(Unit) {
        vm.tabReselect.collect { r -> if (r == "discover") { if (searching) searching = false else feedList.animateScrollToItem(0) } }
    }
    // a different view starts at the top of the list
    LaunchedEffect(filter) { if (feedList.firstVisibleItemIndex > 3) feedList.scrollToItem(3) }
    // keep scrolling: close to the end of the feed, read the next page of deals
    LaunchedEffect(feedList, needsSetup) {
        snapshotFlow { val li = feedList.layoutInfo; li.totalItemsCount > 0 && (li.visibleItemsInfo.lastOrNull()?.index ?: 0) >= li.totalItemsCount - 4 }
            .distinctUntilChanged()
            .collect { near -> if (near && !needsSetup && picks.isNotEmpty() && filter != SAVED) vm.loadMoreDiscover() }
    }
    AnimatedContent(searching, label = "discover-search", transitionSpec = {
        if (targetState) (fadeIn(tween(Motion.ms(220))) + slideInVertically(tween(Motion.ms(260))) { it / 12 }) togetherWith fadeOut(tween(Motion.ms(150)))
        else fadeIn(tween(Motion.ms(220))) togetherWith (fadeOut(tween(Motion.ms(150))) + slideOutVertically(tween(Motion.ms(220))) { it / 12 })
    }) { inSearch ->
    if (inSearch) DiscoverSearch(vm, s, picks, onExit = { searching = false })
    else Box(Modifier.fillMaxSize().nestedScroll(pull.nestedScrollConnection)) {
        LazyColumn(Modifier.fillMaxSize(), state = feedList, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Box(Modifier.padding(horizontal = 16.dp)) {
                    ScreenHeader("Discover", when {
                        needsSetup -> "Deals picked for what you're into"
                        running && picks.isEmpty() -> "Finding the best deals for you..."
                        else -> (if (s.personalized) "Personalized \u00b7 " else "") + "${picks.size} pick${if (picks.size == 1) "" else "s"} \u00b7 updated ${ago(vm.discoverLast())}"
                    }) {
                        IconButton(onClick = { h.tap(); onSetup() }) { Icon(Icons.Rounded.Tune, "Edit interests") }
                        SettingsGear()
                    }
                }
            }
            item { SearchPill(lastSearch?.raw, onClick = { searching = true }, modifier = Modifier.padding(horizontal = 16.dp)) }
            if (needsSetup) item { SetupCard(onSetup) { vm.updateSettings { it.copy(discoverSetupDone = true) }; vm.refreshDiscover() } }
            else {
                if (!s.personalized && !s.personalizeOffered) item(key = "offer") { PersonalizeCard(onOn = { vm.setPersonalized(true) }, onNo = { vm.declinePersonalized() }) }
                if (picks.isNotEmpty()) item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { FilterChip(filter == null, { filter = null }, label = { Text("For you") }, leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(16.dp)) }) }
                        item { FilterChip(filter == TRENDING, { filter = if (filter == TRENDING) null else TRENDING }, label = { Text("Trending") }, leadingIcon = { Icon(Icons.Rounded.LocalFireDepartment, null, Modifier.size(16.dp)) }) }
                        item { FilterChip(filter == NEWEST, { filter = if (filter == NEWEST) null else NEWEST }, label = { Text("Newest") }, leadingIcon = { Icon(Icons.Rounded.Schedule, null, Modifier.size(16.dp)) }) }
                        item { FilterChip(filter == DISCOUNT, { filter = if (filter == DISCOUNT) null else DISCOUNT }, label = { Text("Biggest discount") }, leadingIcon = { Icon(Icons.Rounded.Percent, null, Modifier.size(16.dp)) }) }
                        if (picks.any { it.couponList.isNotEmpty() || it.clipCoupon != null || "needs-coupon" in it.flags })
                            item { FilterChip(filter == CODES, { filter = if (filter == CODES) null else CODES }, label = { Text("Needs a code") }, leadingIcon = { Icon(Icons.Rounded.ConfirmationNumber, null, Modifier.size(16.dp)) }) }
                        val savedN = picks.count { it.saved }
                        if (savedN > 0) item { FilterChip(filter == SAVED, { filter = if (filter == SAVED) null else SAVED }, label = { Text("Saved ($savedN)") }, leadingIcon = { Icon(Icons.Rounded.Bookmark, null, Modifier.size(16.dp)) }) }
                        items(tabs, key = { it.id }) { i -> FilterChip(filter == i.id, { filter = if (filter == i.id) null else i.id }, label = { Text("${i.emoji} ${i.label}") }) }
                        if (picks.any { it.interest == "custom" }) item { FilterChip(filter == "custom", { filter = if (filter == "custom") null else "custom" }, label = { Text("Your keywords") }) }
                    }
                }
                error?.let { e -> item { Text(e, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) } }
                if (picks.isEmpty() && running) items(4) { SkeletonCard() }
                else if (visible.isEmpty()) item {
                    EmptyState(Icons.Rounded.TravelExplore, if (filter == SAVED) "Nothing saved" else "No picks right now",
                        if (filter == SAVED) "Swipe a pick to the right, or tap the bookmark, to keep it here."
                        else "Pull down to look again, or add interests and keywords so Discover has more to go on.") {
                        OutlinedButton(onClick = onSetup) { Text("Edit interests") }
                    }
                }
                if (top.isNotEmpty()) {
                    item { SectionLabel("Top picks", "the best of the best right now") }
                    item {
                        LazyRow(state = topRow, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(top, key = { it.id }) { d -> HeroCard(d, Modifier.animateItemPlacement()) { vm.openDiscover(d) } }
                        }
                    }
                }
                if (rest.isNotEmpty()) item {
                    SectionLabel(when (filter) { SAVED -> "Saved"; TRENDING -> "Trending now"; NEWEST -> "Newest"; DISCOUNT -> "Biggest discounts"; CODES -> "Codes and coupons"; else -> "More for you" },
                        when (filter) { SAVED -> null; TRENDING -> "most upvoted for how new they are"; NEWEST -> "just posted first"; DISCOUNT -> "biggest % off first"; CODES -> "tap a code to copy it"; else -> "swipe right to save, left to hide" })
                }
                items(rest, key = { it.id }) { d ->
                    SwipePick(d, onSave = { vm.toggleDiscoverSaved(d.id) }, onHide = { vm.hideDiscover(d) }, modifier = Modifier.animateItemPlacement().padding(horizontal = 16.dp)) {
                        PickCard(d, onSave = { vm.toggleDiscoverSaved(d.id) }, onHide = { vm.hideDiscover(d) }) { vm.openDiscover(d) }
                    }
                }
                // keep scrolling: the next page loads as the end comes into view
                if (picks.isNotEmpty() && !needsSetup && filter != SAVED) item(key = "more") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        when {
                            loadingMore -> Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp))
                                Text("Finding more deals...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            !moreLeft -> Text("That's every deal for now. Pull down for fresh ones.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else -> TextButton(onClick = { vm.loadMoreDiscover() }) { Text("Show more deals") }
                        }
                    }
                }
                if (fromAlerts.isNotEmpty() && filter == null) {
                    item { SectionLabel("From your alerts", "your best-scoring deals") }
                    items(fromAlerts, key = { "a${it.id}" }) { d -> Box(Modifier.padding(horizontal = 16.dp)) { DealCard(d, alertName = null, highlight = false) { onOpenDeal(d) } } }
                }
                if (picks.isNotEmpty()) item {
                    Text(
                        "Picks come from public deal feeds (Slickdeals, DealNews, Ben's Bargains, TechBargains), ranked by how well they match you" + (if (s.personalized) " (including what you've searched, watched, bought, saved and hidden)" else "") + ", how big the saving is, how popular they are and how fresh. Always confirm the price at the store.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            }
        }
        PullToRefreshContainer(pull, Modifier.align(Alignment.TopCenter))
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SectionLabel(title: String, sub: String?) {
    FlowRow(Modifier.padding(start = 20.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.alignByBaseline(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        sub?.let { Text(it, Modifier.alignByBaseline(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun SetupCard(onSetup: () -> Unit, onSkip: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Text("Tell Price Ping what you're into", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(
                "Pick a few interests or hobbies and the kind of deals you like. Discover then finds the best deals in them every few hours, " +
                    "learns from what you open, save and hide, and can ping you about the standouts.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onSetup) { Text("Pick interests") }
                TextButton(onClick = onSkip) { Text("Just show top deals") }
            }
        }
    }
}

/** Offered once: personalization is off until the user says yes. */
@Composable
private fun PersonalizeCard(onOn: () -> Unit, onNo: () -> Unit) {
    val h = rememberHaptics()
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                Spacer(Modifier.width(8.dp))
                Text("Make Discover yours", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Text(
                "Rank deals by what you search, watch, buy, save and hide. It stays on this phone, and you can see or delete it any time in Settings > Discover.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { h.confirm(); onOn() }) { Text("Turn on") }
                TextButton(onClick = { h.tap(); onNo() }) { Text("Not now") }
            }
        }
    }
}

/** Big card for the "Top picks" carousel. */
@Composable
internal fun HeroCard(d: DiscoverEntity, modifier: Modifier, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Card(modifier.width(236.dp).pressFx(shape, onClick = onOpen), shape = shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Box {
            NetImage(d.imageUrl, Modifier.fillMaxWidth().height(150.dp), maxPx = 500, contentScale = ContentScale.Crop, description = d.title)
            d.discountPct?.takeIf { it >= 5 }?.let { OffBadge(it, Modifier.align(Alignment.TopStart).padding(8.dp)) }
            Box(Modifier.align(Alignment.TopEnd).padding(6.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), RoundedCornerShape(50)).padding(2.dp)) {
                ScoreRing(d.score, 34.dp, 4.dp)
            }
            if (d.saved) Icon(Icons.Rounded.Bookmark, "Saved", Modifier.align(Alignment.BottomEnd).padding(8.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(d.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.heightIn(min = 40.dp))
            PriceLine(d, big = true)
            DealExtras(d, compact = true)
            Text(listOfNotNull(d.store, interestLabel(d.interest)).joinToString(" - "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Row card for the list under the carousel. [onSave] / [onHide] add the same two actions swiping does, as a menu button and as
 * screen-reader actions, so nothing depends on being able to swipe.
 */
@Composable
internal fun PickCard(d: DiscoverEntity, onSave: (() -> Unit)? = null, onHide: (() -> Unit)? = null, onOpen: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val h = rememberHaptics()
    val saveLabel = if (d.saved) "Unsave" else "Save"
    Card(
        Modifier.fillMaxWidth().pressFx(onClick = onOpen).semantics {
            customActions = listOfNotNull(
                onSave?.let { CustomAccessibilityAction(saveLabel) { it(); true } },
                onHide?.let { CustomAccessibilityAction("Not interested") { it(); true } },
            )
        },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                NetImage(d.imageUrl, Modifier.size(84.dp).clip(RoundedCornerShape(12.dp)), maxPx = 240, contentScale = ContentScale.Crop, description = d.title)
                if (d.saved) Icon(Icons.Rounded.Bookmark, "Saved", Modifier.align(Alignment.TopEnd).size(20.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(d.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                PriceLine(d, big = false)
                Text(listOfNotNull(d.store, d.source, ago(d.postedAt)).joinToString(" - "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // why it is here, when it is here because of the user's own activity; otherwise what the post says
                val why = d.reasons.lineSequence().firstOrNull()?.takeIf { r -> personalReasons.any { r.startsWith(it) } }
                if (why != null) Text(why, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                else if (d.summary.isNotBlank()) Text(d.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                DealExtras(d, compact = true)
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ScoreRing(d.score, 42.dp, 5.dp)
                // with large text the word under the ring would take the title's room; the ring alone says it
                if (roomForRingLabels()) Text(pickLabel(d.score), style = MaterialTheme.typography.labelSmall, color = scoreColor(d.score), maxLines = 1)
                if (onSave != null || onHide != null) Box {
                    IconButton(onClick = { h.tap(); menu = true }) { Icon(Icons.Rounded.MoreHoriz, "Save or hide this pick") }
                    DropdownMenu(menu, { menu = false }) {
                        onSave?.let { act -> DropdownMenuItem(text = { Text(saveLabel) }, leadingIcon = { Icon(if (d.saved) Icons.Rounded.BookmarkRemove else Icons.Rounded.BookmarkAdd, null) }, onClick = { menu = false; h.confirm(); act() }) }
                        onHide?.let { act -> DropdownMenuItem(text = { Text("Not interested") }, leadingIcon = { Icon(Icons.Rounded.VisibilityOff, null) }, onClick = { menu = false; h.reject(); act() }) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PriceLine(d: DiscoverEntity, big: Boolean) {
    // a wrapping row: with a large font the extra figures move to the next line instead of being squeezed letter by letter
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(money(d.price), Modifier.alignByBaseline(), style = if (big) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
        d.wasPrice?.takeIf { it > d.price }?.let {
            Text(money(it), Modifier.alignByBaseline(), style = MaterialTheme.typography.bodySmall, textDecoration = TextDecoration.LineThrough, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        if (!big) d.discountPct?.takeIf { it >= 5 }?.let { Text("-$it%", Modifier.alignByBaseline(), style = MaterialTheme.typography.labelMedium, color = Color(0xFF16A34A), fontWeight = FontWeight.Bold, maxLines = 1) }
    }
}

@Composable
private fun OffBadge(pct: Int, modifier: Modifier) {
    Text("-$pct%", modifier.background(Color(0xFF16A34A), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
}

fun pickLabel(score: Int) = when {
    score >= 85 -> "Standout"
    score >= 70 -> "Great pick"
    score >= 55 -> "Good pick"
    else -> "Worth a look"
}

/**
 * What a deal needs that the price doesn't say: promo codes (tap to copy), a coupon to clip, Prime / membership. [compact] = one row for cards.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DealExtras(d: DiscoverEntity, compact: Boolean) {
    val codes = d.couponList
    val needs = d.flags.split(',')
    // the post says a code or coupon is needed but does not spell it out: say so, so the price is not read as the shelf price
    val unnamed = "needs-coupon" in needs && codes.isEmpty() && d.clipCoupon == null
    if (!unnamed && codes.isEmpty() && d.clipCoupon == null && "needs-prime" !in needs && "needs-membership" !in needs) return
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    val ctx = LocalContext.current
    val h = rememberHaptics()
    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        codes.take(if (compact) 2 else 3).forEach { c ->
            Row(Modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.tertiaryContainer)
                .clickable(onClickLabel = "Copy code $c") {
                    h.confirm(); clip.setText(androidx.compose.ui.text.AnnotatedString(c))
                    android.widget.Toast.makeText(ctx, "Code $c copied", android.widget.Toast.LENGTH_SHORT).show()
                }.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.ContentCopy, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
                Spacer(Modifier.width(4.dp))
                Text("Code $c", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
        }
        d.clipCoupon?.let { amt -> Tag(if (amt.isBlank()) "Clip coupon" else "Clip $amt coupon") }
        if (unnamed) Tag("Code needed")
        if ("needs-prime" in needs) Tag("Prime price")
        if ("needs-membership" in needs) Tag("Members only")
    }
}

@Composable
private fun Tag(text: String) = Text(text, Modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 8.dp, vertical = 3.dp),
    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)

private fun interestLabel(id: String?): String? = when (id) {
    null -> "Popular"
    "custom" -> "Your keywords"
    "you" -> "For you"
    else -> Discover.interest(id)?.let { "${it.emoji} ${it.label}" }
}

/**
 * Swipe right = save / unsave (snaps back), swipe left = hide. Only a clearly sideways drag counts: the finger must move sideways
 * well past the touch slop and at least 2.5x more than it moves up or down, so scrolling the feed never triggers it; and only the
 * distance decides (40% of the card), never a quick flick. A haptic tick when the swipe passes the point where letting go acts.
 */
@Composable
private fun SwipePick(d: DiscoverEntity, onSave: () -> Unit, onHide: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    val h = rememberHaptics()
    val save by rememberUpdatedState(onSave)
    val hide by rememberUpdatedState(onHide)
    val scope = rememberCoroutineScope()
    val offset = remember { androidx.compose.animation.core.Animatable(0f) }
    var width by remember { mutableIntStateOf(1) }
    var armed by remember { mutableStateOf(false) }
    val slop = androidx.compose.ui.platform.LocalViewConfiguration.current.touchSlop
    Box(modifier.onSizeChanged { width = it.width }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var dx = 0f; var dy = 0f; var dragging = false
            while (true) {
                val ev = awaitPointerEvent()
                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                if (!c.pressed) break
                val delta = c.positionChange()
                if (!dragging) {
                    if (c.isConsumed) break
                    dx += delta.x; dy += delta.y
                    if (kotlin.math.abs(dy) > slop) break                                   // the list is being scrolled
                    if (kotlin.math.abs(dx) > slop * 1.5f) {
                        if (kotlin.math.abs(dx) > 2.5f * kotlin.math.abs(dy)) { dragging = true; c.consume() } else break
                    }
                } else {
                    c.consume()
                    val v = offset.value + delta.x
                    scope.launch { offset.snapTo(v) }
                    val past = kotlin.math.abs(v) >= width * 0.4f
                    if (past != armed) { armed = past; if (past) h.tick() }
                }
            }
            if (dragging) {
                val v = offset.value
                armed = false
                when {
                    v >= width * 0.4f -> { h.confirm(); save(); scope.launch { offset.animateTo(0f, spring(dampingRatio = 0.75f)) } }
                    v <= -width * 0.4f -> { h.reject(); scope.launch { offset.animateTo(-width * 1.1f, tween(Motion.ms(180))); hide(); offset.snapTo(0f) } }
                    else -> scope.launch { offset.animateTo(0f, spring(dampingRatio = 0.8f)) }
                }
            }
        }
    }) {
        val v = offset.value
        if (v != 0f) {
            val saving = v > 0
            val past = kotlin.math.abs(v) >= width * 0.4f
            val color by animateColorAsState(
                when { !past -> MaterialTheme.colorScheme.surfaceContainerHigh; saving -> MaterialTheme.colorScheme.primaryContainer; else -> MaterialTheme.colorScheme.errorContainer },
                label = "swipe")
            Box(Modifier.matchParentSize().clip(RoundedCornerShape(12.dp)).background(color).padding(horizontal = 24.dp),
                contentAlignment = if (saving) Alignment.CenterStart else Alignment.CenterEnd) {
                val scale by animateFloatAsState(if (past) 1.15f else 0.85f, label = "icon")
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) {
                    if (saving) { Icon(if (d.saved) Icons.Rounded.BookmarkRemove else Icons.Rounded.BookmarkAdd, null); Spacer(Modifier.width(6.dp)); Text(if (d.saved) "Unsave" else "Save") }
                    else { Text("Not interested"); Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.VisibilityOff, null) }
                }
            }
        }
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(offset.value.roundToInt(), 0) }) { content() }
    }
}

/** Grey placeholder cards that shimmer while the first picks load. */
@Composable
internal fun SkeletonCard() {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-1f, 2f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "x")
    val base = MaterialTheme.colorScheme.surfaceVariant
    val hi = MaterialTheme.colorScheme.surface
    val brush = Brush.linearGradient(listOf(base, hi, base), start = androidx.compose.ui.geometry.Offset(x * 600f, 0f), end = androidx.compose.ui.geometry.Offset(x * 600f + 400f, 200f))
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp)) {
        Box(Modifier.size(84.dp).clip(RoundedCornerShape(12.dp)).background(brush))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(4.dp)).background(brush))
            Box(Modifier.fillMaxWidth(0.7f).height(14.dp).clip(RoundedCornerShape(4.dp)).background(brush))
            Box(Modifier.fillMaxWidth(0.35f).height(18.dp).clip(RoundedCornerShape(4.dp)).background(brush))
        }
    }
}

/** Full page for one pick: photo, price and saving, why it was picked, and what to do with it. */
@Composable
fun DiscoverDetail(vm: AppViewModel, d: DiscoverEntity, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val h = rememberHaptics()
    fun open(url: String) = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    androidx.activity.compose.BackHandler(onBack = onClose)
    Surface(Modifier.fillMaxSize().clickable(enabled = false) {}, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { h.tap(); onClose() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text(d.store ?: d.source, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { h.toggle(!d.saved); vm.toggleDiscoverSaved(d.id) }) {
                    AnimatedContent(d.saved, transitionSpec = { scaleIn(tween(Motion.ms(200))) togetherWith scaleOut(tween(Motion.ms(120))) }, label = "save") { saved ->
                        Icon(if (saved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, if (saved) "Unsave" else "Save", tint = if (saved) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                    }
                }
                IconButton(onClick = {
                    h.tap(); vm.notePick(com.dealhunter.app.engine.Taste.Kind.SHARE, d)
                    runCatching {
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, "${d.title}\n${money(d.price)}${d.store?.let { " at $it" } ?: ""}\n${d.url}"), "Share deal").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }) { Icon(Icons.Rounded.Share, "Share") }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box {
                    NetImage(d.imageUrl, Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(20.dp)), maxPx = 900, description = d.title)
                    d.discountPct?.takeIf { it >= 5 }?.let { OffBadge(it, Modifier.align(Alignment.TopStart).padding(12.dp)) }
                }
                Text(d.title, style = MaterialTheme.typography.titleLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(money(d.price), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                            d.wasPrice?.takeIf { it > d.price }?.let {
                                Spacer(Modifier.width(8.dp))
                                Text(money(it), style = MaterialTheme.typography.bodyMedium, textDecoration = TextDecoration.LineThrough, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        d.wasPrice?.takeIf { it > d.price }?.let { Text("You save ${money(it - d.price)} (the post's own \"was\" price - confirm it at the store)", style = MaterialTheme.typography.bodySmall, color = Color(0xFF16A34A)) }
                        Text("Posted ${ago(d.postedAt)} on ${d.source}" + (d.thumbs?.let { " - +$it thumbs-up" } ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ScoreRing(d.score, 60.dp, 6.dp)
                        Text(pickLabel(d.score), style = MaterialTheme.typography.labelMedium, color = scoreColor(d.score))
                    }
                }
                if (d.summary.isNotBlank() || d.couponList.isNotEmpty() || d.clipCoupon != null) OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("About this deal", style = MaterialTheme.typography.titleSmall)
                        if (d.summary.isNotBlank()) Text(d.summary, style = MaterialTheme.typography.bodyMedium)
                        if (d.couponList.isNotEmpty()) Text(
                            if (d.couponList.size == 1) "Use code ${d.couponList[0]} at checkout - tap it to copy." else "Use codes ${d.couponList.joinToString(" and ")} at checkout - tap one to copy.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        d.clipCoupon?.let { Text("Clip the ${if (it.isBlank()) "" else "$it "}coupon on the product page before adding it to your cart.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        DealExtras(d, compact = false)
                    }
                }
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Why it's picked for you", style = MaterialTheme.typography.titleSmall)
                        d.reasons.lineSequence().filter { it.isNotBlank() }.forEach { r ->
                            Row(verticalAlignment = Alignment.Top) {
                                Icon(Icons.Rounded.Check, null, Modifier.size(16.dp).padding(top = 2.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(6.dp)); Text(r, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                val notes = d.flags.split(',').filter { it.isNotBlank() }.mapNotNull {
                    when (it) {
                        "needs-prime" -> "This price is for Prime members"
                        "needs-membership" -> "Needs a store membership (Costco, Sam's Club...)"
                        "needs-coupon" -> if (d.couponList.isEmpty() && d.clipCoupon == null) "Needs a coupon or promo code - the post explains which" else null
                        "refurb" -> "Refurbished"
                        "used" -> "Used or open-box"
                        else -> null
                    }
                }
                notes.forEach { Text("- $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                vm.watchingAlert(d, vm.alerts.collectAsState().value)?.let { a ->
                    Text("Price Ping is watching this as the alert \"${a.name}\"" + (a.maxPrice?.let { " (up to ${money(it)})" } ?: "") + ". Tap Watching to see it on the Alerts tab.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Text(
                    "This deal was posted by the ${d.source} community / editors. Prices and stock change fast: " +
                        if (d.source == "TechBargains") "the link goes to the store through the deal site." else "the link opens the post, which links to the store.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val alertsNow by vm.alerts.collectAsState()
                val watching = remember(alertsNow, d.title) { vm.watchingAlert(d, alertsNow) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AnimatedContent(watching != null, label = "watch") { on ->
                        if (on) FilledTonalButton(onClick = { h.tap(); vm.openWatched() }) {
                            Icon(Icons.Rounded.NotificationsActive, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Watching")
                        } else OutlinedButton(onClick = { h.confirm(); vm.watchDiscover(d) }) {
                            Icon(Icons.Rounded.NotificationAdd, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Watch price")
                        }
                    }
                    OutlinedButton(onClick = { h.reject(); vm.hideDiscover(d) }) { Icon(Icons.Rounded.VisibilityOff, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Not interested") }
                }
                Spacer(Modifier.height(8.dp))
            }
            Button(onClick = { h.tap(); vm.notePick(com.dealhunter.app.engine.Taste.Kind.VISIT, d); open(d.url) }, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Icon(Icons.Rounded.Public, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Open deal")
            }
        }
    }
}

/**
 * Interests, hobbies and deal style. Changes save as they are made; used in first-run setup and from Discover / Settings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InterestEditor(vm: AppViewModel, s: AppSettings, modifier: Modifier = Modifier) {
    var keywords by remember { mutableStateOf(s.discoverKeywords) }
    var avoid by remember { mutableStateOf(s.discoverAvoid) }
    LaunchedEffect(keywords) { delay(500); if (keywords != s.discoverKeywords) vm.updateSettings(reschedule = true) { it.copy(discoverKeywords = keywords) } }
    LaunchedEffect(avoid) { delay(500); if (avoid != s.discoverAvoid) vm.updateSettings { it.copy(discoverAvoid = avoid) } }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Interests", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            Discover.interests.forEach { i ->
                val on = i.id in s.discoverInterests
                FilterChip(on, { vm.updateSettings(reschedule = true) { it.copy(discoverInterests = if (on) it.discoverInterests - i.id else it.discoverInterests + i.id) } },
                    label = { Text("${i.emoji} ${i.label}") })
            }
        }
        OutlinedTextField(
            keywords, { keywords = it }, Modifier.fillMaxWidth(),
            label = { Text("Hobbies or things you're hunting for") },
            placeholder = { Text("e.g. espresso, woodworking, 4K monitor") },
            supportingText = { Text("Separate with commas. These count the most.") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), singleLine = true,
        )
        Text("Kind of deals", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Discover.Style.entries.forEach { st ->
                val on = st.name in s.discoverStyles
                FilterChip(on, { vm.updateSettings { it.copy(discoverStyles = if (on) it.discoverStyles - st.name else it.discoverStyles + st.name) } },
                    label = { Text("${st.label} (${st.hint})") })
            }
        }
        Text("Price limit", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0, 25, 50, 100, 250, 500, 1000).forEach { m ->
                FilterChip(s.discoverMaxPrice == m, { vm.updateSettings { it.copy(discoverMaxPrice = m) } }, label = { Text(if (m == 0) "Any" else "Up to $$m") })
            }
        }
        OutlinedTextField(
            avoid, { avoid = it }, Modifier.fillMaxWidth(),
            label = { Text("Never show me") }, placeholder = { Text("e.g. refurbished, subscription, kids") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), singleLine = true,
        )
        SettingRow("Refurbished & open-box", "Include them in your picks", trailing = { Switch(s.discoverRefurb, { c -> vm.updateSettings { it.copy(discoverRefurb = c) } }) })
        SettingRow("Trending deals", "Also show exceptional deals outside your interests", trailing = { Switch(s.discoverPopular, { c -> vm.updateSettings { it.copy(discoverPopular = c) } }) })
    }
}

/** The interests screen opened from Discover or Settings. */
@Composable
fun DiscoverSetupScreen(vm: AppViewModel, s: AppSettings, onDone: () -> Unit) {
    val h = rememberHaptics()
    fun done() { h.confirm(); vm.finishDiscoverSetup(); onDone() }
    androidx.activity.compose.BackHandler { done() }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { done() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("What are you into?", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = { done() }) { Text("Done") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text(
                "Discover finds the best deals in these and learns from what you open, save and hide. Everything stays on your phone; " +
                    "Settings > Discover has the personalization switch and Delete my preferences.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp),
            )
            InterestEditor(vm, s)
        }
    }
}
