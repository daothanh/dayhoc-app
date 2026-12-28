package vn.dayhoc.app.parent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

data class FamilyGradesUiState(
    /** Con của [classes]; màn chỉ hiện khi đúng con của mình. */
    val studentId: String? = null,
    /** `null` = chưa có gì để hiện. */
    val classes: List<FamilyGradeClassDto>? = null,
    /** Lúc tải [classes] từ máy chủ. */
    val loadedAt: Instant = Instant.EPOCH,
    val loading: Boolean = false,
    val failed: Boolean = false,
    /** Lần tải gần nhất không có mạng; [classes] là bản cũ. */
    val offline: Boolean = false,
    /** Có mạng nhưng máy chủ chưa trả lời được; [classes] là bản cũ. */
    val stale: Boolean = false,
    /** Máy chủ không cho xem con này nữa (404, 403). */
    val gone: Boolean = false,
)

/** Điểm của con đang xem, dùng chung cho khối Điểm ở tab Con (P02) và P20. Mất mạng thì xem bản tải lần trước (L11). */
class FamilyGradesViewModel(
    private val api: ParentApi,
    private val cache: FamilyCache? = null,
    private val onError: (ApiError) -> Unit = {},
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
    private val _state = MutableStateFlow(FamilyGradesUiState())
    val state: StateFlow<FamilyGradesUiState> = _state.asStateFlow()

    private var job: Job? = null

    /** Màn của [studentId] hiện lên, mạng vừa đổi. Đổi con thì bỏ ngay điểm của con cũ. */
    fun show(studentId: String) {
        if (_state.value.studentId != studentId) _state.value = FamilyGradesUiState(studentId)
        refresh()
    }

    /** Bỏ lượt đang bay: nó có thể cũ hơn, hoặc của con khác. */
    fun refresh() {
        val id = _state.value.studentId ?: return
        job?.cancel()
        _state.update { it.copy(loading = true, failed = false, gone = false) }
        job = viewModelScope.launch {
            val user = cache?.userId()
            val slow = launch {
                delay(ApiError.CACHE_WAIT_MS)
                val (classes, at) = saved(id) ?: return@launch
                _state.update { it.copy(classes = classes, loadedAt = at, stale = !it.offline) }
            }
            try {
                val data = apiCall { api.grades(id) }
                slow.cancel()
                ensureActive()
                _state.value = FamilyGradesUiState(id, data.classes, now())
                cache?.saveGrades(user, id, data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                slow.cancel()
                ensureActive()
                if (e is ApiError.Http && (e.httpStatus == 404 || e.httpStatus == 403)) {
                    cache?.forgetGrades(user, id)
                    ensureActive()
                    _state.value = FamilyGradesUiState(id, failed = true, gone = true)
                } else {
                    val old = if (e.allowsCache) saved(id) else shown()
                    val offline = e.isOffline()
                    _state.update {
                        if (old == null) it.copy(loading = false, failed = true, offline = offline)
                        else it.copy(classes = old.first, loadedAt = old.second, loading = false, offline = offline, stale = !offline)
                    }
                }
                onError(e)
            }
        }
    }

    private fun shown() = _state.value.let { s -> s.classes?.let { it to s.loadedAt } }

    /** Bản đang hiện, không thì bản trên máy. */
    private suspend fun saved(id: String): Pair<List<FamilyGradeClassDto>, Instant>? =
        shown() ?: cache?.grades(id)?.let { it.data.classes to Instant.ofEpochMilli(it.at) }
}
