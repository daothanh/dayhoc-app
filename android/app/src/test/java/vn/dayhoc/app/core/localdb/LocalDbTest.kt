package vn.dayhoc.app.core.localdb

import java.io.IOException
import java.security.KeyStoreException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** D1-24: dọn lỗi không được làm mất điểm danh của người khác, và phải dọn bù trước lần dùng sau. */
class LocalDbTest {
    private val dao = MemoryDao()
    private val files = object : LocalDbFiles {
        override var pendingWipes = emptySet<String>()
        var present = true

        @Volatile
        var openError: Exception? = null
        var destroyed = 0
        override fun exists() = present
        override fun open(): OpenDb {
            openError?.let { throw it }
            present = true
            return OpenDb(dao) {}
        }

        override fun destroy() {
            destroyed++
            present = false
            dao.batches.clear()
            dao.rosters.clear()
        }
    }

    /** Tiến trình mới: kết nối mới, tệp và prefs cũ. */
    private fun db() = LocalDb(files)

    private fun batch(key: String, user: String) = OutboxBatchEntity(key, "s-$key", user, "t1", "d", "t", "[]", true, 1, 0, "pending", null)

    private suspend fun seed(vararg users: String) = users.forEach {
        dao.insertBatch(batch("k-$it", it))
        dao.putRoster(RosterEntity("s", it, "t1", "{}", 1))
    }

    @Test
    fun `con nguoi khac thi giu tep, khong thi xoa tep va khoa`() = runTest {
        seed("A", "B")
        db().wipe("B")
        assertEquals(listOf("A"), dao.batches.map { it.ownerUserId })
        assertEquals(0, files.destroyed)
        assertTrue(files.pendingWipes.isEmpty())
        db().wipe("A")
        assertEquals(1, files.destroyed)
        assertTrue(files.pendingWipes.isEmpty())
    }

    @Test
    fun `Keystore loi tam thi giu tep, lan mo sau don truoc khi dung`() = runTest {
        seed("A", "B")
        files.openError = KeyStoreException("bận")
        db().wipe("B")
        assertEquals(0, files.destroyed)
        assertEquals(setOf("B"), files.pendingWipes)

        files.openError = null
        assertEquals(listOf("A"), db().dao().batches().map { it.ownerUserId })
        assertEquals(listOf("A"), dao.rosters.map { it.ownerUserId })
        assertTrue(files.pendingWipes.isEmpty())
    }

    @Test
    fun `het cho khi xoa dong thi giu tep, chua don xong thi khong cho dung`() = runTest {
        seed("A", "B")
        val db = db()
        db.dao()
        dao.deleteError = IOException("database or disk is full")
        db.wipe("B")
        assertEquals(0, files.destroyed)
        try {
            db.dao()
            fail("phải ném")
        } catch (e: IOException) {
            // Chưa dọn được thì chưa dùng.
        }
        assertEquals(setOf("B"), files.pendingWipes)

        dao.deleteError = null
        assertEquals(listOf("A"), db.dao().batches().map { it.ownerUserId })
    }

    @Test
    fun `hai nguoi deu don loi thi don bu ca hai, het du lieu thi xoa tep`() = runTest {
        seed("A", "B")
        files.openError = KeyStoreException("bận")
        db().wipe("B")
        db().wipe("A")
        assertEquals(setOf("A", "B"), files.pendingWipes)
        files.openError = null
        db().wipe("C")
        assertEquals(1, files.destroyed)
        assertTrue(files.pendingWipes.isEmpty())
    }

    @Test
    fun `chua co CSDL thi khong tao`() = runTest {
        files.present = false
        db().wipe("A")
        assertFalse(files.present)
        assertTrue(files.pendingWipes.isEmpty())
    }

    @Test
    fun `theo doi lo gap loi mo tam thi thu lai, khong nem ra man hinh`() = runTest {
        seed("A")
        files.openError = KeyStoreException("bận")
        backgroundScope.launch {
            delay(1_000)
            files.openError = null
        }
        assertEquals(1, db().observe { it.observeBatches() }.first().size)
    }
}

private class MemoryDao : LocalDao {
    val batches = mutableListOf<OutboxBatchEntity>()
    val rosters = mutableListOf<RosterEntity>()
    var deleteError: Exception? = null

    override fun observeBatches(): Flow<List<OutboxBatchEntity>> = flow { emit(batches.toList()) }
    override suspend fun batches() = batches.toList()
    override suspend fun insertBatch(batch: OutboxBatchEntity) { batches += batch }
    override suspend fun deleteBatchesOf(userId: String) {
        deleteError?.let { throw it }
        batches.removeAll { it.ownerUserId == userId || it.ownerUserId == "" }
    }

    override suspend fun batchCount() = batches.size
    override suspend fun putRoster(roster: RosterEntity) { rosters += roster }
    override suspend fun deleteRostersOf(userId: String) { rosters.removeAll { it.ownerUserId == userId || it.ownerUserId == "" } }
    override suspend fun deleteBatch(key: String) = error("không dùng")
    override suspend fun addAttempt(key: String) = error("không dùng")
    override suspend fun markFailed(key: String, code: String) = error("không dùng")
    override suspend fun retryFailed(sessionId: String) = error("không dùng")
    override suspend fun roster(sessionId: String, userId: String, tenantId: String) = error("không dùng")
    override suspend fun deleteRoster(sessionId: String) = error("không dùng")
    override suspend fun deleteRosterBefore(before: Long) = error("không dùng")
    override suspend fun deleteForeignRosters(userId: String, tenantId: String) = error("không dùng")
}
