package com.dealhunter.app.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.dealhunter.app.data.AppSettings
import com.dealhunter.app.work.Notifier

@Composable
fun OnboardingScreen(vm: AppViewModel, s: AppSettings) {
    val ctx = LocalContext.current
    var step by remember { mutableIntStateOf(0) }
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose {} }

    val notifOk = remember(tick) { Notifier.canPost(ctx) }
    val battOk = remember(tick) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val last = 5
    val h = rememberHaptics()
    var forward by remember { mutableStateOf(true) }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp)) {
        LinearProgressIndicator(progress = { (step + 1f) / (last + 1) }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(24.dp))
        AnimatedContent(step, modifier = Modifier.weight(1f), label = "step", transitionSpec = {
            val dir = if (forward) 1 else -1
            (androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(Motion.ms(320))) { it / 3 * dir } + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(Motion.ms(320)))) togetherWith
                (androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(Motion.ms(320))) { -it / 3 * dir } + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(Motion.ms(200))))
        }) { st ->
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (st) {
                    0 -> Page(Icons.Rounded.Sell, "Welcome to Price Ping", "Watch products across stores, score every price against the market and its own history, and get a push only when it's genuinely a deal.\n\nA quick setup takes under a minute.", logo = true)
                    1 -> Page(
                        Icons.Rounded.NotificationsActive, "Deal notifications",
                        "Price Ping needs permission to notify you when a listing beats your score threshold.",
                    ) {
                        if (Build.VERSION.SDK_INT < 33 || notifOk) StatusLine(true, "Notifications are allowed")
                        else Button(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow notifications") }
                    }
                    2 -> Page(
                        Icons.Rounded.BatteryChargingFull, "Background checking",
                        "Price Ping uses Android's battery-friendly job scheduler: no always-on service, no wake-locks. Checks are batched with other apps' work and skipped on low battery.\n\nSome phones (OnePlus included) are aggressive about killing background apps. Exempting Price Ping from battery optimization makes checks more reliable, and it's still very light. This step is optional.",
                    ) {
                        if (battOk) StatusLine(true, "Exempt from battery optimization")
                        else Button(onClick = {
                            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) { Text("Allow background activity") }
                        Spacer(Modifier.height(12.dp))
                        Text("OnePlus tip: Settings > Battery > Battery optimization > Price Ping > Don't optimize. Also allow Auto-launch in App info if you see it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    3 -> Page(Icons.Rounded.Palette, "Make it yours", "Pick a look and how often to check. You can change everything later in Settings.") {
                        ThemePickers(vm, s)
                        Text("Check every", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
                        IntervalPicker(vm, s)
                    }
                    4 -> Page(Icons.Rounded.AutoAwesome, "What are you into?", "Pick interests, hobbies and the kind of deals you like. The Discover tab then shows the best deals in them and learns from what you open. Optional - you can change or delete this any time.") {
                        SettingRow("Personalized Discover", "Also rank by what you search, watch, buy, save and hide. Stays on this phone.",
                            trailing = { Switch(s.personalized, { on -> vm.updateSettings { it.copy(personalized = on, personalizeOffered = true) } }) })
                        InterestEditor(vm, s)
                    }
                    else -> Page(Icons.Rounded.Check, "You're all set", "Discover opens first with deals picked for you. To track a specific product, create an alert on the Alerts tab. A simulated Demo Store is on so you can try everything immediately - turn it off in Settings > Stores once you've seen how it works.")
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (step > 0) TextButton(onClick = { h.tap(); forward = false; step-- }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null); Spacer(Modifier.width(4.dp)); Text("Back") }
            Spacer(Modifier.weight(1f))
            if (step in 1..2 || step == 4) TextButton(onClick = { h.tap(); forward = true; step++ }) { Text("Skip") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = {
                if (step < last) { h.tap(); forward = true; step++ }
                else { h.confirm(); vm.updateSettings(reschedule = true) { it.copy(onboarded = true, discoverSetupDone = it.discoverSetupDone || it.hasDiscoverPrefs || it.personalized) } }
            }) { Text(if (step < last) "Next" else "Get started") }
        }
    }
}

@Composable
private fun Page(icon: ImageVector, title: String, body: String, logo: Boolean = false, extra: @Composable ColumnScope.() -> Unit = {}) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (logo) androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(com.dealhunter.app.R.drawable.pp_logo), contentDescription = "Price Ping",
            modifier = Modifier.size(96.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(24.dp)),
        ) else
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(84.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(42.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
        }
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        extra()
    }
}

@Composable
private fun StatusLine(ok: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Rounded.Check else Icons.Rounded.Warning, null, tint = if (ok) scoreColor(90) else MaterialTheme.colorScheme.tertiary)
        Spacer(Modifier.width(8.dp)); Text(text)
    }
}
