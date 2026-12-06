package com.dealhunter.app.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "alerts")
data class AlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "search_terms") val query: String,
    val excludeTerms: String = "",
    val minPrice: Double? = null,
    val maxPrice: Double? = null,
    val condition: String = "ANY", // ANY | NEW | USED
    val retailers: String = "",     // csv of retailer ids; empty = all enabled retailers
    val sensitivity: Int = 50,      // 0 = strict .. 100 = eager
    val minScore: Int = 70,         // push-notification threshold (0..100)
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val lastCheckedAt: Long = 0,
    val lastError: String? = null,
    val soundUri: String? = null,    // null = Price Ping default sound, "silent", or a content/android.resource URI
    /** From the last check: "<message>|<corrected search>" when the search looks mistyped ("1TD SSD" -> "1TB SSD"). */
    val hint: String? = null,
    /** "Tell me when it is at or under": pings whatever the score, price including shipping. */
    val targetPrice: Double? = null,
) {
    val retailerIds: List<String> get() = retailers.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    fun toDedupe() = com.dealhunter.app.engine.AlertDedupe.A(id, name, query, excludeTerms, minPrice, maxPrice, condition, retailers, createdAt, enabled)
}

@Entity(tableName = "listings", indices = [Index(value = ["alertId", "itemKey"], unique = true)])
data class ListingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val alertId: Long,
    val itemKey: String,
    val retailerId: String,
    val retailerName: String,
    val title: String,
    val price: Double,
    val shipping: Double?,
    val listPrice: Double?,
    val inStock: Boolean,
    val condition: String,
    val url: String,
    val imageUrl: String?,
    val score: Int,
    val breakdown: String,
    val firstSeen: Long,
    val lastSeen: Long,
    val lastNotifiedPrice: Double? = null,
    val dismissed: Boolean = false,
    val active: Boolean = true,
    val credibility: Int = 100,
    val priceMax: Double? = null,
    val lastNotifiedAt: Long = 0,
    val fingerprint: String = "",
    /** Community deal posts: the store's own product page the post links to (reviews and the live price are read there). */
    val productUrl: String? = null,
) {
    val landed: Double get() = price + (shipping ?: 0.0)
}

/** A deal picked for the user on the Discover tab (from the public deal feeds). Saved picks are kept until unsaved. */
@Entity(tableName = "discover", indices = [Index(value = ["itemKey"], unique = true)])
data class DiscoverEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val itemKey: String,
    val title: String,
    val price: Double,
    val wasPrice: Double?,
    val store: String?,
    val url: String,
    val imageUrl: String?,
    val interest: String?,      // interest id, "custom" (user's keywords) or null (trending)
    val score: Int,
    val reasons: String,        // one reason per line
    val source: String,         // feed name
    val thumbs: Int?,
    val postedAt: Long,
    val firstSeen: Long,
    val lastSeen: Long,
    val saved: Boolean = false,
    val hidden: Boolean = false,
    val notifiedAt: Long = 0,
    val flags: String = "",     // comma list: needs-prime, needs-coupon, needs-membership, refurb, used
    /** One or two sentences from the post about the deal. */
    @ColumnInfo(defaultValue = "") val summary: String = "",
    /** Promo codes the post says to use, comma separated. */
    @ColumnInfo(defaultValue = "") val coupons: String = "",
    /** "Clip the $2.46 coupon": the amount ("" when the post gives none), or null when there is no coupon to clip. */
    val clipCoupon: String? = null,
    val productUrl: String? = null,
) {
    val couponList: List<String> get() = coupons.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    val discountPct: Int? get() = wasPrice?.takeIf { it > price }?.let { Math.round((it - price) / it * 100).toInt() }
}

/** What a Discover refresh may change on an existing pick: its content, never the user's saved / hidden choice. */
data class DiscoverContent(
    val id: Long, val title: String, val price: Double, val wasPrice: Double?, val store: String?, val url: String, val imageUrl: String?,
    val interest: String?, val score: Int, val reasons: String, val source: String, val thumbs: Int?, val postedAt: Long, val lastSeen: Long, val flags: String,
    val summary: String, val coupons: String, val clipCoupon: String?, val productUrl: String?,
)

