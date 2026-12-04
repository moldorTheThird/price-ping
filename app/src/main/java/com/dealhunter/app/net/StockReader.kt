package com.dealhunter.app.net

import com.dealhunter.app.data.AppDb
import com.dealhunter.app.data.ListingEntity
import com.dealhunter.app.engine.Stock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Reads a deal's store page for stock and keeps what it says on the stored deal: a sold-out one stops scoring as a deal. */
object StockReader {
    /** A read that has started is finished and kept, even if the card has scrolled away meanwhile. */
    suspend fun read(db: AppDb, d: ListingEntity, allowBrowser: Boolean): LiveProduct.Result = withContext(NonCancellable + Dispatchers.IO) {
        val r = LiveProduct.fetch(d.url, allowBrowser, force = false, background = true)
        if (r.via != "rest") keep(db, d, r)
        android.util.Log.i("Stock", "${d.retailerId}: read page, stock=${Stock.fromPage(r.snap, d.condition)}")
        r
    }

    /** Keeps what a store page showed beyond the price: whether it is sold out, and a photo the card was missing. */
    suspend fun keep(db: AppDb, d: ListingEntity, r: LiveProduct.Result) {
        // a community post's link is not the store's product page: it says nothing about stock
        val there = if (d.retailerId == "feeds") null else Stock.fromPage(r.snap, d.condition)
        StockMemory.put(Ctx.app, d.itemKey, there)
        val img = ImageUrls.fix(r.snap?.images?.firstOrNull())
        db.listings().byId(d.id)?.let { cur ->
            val inStock = there ?: cur.inStock
            val next = cur.copy(inStock = inStock, score = Stock.shownScore(cur.score, inStock), imageUrl = cur.imageUrl ?: img)
            if (next != cur) db.listings().upsert(next)
        }
    }
}
