package com.dealhunter.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.dealhunter.app.net.Http
import com.dealhunter.app.net.ImageUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Small, battery-friendly image loader for product photos: downloads once, decodes at the size it is shown (not full resolution),
 * keeps a 24 MB memory cache, and leaves a failed link alone for a while so it is not retried on every scroll.
 */
object Images {
    /** 1/8 of the app's memory allowance, between 8 and 32 MB. */
    private val budget: Int = run {
        val mb = runCatching { (com.dealhunter.app.net.Ctx.app.getSystemService(android.app.ActivityManager::class.java)).memoryClass / 8 }.getOrDefault(24)
        mb.coerceIn(8, 32) * 1024 * 1024
    }
    private val cache = object : LruCache<String, Bitmap>(budget) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    /** Link -> when it may be tried again. */
    private val failed = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun fail(url: String, code: Int?) { failed[url] = System.currentTimeMillis() + ImageUrls.retryAfterMs(code) }
    /** How long until [url] is worth asking for again; null when it never will be. */
    fun retryIn(url: String): Long? = failed[url]?.let { (it - System.currentTimeMillis()).coerceAtLeast(0L) }

    fun memoryBytes(): Long = cache.size().toLong()
    /** Called when Android asks apps to free memory. */
    fun trim(all: Boolean) { if (all) cache.evictAll() else cache.trimToSize(budget / 2) }

    fun cached(url: String, maxPx: Int): Bitmap? = cache.get("$maxPx|$url")

    suspend fun load(url: String, maxPx: Int): Bitmap? {
        val key = "$maxPx|$url"
        cache.get(key)?.let { return it }
        val link = ImageUrls.fix(url) ?: return null
        if (System.currentTimeMillis() < (failed[url] ?: 0L)) return null
        if (failed.size > 500) failed.clear()
        return withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder().url(link).header("User-Agent", Http.UA).header("Accept", "image/avif,image/webp,image/*;q=0.8").build()
                var code = 0
                val bytes = Http.client.newCall(req).execute().use { r -> code = r.code; if (!r.isSuccessful) null else r.body?.bytes() }
                    ?: run { fail(url, code); return@withContext null }
                if (bytes.size > 15_000_000) { fail(url, code); return@withContext null }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                if (bmp == null || bmp.width < 8 || bmp.height < 8) { fail(url, code); null }   // tracking pixels / spacer gifs
                else { failed.remove(url); cache.put(key, bmp); bmp }
            } catch (e: Exception) { fail(url, null); null }
        }
    }
}

/** A product photo from the web, with a neutral placeholder while loading or if there is none. */
@Composable
fun NetImage(url: String?, modifier: Modifier, maxPx: Int = 400, contentScale: ContentScale = ContentScale.Fit, description: String? = null) {
    var img by remember(url, maxPx) { mutableStateOf<ImageBitmap?>(url?.let { Images.cached(it, maxPx) }?.asImageBitmap()) }
    LaunchedEffect(url, maxPx) {
        // a photo that did not arrive is asked for again while it is still on screen (the phone may have been offline for a moment)
        var tries = 0
        while (img == null && url != null && tries++ < 3) {
            img = Images.load(url, maxPx)?.asImageBitmap()
            if (img == null) kotlinx.coroutines.delay(Images.retryIn(url)?.takeIf { it <= 60_000L }?.plus(500) ?: break)
        }
    }
    // photos fade in when they arrive (instantly when they were already cached)
    androidx.compose.animation.Crossfade(img, modifier, animationSpec = androidx.compose.animation.core.tween(if (Motion.on) 220 else 0), label = "photo") { i ->
        if (i != null) Image(i, description, Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.White), contentScale = contentScale)
        else Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Image, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
