package com.dealhunter.app.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonElevation
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** App-wide animation switch (Settings > Interface > Smooth animations; also off when Android's animations are turned off). */
object Motion {
    var on by mutableStateOf(true)
    fun ms(v: Int) = if (on) v else 0
}

/**
 * Touch feedback. Uses Android's own haptic effects, so it follows the phone's "touch feedback" setting and feels native;
 * Settings > Interface > Haptic feedback turns it off inside Price Ping.
 */
object Haptics {
    var on = true
    private var lastAt = 0L
    private var vibrator: android.os.Vibrator? = null

    /**
     * One effect at a time: a control's own tap and the screen's tap/confirm for the same press can't buzz twice (90 ms window;
     * the more meaningful one, called first, wins). If the view can't play it - a dialog or sheet that closed on the same tap is
     * already detached - the same effect is played on the vibrator, unless the phone's touch feedback is turned off.
     */
    private fun go(v: View, c: Int, effect: Int) {
        if (!on) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastAt < 90) return
        lastAt = now
        val played = v.isAttachedToWindow && v.performHapticFeedback(c)
        if (!played && Build.VERSION.SDK_INT >= 29) runCatching {
            val ctx = v.context.applicationContext
            if (android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) return
            val vib = vibrator ?: (if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
                else @Suppress("DEPRECATION") ctx.getSystemService(android.os.Vibrator::class.java)).also { vibrator = it }
            vib?.vibrate(android.os.VibrationEffect.createPredefined(effect))
        }
    }
    private const val CLICK = 0; private const val DOUBLE = 1; private const val TICK = 2; private const val HEAVY = 5   // VibrationEffect.EFFECT_*
    fun tap(v: View) = go(v, HapticFeedbackConstants.VIRTUAL_KEY, CLICK)
    // CLOCK_TICK, not SEGMENT_TICK: the "segment" tick is so faint on most phones that it feels like nothing happened
    fun tick(v: View) = go(v, HapticFeedbackConstants.CLOCK_TICK, TICK)
    fun confirm(v: View) = go(v, if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY, CLICK)
    fun reject(v: View) = go(v, if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS, DOUBLE)
    fun toggle(v: View, on: Boolean) = go(v, if (Build.VERSION.SDK_INT >= 34) (if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF) else HapticFeedbackConstants.VIRTUAL_KEY, CLICK)
    fun long(v: View) = go(v, HapticFeedbackConstants.LONG_PRESS, HEAVY)
}

/** The haptics bound to the current view, for use in click handlers: `val h = rememberHaptics(); onClick = { h.tap(); ... }`. */
class Feel(private val v: View) {
    fun tap() = Haptics.tap(v)
    fun tick() = Haptics.tick(v)
    fun confirm() = Haptics.confirm(v)
    fun reject() = Haptics.reject(v)
    fun toggle(on: Boolean) = Haptics.toggle(v, on)
    fun long() = Haptics.long(v)
}

@Composable
fun rememberHaptics(): Feel { val v = LocalView.current; return remember(v) { Feel(v) } }

