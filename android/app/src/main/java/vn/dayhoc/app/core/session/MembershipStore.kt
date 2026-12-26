package vn.dayhoc.app.core.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import vn.dayhoc.app.core.localdb.JsonCache
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

/**
 * Vai trò của người dùng và vai trò đang mở (Technical Spec 3.7, US-0.10, US-0.11).
 * Đổi vai trò không đổi JWT: chỉ đổi [state], lưu id trên máy và báo `PUT /me/active-membership`.
 */
class MembershipStore(
    private val api: SessionApi,
    private val prefs: DataStore<Preferences>,
    /** Chạy lời báo vai trò lên server, không chặn người dùng. */
    private val appScope: CoroutineScope,
    /** Bản lưu vai trò để mở app khi mất mạng. */
    private val cache: JsonCache? = null,
    /** `false` = phiên vừa bị từ chối: không vào bằng bản lưu. */
    private val signedIn: () -> Boolean = { true },
    /** Server trả 401 mà làm mới phiên không cứu được. */
    private val onUnauthorized: () -> Unit = {},
) {
    /**
     * [loaded] = đã có vai trò trong tiến trình này; phân biệt với người chưa có vai trò nào.
     * [stale] = đang dùng bản lưu, chưa tải lại được ([keepFresh]).
     */
    data class State(
        val items: List<MembershipDto> = emptyList(),
        val active: MembershipDto? = null,
        val loaded: Boolean = false,
        val stale: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Vai trò đang mở vừa bị gỡ trên server: gốc điều hướng rời không gian đó, báo một lần rồi đặt lại `null`. */
    val removed = MutableStateFlow<MembershipDto?>(null)

    /** Phát khi bản mới từ server vừa thay bản lưu: dữ liệu đang hiện nên tải lại. */
    val refreshed: Flow<Unit> = state.filter { it.loaded }.map { it.stale }.distinctUntilChanged().drop(1).filter { !it }.map { }

    /** Thứ tự các lần tải: kết quả về muộn không ghi đè lần tải sau hay phiên mới. */
    private val turns = AtomicInteger(0)
    private var publishedTurn = 0

    /**
     * `Idempotency-Key` của lần thêm Giáo viên đang dở: giữ qua các lần thử lại sau lỗi mạng
     * để `POST /workspaces` không tạo hai tenant.
     */
    private var workspaceKey: String? = null

    /** Như [workspaceKey] cho `POST /me/roles`, theo vai trò. */
    private val roleKeys = mutableMapOf<String, String>()

    /** Tải vai trò từ server, thay bản đang dùng và bản lưu. */
    suspend fun load(): State {
        val turn = turns.incrementAndGet()
        val user = cache?.userId()
        val res = try {
            apiCall { api.memberships() }
        } catch (e: ApiError) {
            if (e is ApiError.Http && e.httpStatus == 401 && e.code != ApiError.TOKEN_EXPIRED) onUnauthorized()
            throw e
        }
        val saved = savedId()
        val next = stateOf(res, _state.value.active?.id ?: saved)
        // Đang đổi màn vì bản mới thì vẫn ghi xong bản lưu.
        withContext(NonCancellable) {
            if (!publish(turn, res, saved)) return@withContext
            if (user != null) {
                cache?.cache(CACHE_KIND, user, "", Json.encodeToString(MembershipsResponse.serializer(), res))
                cache?.keepTenants(user, res.items.mapNotNull { it.tenantId }.toSet())
            }
        }
        return next
    }

    /**
     * Vào app (D1): bản mới, hoặc bản lưu khi mất mạng, server lỗi hay quá [ApiError.CACHE_WAIT_MS]. Lần tải chậm vẫn chạy tiếp và tự thay bản lưu.
     */
    suspend fun open(): State {
        val fresh = appScope.async {
            try {
                Result.success(load())
            } catch (e: ApiError) {
                Result.failure(e)
            }
        }
        val saved = readCache() ?: return fresh.await().getOrThrow()
        val result = withTimeoutOrNull(ApiError.CACHE_WAIT_MS) { fresh.await() }
        val error = result?.exceptionOrNull()
        if (result != null && error == null) return result.getOrThrow()
        if (error is ApiError && !error.allowsCache) throw error
        if (!signedIn()) throw error ?: ApiError.Timeout
        return _state.updateAndGet { if (it.loaded && !it.stale) it else saved }
    }

    /** Còn dùng bản lưu thì tải lại: ngay khi được gọi, khi mạng đổi, và đều đặn vì server có thể vừa hết lỗi. */
    suspend fun keepFresh(online: Flow<Boolean>) = state.map { it.stale }.distinctUntilChanged().collectLatest { stale ->
        if (!stale) return@collectLatest
        online.collectLatest {
            while (true) {
                try {
                    load()
                } catch (e: ApiError) {
                    // Vẫn dùng bản lưu.
                }
                delay(RETRY_MS)
            }
        }
    }

    /** Vai trò mở lại: vai trò đang mở hoặc lần chọn trên máy này, rồi lần dùng gần nhất trên server, rồi vai trò duy nhất. */
    private fun stateOf(res: MembershipsResponse, preferred: String?): State {
        fun byId(id: String?) = res.items.firstOrNull { it.id == id }
        return State(res.items, byId(preferred) ?: byId(res.lastMembershipId) ?: res.items.singleOrNull(), loaded = true)
    }

    private fun publish(turn: Int, res: MembershipsResponse, saved: String?): Boolean = synchronized(turns) {
        if (turn <= publishedTurn) return false
        publishedTurn = turn
        val before = _state.getAndUpdate { stateOf(res, it.active?.id ?: saved) }
        serverId = res.lastMembershipId
        before.active?.let { old -> if (res.items.none { it.id == old.id }) removed.value = old }
        true
    }

    private suspend fun savedId(): String? = orNull { prefs.data.first()[ACTIVE_ID] }

    private suspend fun readCache(): State? {
        val user = cache?.userId() ?: return null
        val json = cache.cached(CACHE_KIND, user)?.json ?: return null
        val res = orNull { JSON.decodeFromString(MembershipsResponse.serializer(), json) } ?: return null
        return stateOf(res, _state.value.active?.id ?: savedId()).copy(stale = true)
    }

    /** Vai trò server đang giữ, theo lần tải hoặc lần báo gần nhất; `null` = chưa biết hoặc lần báo gần nhất hỏng. */
    @Volatile private var serverId: String? = null
    private val reporting = Mutex()

    /**
     * `GET /notifications` lọc theo vai trò server giữ: chờ lần báo đang chạy, lần đó hỏng thì báo lại.
     * [again]: báo lại dù đã báo, vì máy khác có thể vừa đổi. Chưa rõ server nhận chưa thì ném lỗi, kẻo tải tin của vai trò kia.
     */
    suspend fun awaitReported(again: Boolean = false) = try {
        report(again)
    } catch (e: ApiError) {
        if (e.retryable) throw e else Unit
    }

    private suspend fun report(again: Boolean = false) = reporting.withLock {
        val id = _state.value.active?.id ?: return@withLock
        if (!again && serverId == id) return@withLock
        serverId = null
        apiCall { api.setActive(ActiveMembershipRequest(id)) }
        serverId = id
    }

    suspend fun select(membership: MembershipDto) {
        _state.update { it.copy(active = membership) }
        orNull { prefs.edit { it[ACTIVE_ID] = membership.id } }
        // Lỗi bỏ qua: máy này vẫn dùng vai trò vừa chọn, [awaitReported] báo lại.
        appScope.launch { orNull { report(again = true) } }
    }

    /** Thêm vai trò rồi mở nó. Giáo viên = `POST /workspaces`; Phụ huynh, Học sinh = `POST /me/roles`. */
    suspend fun addRole(role: String): MembershipDto {
        var posted = false
        try {
            if (role == Roles.TEACHER) {
                val key = workspaceKey ?: UUID.randomUUID().toString().also { workspaceKey = it }
                apiCall { api.createWorkspace(key) }
            } else {
                val key = roleKeys.getOrPut(role) { UUID.randomUUID().toString() }
                apiCall { api.addRole(key, AddRoleRequest(role)) }
            }
            posted = true
            // Chưa thấy vai trò mới thì coi như chưa xong và giữ khóa: bấm lại được server phát lại kết quả cũ.
            val created = load().items.firstOrNull { it.role == role } ?: throw ApiError.InvalidResponse
            select(created)
            workspaceKey = null
            roleKeys.remove(role)
            return created
        } catch (e: ApiError) {
            // 409: vai trò có thể đã được tạo ở lần trước (mất phản hồi). Tải lại, có thì mở luôn.
            if (!posted && e is ApiError.Http && e.httpStatus == 409) {
                val existing = try {
                    load().items.firstOrNull { it.role == role }
                } catch (reload: ApiError) {
                    null
                }
                if (existing != null) {
                    workspaceKey = null
                    roleKeys.remove(role)
                    select(existing)
                    return existing
                }
            }
            // Server từ chối hẳn (409, 422…): lần sau là lệnh mới.
            if (!posted && !e.retryable) {
                workspaceKey = null
                roleKeys.remove(role)
            }
            throw e
        }
    }

    /** Người dùng đổi ý (chọn vai trò khác): lần thêm Giáo viên sau là lệnh mới. */
    fun resetPendingAdd() {
        workspaceKey = null
        roleKeys.clear()
    }

    /** Đăng xuất hoặc hết phiên: quên vai trò của phiên này. */
    suspend fun clear() {
        workspaceKey = null
        roleKeys.clear()
        synchronized(turns) {
            publishedTurn = turns.get()
            _state.value = State()
            serverId = null
        }
        removed.value = null
        orNull { prefs.edit { it.remove(ACTIVE_ID) } }
    }

    private inline fun <T> orNull(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private companion object {
        val ACTIVE_ID = stringPreferencesKey("active_membership_id")
        const val CACHE_KIND = "memberships"
        const val RETRY_MS = 30_000L
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