/** A deal the user dismissed. Permanent: survives re-checks, price changes and listing refreshes until the user restores it. */
/** One review analysis: of a deal's product page, a link the user checked, or reviews they pasted. */
@Entity(tableName = "reviews", indices = [Index(value = ["url"], unique = true), Index(value = ["itemKey"])])
data class ReviewEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,            // product page, or "pasted:<hash>" for pasted text
    val itemKey: String?,       // the deal's item key when it came from a deal
    val title: String,
    val store: String,
    val trust: Int?,
    val grade: String,
    val confidence: Int,
    val rating: Double?,
    val adjusted: Double?,
    val count: Int?,
    val summary: String,
    val report: String,         // ReviewReport.encode()
    val origin: String,         // deal | auto | link | pasted
    val checkedAt: Long,
)

/**
 * "I bought this": a purchase Price Ping keeps watching until the store's price-adjustment / return window closes.
 * [paid] is the item price (before shipping and tax), compared with the store's item price.
 */
@Entity(tableName = "purchases", indices = [Index(value = ["itemKey"])])
data class PurchaseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val alertId: Long?,
    val itemKey: String,
    val retailerId: String,
    val retailerName: String,
    val title: String,
    val url: String,
    val imageUrl: String?,
    val paid: Double,
    val boughtAt: Long,
    val windowDays: Int,
    val kind: String,              // ADJUST | RETURN (PriceProtection.Kind)
    val lastPrice: Double? = null,
    val lastCheckedAt: Long = 0,
    val lowest: Double? = null,
    val lowestAt: Long = 0,
    val notifiedPrice: Double? = null,
    val notifiedAt: Long = 0,
    val status: String = "watching", // watching | claimed | ended
    val lastError: String? = null,
)

@Entity(tableName = "dismissals", indices = [Index(value = ["alertId", "itemKey"], unique = true)])
data class Dismissal(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val alertId: Long,
    val itemKey: String,
    val fingerprint: String,
    val title: String,
    val retailerName: String,
    val ts: Long,
)

@Entity(tableName = "price_points", indices = [Index(value = ["alertId", "itemKey", "ts"])])
data class PricePoint(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val alertId: Long,
    val itemKey: String,
    val price: Double,
    val ts: Long,
)

@Entity(tableName = "custom_sites")
data class CustomSiteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val searchUrl: String,           // must contain {query}
    val mode: String = "AUTO",       // AUTO (structured data) | SELECTORS (CSS)
    val itemSelector: String = "",
    val titleSelector: String = "",
    val priceSelector: String = "",
    val linkSelector: String = "",
    val imageSelector: String = "",
    val enabled: Boolean = true,
    val useBrowser: Boolean = false, // render with an in-app browser engine (for JavaScript-heavy pages)
)

@Dao
interface AlertDao {
    @Query("SELECT * FROM alerts ORDER BY createdAt DESC") fun observeAll(): Flow<List<AlertEntity>>
    @Query("SELECT * FROM alerts") suspend fun getAll(): List<AlertEntity>
    @Query("SELECT * FROM alerts WHERE id = :id") suspend fun get(id: Long): AlertEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(a: AlertEntity): Long
    @Query("DELETE FROM alerts WHERE id = :id") suspend fun delete(id: Long)
    @Query("UPDATE alerts SET enabled = :enabled WHERE id = :id") suspend fun setEnabled(id: Long, enabled: Boolean)
    @Query("UPDATE alerts SET minScore = :v WHERE id = :id") suspend fun setMinScore(id: Long, v: Int)
    @Query("UPDATE alerts SET lastCheckedAt = :ts, lastError = :err WHERE id = :id")
    suspend fun markChecked(id: Long, ts: Long, err: String?)
    @Query("UPDATE alerts SET hint = :hint WHERE id = :id") suspend fun setHint(id: Long, hint: String?)
    @Query("SELECT COUNT(*) FROM alerts WHERE enabled = 1") suspend fun enabledCount(): Int
}

