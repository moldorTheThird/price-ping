package com.dealhunter.app.net

import android.content.Context
import com.dealhunter.app.engine.Stock

/** What store pages said about stock, per listing, on the phone only; entries older than a day are dropped. */
object StockMemory {
    private fun p(ctx: Context) = ctx.getSharedPreferences("stock_seen", Context.MODE_PRIVATE)

    fun load(ctx: Context): Map<String, Stock.Known> =
        p(ctx).all.mapNotNull { (k, v) -> (v as? String)?.let(Stock::decode)?.let { k to it } }.toMap()

    fun get(ctx: Context, key: String): Stock.Known? = p(ctx).getString(key, null)?.let(Stock::decode)

    fun put(ctx: Context, key: String, inStock: Boolean?, now: Long = System.currentTimeMillis()) {
        val e = p(ctx).edit()
        load(ctx).forEach { (k, v) -> if (now - v.at > Stock.REMEMBER_MS) e.remove(k) }
        e.putString(key, Stock.encode(Stock.Known(inStock, now))).apply()
    }

    fun forget(ctx: Context, key: String) { p(ctx).edit().remove(key).apply() }
    fun clear(ctx: Context) { p(ctx).edit().clear().apply() }
}
