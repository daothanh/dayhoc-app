package vn.dayhoc.app.parent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.ConnectivityMonitor
import vn.dayhoc.app.core.network.apiCall

enum class AbsencePhase { Loading, Failed, Form, Done }

data class AbsenceUiState(
    val phase: AbsencePhase = AbsencePhase.Loading,
    val options: List<AbsenceOption> = emptyList(),
    val selectedId: String? = null,
    val reason: AbsenceReason? = null,
    val note: String = "",
    val sending: Boolean = false,
    /** Lỗi gửi gần nhất; màn báo một lần rồi gọi [AbsenceViewModel.errorShown]. */
    val error: AbsenceError? = null,
    val offline: Boolean = false,
    /** Báo vắng vừa ghi nhận (P04a). */
    val done: AbsenceDto? = null,
    /** 403 `CONSENT_REQUIRED`: đóng màn, tab Con tải lại và mở P01a. */
    val consentRequired: Boolean = false,
    /** classId → buổi vắng có phép có tính học phí không; lớp thiếu trường (backend cũ) không có ở đây. */
    val chargeExcused: Map<String, Boolean> = emptyMap(),
) {
    val selected: AbsenceOption? get() = options.firstOrNull { it.sessionId == selectedId }
    val feeNotice: Int get() = absenceFeeNotice(selected?.let { chargeExcused[it.classId] })
    val canSubmit: Boolean get() = !offline && !sending && canSubmit(selected, reason, note)

    /** Đã chọn lý do hoặc gõ ghi chú: đóng màn phải hỏi (Figma C13). Buổi chọn sẵn không tính. */
    val hasInput: Boolean get() = phase == AbsencePhase.Form && (reason != null || note.isNotEmpty())
}

/**
 * [P04] Báo vắng: buổi tuần này và tuần sau (hai lần gọi `attendance?week=`), bỏ buổi đã báo (`absence-requests`).
 * Chỉ gửi khi có mạng. `Idempotency-Key` giữ khi thử lại sau lỗi có thể đã tới server (mạng, 5xx, đang xử lý), đổi sau lỗi khác.
 */
class AbsenceViewModel(
    private val api: ParentApi,
    private val studentId: String,
    private val preferredSessionId: String?,
    connectivity: ConnectivityMonitor,
    private val now: () -> Instant = Instant::now,
    /** shortcut: múi giờ máy vì vai trò phụ huynh không gắn tenant (membership.timezone = null); cần múi giờ theo lớp từ API nếu con học lớp ở múi giờ khác. */
    val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {
    private val _state = MutableStateFlow(AbsenceUiState(offline = !connectivity.online.value))
    val state: StateFlow<AbsenceUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var key: String? = null

    /** Body của lần gửi gần nhất: chỉ dùng lại [key] khi body y hệt (đổi lý do/ghi chú mà giữ khóa thì server trả bản cũ hoặc 422). */
    private var lastBody: AbsenceRequestBody? = null

    init {
        viewModelScope.launch { connectivity.online.collect { on -> _state.update { it.copy(offline = !on) } } }
        load()
    }

    fun load(keepSelection: Boolean = false) {
        if (job?.isActive == true) return
        if (!keepSelection) _state.update { it.copy(phase = AbsencePhase.Loading) }
        job = viewModelScope.launch {
            try {
                // Chỉ để hiện dòng học phí theo lớp, chạy song song; lỗi thì giữ bản trước (lần đầu: câu chung).
                val students = async {
                    try {
                        apiCall { api.students() }.items.firstOrNull { it.id == studentId }?.classes.orEmpty()
                            .mapNotNull { c -> c.chargeExcused?.let { c.id to it } }.toMap()
                    } catch (e: ApiError) {
                        null
                    }
                }
                val reported = apiCall { api.absences(studentId) }.items.map { it.sessionId }.toSet()
                val current = apiCall { api.attendance(studentId) }
                val next = apiCall { api.attendance(studentId, LocalDate.parse(current.weekStart).plusDays(7).toString()) }
                val options = absenceOptions(listOf(current, next), reported, now(), zone)
                val charge = students.await()
                _state.update {
                    val keep = it.selectedId.takeIf { keepSelection } ?: preferredSessionId
                    it.copy(phase = AbsencePhase.Form, options = options, chargeExcused = charge ?: it.chargeExcused, selectedId = nextBookable(options, keep)?.sessionId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isConsentRequired()) {
                    _state.update { it.copy(consentRequired = true) }
                } else if (!keepSelection) {
                    _state.update { it.copy(phase = AbsencePhase.Failed) }
                }
            }
        }
    }

    fun select(sessionId: String) {
        if (_state.value.options.any { it.sessionId == sessionId && !it.reported }) _state.update { it.copy(selectedId = sessionId) }
    }

    fun setReason(reason: AbsenceReason) = _state.update { it.copy(reason = reason) }

    fun setNote(note: String) = _state.update { it.copy(note = truncateNote(note)) }

    fun errorShown() = _state.update { it.copy(error = null) }

    /** "Gửi báo vắng" và "Thử lại" của snackbar lỗi. */
    fun submit() {
        val s = _state.value
        val option = s.selected ?: return
        val reason = s.reason ?: return
        if (!s.canSubmit) return
        val body = AbsenceRequestBody(option.sessionId, studentId, reason.wire, s.note.trim().ifEmpty { null })
        val k = key?.takeIf { body == lastBody } ?: UUID.randomUUID().toString()
        key = k
        lastBody = body
        _state.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            try {
                val created = apiCall { api.reportAbsence(k, body) }
                key = null
                _state.update { it.copy(sending = false, phase = AbsencePhase.Done, done = created) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (!e.retryable) key = null
                if (e.isConsentRequired()) {
                    _state.update { it.copy(sending = false, consentRequired = true) }
                    return@launch
                }
                val error = absenceError(e)
                _state.update { it.copy(sending = false, error = error) }
                if (error.needsRefresh()) load(keepSelection = true)
            }
        }
    }
}

internal fun Throwable.isConsentRequired() =
    this is ApiError.Http && httpStatus == 403 && code == ParentApi.CONSENT_REQUIRED