@Dao
interface ListingDao {
    @Query("SELECT * FROM listings WHERE dismissed = 0 AND active = 1 ORDER BY score DESC, lastSeen DESC")
    fun observeVisible(): Flow<List<ListingEntity>>
    @Query("SELECT * FROM listings WHERE id = :id") suspend fun byId(id: Long): ListingEntity?
    @Query("SELECT * FROM listings") suspend fun all(): List<ListingEntity>
    @Query("SELECT * FROM listings WHERE alertId = :alertId") suspend fun forAlert(alertId: Long): List<ListingEntity>
    @Query("SELECT * FROM listings WHERE lastNotifiedAt >= :since") suspend fun notifiedSince(since: Long): List<ListingEntity>
    @Query("SELECT * FROM listings WHERE alertId = :alertId AND itemKey = :key") suspend fun find(alertId: Long, key: String): ListingEntity?
    @Query("SELECT * FROM listings WHERE alertId = :alertId AND fingerprint = :fp AND fingerprint != '' ORDER BY lastNotifiedAt DESC LIMIT 1")
    suspend fun findByFingerprint(alertId: Long, fp: String): ListingEntity?
    @Query("DELETE FROM listings WHERE alertId = :alertId AND itemKey = :key") suspend fun deleteKey(alertId: Long, key: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(l: ListingEntity): Long
    /** Retire deals this check did not see. [keep]: stores that did not answer properly, whose deals stay until [staleBefore]. */
    @Query("UPDATE listings SET active = 0 WHERE alertId = :alertId AND lastSeen < :before AND (retailerId NOT IN (:keep) OR lastSeen < :staleBefore)")
    suspend fun deactivateUnseen(alertId: Long, before: Long, keep: List<String>, staleBefore: Long)
    /** The alert now asks for something else: its old results are not results any more. */
    @Query("UPDATE listings SET active = 0 WHERE alertId = :alertId AND dismissed = 0") suspend fun retireAll(alertId: Long)
    @Query("UPDATE listings SET dismissed = 1 WHERE id = :id") suspend fun dismiss(id: Long)
    @Query("UPDATE listings SET dismissed = 0") suspend fun undismissAll()
    @Query("UPDATE listings SET dismissed = 0 WHERE id = :id") suspend fun undismiss(id: Long)
    @Query("DELETE FROM listings WHERE alertId = :alertId") suspend fun deleteForAlert(alertId: Long)
    @Query("DELETE FROM listings") suspend fun deleteAll()
    @Query("DELETE FROM listings WHERE lastSeen < :before") suspend fun pruneOld(before: Long)
    // ---- storage manager ----
    @Query("SELECT COUNT(*) FROM listings") suspend fun count(): Int
    /** Deals of paused (disabled) alerts that haven't been seen for a while. */
    @Query("DELETE FROM listings WHERE alertId IN (SELECT id FROM alerts WHERE enabled = 0) AND lastSeen < :before") suspend fun deletePaused(before: Long): Int
    @Query("SELECT * FROM listings WHERE itemKey = :key OR url = :url") suspend fun byKeyOrUrl(key: String, url: String): List<ListingEntity>
    @Query("UPDATE listings SET score = :score, breakdown = :breakdown WHERE id = :id") suspend fun setScore(id: Long, score: Int, breakdown: String)
    @Query("DELETE FROM listings WHERE alertId NOT IN (SELECT id FROM alerts)") suspend fun deleteOrphans(): Int
    @Query("DELETE FROM listings WHERE active = 0 AND lastSeen < :before") suspend fun deleteInactive(before: Long): Int
    @Query("DELETE FROM listings WHERE alertId = :alertId AND id NOT IN (SELECT id FROM listings WHERE alertId = :alertId ORDER BY active DESC, dismissed ASC, score DESC, lastSeen DESC LIMIT :keep)")
    suspend fun capAlert(alertId: Long, keep: Int): Int
    @Query("DELETE FROM listings WHERE id NOT IN (SELECT id FROM listings ORDER BY active DESC, dismissed ASC, lastSeen DESC, score DESC LIMIT :keep)")
    suspend fun capAll(keep: Int): Int
}

@Dao
interface DismissalDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun add(d: Dismissal)
    @Query("SELECT * FROM dismissals WHERE alertId = :alertId") suspend fun all(alertId: Long): List<Dismissal>
    @Query("SELECT itemKey FROM dismissals WHERE alertId = :alertId") suspend fun keys(alertId: Long): List<String>
    @Query("SELECT fingerprint FROM dismissals WHERE alertId = :alertId AND fingerprint != ''") suspend fun fingerprints(alertId: Long): List<String>
    @Query("SELECT COUNT(*) FROM dismissals") fun observeCount(): Flow<Int>
    @Query("DELETE FROM dismissals") suspend fun clear()
    @Query("DELETE FROM dismissals WHERE alertId = :alertId AND itemKey = :key") suspend fun remove(alertId: Long, key: String)
    @Query("DELETE FROM dismissals WHERE alertId = :alertId") suspend fun deleteForAlert(alertId: Long)
    @Query("SELECT COUNT(*) FROM dismissals") suspend fun count(): Int
    @Query("DELETE FROM dismissals WHERE alertId NOT IN (SELECT id FROM alerts)") suspend fun deleteOrphans(): Int
    @Query("DELETE FROM dismissals WHERE id NOT IN (SELECT id FROM dismissals ORDER BY ts DESC LIMIT :keep)") suspend fun cap(keep: Int): Int
    @Query("DELETE FROM dismissals WHERE alertId = :alertId AND id NOT IN (SELECT id FROM dismissals WHERE alertId = :alertId ORDER BY ts DESC LIMIT :keep)")
    suspend fun capAlert(alertId: Long, keep: Int): Int
}

