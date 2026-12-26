package vn.dayhoc.app.core.localdb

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

/** Tệp CSDL, khóa và prefs của máy; test thay bằng bản giả. */
interface LocalDbFiles {
    /** Người có dữ liệu phải dọn mà chưa dọn xong; lưu bền. */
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

    fun exists() = db != null || files.exists()

    suspend fun dao(): LocalDao = lock.withLock { withContext(Dispatchers.IO) { ready() } }

    /** Lỗi mở tạm thời (Keystore bận, hết chỗ) thì thử lại, không ném ra màn đang theo dõi. */
    fun <T> observe(query: (LocalDao) -> Flow<T>): Flow<T> = flow { emitAll(query(dao())) }.retryWhen { e, _ ->
        delay(RETRY_MS)
        e is Exception
    }

    /** Dọn bù phần chưa xong trước khi cho dùng; dọn không được thì ném lỗi, lần gọi sau thử lại. */
    private suspend fun ready(): LocalDao {
        val dao = (db ?: files.open().also { db = it }).dao
        val left = files.pendingWipes
        if (left.isNotEmpty()) {
            left.forEach {
                dao.deleteBatchesOf(it)
                dao.deleteRostersOf(it)
            }
            files.pendingWipes = emptySet()
        }
        return dao
    }

    /**
     * Xóa dữ liệu của [userId] ở mọi tenant. Máy còn điểm danh của người khác thì giữ CSDL và khóa cho họ, không thì xóa cả hai.
     * Dọn lỗi thì cũng giữ, không ném: [ready] dọn bù ở lần mở sau. Ghi tên trước khi dọn nên app bị tắt giữa chừng cũng không sót.
     */
    suspend fun wipe(userId: String?): Unit = lock.withLock {
        withContext(Dispatchers.IO) {
            files.pendingWipes += userId.orEmpty()
            val othersLeft = exists() && try {
                ready().batchCount() > 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext
            }
            if (othersLeft) return@withContext
            db?.close?.invoke()
            db = null
            files.destroy()
            files.pendingWipes = emptySet()
        }
    }

    private companion object {
        const val RETRY_MS = 5_000L
    }
}
