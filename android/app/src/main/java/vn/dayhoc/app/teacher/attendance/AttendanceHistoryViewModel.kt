package vn.dayhoc.app.teacher.attendance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.format.toInstantOrNull

/** Một lần sửa của một em. Trạng thái để nguyên chữ server: giá trị lạ vẫn hiện được. [by] `null` = không rõ người sửa. */
data class HistoryEdit(val id: String, val studentName: String, val from: String, val to: String, val noteBefore: String?, val noteAfter: String?, val by: String?, val at: Instant?) {
    val statusChanged get() = from != to
    val noteChanged get() = noteBefore != noteAfter
}

/** `null` = không phải lần sửa: lần điểm danh đầu, hoặc không đổi gì. */
fun historyEdit(d: AttendanceHistoryItemDto): HistoryEdit? {
    val before = d.before ?: return null
    return HistoryEdit(
        d.id, d.studentName, before.status, d.after.status, cleanNote(before.note.orEmpty()), cleanNote(d.after.note.orEmpty()),
        d.changedByName?.takeIf { it.isNotBlank() }, toInstantOrNull(d.changedAt),
    ).takeIf { it.statusChanged || it.noteChanged }
}

data class AttendanceHistoryUiState(
    /** `null` = đang tải lần đầu, trừ khi [error]. */
    val edits: List<HistoryEdit>? = null,
    val nextCursor: String? = null,
    val loadingMore: Boolean = false,
    /** Lỗi tải: trang đầu ([edits] `null`) hoặc trang sau. */
    val error: ApiError? = null,
)

/** [T05d] Lịch sử sửa điểm danh của một buổi. */
class AttendanceHistoryViewModel(private val api: AttendanceApi, private val sessionId: String) : ViewModel() {
    private val _state = MutableStateFlow(AttendanceHistoryUiState())
    val state: StateFlow<AttendanceHistoryUiState> = _state.asStateFlow()

    init {
        load()
    }

    /** Trang đầu, trang sau, và thử lại của cả hai. */
    fun load() {
        val s = _state.value
        if (s.loadingMore || s.edits != null && s.nextCursor == null) return
        _state.update { it.copy(loadingMore = true, error = null) }
        viewModelScope.launch {
            try {
                var cursor = s.nextCursor
                val found = mutableListOf<HistoryEdit>()
                // Trang toàn lần điểm danh đầu thì tải tiếp, không để người dùng bấm "Xem thêm" mà không thấy gì.
                do {
                    val asked = cursor
                    val page = apiCall { api.history(sessionId, asked) }
                    found += page.items.mapNotNull(::historyEdit)
                    cursor = page.nextCursor?.takeIf { it != asked }
                } while (found.isEmpty() && cursor != null)
                _state.update { it.copy(edits = (it.edits.orEmpty() + found).distinctBy(HistoryEdit::id), nextCursor = cursor, loadingMore = false) }
            } catch (e: ApiError) {
                _state.update { it.copy(loadingMore = false, error = e) }
            }
        }
    }
}
