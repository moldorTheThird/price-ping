package com.dealhunter.app.engine

import com.dealhunter.app.DealHunterApp
import com.dealhunter.app.data.PurchaseEntity
import com.dealhunter.app.net.LiveProduct
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Watches what the user bought until the store's window closes (see [PriceProtection]). Light on battery: each purchase is looked at
 * no more than every 6 hours, a price an alert already found for the same product is used when it is fresh, and the product page is only
 * loaded when it isn't. Rides along with the normal background check; never on its own wake-up.
 */
object PurchaseWatch {
    private const val EVERY = 6 * 3_600_000L
    data class Outcome(val checked: Int, val notified: Int, val ended: Int)

    suspend fun run(app: DealHunterApp, force: Boolean = false, onlyId: Long? = null, notify: Boolean = true): Outcome =
        run(app.db, app.settings, force, onlyId, if (notify) { p, price, kind -> com.dealhunter.app.work.Notifier.notifyPurchase(app, p, price, kind) } else null)

    /** [notifier] null = only record prices (a check the user started while looking at the purchase). */
    suspend fun run(db: com.dealhunter.app.data.AppDb, settings: com.dealhunter.app.data.SettingsRepo, force: Boolean, onlyId: Long?,
                    notifier: ((PurchaseEntity, Double, PriceProtection.Kind) -> Unit)?): Outcome = withContext(Dispatchers.IO) {
        val s = settings.current()
        val now = System.currentTimeMillis()
        var checked = 0; var notified = 0; var ended = 0
        for (p0 in db.purchases().watching().filter { onlyId == null || it.id == onlyId }) {
            var p = p0
            if (!PriceProtection.open(p.boughtAt, p.windowDays, now)) {
                db.purchases().upsert(p.copy(status = "ended")); ended++; continue
            }
            if (!force && now - p.lastCheckedAt < EVERY) continue
            // 1) the same product found by an alert in the last 6 hours (no page load)
            val fromAlerts = db.listings().byKeyOrUrl(p.itemKey, p.url)
                .filter { it.active && now - it.lastSeen < EVERY && (it.itemKey == p.itemKey || it.url == p.url) }
                .minOfOrNull { it.price }
            // 2) the store's own product page
            var price = fromAlerts
            var err: String? = null
            if (price == null) {
                val r = try { LiveProduct.fetch(p.url, s.allowBrowserFallback, force = true) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                price = r?.snap?.price
                err = if (price == null) (r?.error ?: "Couldn't read the store page") else null
            }
            // a price far from what was paid is a different variant / a misread, not a drop
            if (price != null && price !in p.paid * 0.3..p.paid * 2.0) { err = "The store page showed ${"$%,.2f".format(price)}, too far from what you paid to be the same item"; price = null }
            checked++
            p = p.copy(lastCheckedAt = now, lastError = err)
            if (price != null) {
                p = p.copy(lastPrice = price)
                if (p.lowest == null || price < p.lowest!! - 0.005) p = p.copy(lowest = price, lowestAt = now)
                val kind = runCatching { PriceProtection.Kind.valueOf(p.kind) }.getOrDefault(PriceProtection.Kind.RETURN)
                if (notifier != null && PriceProtection.shouldNotify(kind, p.paid, price, p.notifiedPrice)) {
                    notifier(p, price, kind)
                    p = p.copy(notifiedPrice = price, notifiedAt = now); notified++
                }
            }
            // the user may have claimed it, changed its window or removed it while the store page loaded: only the price fields are written
            val cur = db.purchases().byId(p.id) ?: continue
            db.purchases().upsert(cur.copy(lastPrice = p.lastPrice, lastCheckedAt = p.lastCheckedAt, lastError = p.lastError, lowest = p.lowest, lowestAt = p.lowestAt,
                notifiedPrice = p.notifiedPrice, notifiedAt = p.notifiedAt))
        }
        Outcome(checked, notified, ended)
    }

    /** A new purchase from a deal page: the store's usual window, already checked against today's price. */
    fun newPurchase(alertId: Long?, itemKey: String, retailerId: String, retailerName: String, title: String, url: String, imageUrl: String?,
                    paid: Double, boughtAt: Long, windowDays: Int?, now: Long = System.currentTimeMillis()): PurchaseEntity {
        val pol = PriceProtection.policyFor(retailerId, retailerName)
        return PurchaseEntity(alertId = alertId?.takeIf { it > 0 }, itemKey = itemKey, retailerId = retailerId, retailerName = retailerName, title = title,
            url = url, imageUrl = imageUrl, paid = paid, boughtAt = boughtAt, windowDays = windowDays ?: pol.days, kind = pol.kind.name,
            lastPrice = paid, lastCheckedAt = now, lowest = paid, lowestAt = now)
    }
}
