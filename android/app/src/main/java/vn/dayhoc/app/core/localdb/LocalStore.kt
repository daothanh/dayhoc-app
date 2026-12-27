package vn.dayhoc.app.core.localdb

import android.content.Context
import android.util.Base64
import androidx.room.Room
import java.io.IOException
import java.security.InvalidKeyException
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import vn.dayhoc.app.teacher.attendance.DeviceIdProvider
import vn.dayhoc.app.teacher.attendance.OutboxBatch
import vn.dayhoc.app.teacher.attendance.OutboxMutation
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.attendance.OutboxState
import vn.dayhoc.app.teacher.attendance.OutboxStore
import vn.dayhoc.app.teacher.attendance.RosterCache

/**
 * CSDL cục bộ Room mã hóa toàn file bằng SQLCipher (Technical Spec 6.4 mục 7). Khóa 32 byte ngẫu nhiên sinh lần đầu,
 * bọc bằng Keystore rồi lưu trong SharedPreferences riêng; không mở được CSDL chưa mã hóa.
 * [wipe] xóa dữ liệu của người đăng xuất hoặc xóa tài khoản (mã thiết bị giữ theo lần cài đặt).
 * Chủ dữ liệu ([owner]) lưu bền để tác vụ nền (app chưa mở) biết lô nào được gửi.
 */
