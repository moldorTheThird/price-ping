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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Small, battery-friendly image loader for product photos: downloads once, decodes at the size it is shown (not full resolution),
 * keeps a 24 MB memory cache, and remembers failures so a broken link is not retried on every scroll.
 */
object Images {
    /** 1/8 of the app's memory allowance, between 8 and 32 MB. */
    private val budget: Int = run {
        val mb = runCatching { (com.dealhunter.app.net.Ctx.app.getSystemService(android.app.ActivityManager::class.java)).memoryClass / 8 }.getOrDefault(24)
        mb.coerceIn(8, 32) * 1024 * 1024
    }
    private val cache = object : LruCache<String, Bitmap>(budget) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())

    fun memoryBytes(): Long = cache.size().toLong()
    /** Called when Android asks apps to free memory. */
    fun trim(all: Boolean) { if (all) cache.evictAll() else cache.trimToSize(budget / 2) }

    fun cached(url: String, maxPx: Int): Bitmap? = cache.get("$maxPx|$url")

    suspend fun load(url: String, maxPx: Int): Bitmap? {
        val key = "$maxPx|$url"
        cache.get(key)?.let { return it }
        if (url in failed || !url.startsWith("http")) return null
        if (failed.size > 500) failed.clear()
        return withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder().url(url).header("User-Agent", Http.UA).header("Accept", "image/avif,image/webp,image/*;q=0.8").build()
                val bytes = Http.client.newCall(req).execute().use { r -> if (!r.isSuccessful) null else r.body?.bytes() } ?: run { failed += url; return@withContext null }
                if (bytes.size > 15_000_000) { failed += url; return@withContext null }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                if (bmp == null || bmp.width < 8 || bmp.height < 8) { failed += url; null }   // tracking pixels / spacer gifs
                else { cache.put(key, bmp); bmp }
            } catch (e: Exception) { failed += url; null }
        }
    }
}

/** A product photo from the web, with a neutral placeholder while loading or if there is none. */
@Composable
fun NetImage(url: String?, modifier: Modifier, maxPx: Int = 400, contentScale: ContentScale = ContentScale.Fit, description: String? = null) {
    var img by remember(url, maxPx) { mutableStateOf<ImageBitmap?>(url?.let { Images.cached(it, maxPx) }?.asImageBitmap()) }
    LaunchedEffect(url, maxPx) { if (img == null && url != null) img = Images.load(url, maxPx)?.asImageBitmap() }
    // photos fade in when they arrive (instantly when they were already cached)
    androidx.compose.animation.Crossfade(img, modifier, animationSpec = androidx.compose.animation.core.tween(if (Motion.on) 220 else 0), label = "photo") { i ->
        if (i != null) Image(i, description, Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.White), contentScale = contentScale)
        else Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Image, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
