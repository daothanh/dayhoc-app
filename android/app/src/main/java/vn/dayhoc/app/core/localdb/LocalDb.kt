package vn.dayhoc.app.core.localdb

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException

/** Tệp CSDL, khóa và prefs của máy; test thay bằng bản giả. */
interface LocalDbFiles {
    /** Người có dữ liệu phải dọn mà chưa dọn xong; lưu bền. Ghi hỏng thì giữ cả tên cũ lẫn mới trong bộ nhớ rồi ném [IOException]. */
    var pendingWipes: Set<String>

    fun exists(): Boolean
    fun open(): OpenDb

    /** Xóa tệp CSDL và khóa. */
    fun destroy()
}

class OpenDb(val dao: LocalDao, val close: () -> Unit)

/** Giữ kết nối CSDL cục bộ và dọn dữ liệu theo người. */
class LocalDb(private val files: LocalDbFiles) {
    private val lock = Mutex()
    private var db: OpenDb? = null

    /** Đã [markWipe], [wipe] chưa xong: mở CSDL trong lúc đó vẫn dọn nhưng giữ dấu, vì còn có thể ghi muộn. */
    private val wiping = mutableSetOf<String>()

    fun exists() = db != null || files.exists()

    suspend fun dao(): LocalDao = use { it }

    /** Như [dao], nhưng [wipe] không chen được vào giữa [block]: ghi muộn không để lại dữ liệu của người vừa đăng xuất. */
    suspend fun <T> use(block: suspend (LocalDao) -> T): T = lock.withLock { withContext(Dispatchers.IO) { block(ready()) } }

    /** Lỗi mở tạm thời (Keystore bận, hết chỗ) thì thử lại, không ném ra màn đang theo dõi. */
    fun <T> observe(query: (LocalDao) -> Flow<T>): Flow<T> = flow { emitAll(query(dao())) }.retryWhen { e, _ ->
        delay(RETRY_MS)
        e is Exception
    }

    /**
     * Chỉ khi chắc chắn tệp hỏng (khóa vẫn tốt) mới xóa và tạo lại một lần, nếu không máy không bao giờ lưu được điểm danh nữa.
     * Lỗi khác (hết chỗ, đọc đĩa, Keystore) thì ném và giữ tệp, lần gọi sau thử lại.
     */
    private suspend fun ready(): LocalDao = try {
        prepare()
    } catch (e: SQLiteException) {
        if (e !is SQLiteNotADatabaseException && e !is SQLiteDatabaseCorruptException) throw e
        destroy()
        prepare()
    }

    /** Mở và dọn bù phần chưa xong trước khi cho dùng. */
    private suspend fun prepare(): LocalDao {
        val dao = (db ?: openChecked().also { db = it }).dao
        val left = files.pendingWipes
        if (left.isNotEmpty()) {
            left.forEach {
                dao.deleteBatchesOf(it)
                dao.deleteRostersOf(it)
                dao.deletePaymentAttemptsOf(it)
                dao.deleteCacheOf(it)
            }
            synchronized(wiping) { files.pendingWipes = files.pendingWipes - (left - wiping) }
        }
        return dao
    }

    /** Room mở tệp trễ: đọc thử để lỗi tệp lộ ra ngay ở đây. */
    private suspend fun openChecked(): OpenDb {
        val opened = files.open()
        try {
            opened.dao.batchCount()
        } catch (e: Exception) {
            opened.close()
            throw e
        }
        return opened
    }

    private fun destroy() {
        db?.close?.invoke()
        db = null
        files.destroy()
    }

    /**
     * Xóa dữ liệu của [userId] ở mọi tenant. Máy còn điểm danh hoặc lần ghi thu chưa rõ của người khác thì giữ CSDL và khóa cho họ, không thì xóa cả hai.
     * Dọn lỗi thì cũng giữ, không ném: [ready] dọn bù ở lần mở sau. Ghi tên trước khi dọn nên app bị tắt giữa chừng cũng không sót.
     */
    suspend fun wipe(userId: String?) {
        markWipe(userId)
        try {
            lock.withLock { wipeMarked(userId.orEmpty()) }
        } finally {
            synchronized(wiping) { wiping -= userId.orEmpty() }
        }
    }

    /** Ghi bền rằng dữ liệu của [userId] phải dọn, không chờ khóa nào: gọi trước mọi việc có thể phải chờ. Sau đó phải gọi [wipe]. */
    suspend fun markWipe(userId: String?) = withContext(Dispatchers.IO) {
        synchronized(wiping) {
            wiping += userId.orEmpty()
            savePending(files.pendingWipes + userId.orEmpty())
        }
    }

    private suspend fun wipeMarked(user: String) {
        withContext(Dispatchers.IO) {
            val othersLeft = exists() && try {
                ready().let { it.batchCount() > 0 || it.paymentAttemptCount() > 0 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext
            }
            if (!othersLeft) destroy()
            synchronized(wiping) { savePending(if (othersLeft) files.pendingWipes - user else emptySet()) }
        }
    }

    /** Ghi hỏng thì bỏ qua: [LocalDbFiles.pendingWipes] vẫn giữ tên trong bộ nhớ, [ready] sẽ dọn và ghi lại. */
    private fun savePending(users: Set<String>) = try {
        files.pendingWipes = users
    } catch (e: IOException) {
        // Như trên.
    }

    private companion object {
        const val RETRY_MS = 5_000L
    }
}
