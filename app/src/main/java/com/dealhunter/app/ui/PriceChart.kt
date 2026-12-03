package com.dealhunter.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dealhunter.app.engine.ChartDots
import com.dealhunter.app.engine.PriceInsight.Pt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Where things are on the chart, for both drawing and finding the dot a finger touched. */
private class Geom(
    val left: Float, val top: Float, val bottom: Float, val right: Float, val laneLeft: Float, val seriesRight: Float,
    val t0: Long, val t1: Long, val lo: Double, val hi: Double,
) {
    fun x(ts: Long) = left + (seriesRight - left) * ((ts - t0).toFloat() / (t1 - t0).toFloat())
    fun y(p: Double) = (bottom - (bottom - top) * ((p - lo) / (hi - lo))).toFloat()
    /** The dots sit in a lane at the right edge ("what it costs elsewhere right now"), staggered in 4 columns so close prices don't overlap. */
    fun dotX(i: Int) = laneLeft + (right - laneLeft) * (0.14f + 0.24f * (i % 4))
}

private fun geometry(w: Float, h: Float, d: Float, item: List<Pt>, market: List<Pt>, listPrice: Double?, dots: List<ChartDots.Dot>): Geom? {
    val all = item + market
    if (all.isEmpty() || w <= 0f || h <= 0f) return null
    val t0 = all.minOf { it.ts }; val t1 = maxOf(all.maxOf { it.ts }, t0 + 3_600_000L)
    val values = all.map { it.price } + listOfNotNull(listPrice) + dots.map { it.item.landed }
    var lo = values.min(); var hi = values.max()
    if (hi - lo < hi * 0.04) { lo -= hi * 0.03; hi += hi * 0.03 }
    val pad = (hi - lo) * 0.08; lo = maxOf(0.0, lo - pad); hi += pad
    val left = 52f * d; val bottom = h - 18f * d; val top = 8f * d; val right = w - 6f * d
    val lane = if (dots.isEmpty()) 0f else (right - left) * 0.2f
    val laneLeft = right - lane
    return Geom(left, top, bottom, right, laneLeft, if (dots.isEmpty()) right else laneLeft - 10f * d, t0, t1, lo, hi)
}

/** The chart in words, for a screen reader: where the price is, its range, and how it stands against the market. */
internal fun chartSummary(item: List<Pt>, market: List<Pt>, listPrice: Double?, dots: Int): String {
    if (item.isEmpty()) return "Price history chart, no readings yet"
    val s = item.sortedBy { it.ts }
    return "Price history chart. Now ${money(s.last().price)}, lowest ${money(s.minOf { it.price })}, highest ${money(s.maxOf { it.price })}." +
        (market.maxByOrNull { it.ts }?.let { " Typical market price ${money(it.price)}." } ?: "") +
        (listPrice?.let { " Store's was price ${money(it)}." } ?: "") +
        (if (dots > 0) " $dots listings at other retailers are shown." else "")
}

/** Deal-score bands are told apart by shape as well as colour (four greens look alike to many people). */
private fun scoreShape(score: Int) = when { score >= 85 -> 0; score >= 70 -> 1; score >= 55 -> 2; else -> 3 }

private fun DrawScope.mark(shape: Int, color: Color, r: Float, c: Offset, style: DrawStyle = Fill) {
    when (shape) {
        0 -> drawCircle(color, r, c, style = style)
        1 -> drawRect(color, Offset(c.x - r * 0.88f, c.y - r * 0.88f), Size(r * 1.76f, r * 1.76f), style = style)
        2 -> drawPath(Path().apply { moveTo(c.x, c.y - r * 1.25f); lineTo(c.x + r * 1.25f, c.y); lineTo(c.x, c.y + r * 1.25f); lineTo(c.x - r * 1.25f, c.y); close() }, color, style = style)
        else -> drawPath(Path().apply { moveTo(c.x, c.y - r * 1.15f); lineTo(c.x + r * 1.15f, c.y + r * 0.85f); lineTo(c.x - r * 1.15f, c.y + r * 0.85f); close() }, color, style = style)
    }
}

