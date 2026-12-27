package vn.dayhoc.app.core.localdb

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import java.io.IOException
import java.security.KeyStoreException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** D1-24: dọn lỗi không được làm mất điểm danh của người khác, và phải dọn bù trước lần dùng sau. */
class LocalDbTest {
    private val dao = MemoryDao()
    private val files = object : LocalDbFiles {
        var saveError: Exception? = null
        override var pendingWipes = emptySet<String>()
            set(value) {
                // Như LocalStore: ghi hỏng thì giữ mọi tên rồi ném.
                field = if (saveError == null) value else field + value
                saveError?.let { throw it }
            }
        var present = true

        @Volatile
        var openError: Exception? = null
        var destroyed = 0
        var opened = 0
        override fun exists() = present
        override fun open(): OpenDb {
            openError?.let { throw it }
            present = true
            opened++
            return OpenDb(dao) {}
        }

        override fun destroy() {
            destroyed++
            present = false
            dao.batches.clear()
            dao.rosters.clear()
            dao.attempts.clear()
            dao.cache.clear()
            dao.readError = null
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

    private fun attempt(user: String, tenant: String = "t1") = PaymentAttemptEntity(user, tenant, "i1", "s1", "TH-1", "k-$user-$tenant", "{}", 1)

    @Test
    fun `dang xuat chi xoa dau ghi thu cua nguoi do o moi tenant, dau cua nguoi khac giu duoc tep`() = runTest {
        dao.attempts += listOf(attempt("A"), attempt("B"), attempt("B", "t2"))
        db().wipe("B")
        assertEquals(listOf("A"), dao.attempts.map { it.ownerUserId })
        assertEquals(0, files.destroyed)
        db().wipe("A")
        assertEquals(1, files.destroyed)
    }

    @Test
    fun `don loi thi don bu ca dau ghi thu truoc khi dung lai`() = runTest {
        dao.attempts += listOf(attempt("A"), attempt("B"))
        files.openError = KeyStoreException("bận")
        db().wipe("B")
        assertEquals(2, dao.attempts.size)
        files.openError = null
        db().dao()
        assertEquals(listOf("A"), dao.attempts.map { it.ownerUserId })
    }

    private fun cacheOf(user: String, tenant: String = "t1") = JsonCacheEntity("schedule", user, tenant, "{}", 1)

    @Test
    fun `dang xuat don ban luu cua nguoi do o moi tenant, don loi thi don bu`() = runTest {
        seed("A", "B")
        dao.cache += listOf(cacheOf("A"), cacheOf("B"), cacheOf("B", "t2"))
        files.openError = KeyStoreException("bận")
        db().wipe("B")
        assertEquals(3, dao.cache.size)
        files.openError = null
        db().dao()
        assertEquals(listOf("A"), dao.cache.map { it.ownerUserId })
        assertEquals(listOf("A"), dao.batches.map { it.ownerUserId })
    }

    @Test
    fun `chi con ban luu thi khong giu tep, dang xuat xoa ca tep va khoa`() = runTest {
        dao.cache += cacheOf("A")
        db().wipe("A")
        assertEquals(1, files.destroyed)
    }

    @Test
    fun `da ghi can don ma app bi tat truoc khi don thi lan mo sau don bu`() = runTest {
        seed("A", "B")
        db().markWipe("B")
        assertEquals(setOf("B"), files.pendingWipes)
        db().dao()
        assertEquals(listOf("A"), dao.batches.map { it.ownerUserId })
        assertTrue(files.pendingWipes.isEmpty())
    }

    @Test
    fun `mo CSDL trong luc cho don thi chua xoa dau, ghi muon van duoc don`() = runTest {
        seed("A", "B")
        val db = db()
        db.markWipe("B")
        db.dao().insertBatch(batch("muộn", "B"))
        assertEquals(setOf("B"), files.pendingWipes)
        db.wipe("B")
        assertEquals(listOf("A"), dao.batches.map { it.ownerUserId })
        assertTrue(files.pendingWipes.isEmpty())
        // Đăng nhập lại sau đó thì dữ liệu mới được giữ.
        db.dao().insertBatch(batch("mới", "B"))
        assertEquals(2, db.dao().batches().size)
    }

    @Test
    fun `don khong chen vao giua mot lan ghi`() = runTest {
        seed("B")
        val db = db()
        val order = mutableListOf<String>()
        val write = async {
            db.use {
                order += "ghi"
                delay(100)
                it.putCache(cacheOf("A"))
                order += "ghi xong"
            }
        }
        testScheduler.runCurrent()
        while (order.isEmpty()) Thread.sleep(1)
        db.wipe("A")
        order += "dọn xong"
        write.await()
        assertEquals(listOf("ghi", "ghi xong", "dọn xong"), order)
        assertTrue(dao.cache.isEmpty())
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

    /** android.jar của unit test không cho gọi hàm tạo của SQLiteException. */
    private fun <E : Exception> sqlError(type: Class<E>): E {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        @Suppress("UNCHECKED_CAST")
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, type) as E
    }

    @Test
    fun `tep hong ma khoa con tot thi xoa, mo lai mot lan va dung duoc`() = runTest {
        listOf(SQLiteNotADatabaseException::class.java, SQLiteDatabaseCorruptException::class.java).forEachIndexed { i, type ->
            files.present = true
            files.pendingWipes = setOf("B")
            dao.readError = sqlError(type)
            val db = db()
            db.dao().insertBatch(batch("k", "A"))
            assertEquals(i + 1, files.destroyed)
            assertEquals(1, db.dao().batches().size)
            assertTrue(files.pendingWipes.isEmpty())
            dao.batches.clear()
        }
    }

    @Test
    fun `het cho, loi doc dia, loi SQLite khac thi giu tep`() = runTest {
        seed("A")
        listOf(SQLiteFullException::class.java, SQLiteDiskIOException::class.java, SQLiteException::class.java).forEach { type ->
            dao.readError = sqlError(type)
            val e = runCatching { db().dao() }.exceptionOrNull()
            assertTrue("$type: $e", type.isInstance(e))
        }
        assertEquals(0, files.destroyed)
        dao.readError = null
        assertEquals(1, db().dao().batches().size)
    }

    @Test
    fun `ghi da don khong duoc thi chua cho dung, dang xuat khong sap`() = runTest {
        seed("A", "B")
        files.saveError = IOException("prefs")
        val db = db()
        db.wipe("B")
        assertEquals(0, files.destroyed)
        repeat(2) { assertTrue(runCatching { db.dao() }.exceptionOrNull() is IOException) }
        files.saveError = null
        assertEquals(listOf("A"), db.dao().batches().map { it.ownerUserId })
        assertTrue(files.pendingWipes.isEmpty())
    }

    @Test
    fun `cung nguoi dang nhap lai va co lo moi thi don bu khong xoa lo moi`() = runTest {
        seed("A", "B")
        files.openError = KeyStoreException("bận")
        db().wipe("B")
        files.openError = null
        val db = db()
        db.dao().insertBatch(batch("new", "B"))
        assertEquals(listOf("k-A", "new"), db.dao().batches().map { it.idempotencyKey })
        assertEquals(listOf("k-A", "new"), db().dao().batches().map { it.idempotencyKey })
    }

    @Test
    fun `hai luong mo cung luc chi mo va don mot lan`() = runTest {
        seed("A", "B")
        files.pendingWipes = setOf("B")
        val db = db()
        List(2) { async { db.dao() } }.awaitAll()
        assertEquals(1, dao.deletes)
        assertEquals(1, files.opened)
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
    var readError: Exception? = null
    var deletes = 0

    override fun observeBatches(): Flow<List<OutboxBatchEntity>> = flow { emit(batches.toList()) }
    override suspend fun batches() = batches.toList()
    override suspend fun insertBatch(batch: OutboxBatchEntity) { batches += batch }
    override suspend fun deleteBatchesOf(userId: String) {
        deletes++
        deleteError?.let { throw it }
        batches.removeAll { it.ownerUserId == userId || it.ownerUserId == "" }
    }

    override suspend fun batchCount(): Int {
        readError?.let { throw it }
        return batches.size
    }

    override suspend fun putRoster(roster: RosterEntity) { rosters += roster }
    override suspend fun deleteRostersOf(userId: String) { rosters.removeAll { it.ownerUserId == userId || it.ownerUserId == "" } }
    val attempts = mutableListOf<PaymentAttemptEntity>()
    override suspend fun deletePaymentAttemptsOf(userId: String) { attempts.removeAll { it.ownerUserId == userId } }
    override suspend fun paymentAttemptCount() = attempts.size
    val cache = mutableListOf<JsonCacheEntity>()
    override suspend fun putCache(entry: JsonCacheEntity) { cache += entry }
    override suspend fun deleteCacheOf(userId: String) { cache.removeAll { it.ownerUserId == userId } }
    override suspend fun cached(kind: String, userId: String, tenantId: String) = error("không dùng")
    override suspend fun deleteCacheOutside(userId: String, tenantIds: Set<String>) = error("không dùng")
    override suspend fun deleteForeignCache(userId: String) = error("không dùng")
    override suspend fun paymentAttempts(userId: String, tenantId: String, studentId: String) = error("không dùng")
    override suspend fun insertPaymentAttempt(attempt: PaymentAttemptEntity) = error("không dùng")
    override suspend fun deletePaymentAttempt(key: String) = error("không dùng")
    override suspend fun paymentAttemptCountOf(userId: String) = error("không dùng")
    override suspend fun deleteBatch(key: String) = error("không dùng")
    override suspend fun addAttempt(key: String) = error("không dùng")
    override suspend fun markFailed(key: String, code: String) = error("không dùng")
    override suspend fun retryFailed(sessionId: String) = error("không dùng")
    override suspend fun roster(sessionId: String, userId: String, tenantId: String) = error("không dùng")
    override suspend fun deleteRoster(sessionId: String) = error("không dùng")
    override suspend fun deleteRosterBefore(before: Long) = error("không dùng")
    override suspend fun deleteForeignRosters(userId: String, tenantId: String) = error("không dùng")
    override suspend fun deleteRostersOfOthers(userId: String) = error("không dùng")
    override suspend fun deleteRostersOutside(userId: String, tenantIds: Set<String>) = error("không dùng")
}
