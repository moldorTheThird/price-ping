package com.dealhunter.app.data

import android.app.Application
import org.robolectric.RuntimeEnvironment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 2.7.0 adds the target price column: an existing phone keeps its alerts when it updates. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MigrationTest {
    @Test fun alertsSurviveTheUpdateToVersion10() { runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.deleteDatabase("dealhunter.db")
        // a database as the previous version left it: the current layout without the new column, marked version 9
        AppDb.create(ctx).let { db ->
            db.alerts().upsert(AlertEntity(name = "SSD", query = "1TB SSD", condition = "NEW", minScore = 80))
            db.close()
        }
        val raw = android.database.sqlite.SQLiteDatabase.openDatabase(ctx.getDatabasePath("dealhunter.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)
        // (the desktop SQLite here cannot drop a column: rebuild the table without it)
        val create = raw.rawQuery("SELECT sql FROM sqlite_master WHERE name = 'alerts'", null).use { it.moveToFirst(); it.getString(0) }
        val v9 = create.replace(", `targetPrice` REAL", "")
        assertNotEquals(create, v9)
        raw.execSQL("ALTER TABLE alerts RENAME TO alerts_now")
        raw.execSQL(v9)
        raw.execSQL("INSERT INTO alerts (id, name, search_terms, excludeTerms, minPrice, maxPrice, condition, retailers, sensitivity, minScore, enabled, createdAt, lastCheckedAt, lastError, soundUri, hint) " +
            "SELECT id, name, search_terms, excludeTerms, minPrice, maxPrice, condition, retailers, sensitivity, minScore, enabled, createdAt, lastCheckedAt, lastError, soundUri, hint FROM alerts_now")
        raw.execSQL("DROP TABLE alerts_now")
        raw.version = 9
        raw.close()
        val db = AppDb.create(ctx)
        val a = db.alerts().getAll().single()
        assertEquals("1TB SSD", a.query); assertEquals(80, a.minScore); assertNull(a.targetPrice)
        db.alerts().upsert(a.copy(targetPrice = 55.5))
        assertEquals(55.5, db.alerts().getAll().single().targetPrice!!, 0.001)
        db.close()
        ctx.deleteDatabase("dealhunter.db")
    } }
}