/**
 * Price over time for one listing (solid line: what this listing cost on each check), the market's typical price for the same
 * search (dashed), and the store's claimed "was" price (dotted). Steps, not curves: prices jump, they don't glide.
 *
 * [dots]: what the same product (filled) and similar ones (hollow) cost at other retailers right now, in a lane at the right edge.
 * Compact (default): tapping anywhere calls [onExpand]. [expanded]: tapping a dot selects it ([onSelect]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PriceChart(
    item: List<Pt>, market: List<Pt>, listPrice: Double?, modifier: Modifier = Modifier,
    dots: List<ChartDots.Dot> = emptyList(), selected: Long? = null, onSelect: ((Long?) -> Unit)? = null,
    height: Dp = 180.dp, expanded: Boolean = false, onExpand: (() -> Unit)? = null,
) {
    val itemColor = MaterialTheme.colorScheme.primary
    val marketColor = MaterialTheme.colorScheme.tertiary
    val listColor = MaterialTheme.colorScheme.error
    val grid = MaterialTheme.colorScheme.outlineVariant
    val bg = MaterialTheme.colorScheme.surface
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val strong = MaterialTheme.colorScheme.onSurface
    val tm = rememberTextMeasurer()
    val style = TextStyle(fontSize = if (expanded) 11.sp else 10.sp, color = label)
    val fmt = remember { SimpleDateFormat("MMM d", Locale.US) }
    val hm = remember { SimpleDateFormat("h:mm a", Locale.US) }
    val ordered = remember(dots) { dots.sortedBy { it.item.landed } }
    val density = LocalDensity.current.density
    val desc = chartSummary(item, market, listPrice, dots.size)

    Column(modifier) {
        Canvas(
            Modifier.fillMaxWidth().height(height).semantics { contentDescription = desc }
                .pointerInput(ordered, item, market, listPrice, expanded) {
                    detectTapGestures { off ->
                        if (!expanded) { onExpand?.invoke(); return@detectTapGestures }
                        val g = geometry(size.width.toFloat(), size.height.toFloat(), density, item, market, listPrice, ordered) ?: return@detectTapGestures
                        // the dot nearest the finger, within a generous 28 dp
                        val hit = ordered.withIndex().minByOrNull { (i, dt) -> (Offset(g.dotX(i), g.y(dt.item.landed)) - off).getDistance() }
                        val near = hit?.let { (i, dt) -> (Offset(g.dotX(i), g.y(dt.item.landed)) - off).getDistance() <= 28f * density }
                        onSelect?.invoke(if (near == true) hit.value.item.ref else null)
                    }
                },
        ) {
            val g = geometry(size.width, size.height, density, item, market, listPrice, ordered) ?: return@Canvas
            val left = g.left; val bottom = g.bottom; val right = g.right

            // grid + price labels
            for (k in 0..3) {
                val v = g.lo + (g.hi - g.lo) * k / 3
                val yy = g.y(v)
                drawLine(grid, Offset(left, yy), Offset(right, yy), 1f)
                val t = tm.measure("$%,.0f".format(v), style)
                drawText(t, topLeft = Offset(left - t.size.width - 6f, yy - t.size.height / 2f))
            }
            // date labels: under two days of history: label with times of day, otherwise dates
            val f = if (g.t1 - g.t0 < 2 * 86_400_000L) hm else fmt
            val d0 = tm.measure(f.format(Date(g.t0)), style); drawText(d0, topLeft = Offset(left, bottom + 4f))
            val d1 = tm.measure(f.format(Date(g.t1)), style); drawText(d1, topLeft = Offset(g.seriesRight - d1.size.width, bottom + 4f))

            listPrice?.let { lp ->
                if (lp in g.lo..g.hi) drawLine(listColor, Offset(left, g.y(lp)), Offset(right, g.y(lp)), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 6f)))
            }
            fun steps(pts: List<Pt>, color: Color, dashed: Boolean) {
                if (pts.isEmpty()) return
                val s = pts.sortedBy { it.ts }
                val path = Path().apply {
                    moveTo(g.x(s[0].ts), g.y(s[0].price))
                    for (i in 1 until s.size) { lineTo(g.x(s[i].ts), g.y(s[i - 1].price)); lineTo(g.x(s[i].ts), g.y(s[i].price)) }
                    lineTo(g.seriesRight, g.y(s.last().price))
                }
                drawPath(path, color, style = Stroke(if (dashed) 3f else 5f, cap = StrokeCap.Round, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(12f, 8f)) else null))
                if (!dashed) s.forEach { drawCircle(color, 6f, Offset(g.x(it.ts), g.y(it.price))) }
            }
            steps(market, marketColor, true)
            steps(item, itemColor, false)

            if (ordered.isNotEmpty()) {
                // the lane: a divider, this listing's price carried across it (so every dot reads as cheaper or dearer), then the dots
                drawLine(grid, Offset(g.laneLeft - 4f * density, g.top), Offset(g.laneLeft - 4f * density, bottom), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f)))
                item.maxByOrNull { it.ts }?.let { cur -> drawLine(itemColor.copy(alpha = 0.35f), Offset(g.seriesRight, g.y(cur.price)), Offset(right, g.y(cur.price)), 2f) }
                val lbl = tm.measure("elsewhere", style)
                drawText(lbl, topLeft = Offset(g.laneLeft + (right - g.laneLeft - lbl.size.width) / 2f, bottom + 4f))
                val r = (if (expanded) 8f else 6f) * density
                ordered.forEachIndexed { i, dt ->
                    val c = Offset(g.dotX(i), g.y(dt.item.landed))
                    val sel = dt.item.ref == selected
                    if (sel) drawCircle(itemColor, r * 1.9f, c, alpha = 0.22f)
                    // the dot's colour is its deal score (the same greens as everywhere else in the app); out of stock is faded
                    val sc = scoreColor(dt.item.score).let { if (dt.item.inStock) it else it.copy(alpha = 0.45f) }
                    val shape = scoreShape(dt.item.score)
                    if (dt.same) {
                        mark(shape, bg, r + 2f * density, c)
                        mark(shape, sc, r, c)
                    } else {
                        mark(shape, bg, r, c)
                        mark(shape, sc.copy(alpha = sc.alpha * 0.22f), r, c)
                        mark(shape, sc, r, c, Stroke(2.75f * density))
                    }
                    if (sel) drawCircle(itemColor, r + 3f * density, c, style = Stroke(2.5f * density))
                }
                // the selected dot's price, above it
                ordered.withIndex().firstOrNull { it.value.item.ref == selected }?.let { (i, dt) ->
                    val t = tm.measure("$%,.0f".format(dt.item.landed), style.copy(fontWeight = FontWeight.Bold, color = strong))
                    val c = Offset(g.dotX(i), g.y(dt.item.landed))
                    drawText(t, topLeft = Offset((c.x - t.size.width / 2f).coerceIn(g.laneLeft - 20f * density, right - t.size.width), (c.y - r * 2.4f - t.size.height).coerceAtLeast(0f)))
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Legend(itemColor, "This listing")
            if (market.isNotEmpty()) Legend(marketColor, "Typical market price")
            if (listPrice != null) Legend(listColor, "Store's \"was\" price")
        }
        if (dots.isNotEmpty()) {
            FlowRow(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Legend(label, "Same product elsewhere")
                if (dots.any { !it.same }) Legend(label, "Similar product", hollow = true)
            }
            // shape and colour = deal score, the colours the same as the score rings
            FlowRow(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Deal score:", style = MaterialTheme.typography.labelSmall, color = label)
                Legend(scoreColor(90), "85+", shape = 0)
                Legend(scoreColor(75), "70+", shape = 1)
                Legend(scoreColor(60), "55+", shape = 2)
                Legend(scoreColor(10), "under 55", shape = 3)
            }
        }
    }
}

@Composable
private fun Legend(c: Color, text: String, hollow: Boolean = false, shape: Int = 0) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(10.dp)) { mark(shape, c, size.minDimension / 2.3f, center, if (hollow) Stroke(2.5f) else Fill) }
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The chart full screen. Tap a dot to see that listing: where it is, what it costs against this listing, and its deal score.
 * [itemAll] / [marketAll] are the whole history; the range chips here filter it.
 */