class LocalStore(
    context: Context,
    /** Test dùng khóa riêng để không đụng khóa của app trên máy. */
    keyAlias: String = KEY_ALIAS,
) : OutboxStore, RosterCache, DeviceIdProvider, PaymentAttemptStore, JsonCache {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher(keyAlias)
    private val json = Json { ignoreUnknownKeys = true }

    private val _owner = MutableStateFlow(readOwner())
    val owner: StateFlow<OutboxOwner?> = _owner.asStateFlow()

    private val files = object : LocalDbFiles {
        override var pendingWipes: Set<String>
            get() = prefs.getStringSet(PENDING_WIPES, null).orEmpty().toSet()
            set(value) {
                val old = pendingWipes
                if (prefs.edit().putStringSet(PENDING_WIPES, value).commit()) return
                // commit() hỏng vẫn đổi bản trong bộ nhớ: trả lại tên cũ để không coi là đã dọn.
                prefs.edit().putStringSet(PENDING_WIPES, old + value).apply()
                throw IOException("Không ghi được danh sách cần dọn")
            }

        override fun exists() = app.getDatabasePath(DB_NAME).exists()

        override fun open(): OpenDb {
            System.loadLibrary("sqlcipher")
            val db = Room.databaseBuilder(app, LocalDatabase::class.java, DB_NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .openHelperFactory(SupportOpenHelperFactory(passphrase()))
                .build()
            return OpenDb(db.dao(), db::close)
        }

        override fun destroy() {
            app.deleteDatabase(DB_NAME)
            prefs.edit().remove(KEY_BLOB).commit()
            try {
                cipher.deleteKey()
            } catch (e: Exception) {
                // Keystore lỗi: khóa bọc không dùng lại được (blob đã xóa), khóa mới sẽ sinh ở lần mở sau.
            }
        }
    }
    private val db = LocalDb(files)

    private suspend fun dao(): LocalDao = db.dao()

    /**
     * Chỉ bỏ dữ liệu khi chắc chắn không giải mã được (khóa Keystore mất hoặc không hợp lệ: [AEADBadTagException],
     * [InvalidKeyException]); lỗi Keystore khác ném ra để lần mở sau thử lại, không xóa nhầm.
     */
    private fun passphrase(): ByteArray {
        val blob = prefs.getString(KEY_BLOB, null)
        if (blob != null) {
            try {
                return cipher.decrypt(Base64.decode(blob, Base64.NO_WRAP))
            } catch (e: AEADBadTagException) {
                // khóa bọc đã đổi/mất
            } catch (e: InvalidKeyException) {
                // khóa bị vô hiệu hóa
            } catch (e: IllegalArgumentException) {
                // blob hỏng (Base64)
            }
        }
        // Khóa mới: CSDL cũ (nếu có) không còn giải mã được, xóa trước khi ghi khóa mới.
        app.deleteDatabase(DB_NAME)
        val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
        check(prefs.edit().putString(KEY_BLOB, Base64.encodeToString(cipher.encrypt(fresh), Base64.NO_WRAP)).commit()) { "Không ghi được khóa CSDL" }
        return fresh
    }

    /**
     * Chưa có chủ (chưa đăng nhập, hết phiên, vừa đăng xuất) thì phát danh sách rỗng và KHÔNG mở CSDL: không tạo CSDL
     * và khóa mới sau [wipe]. Có chủ (kể cả đăng nhập lại) thì theo dõi CSDL từ đầu.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    override val batches: Flow<List<OutboxBatch>> = _owner.flatMapLatest { owner ->
        if (owner == null) flowOf(emptyList())
        else db.observe { dao -> dao.observeBatches().map { list -> list.map { it.toDomain() } } }.flowOn(Dispatchers.IO)
    }

    override suspend fun enqueue(batch: OutboxBatch) = dao().insertBatch(batch.toEntity())
    override suspend fun all(): List<OutboxBatch> = dao().batches().map { it.toDomain() }
    override suspend fun remove(idempotencyKey: String) = dao().deleteBatch(idempotencyKey)
    override suspend fun addAttempt(idempotencyKey: String) = dao().addAttempt(idempotencyKey)
    override suspend fun markFailed(idempotencyKey: String, code: String) = dao().markFailed(idempotencyKey, code)
    override suspend fun retryFailed(sessionId: String) = dao().retryFailed(sessionId)

    override suspend fun get(sessionId: String, owner: OutboxOwner): String? = dao().roster(sessionId, owner.userId, owner.tenantId)

    override suspend fun put(sessionId: String, owner: OutboxOwner, json: String) {
        val now = System.currentTimeMillis()
        db.use { dao ->
            // Tải trước chạy nền: đã đăng xuất hoặc đổi tenant thì bỏ.
            if (_owner.value != owner) return@use
            dao.putRoster(RosterEntity(sessionId, owner.userId, owner.tenantId, json, now))
            dao.deleteRosterBefore(now - ROSTER_TTL_MS)
        }
    }

    override suspend fun cached(kind: String, userId: String, tenantId: String): CachedJson? = orNull {
        if (!db.exists()) null else dao().cached(kind, userId, tenantId)?.let { CachedJson(it.json, it.cachedAt) }
    }

    override suspend fun cache(kind: String, userId: String, tenantId: String, json: String) {
        orNull {
            db.use { dao ->
                if (userId() != userId) return@use
                dao.deleteForeignCache(userId)
                dao.deleteRostersOfOthers(userId)
                dao.putCache(JsonCacheEntity(kind, userId, tenantId, json, System.currentTimeMillis()))
            }
        }
    }

    override suspend fun keepTenants(userId: String, tenantIds: Set<String>) {
        orNull {
            db.use { dao ->
                if (userId() != userId) return@use
                dao.deleteCacheOutside(userId, tenantIds)
                dao.deleteRostersOutside(userId, tenantIds)
            }
        }
    }

    private inline fun <T> orNull(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override suspend fun removeRoster(sessionId: String) = dao().deleteRoster(sessionId)

    override suspend fun paymentAttempts(owner: OutboxOwner, studentId: String): List<PaymentAttempt> =
        dao().paymentAttempts(owner.userId, owner.tenantId, studentId).map { PaymentAttempt(it.invoiceId, it.studentId, it.invoiceCode, it.idempotencyKey, it.bodyJson, it.createdAt) }

    override suspend fun addPaymentAttempt(owner: OutboxOwner, attempt: PaymentAttempt) = with(attempt) {
        dao().insertPaymentAttempt(PaymentAttemptEntity(owner.userId, owner.tenantId, invoiceId, studentId, invoiceCode, idempotencyKey, bodyJson, createdAt))
    }

    override suspend fun removePaymentAttempt(idempotencyKey: String) = dao().deletePaymentAttempt(idempotencyKey)

    override suspend fun get(): String = prefs.getString(DEVICE_ID, null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString(DEVICE_ID, it).commit() }

    /** Mã người dùng từ phản hồi đăng nhập, lưu bền để gắn chủ cả khi mở app ngoại tuyến. */
    fun rememberUser(userId: String) {
        prefs.edit().putString(USER_ID, userId).commit()
    }

    override fun userId(): String? = prefs.getString(USER_ID, null)

    /**
     * Gắn chủ (người dùng + tenant đang mở; gắn lại khi đổi tenant). Lần ghi thu chưa rõ của chủ cũ giữ nguyên, lô của chủ cũ giữ nguyên trong outbox, không gửi,
     * chờ chủ đó đăng nhập lại; chỉ bản chụp danh sách (có tên học sinh) của chủ khác bị xóa.
     */
    suspend fun adopt(owner: OutboxOwner) {
        prefs.edit().putString(OWNER, json.encodeToString(OutboxOwner.serializer(), owner)).commit()
        _owner.value = owner
        try {
            dao().deleteForeignRosters(owner.userId, owner.tenantId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // CSDL chưa mở được: bản chụp của chủ khác vẫn mã hóa và không đọc được theo chủ này, lần gắn sau dọn lại.
        }
    }

    /** Hết phiên: bỏ gắn chủ (SyncEngine không gửi gì khi chưa có chủ), giữ nguyên lô để gửi sau khi đăng nhập lại. */
    fun unbindOwner() {
        prefs.edit().remove(OWNER).remove(USER_ID).commit()
        _owner.value = null
    }

    /** Lô chưa đồng bộ (chờ hoặc lỗi) của [userId] ở mọi tenant. Chưa có CSDL thì không tạo. */
    suspend fun batchesOf(userId: String): List<OutboxBatch> =
        if (db.exists()) all().filter { it.owner.userId == userId } else emptyList()

    /** Số lần ghi thu chưa rõ kết quả của [userId] ở mọi tenant. Chưa có CSDL thì không tạo. */
    suspend fun paymentAttemptCountOf(userId: String): Int = if (db.exists()) dao().paymentAttemptCountOf(userId) else 0

    /** Gọi ngay khi chắc chắn phải [wipe], trước mọi việc phải chờ: app bị tắt lúc đó thì lần mở CSDL sau dọn bù. */
    suspend fun markWipe(userId: String?) = db.markWipe(userId)

    /**
     * Đăng xuất hoặc xóa tài khoản: xóa dữ liệu của [userId], xem [LocalDb.wipe]. Gọi sau khi đã hủy việc đồng bộ nền.
     * Hết phiên thì không gọi (giữ lô).
     */
    suspend fun wipe(userId: String?) {
        // Bỏ chủ trước: luồng `batches` thôi theo dõi CSDL rồi mới đóng nó.
        _owner.value = null
        prefs.edit().remove(OWNER).remove(USER_ID).commit()
        db.wipe(userId)
    }

    private fun readOwner(): OutboxOwner? =
        prefs.getString(OWNER, null)?.let { runCatching { json.decodeFromString(OutboxOwner.serializer(), it) }.getOrNull() }

    private fun OutboxBatchEntity.toDomain(): OutboxBatch {
        val mutations = runCatching { json.decodeFromString(ListSerializer(OutboxMutation.serializer()), mutationsJson) }.getOrNull()
        // Dòng hỏng (không đọc được nội dung): đánh dấu lỗi riêng, không làm sập các lô khác.
        return OutboxBatch(
            idempotencyKey, sessionId, OutboxOwner(ownerUserId, tenantId), deviceId, deviceTime, mutations.orEmpty(),
            markSessionTaught, createdAt, attempts,
            state = if (mutations == null) OutboxState.Failed else OutboxState.fromWire(state),
            errorCode = if (mutations == null) "CORRUPT" else errorCode,
        )
    }

    private fun OutboxBatch.toEntity() = OutboxBatchEntity(
        idempotencyKey, sessionId, owner.userId, owner.tenantId, deviceId, deviceTime,
        json.encodeToString(ListSerializer(OutboxMutation.serializer()), mutations),
        markSessionTaught, createdAt, attempts, state.wire, errorCode,
    )

    private companion object {
        const val PREFS = "dayhoc_local_db"
        const val KEY_BLOB = "db_key"
        const val DEVICE_ID = "device_id"
        const val OWNER = "owner"
        const val USER_ID = "user_id"
        const val PENDING_WIPES = "pending_wipes"
        const val KEY_ALIAS = "dayhoc_local_db"
        const val DB_NAME = "dayhoc_local.db"
        const val ROSTER_TTL_MS = 14L * 24 * 60 * 60 * 1000
    }
}