@Dao
interface PriceDao {
    @Insert suspend fun insert(p: PricePoint)
    @Query("SELECT price FROM price_points WHERE alertId = :alertId AND itemKey = :key AND ts >= :since ORDER BY ts ASC")
    suspend fun history(alertId: Long, key: String, since: Long): List<Double>
    @Query("SELECT * FROM price_points WHERE alertId = :alertId AND itemKey = :key AND ts >= :since ORDER BY ts ASC")
    suspend fun points(alertId: Long, key: String, since: Long): List<PricePoint>
    /** The same product's readings under any alert (a search result has no alert of its own). */
    @Query("SELECT * FROM price_points WHERE itemKey = :key AND ts >= :since ORDER BY ts ASC")
    suspend fun pointsAnyAlert(key: String, since: Long): List<PricePoint>
    @Query("SELECT * FROM price_points WHERE itemKey IN (:keys) AND ts >= :since ORDER BY ts ASC")
    suspend fun pointsForKeys(keys: List<String>, since: Long): List<PricePoint>
    @Query("SELECT * FROM price_points WHERE alertId = :alertId AND itemKey = :key ORDER BY ts DESC LIMIT 1")
    suspend fun last(alertId: Long, key: String): PricePoint?
    @Query("DELETE FROM price_points WHERE ts < :before") suspend fun prune(before: Long)
    @Query("DELETE FROM price_points WHERE alertId = :alertId") suspend fun deleteForAlert(alertId: Long)
    @Query("DELETE FROM price_points") suspend fun deleteAll()
    // ---- storage manager ----
    @Query("SELECT COUNT(*) FROM price_points") suspend fun count(): Int
    @Query("SELECT * FROM price_points WHERE ts < :before") suspend fun olderThan(before: Long): List<PricePoint>
    @Query("SELECT * FROM price_points WHERE alertId = :alertId AND itemKey = :key") suspend fun series(alertId: Long, key: String): List<PricePoint>
    @Query("SELECT alertId || '|' || itemKey FROM price_points GROUP BY alertId, itemKey HAVING COUNT(*) > :n") suspend fun crowdedSeries(n: Int): List<String>
    @Query("DELETE FROM price_points WHERE id IN (:ids)") suspend fun deleteIds(ids: List<Long>): Int
    @Query("DELETE FROM price_points WHERE id IN (SELECT id FROM price_points ORDER BY ts ASC LIMIT :n)") suspend fun deleteOldest(n: Int): Int
    @Query("DELETE FROM price_points WHERE alertId NOT IN (SELECT id FROM alerts)") suspend fun deleteOrphans(): Int
    @Query("DELETE FROM price_points WHERE itemKey != '__market__' AND ts < :before AND NOT EXISTS (SELECT 1 FROM listings l WHERE l.alertId = price_points.alertId AND l.itemKey = price_points.itemKey)")
    suspend fun deleteOrphanSeries(before: Long): Int
}

