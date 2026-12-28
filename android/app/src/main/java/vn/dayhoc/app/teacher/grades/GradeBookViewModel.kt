package vn.dayhoc.app.teacher.grades

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import vn.dayhoc.app.R
import vn.dayhoc.app.core.localdb.JsonCache
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.onboarding.Snack

data class GradeBookUiState(
    /** `null` = chưa có gì để hiện. */
    val items: List<GradeItemDto>? = null,
    /** Lúc tải [items] từ máy chủ. */
    val loadedAt: Instant = Instant.EPOCH,
    val loading: Boolean = true,
    val failed: Boolean = false,
    /** Lần tải gần nhất không có mạng; [items] là bản cũ. */
    val offline: Boolean = false,
    /** Có mạng nhưng máy chủ chưa trả lời được; [items] là bản cũ. */
    val stale: Boolean = false,
    val snack: Snack? = null,
)

/** [T20] Đầu điểm của một lớp. Mất mạng thì xem bản tải lần trước (L11). */
class GradeBookViewModel(
    private val api: GradesApi,
    private val classId: String,
    private val cache: JsonCache,
    private val owner: suspend () -> OutboxOwner?,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
    private val _state = MutableStateFlow(GradeBookUiState())
    val state: StateFlow<GradeBookUiState> = _state.asStateFlow()

    private var job: Job? = null

    /** Mở tab, quay lại từ form, kéo làm mới, mạng vừa đổi. Bỏ lượt đang bay: nó có thể cũ hơn đầu điểm vừa lưu. */
    fun refresh() {
        job?.cancel()
        _state.update { it.copy(loading = true, failed = false) }
        job = viewModelScope.launch {
            val me = owner()
            val slow = launch {
                delay(ApiError.CACHE_WAIT_MS)
                val old = saved(me) ?: return@launch
                _state.update { it.copy(items = old.first, loadedAt = old.second, stale = !it.offline) }
            }
            try {
                val list = apiCall { api.list(classId) }
                slow.cancel()
                _state.update { GradeBookUiState(list.items, now(), loading = false, snack = it.snack) }
                if (me != null) cache.cache(kind, me.userId, me.tenantId, JSON.encodeToString(GradeItemListDto.serializer(), list))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                slow.cancel()
                val offline = e == ApiError.Network
                val old = if (e is ApiError && e.allowsCache) saved(me) else null
                _state.update {
                    when {
                        old != null -> it.copy(items = old.first, loadedAt = old.second, loading = false, offline = offline, stale = !offline)
                        it.items == null -> it.copy(loading = false, failed = true, offline = offline)
                        else -> it.copy(loading = false, snack = Snack(R.string.today_refresh_failed))
                    }
                }
            }
        }
    }

    /** Bản đang hiện, không thì bản trên máy. */
    private suspend fun saved(me: OutboxOwner?): Pair<List<GradeItemDto>, Instant>? {
        _state.value.let { s -> s.items?.let { return it to s.loadedAt } }
        val entry = me?.let { cache.cached(kind, it.userId, it.tenantId) } ?: return null
        return try {
            JSON.decodeFromString(GradeItemListDto.serializer(), entry.json).items to Instant.ofEpochMilli(entry.cachedAt)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Form vừa đóng; danh sách tự tải lại khi màn hiện lên. */
    fun formClosed(done: GradeFormDone) = _state.update {
        it.copy(snack = Snack(if (done == GradeFormDone.Saved) R.string.grade_form_saved else R.string.grade_form_deleted))
    }

    fun snackShown() = _state.update { it.copy(snack = null) }

    private val kind = "grade_items/$classId"

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
