package com.dealhunter.app.engine

import android.content.Context

/** What each store's recent searches returned, on the phone only (see [StoreHealth.silent]). */
object HealthStore {
    private fun p(ctx: Context) = ctx.getSharedPreferences("store_health", Context.MODE_PRIVATE)

    @Synchronized
    fun record(ctx: Context, store: String, query: String, count: Int) {
        val h = StoreHealth.add(StoreHealth.decode(p(ctx).getString("h_$store", "").orEmpty()), StoreHealth.Read(query.trim().lowercase().hashCode(), count))
        p(ctx).edit().putString("h_$store", StoreHealth.encode(h)).apply {
            if (count > 0) putBoolean("ok_$store", true)
        }.apply()
    }

    fun silent(ctx: Context, store: String): Boolean =
        StoreHealth.silent(StoreHealth.decode(p(ctx).getString("h_$store", "").orEmpty()), p(ctx).getBoolean("ok_$store", false))

    fun clear(ctx: Context) { p(ctx).edit().clear().apply() }
}