@Dao
interface DiscoverDao {
    @Query("SELECT * FROM discover WHERE hidden = 0 ORDER BY score DESC, postedAt DESC") fun observeVisible(): Flow<List<DiscoverEntity>>
    @Query("SELECT * FROM discover") suspend fun all(): List<DiscoverEntity>
    @Query("SELECT * FROM discover WHERE id = :id") suspend fun byId(id: Long): DiscoverEntity?
    @Query("SELECT * FROM discover WHERE itemKey = :key") suspend fun find(key: String): DiscoverEntity?
    @Query("SELECT itemKey FROM discover WHERE hidden = 1") suspend fun hiddenKeys(): List<String>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(d: DiscoverEntity): Long
    /** A refresh updates an existing pick's content only, so a save / hide made while it runs is never overwritten. */
    @Update(entity = DiscoverEntity::class) suspend fun updateContent(c: DiscoverContent)
    @Query("UPDATE discover SET saved = :saved WHERE id = :id") suspend fun setSaved(id: Long, saved: Boolean)
    @Query("UPDATE discover SET score = :score WHERE id = :id") suspend fun setScore(id: Long, score: Int)
    @Query("UPDATE discover SET hidden = :hidden WHERE id = :id") suspend fun setHidden(id: Long, hidden: Boolean)
    @Query("UPDATE discover SET notifiedAt = :ts WHERE id = :id") suspend fun markNotified(id: Long, ts: Long)
    @Query("SELECT COUNT(*) FROM discover WHERE notifiedAt >= :since") suspend fun notifiedSince(since: Long): Int
    @Query("SELECT COUNT(*) FROM discover") suspend fun count(): Int
    @Query("DELETE FROM discover") suspend fun deleteAll()
    @Query("DELETE FROM discover WHERE id IN (:ids)") suspend fun deleteIds(ids: List<Long>): Int
    @Query("DELETE FROM discover WHERE saved = 0 AND hidden = 0 AND lastSeen < :before") suspend fun deleteStale(before: Long): Int
    @Query("DELETE FROM discover WHERE hidden = 1 AND saved = 0 AND lastSeen < :before") suspend fun forgetHidden(before: Long): Int
    @Query("DELETE FROM discover WHERE saved = 0 AND hidden = 0 AND id NOT IN (SELECT id FROM discover WHERE saved = 0 AND hidden = 0 ORDER BY score DESC, lastSeen DESC LIMIT :keep)")
    suspend fun capUnsaved(keep: Int): Int
    @Query("DELETE FROM discover WHERE saved = 1 AND id NOT IN (SELECT id FROM discover WHERE saved = 1 ORDER BY lastSeen DESC LIMIT :keep)")
    suspend fun capSaved(keep: Int): Int
}