/**
 * Tap target with feel: shrinks slightly while pressed (spring back on release), ripples inside [shape], and clicks.
 * Optional long-press. Used for cards and tiles.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.pressFx(shape: Shape = RoundedCornerShape(12.dp), enabled: Boolean = true, onLongClick: (() -> Unit)? = null, onClick: () -> Unit): Modifier = composed {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && Motion.on) 0.97f else 1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium), label = "press")
    val h = rememberHaptics()
    this.graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(shape)
        .combinedClickable(
            interactionSource = src, indication = LocalIndication.current, enabled = enabled,
            onLongClick = onLongClick?.let { lc -> { h.long(); lc() } },
        ) { h.tap(); onClick() }
}

// ---- Material controls with touch feedback ----
// These have the same names and parameters as the Material 3 ones. Kotlin picks functions from this package over the
// star-imported androidx.compose.material3.*, so every switch, chip and slider in the app's screens gets haptics without
// changing each call site. Anything that needs more parameters falls through to the Material 3 version.

@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val h = rememberHaptics()
    androidx.compose.material3.Switch(checked, onCheckedChange?.let { f -> { c: Boolean -> h.toggle(c); f(c) } }, modifier, enabled = enabled)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilterChip(
    selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null, trailingIcon: @Composable (() -> Unit)? = null,
    colors: SelectableChipColors = FilterChipDefaults.filterChipColors(),
) {
    val h = rememberHaptics()
    androidx.compose.material3.FilterChip(selected, { h.tick(); onClick() }, label, modifier, enabled, leadingIcon, trailingIcon, colors = colors)
}

@Composable
fun Slider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0, onValueChangeFinished: (() -> Unit)? = null,
) {
    val h = rememberHaptics()
    // a tick per step (or per 5% of the range on a smooth slider), like a physical detent
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val notches = if (steps > 0) steps + 1 else 20
    var last by remember { mutableIntStateOf(((value - valueRange.start) / span * notches).roundToInt()) }
    androidx.compose.material3.Slider(value, { v ->
        val n = ((v - valueRange.start) / span * notches).roundToInt()
        if (n != last) { last = n; h.tick() }
        onValueChange(v)
    }, modifier, enabled, valueRange, steps, onValueChangeFinished)
}

// Buttons: the action runs first, then the tap - so a screen that already plays a confirm / reject for the press keeps it.

@Composable
fun Button(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.buttonColors(), elevation: ButtonElevation? = ButtonDefaults.buttonElevation(), border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit,
) {
    val h = rememberHaptics()
    androidx.compose.material3.Button({ onClick(); h.tap() }, modifier, enabled, shape, colors, elevation, border, contentPadding, content = content)
}

@Composable
fun OutlinedButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = ButtonDefaults.outlinedShape,
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(), border: BorderStroke? = ButtonDefaults.outlinedButtonBorder,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit,
) {
    val h = rememberHaptics()
    androidx.compose.material3.OutlinedButton({ onClick(); h.tap() }, modifier, enabled, shape, colors, null, border, contentPadding, content = content)
}

@Composable
fun TextButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = ButtonDefaults.textShape,
    colors: ButtonColors = ButtonDefaults.textButtonColors(), contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val h = rememberHaptics()
    androidx.compose.material3.TextButton({ onClick(); h.tap() }, modifier, enabled, shape, colors, null, null, contentPadding, content = content)
}

@Composable
fun FilledTonalButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = ButtonDefaults.filledTonalShape,
    colors: ButtonColors = ButtonDefaults.filledTonalButtonColors(), contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val h = rememberHaptics()
    androidx.compose.material3.FilledTonalButton({ onClick(); h.tap() }, modifier, enabled, shape, colors, ButtonDefaults.filledTonalButtonElevation(), null, contentPadding, content = content)
}

@Composable
fun IconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, colors: IconButtonColors = IconButtonDefaults.iconButtonColors(), content: @Composable () -> Unit) {
    val h = rememberHaptics()
    androidx.compose.material3.IconButton({ onClick(); h.tap() }, modifier, enabled, colors, content = content)
}

@Composable
fun FilledTonalIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val h = rememberHaptics()
    androidx.compose.material3.FilledTonalIconButton({ onClick(); h.tap() }, modifier, enabled, content = content)
}

@Composable
fun ExtendedFloatingActionButton(text: @Composable () -> Unit, icon: @Composable () -> Unit, onClick: () -> Unit, modifier: Modifier = Modifier, expanded: Boolean = true) {
    val h = rememberHaptics()
    androidx.compose.material3.ExtendedFloatingActionButton(text, icon, { onClick(); h.tap() }, modifier, expanded)
}

@Composable
fun DropdownMenuItem(
    text: @Composable () -> Unit, onClick: () -> Unit, modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null, trailingIcon: @Composable (() -> Unit)? = null, enabled: Boolean = true,
) {
    val h = rememberHaptics()
    androidx.compose.material3.DropdownMenuItem(text, { onClick(); h.tap() }, modifier, leadingIcon, trailingIcon, enabled)
}

@Composable
fun Checkbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val h = rememberHaptics()
    androidx.compose.material3.Checkbox(checked, onCheckedChange?.let { f -> { c: Boolean -> f(c); h.toggle(c) } }, modifier, enabled)
}

@Composable
fun RadioButton(selected: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val h = rememberHaptics()
    androidx.compose.material3.RadioButton(selected, onClick?.let { f -> { f(); h.tick() } }, modifier, enabled)
}

@Composable
fun AssistChip(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, leadingIcon: @Composable (() -> Unit)? = null) {
    val h = rememberHaptics()
    androidx.compose.material3.AssistChip({ onClick(); h.tick() }, label, modifier, enabled, leadingIcon)
}

@Composable
fun SuggestionChip(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val h = rememberHaptics()
    androidx.compose.material3.SuggestionChip({ onClick(); h.tick() }, label, modifier, enabled)
}