@Composable
fun PriceChartExpanded(
    title: String, itemAll: List<Pt>, marketAll: List<Pt>, listPrice: Double?, dots: List<ChartDots.Dot>, thisLanded: Double,
    initialRange: Int, now: Long, onOpenDot: (ChartDots.Item) -> Unit, onOpenStore: (String) -> Unit, onClose: () -> Unit,
) {
    var range by remember { mutableIntStateOf(initialRange) }
    var selected by remember { mutableStateOf<Long?>(null) }
    var listed by remember { mutableStateOf(false) }
    val h = rememberHaptics()
    val since = now - range * 86_400_000L
    val item = remember(itemAll, range) { itemAll.filter { it.ts >= since } + Pt(now, thisLanded) }
    val market = remember(marketAll, range) { marketAll.filter { it.ts >= since } }
    val sel = dots.firstOrNull { it.item.ref == selected }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close chart") }
                    Column(Modifier.weight(1f)) {
                        Text("Price history", style = MaterialTheme.typography.titleMedium)
                        Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(30 to "30d", 90 to "90d", 365 to "All").forEach { (days, l) -> FilterChip(range == days, { range = days }, label = { Text(l) }) }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PriceChart(item, market, listPrice, dots = dots, selected = selected, onSelect = { new -> if (new != null) h.tick(); selected = new }, height = 360.dp, expanded = true)
                    if (dots.isEmpty()) Text(
                        "No other retailers' listings of this product were found recently. They appear here as dots after checks (or a search) find them.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) else Text(
                        "Each dot is a listing found at another retailer. Tap one to see it.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // the same listings as a list: for screen readers, and for anyone who finds small dots hard to tap
                    if (dots.isNotEmpty()) {
                        TextButton(onClick = { h.tap(); listed = !listed }) { Text(if (listed) "Hide the list" else "List these ${dots.size}") }
                        if (listed) dots.sortedBy { it.item.landed }.forEach { dt ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { h.tap(); selected = dt.item.ref }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(dt.item.store + (if (dt.same) " - same product" else " - similar"), style = MaterialTheme.typography.bodyMedium)
                                    Text(money(dt.item.landed) + " - deal score ${dt.item.score}" + (if (!dt.item.inStock) " - out of stock" else ""),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (dt.item.ref == selected) Icon(Icons.Rounded.Check, "Selected")
                            }
                        }
                    }
                    AnimatedVisibility(sel != null, enter = fadeIn(tween(Motion.ms(160))) + expandVertically(tween(Motion.ms(200))), exit = fadeOut(tween(Motion.ms(120))) + shrinkVertically(tween(Motion.ms(160)))) {
                        sel?.let { DotCard(it, thisLanded, { h.tap(); onOpenDot(it.item) }, { h.tap(); onOpenStore(it.item.url) }) }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

/** The little card for a selected dot: the listing, its price against this listing's, and its deal score. */
@Composable
private fun DotCard(d: ChartDots.Dot, thisLanded: Double, onOpenDeal: () -> Unit, onOpenStore: () -> Unit) {
    val it = d.item
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        it.store + " - " + (if (d.same) "the same product" else "a similar product") + (if (it.condition.uppercase() in setOf("REFURB", "USED")) " (${it.condition.lowercase()})" else ""),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                    )
                    Text(it.title, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(money(it.landed), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(8.dp))
                        val diff = d.diff
                        Text(
                            when { kotlin.math.abs(diff) < 0.5 -> "same as this listing"; diff < 0 -> "${money(-diff)} cheaper"; else -> "${money(diff)} more" },
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 3.dp),
                            color = when { kotlin.math.abs(diff) < 0.5 -> MaterialTheme.colorScheme.onSurfaceVariant; diff < 0 -> androidx.compose.ui.graphics.Color(0xFF16A34A); else -> MaterialTheme.colorScheme.error },
                        )
                    }
                    Text(
                        (if (it.inStock) "In stock" else "Out of stock") + " - trust ${it.trust}/100 (${trustLabel(it.trust)}) - seen ${ago(it.seenAt)}",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ScoreRing(it.score, 56.dp, 6.dp)
                    Text("Deal score", style = MaterialTheme.typography.labelSmall, color = scoreColor(it.score))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onOpenDeal) { Text("See the deal") }
                OutlinedButton(onClick = onOpenStore) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Open store page") }
            }
        }
    }
}