@Dao
interface ReviewDao {
    @Query("SELECT * FROM reviews ORDER BY checkedAt DESC") fun observeAll(): Flow<List<ReviewEntity>>
    @Query("SELECT * FROM reviews WHERE checkedAt >= :since") suspend fun since(since: Long): List<ReviewEntity>
    @Query("SELECT * FROM reviews WHERE id = :id") suspend fun byId(id: Long): ReviewEntity?
    @Query("SELECT * FROM reviews WHERE url = :url") suspend fun byUrl(url: String): ReviewEntity?
    @Query("SELECT * FROM reviews WHERE itemKey = :key ORDER BY checkedAt DESC LIMIT 1") suspend fun byKey(key: String): ReviewEntity?
    @Query("SELECT * FROM reviews WHERE url = :url OR itemKey = :key ORDER BY checkedAt DESC LIMIT 1") fun observeFor(url: String, key: String): Flow<ReviewEntity?>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(r: ReviewEntity): Long
    @Query("DELETE FROM reviews WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM reviews") suspend fun deleteAll()
    @Query("SELECT COUNT(*) FROM reviews") suspend fun count(): Int
    @Query("SELECT COALESCE(SUM(LENGTH(report)), 0) FROM reviews") suspend fun bytes(): Long
    /** Checks made for deals (opened or automatic) whose deal no longer exists. Links and pasted reviews the user checked are kept. */
    @Query("DELETE FROM reviews WHERE origin IN ('deal', 'auto') AND checkedAt < :before AND (itemKey IS NULL OR itemKey NOT IN (SELECT itemKey FROM listings))")
    suspend fun deleteOrphans(before: Long): Int
    /** Old analyses, except those of deals that are still showing. */
    @Query("DELETE FROM reviews WHERE checkedAt < :before AND (itemKey IS NULL OR itemKey NOT IN (SELECT itemKey FROM listings WHERE active = 1))")
    suspend fun deleteOld(before: Long): Int
    @Query("DELETE FROM reviews WHERE id NOT IN (SELECT id FROM reviews ORDER BY checkedAt DESC LIMIT :keep)") suspend fun cap(keep: Int): Int
}

@Dao
interface PurchaseDao {
    @Query("SELECT * FROM purchases ORDER BY CASE status WHEN 'watching' THEN 0 ELSE 1 END, boughtAt DESC") fun observeAll(): Flow<List<PurchaseEntity>>
    @Query("SELECT * FROM purchases WHERE status = 'watching'") suspend fun watching(): List<PurchaseEntity>
    @Query("SELECT COUNT(*) FROM purchases WHERE status = 'watching'") suspend fun watchingCount(): Int
    @Query("SELECT * FROM purchases WHERE id = :id") suspend fun byId(id: Long): PurchaseEntity?
    @Query("SELECT * FROM purchases WHERE itemKey = :key OR url = :url ORDER BY boughtAt DESC LIMIT 1") fun observeFor(key: String, url: String): Flow<PurchaseEntity?>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(p: PurchaseEntity): Long
    @Query("DELETE FROM purchases WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT COUNT(*) FROM purchases") suspend fun count(): Int
    @Query("SELECT * FROM purchases") suspend fun all(): List<PurchaseEntity>
    @Query("UPDATE purchases SET alertId = :to WHERE alertId = :from") suspend fun moveAlert(from: Long, to: Long)
    /** Finished purchases (window closed or claimed) are kept a while for reference, then removed by the cleaner. */
    @Query("DELETE FROM purchases WHERE status != 'watching' AND boughtAt < :before") suspend fun deleteFinished(before: Long): Int
}

@Dao
interface MergeDao {
    @Query("UPDATE OR IGNORE listings SET alertId = :to WHERE alertId = :from") suspend fun moveListings(from: Long, to: Long)
    @Query("UPDATE price_points SET alertId = :to WHERE alertId = :from") suspend fun movePrices(from: Long, to: Long)
    /** Both alerts were checked in the same runs: their readings share timestamps. Keep one reading per product per moment. */
    @Query("DELETE FROM price_points WHERE alertId = :id AND id NOT IN (SELECT MIN(id) FROM price_points WHERE alertId = :id GROUP BY itemKey, ts)") suspend fun dedupePrices(id: Long): Int
    @Query("UPDATE OR IGNORE dismissals SET alertId = :to WHERE alertId = :from") suspend fun moveDismissals(from: Long, to: Long)
}

@Dao
interface SiteDao {
    @Query("SELECT * FROM custom_sites ORDER BY name COLLATE NOCASE") fun observeAll(): Flow<List<CustomSiteEntity>>
    @Query("SELECT * FROM custom_sites") suspend fun getAll(): List<CustomSiteEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(s: CustomSiteEntity): Long
    @Query("DELETE FROM custom_sites WHERE id = :id") suspend fun delete(id: Long)
    @Query("UPDATE custom_sites SET enabled = :enabled WHERE id = :id") suspend fun setEnabled(id: Long, enabled: Boolean)
}

