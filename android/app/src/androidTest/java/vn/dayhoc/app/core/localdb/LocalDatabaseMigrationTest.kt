package vn.dayhoc.app.core.localdb

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Migration giữ dữ liệu cũ và khớp schema đã xuất (`app/schemas`). Chạy ở instrumentation, dùng SQLite hệ thống. */
@RunWith(AndroidJUnit4::class)
class LocalDatabaseMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LocalDatabase::class.java)

    @Test
    fun migrate1To2KeepsRowsAndAddsOwnerColumns() {
        helper.createDatabase(NAME, 1).apply {
            execSQL(
                "INSERT INTO outbox_batches (idempotencyKey, sessionId, mutationsJson, markSessionTaught, createdAt, attempts) " +
                    "VALUES ('k1', 's1', '[]', 1, 10, 2)",
            )
            execSQL("INSERT INTO roster_cache (sessionId, json, cachedAt) VALUES ('s1', '{}', 5)")
            close()
        }

        val db = helper.runMigrationsAndValidate(NAME, 2, true, MIGRATION_1_2)

        db.query("SELECT ownerUserId, tenantId, deviceId, deviceTime, state, errorCode, attempts FROM outbox_batches WHERE idempotencyKey = 'k1'").use {
            assertEquals(true, it.moveToFirst())
            assertEquals("", it.getString(0))
            assertEquals("", it.getString(1))
            assertEquals("", it.getString(2))
            assertEquals("", it.getString(3))
            assertEquals("pending", it.getString(4))
            assertEquals(true, it.isNull(5))
            assertEquals(2, it.getInt(6))
        }
        db.query("SELECT ownerUserId, tenantId, json, cachedAt FROM roster_cache WHERE sessionId = 's1'").use {
            assertEquals(true, it.moveToFirst())
            assertEquals("", it.getString(0))
            assertEquals("", it.getString(1))
            assertEquals("{}", it.getString(2))
            assertEquals(5L, it.getLong(3))
        }
    }

    @Test
    fun migrate2To3KeepsUnsentAttendanceAndAddsPaymentAttempts() {
        helper.createDatabase(NAME, 2).apply {
            execSQL(
                "INSERT INTO outbox_batches (idempotencyKey, sessionId, ownerUserId, tenantId, deviceId, deviceTime, mutationsJson, markSessionTaught, createdAt, attempts, state, errorCode) " +
                    "VALUES ('k1', 's1', 'A', 't1', 'd', '2026-12-07T09:00:00+07:00', '[{\"a\":1}]', 1, 10, 2, 'failed', 'X')",
            )
            execSQL("INSERT INTO roster_cache (sessionId, ownerUserId, tenantId, json, cachedAt) VALUES ('s1', 'A', 't1', '{}', 5)")
            close()
        }

        val db = helper.runMigrationsAndValidate(NAME, 3, true, MIGRATION_2_3)

        db.query("SELECT ownerUserId, tenantId, deviceId, deviceTime, mutationsJson, attempts, state, errorCode FROM outbox_batches WHERE idempotencyKey = 'k1'").use {
            assertEquals(true, it.moveToFirst())
            assertEquals(listOf("A", "t1", "d", "2026-12-07T09:00:00+07:00", "[{\"a\":1}]", "2", "failed", "X"), List(8, it::getString))
        }
        db.query("SELECT COUNT(*) FROM roster_cache").use {
            it.moveToFirst()
            assertEquals(1, it.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM payment_attempts").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
        }
    }

    @Test
    fun migrate3To4KeepsUnsentAttendanceAndPaymentAttempts() {
        helper.createDatabase(NAME, 3).apply {
            execSQL(
                "INSERT INTO outbox_batches (idempotencyKey, sessionId, ownerUserId, tenantId, deviceId, deviceTime, mutationsJson, markSessionTaught, createdAt, attempts, state, errorCode) " +
                    "VALUES ('k1', 's1', 'A', 't1', 'd', '2026-12-07T09:00:00+07:00', '[{\"a\":1}]', 1, 10, 2, 'pending', NULL)",
            )
            execSQL("INSERT INTO roster_cache (sessionId, ownerUserId, tenantId, json, cachedAt) VALUES ('s1', 'A', 't1', '{}', 5)")
            execSQL(
                "INSERT INTO payment_attempts (ownerUserId, tenantId, invoiceId, studentId, invoiceCode, idempotencyKey, bodyJson, createdAt) " +
                    "VALUES ('A', 't1', 'i1', 'st1', 'TH-1', 'p1', '{\"amount\":500000}', 7)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(NAME, 4, true, MIGRATION_3_4)

        db.query("SELECT idempotencyKey, ownerUserId, tenantId, deviceTime, mutationsJson, attempts, state FROM outbox_batches").use {
            assertEquals(true, it.moveToFirst())
            assertEquals(listOf("k1", "A", "t1", "2026-12-07T09:00:00+07:00", "[{\"a\":1}]", "2", "pending"), List(7, it::getString))
            assertEquals(1, it.count)
        }
        db.query("SELECT ownerUserId, tenantId, invoiceId, studentId, invoiceCode, idempotencyKey, bodyJson, createdAt FROM payment_attempts").use {
            assertEquals(true, it.moveToFirst())
            assertEquals(listOf("A", "t1", "i1", "st1", "TH-1", "p1", "{\"amount\":500000}", "7"), List(8, it::getString))
        }
        db.query("SELECT (SELECT COUNT(*) FROM roster_cache), (SELECT COUNT(*) FROM json_cache)").use {
            it.moveToFirst()
            assertEquals(1 to 0, it.getInt(0) to it.getInt(1))
        }
    }

    private companion object {
        const val NAME = "migration-test"
    }
}
