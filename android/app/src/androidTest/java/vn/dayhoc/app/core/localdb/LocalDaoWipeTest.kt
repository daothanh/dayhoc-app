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

    @Test
    fun danh_sach_hoc_sinh_khong_nam_lai_cho_nguoi_sau_hoac_vai_tro_bi_thu_hoi() = runBlocking {
        listOf("A" to "t1", "B" to "t1", "B" to "t2").forEach { (user, tenant) -> dao.putRoster(RosterEntity("s1", user, tenant, "{}", 1)) }
        dao.insertBatch(batch("a1", "A", "t1"))

        dao.deleteRostersOutside("B", setOf("t2"))
        assertNull(dao.roster("s1", "B", "t1"))
        assertNotNull(dao.roster("s1", "B", "t2"))
        assertNotNull(dao.roster("s1", "A", "t1"))

        dao.deleteRostersOfOthers("B")
        assertNull(dao.roster("s1", "A", "t1"))
        assertNotNull(dao.roster("s1", "B", "t2"))
        assertEquals("điểm danh chưa gửi của người trước còn nguyên", listOf("a1"), dao.batches().map { it.idempotencyKey })
        dao.deleteRostersOutside("B", emptySet())
        assertNull(dao.roster("s1", "B", "t2"))
    }

    @Test
    fun ban_luu_khoa_theo_nguoi_va_tenant() = runBlocking {
        fun entry(user: String, tenant: String, json: String) = JsonCacheEntity("schedule", user, tenant, json, 1)
        listOf(entry("A", "t1", "a1"), entry("B", "t1", "b1"), entry("B", "t2", "b2"), entry("B", "t1", "b1 mới")).forEach { dao.putCache(it) }
        assertEquals("a1", dao.cached("schedule", "A", "t1")?.json)
        assertEquals("b1 mới", dao.cached("schedule", "B", "t1")?.json)
        assertNull(dao.cached("schedule", "A", "t2"))
        assertNull(dao.cached("memberships", "A", "t1"))

        dao.putCache(entry("B", "", "vai trò"))
        dao.deleteCacheOutside("B", setOf("t2"))
        assertNull(dao.cached("schedule", "B", "t1"))
        assertEquals("b2", dao.cached("schedule", "B", "t2")?.json)
        assertEquals("a1", dao.cached("schedule", "A", "t1")?.json)
        dao.deleteCacheOutside("B", emptySet())
        assertNull(dao.cached("schedule", "B", "t2"))
        assertEquals("vai trò", dao.cached("schedule", "B", "")?.json)
        dao.putCache(entry("B", "t2", "b2"))

        dao.deleteCacheOf("B")
        assertNull(dao.cached("schedule", "B", "t2"))
        assertEquals("a1", dao.cached("schedule", "A", "t1")?.json)
        dao.putCache(entry("B", "t1", "b1"))
        dao.deleteForeignCache("B")
        assertNull(dao.cached("schedule", "A", "t1"))
        assertEquals("b1", dao.cached("schedule", "B", "t1")?.json)
    }
}
