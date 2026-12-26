package vn.dayhoc.app.core.localdb

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** D1-24: xóa dữ liệu của một người ở mọi tenant, giữ điểm danh chưa gửi của người khác. CSDL trong bộ nhớ, không đụng app trên máy. */
@RunWith(AndroidJUnit4::class)
class LocalDaoWipeTest {
    private val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, LocalDatabase::class.java).build()
    private val dao = db.dao()

    @After
    fun close() = db.close()

    private fun batch(key: String, user: String, tenant: String) =
        OutboxBatchEntity(key, "s-$key", user, tenant, "d1", "2026-11-09T17:40:00.000+07:00", "[]", true, 1, 0, "pending", null)

    @Test
    fun xoa_theo_nguoi_o_moi_tenant_va_giu_nguoi_khac() = runBlocking {
        listOf(batch("a1", "A", "t1"), batch("b1", "B", "t1"), batch("b2", "B", "t2"), batch("old", "", "")).forEach { dao.insertBatch(it) }
        dao.putRoster(RosterEntity("s1", "A", "t1", "{}", 1))
        dao.putRoster(RosterEntity("s1", "B", "t1", "{}", 1))

        dao.deleteBatchesOf("B")
        dao.deleteRostersOf("B")

        assertEquals(listOf("a1"), dao.batches().map { it.idempotencyKey })
        assertEquals(1, dao.batchCount())
        assertNotNull(dao.roster("s1", "A", "t1"))
        assertNull(dao.roster("s1", "B", "t1"))
    }
}
