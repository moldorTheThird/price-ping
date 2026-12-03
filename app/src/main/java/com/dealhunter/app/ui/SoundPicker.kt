package com.dealhunter.app.ui

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dealhunter.app.work.Notifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object Sounds {
    fun label(ctx: Context, stored: String?): String = when {
        stored.isNullOrBlank() -> "Price Ping sound"
        stored == Notifier.SILENT -> "Silent"
        else -> runCatching { RingtoneManager.getRingtone(ctx, Uri.parse(stored))?.getTitle(ctx) }.getOrNull() ?: "Custom sound"
    }

    /**
     * Copies a user-picked audio file into the shared Notifications folder (via MediaStore, no permission needed on Android 10+)
     * so the system notification service can play it. Returns the new content URI, or null if it can't be imported.
     */
    fun import(ctx: Context, src: Uri): String? = runCatching {
        val resolver = ctx.contentResolver
        val name = resolver.query(src, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) { if (c.getLong(1) > 5_000_000) return null; c.getString(0) } else null
        } ?: "sound.mp3"
        if (Build.VERSION.SDK_INT < 29) return src.toString()
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "dealhunter_$name")
            put(MediaStore.Audio.Media.MIME_TYPE, resolver.getType(src) ?: "audio/mpeg")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Notifications/DealHunter")
            put(MediaStore.Audio.Media.IS_NOTIFICATION, 1)
        }
        val dest = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openInputStream(src)!!.use { i -> resolver.openOutputStream(dest)!!.use { o -> i.copyTo(o) } }
        dest.toString()
    }.getOrNull()
}

@Composable
fun SoundStep(sound: String?, onChange: (String?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // Explicit mode: exactly one card is ever selected, whatever order the user taps in.
    var mode by rememberSaveable { mutableStateOf(when { sound == Notifier.SILENT -> 2; sound.isNullOrBlank() -> 0; else -> 1 }) } // 0 default, 1 custom, 2 silent
    var note by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<Ringtone?>(null) }
    DisposableEffect(Unit) { onDispose { playing?.stop() } }

    val phonePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            val u: Uri? = if (Build.VERSION.SDK_INT >= 33) r.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            else @Suppress("DEPRECATION") r.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            if (u != null) { onChange(u.toString()); mode = 1; note = null }
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val stored = withContext(Dispatchers.IO) { Sounds.import(ctx, uri) }
            if (stored != null) { onChange(stored); mode = 1; note = null }
            else note = "Couldn't use that file. Pick an audio file under 5 MB."
        }
    }

    StepHeading("Pick a notification sound", "Choose what this alert sounds like when it finds a deal.")
    ChoiceCard(mode == 0, "Price Ping sound (default)", "The sound that comes with the app.") { mode = 0; onChange(null) }
    val picked = !sound.isNullOrBlank() && sound != Notifier.SILENT
    ChoiceCard(
        mode == 1, "Custom sound",
        if (mode == 1 && picked) "Selected: ${Sounds.label(ctx, sound)}"
        else if (mode == 1) "Pick a sound below. Until you do, the default sound plays."
        else "Use one of your phone's sounds, or your own audio file.",
    ) { mode = 1; if (sound == Notifier.SILENT) onChange(null) }
    if (mode == 1) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                phonePicker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                    putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Alert sound")
                    if (picked) putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(sound))
                })
            }) { Text("Phone sounds") }
            OutlinedButton(onClick = { filePicker.launch(arrayOf("audio/*")) }) { Text("Audio file") }
        }
    }
    ChoiceCard(mode == 2, "Silent", "Notification appears with no sound.") { mode = 2; onChange(Notifier.SILENT) }
    note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = {
            playing?.stop()
            val uri = Notifier.soundFor(ctx, sound)
            playing = uri?.let { RingtoneManager.getRingtone(ctx, it)?.also { r -> r.play() } }
        }) { Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Preview") }
        FilledTonalButton(onClick = { Notifier.sendTest(ctx, sound) }) {
            Icon(Icons.Rounded.NotificationsActive, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Send test notification")
        }
    }
    Explain("Android also lets you adjust volume, vibration and lock-screen behaviour per sound in the phone's notification settings.")
}
