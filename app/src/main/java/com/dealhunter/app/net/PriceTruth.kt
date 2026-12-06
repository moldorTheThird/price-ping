package com.dealhunter.app.net

import android.content.Context
import com.dealhunter.app.engine.PriceVerify

/**
 * Memory of card-vs-page checks, on the phone only.
 *  - [PriceTruth]: a listing whose search card showed one price and whose page showed another keeps the page's price while the card shows the
 *    same number (3 days), so the same wrong card cannot fire the same wrong alert again.
 *  - [PriceStats]: per store, how often its cards agreed with its pages; a store that often disagrees is only announced once confirmed.
 */
object PriceTruth {
    private fun p(ctx: Context) = ctx.getSharedPreferences("price_truth", Context.MODE_PRIVATE)

    fun load(ctx: Context): Map<String, PriceVerify.Truth> {
        val now = System.currentTimeMillis()
        return p(ctx).all.mapNotNull { (k, v) ->
            val f = (v as? String)?.split('|') ?: return@mapNotNull null
            if (f.size < 3) return@mapNotNull null
            val t = PriceVerify.Truth(f[0].toDoubleOrNull() ?: return@mapNotNull null, f[1].toDoubleOrNull() ?: return@mapNotNull null, f[2].toLongOrNull() ?: return@mapNotNull null)
            if (now - t.at > 3L * 86_400_000L) null else k to t
        }.toMap()
    }

    fun forget(ctx: Context, key: String) { p(ctx).edit().remove(key).apply() }
    fun clear(ctx: Context) { p(ctx).edit().clear().apply() }

    fun put(ctx: Context, key: String, t: PriceVerify.Truth) {
        val e = p(ctx).edit().putString(key, "${t.card}|${t.page}|${t.at}")
        // keep it small: forget what is older than 3 days
        val now = System.currentTimeMillis()
        p(ctx).all.forEach { (k, v) -> val at = (v as? String)?.split('|')?.getOrNull(2)?.toLongOrNull(); if (at == null || now - at > 3L * 86_400_000L) e.remove(k) }
        e.apply()
    }
}

object PriceStats {
    private fun p(ctx: Context) = ctx.getSharedPreferences("price_stats", Context.MODE_PRIVATE)

    fun record(ctx: Context, store: String, kind: PriceVerify.Kind) {
        if (kind == PriceVerify.Kind.UNKNOWN) return
        val ok = p(ctx).getInt("ok_$store", 0); val bad = p(ctx).getInt("bad_$store", 0)
        var o = ok + if (kind == PriceVerify.Kind.CONFIRMED) 1 else 0; var b = bad + if (kind == PriceVerify.Kind.CORRECTED) 1 else 0
        if (o + b > 40) { o /= 2; b /= 2 }            // recent behaviour counts more
        p(ctx).edit().putInt("ok_$store", o).putInt("bad_$store", b).apply()
    }

    fun forget(ctx: Context, store: String) { p(ctx).edit().remove("ok_$store").remove("bad_$store").apply() }

    fun clear(ctx: Context) { p(ctx).edit().clear().apply() }

    fun needsProof(ctx: Context, store: String) = PriceVerify.needsProof(p(ctx).getInt("ok_$store", 0), p(ctx).getInt("bad_$store", 0))
}
