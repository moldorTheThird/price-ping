package com.dealhunter.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** What every screen header needs from the app frame: the way into Settings, and how many stores want attention. */
data class Shell(val openSettings: () -> Unit = {}, val openStores: () -> Unit = {}, val storesNeedingCheck: Int = 0)

val LocalShell = staticCompositionLocalOf { Shell() }

/** The title block at the top of a screen. [onBack] is set on pages opened on top of a tab. */
@Composable
fun ScreenHeader(title: String, subtitle: String? = null, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    val h = rememberHaptics()
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = if (onBack == null) 4.dp else 0.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = { h.tap(); onBack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Spacer(Modifier.width(4.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
}

/** Settings (with Stores inside) lives behind this button on every tab; a dot says a store is waiting for a human check. */
@Composable
fun SettingsGear() {
    val shell = LocalShell.current
    val h = rememberHaptics()
    IconButton(onClick = { h.tap(); shell.openSettings() }) {
        BadgedBox(badge = { if (shell.storesNeedingCheck > 0) Badge() }) {
            Icon(Icons.Rounded.Settings, if (shell.storesNeedingCheck > 0) "Settings, ${shell.storesNeedingCheck} store(s) need a check" else "Settings")
        }
    }
}