@Database(
    entities = [AlertEntity::class, ListingEntity::class, PricePoint::class, CustomSiteEntity::class, Dismissal::class, DiscoverEntity::class, ReviewEntity::class, PurchaseEntity::class],
    version = 10,
    exportSchema = false,
)
abstract class AppDb : RoomDatabase() {
    abstract fun alerts(): AlertDao
    abstract fun listings(): ListingDao
    abstract fun prices(): PriceDao
    abstract fun sites(): SiteDao
    abstract fun dismissals(): DismissalDao
    abstract fun discover(): DiscoverDao
    abstract fun reviews(): ReviewDao
    abstract fun purchases(): PurchaseDao
    abstract fun merge(): MergeDao

    /**
     * Merge alerts that watch the same thing into [keep]: their found deals, price history, dismissed deals and purchases move over
     * (where the kept alert already has the same deal, its own row wins), then the others are deleted. One transaction: all or nothing.
     */
    suspend fun mergeAlerts(keep: Long, others: List<Long>) = withTransaction {
        val k = alerts().get(keep) ?: return@withTransaction
        var enabled = k.enabled; var last = k.lastCheckedAt
        var target = k.targetPrice
        for (o in others.filter { it != keep }) {
            val a = alerts().get(o) ?: continue
            enabled = enabled || a.enabled; last = maxOf(last, a.lastCheckedAt)
            target = target ?: a.targetPrice
            merge().moveListings(o, keep); listings().deleteForAlert(o)
            merge().movePrices(o, keep)
            merge().moveDismissals(o, keep); dismissals().deleteForAlert(o)
            purchases().moveAlert(o, keep)
            alerts().delete(o)
        }
        merge().dedupePrices(keep)
        alerts().upsert(k.copy(enabled = enabled, lastCheckedAt = last, targetPrice = target))
    }

    /** Dismiss for good: remembered by exact key AND by title fingerprint, so a changed URL / price / tracking id can't resurrect it. */
    suspend fun dismissListing(l: ListingEntity) = withTransaction {
        dismissals().add(Dismissal(alertId = l.alertId, itemKey = l.itemKey,
            fingerprint = l.fingerprint.ifBlank { com.dealhunter.app.net.ItemKey.fingerprint(l.retailerId, l.title) },
            title = l.title, retailerName = l.retailerName, ts = System.currentTimeMillis()))
        listings().dismiss(l.id)
    }

    companion object {
        val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE alerts ADD COLUMN targetPrice REAL")
            }
        }

        fun create(ctx: Context): AppDb =
            Room.databaseBuilder(ctx, AppDb::class.java, "dealhunter.db")
                .addMigrations(object : androidx.room.migration.Migration(1, 2) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("ALTER TABLE custom_sites ADD COLUMN useBrowser INTEGER NOT NULL DEFAULT 0")
                    }
                })
                .addMigrations(object : androidx.room.migration.Migration(2, 3) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("ALTER TABLE alerts ADD COLUMN soundUri TEXT")
                    }
                })
                .addMigrations(object : androidx.room.migration.Migration(3, 4) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("ALTER TABLE listings ADD COLUMN credibility INTEGER NOT NULL DEFAULT 100")
                    }
                })
                .addMigrations(object : androidx.room.migration.Migration(4, 5) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("ALTER TABLE listings ADD COLUMN priceMax REAL")
                        db.execSQL("ALTER TABLE listings ADD COLUMN lastNotifiedAt INTEGER NOT NULL DEFAULT 0")
                        db.execSQL("ALTER TABLE listings ADD COLUMN fingerprint TEXT NOT NULL DEFAULT ''")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `dismissals` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `alertId` INTEGER NOT NULL, `itemKey` TEXT NOT NULL, `fingerprint` TEXT NOT NULL, `title` TEXT NOT NULL, `retailerName` TEXT NOT NULL, `ts` INTEGER NOT NULL)")
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_dismissals_alertId_itemKey` ON `dismissals` (`alertId`, `itemKey`)")
                        // Carry over anything the user already dismissed (remembered by title fingerprint, since old keys were unstable)
                        db.query("SELECT alertId, itemKey, retailerId, retailerName, title FROM listings WHERE dismissed = 1").use { c ->
                            while (c.moveToNext()) {
                                val fp = com.dealhunter.app.net.ItemKey.fingerprint(c.getString(2), c.getString(4))
                                db.execSQL("INSERT OR IGNORE INTO dismissals (alertId, itemKey, fingerprint, title, retailerName, ts) VALUES (?, ?, ?, ?, ?, ?)",
                                    arrayOf<Any>(c.getLong(0), c.getString(1), fp, c.getString(4), c.getString(3), System.currentTimeMillis()))
                            }
                        }
                        // Old rows hold prices read by the old (buggy) extractor and unstable keys: retire them so nothing wrong lingers.
                        db.execSQL("UPDATE listings SET active = 0 WHERE dismissed = 0")
                        db.execSQL("DELETE FROM price_points")
                    }
                })
                .addMigrations(object : androidx.room.migration.Migration(5, 6) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `discover` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `itemKey` TEXT NOT NULL, `title` TEXT NOT NULL, `price` REAL NOT NULL, `wasPrice` REAL, `store` TEXT, `url` TEXT NOT NULL, `imageUrl` TEXT, `interest` TEXT, `score` INTEGER NOT NULL, `reasons` TEXT NOT NULL, `source` TEXT NOT NULL, `thumbs` INTEGER, `postedAt` INTEGER NOT NULL, `firstSeen` INTEGER NOT NULL, `lastSeen` INTEGER NOT NULL, `saved` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, `notifiedAt` INTEGER NOT NULL, `flags` TEXT NOT NULL)")
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_discover_itemKey` ON `discover` (`itemKey`)")
                    }
                })
                .addMigrations(object : androidx.room.migration.Migration(6, 7) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `reviews` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `url` TEXT NOT NULL, `itemKey` TEXT, `title` TEXT NOT NULL, `store` TEXT NOT NULL, `trust` INTEGER, `grade` TEXT NOT NULL, `confidence` INTEGER NOT NULL, `rating` REAL, `adjusted` REAL, `count` INTEGER, `summary` TEXT NOT NULL, `report` TEXT NOT NULL, `origin` TEXT NOT NULL, `checkedAt` INTEGER NOT NULL)")
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_reviews_url` ON `reviews` (`url`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_reviews_itemKey` ON `reviews` (`itemKey`)")
                    }
                })
                .addMigrations(object : androidx.room.migration.Migration(7, 8) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `purchases` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `alertId` INTEGER, `itemKey` TEXT NOT NULL, `retailerId` TEXT NOT NULL, `retailerName` TEXT NOT NULL, `title` TEXT NOT NULL, `url` TEXT NOT NULL, `imageUrl` TEXT, `paid` REAL NOT NULL, `boughtAt` INTEGER NOT NULL, `windowDays` INTEGER NOT NULL, `kind` TEXT NOT NULL, `lastPrice` REAL, `lastCheckedAt` INTEGER NOT NULL, `lowest` REAL, `lowestAt` INTEGER NOT NULL, `notifiedPrice` REAL, `notifiedAt` INTEGER NOT NULL, `status` TEXT NOT NULL, `lastError` TEXT)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchases_itemKey` ON `purchases` (`itemKey`)")
                    }
                })
                .addMigrations(object : androidx.room.migration.Migration(8, 9) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("ALTER TABLE listings ADD COLUMN productUrl TEXT")
                        db.execSQL("ALTER TABLE alerts ADD COLUMN hint TEXT")
                        db.execSQL("ALTER TABLE discover ADD COLUMN summary TEXT NOT NULL DEFAULT ''")
                        db.execSQL("ALTER TABLE discover ADD COLUMN coupons TEXT NOT NULL DEFAULT ''")
                        db.execSQL("ALTER TABLE discover ADD COLUMN clipCoupon TEXT")
                        db.execSQL("ALTER TABLE discover ADD COLUMN productUrl TEXT")
                    }
                })
                .addMigrations(MIGRATION_9_10)
                .fallbackToDestructiveMigration()
                .build()
    }
}
