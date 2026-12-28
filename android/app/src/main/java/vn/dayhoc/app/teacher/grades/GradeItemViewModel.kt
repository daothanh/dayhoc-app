package vn.dayhoc.app.teacher.grades

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import retrofit2.Response
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.sendOnce

enum class GradeFormDone { Saved, Deleted }

enum class GradeSending { Save, Delete }

/** Vì sao lần lưu gần nhất chưa xong; lần xóa không có [Partly], [ScaleKept]. */
enum class GradeProblem {
    /** Chắc chắn chưa tới máy chủ. */
    Network,

    /** Máy chủ từ chối, thử lại sau. */
    Later,

    /** Lần trước đã lưu, phần sửa thêm bị từ chối. */
    Partly,

    /** 409: vừa có điểm nên thang giữ nguyên. */
    ScaleKept,
    ReadOnly,
    Archived,
}

data class GradeItemUiState(
    val fields: GradeFields,
    /** Bản trên máy chủ; `null` = chưa tạo. */
    val base: GradeItemDto? = null,
    private val initial: GradeFields = fields,
    /** Đã bấm lưu một lần: từ đó hiện lỗi dưới ô. */
    val showErrors: Boolean = false,
    val sending: GradeSending? = null,
    val problem: GradeProblem? = null,
    val deleteProblem: GradeProblem? = null,
    /** Có lần gửi mất phản hồi, chưa biết máy chủ đã làm chưa. */
    val saveUnsure: Boolean = false,
    val deleteUnsure: Boolean = false,
    val confirmDelete: Boolean = false,
    /** Đầu điểm đã bị xóa ở máy khác. */
    val gone: Boolean = false,
    val done: GradeFormDone? = null,
) {
    val errors get() = if (showErrors) gradeErrors(fields) else emptyMap()
    val dirty get() = if (base == null) fields != initial else gradeBody(base, fields)?.isEmpty() != true
    val unsure get() = saveUnsure || deleteUnsure
    val unsaved get() = done == null && (dirty || unsure)
    val locked get() = sending != null || done != null || gone

    /** Lớp vừa thành chỉ xem: không lưu, xóa được nữa. */
    val closed get() = problem == GradeProblem.ReadOnly || problem == GradeProblem.Archived
    val canSave get() = !locked && !closed && (base == null || dirty || saveUnsure)
}

/**
 * [T20a] Thêm, sửa, xóa đầu điểm. Lần gửi chưa rõ kết quả giữ nguyên khóa và nội dung tới khi máy chủ trả lời chắc chắn ([settlesLostWrite]);
 * bấm Thử lại thì gửi lại đúng lần đó trước, rồi mới gửi phần sửa thêm (A21).
 */
class GradeItemViewModel(private val api: GradesApi, private val classId: String, item: GradeItemDto?, today: LocalDate) : ViewModel() {
    private val _state = MutableStateFlow(GradeItemUiState(item?.let { gradeFieldsOf(it, today) } ?: GradeFields(date = today), item))
    val state: StateFlow<GradeItemUiState> = _state.asStateFlow()

    /** Một lệnh ghi: gửi lại luôn đúng khóa và nội dung này. */
    private class Command(val payload: Any?, val expected: Int, private val call: suspend (key: String) -> Response<*>) {
        private val key = UUID.randomUUID().toString()
        var maybeSent = false

        suspend fun send() = call(key)
    }

    private var save: Command? = null
    private var delete: Command? = null

    fun update(change: (GradeFields) -> GradeFields) = _state.update {
        if (it.locked) return@update it
        val next = change(it.fields)
        it.copy(fields = if (it.base?.scaleLocked == true) next.copy(scale = it.fields.scale) else next)
    }

    /** Trả `false` khi form còn lỗi (màn cuộn tới ô đầu tiên). */
    fun save(): Boolean {
        val s = _state.value
        if (!s.canSave) return true
        _state.update { it.copy(showErrors = true) }
        if (gradeErrors(s.fields).isNotEmpty()) return false
        _state.update { it.copy(sending = GradeSending.Save, problem = null, deleteProblem = null) }
        viewModelScope.launch {
            val lost = save?.takeIf { it.maybeSent }
            if (lost != null && !sendSave(lost, partly = false)) return@launch
            val next = nextSave()
            if (next != null && !sendSave(next, partly = lost != null)) return@launch
            _state.update { it.copy(sending = null, done = GradeFormDone.Saved) }
        }
        return true
    }

    /** `null` = không còn gì khác bản trên máy chủ. Nội dung như lần chưa gửi được thì dùng lại khóa. */
    private fun nextSave(): Command? {
        val base = _state.value.base
        val body = gradeBody(base, _state.value.fields)?.takeIf { it.isNotEmpty() } ?: return null
        save?.takeIf { it.payload == body }?.let { return it }
        val command = if (base == null) Command(body, 201) { api.create(classId, it, body) } else Command(body, 200) { api.update(base.id, it, body) }
        return command.also { save = it }
    }

    private suspend fun sendSave(command: Command, partly: Boolean): Boolean {
        var item: GradeItemDto? = null
        val failure = sendOnce(command.expected) { command.send().also { item = it.body() as? GradeItemDto } }
        val saved = item
        if (failure == null && saved != null) {
            save = null
            _state.update { it.copy(base = saved, saveUnsure = false) }
            return true
        }
        if (failure == null || failure.maybeApplied) command.maybeSent = true
        val error = failure?.error ?: ApiError.InvalidResponse
        if (command.maybeSent && !settlesLostWrite(error)) {
            _state.update { it.copy(sending = null, saveUnsure = true) }
            return false
        }
        val http = error as? ApiError.Http
        // Máy chủ đã trả lời: lần bấm sau là lệnh mới. 401, 429 chưa tới lệnh nên giữ khóa.
        if (http != null && !http.retryable) save = null
        if (http?.code == ApiError.GRADE_ITEM_HAS_GRADES) lockScale(http)
        _state.update {
            it.copy(
                sending = null,
                saveUnsure = false,
                gone = http?.httpStatus == 404 && it.base != null,
                problem = when {
                    http?.code == ApiError.GRADE_ITEM_HAS_GRADES -> GradeProblem.ScaleKept
                    else -> http?.let(::closedBy) ?: if (partly) GradeProblem.Partly else retryLater(http)
                },
            )
        }
        return false
    }

    private fun retryLater(e: ApiError.Http?) = if (e == null) GradeProblem.Network else GradeProblem.Later

    private fun closedBy(e: ApiError.Http) = when {
        e.code == ApiError.READONLY_PLAN_LIMIT -> GradeProblem.ReadOnly
        e.code == ApiError.CONFLICT_STALE && e.detailString("reason") == "class_archived" -> GradeProblem.Archived
        else -> null
    }

    /** Máy chủ báo vừa có điểm: lấy số đếm mới, trả thang cũ, giữ các ô khác. */
    private fun lockScale(e: ApiError.Http) = _state.update {
        val base = it.base ?: return@update it
        val counted = base.copy(
            // Thiếu số đếm vẫn biết chắc có ít nhất một em, để lần xóa sau gửi `force`.
            gradedCount = e.detailInt("gradedCount") ?: maxOf(base.gradedCount, 1),
            gradedLeftCount = e.detailInt("gradedLeftCount") ?: base.gradedLeftCount,
            commentCount = e.detailInt("commentCount") ?: base.commentCount,
            scaleLocked = true,
        )
        it.copy(base = counted, fields = it.fields.copy(scale = gradeFieldsOf(base, it.fields.date).scale))
    }

    fun askDelete() = _state.update { if (it.locked || it.closed || it.base == null) it else it.copy(confirmDelete = true) }

    fun keep() = _state.update { it.copy(confirmDelete = false) }

    /** Đã xác nhận ở hộp thoại, hoặc "Thử lại" sau lần xóa chưa xong. */
    fun delete() {
        val s = _state.value
        val base = s.base ?: return
        if (s.locked || s.closed) return
        val force = base.gradedCount > 0
        val command = delete?.takeIf { it.maybeSent || it.payload == force }
            ?: Command(force, 204) { api.delete(base.id, it, if (force) true else null) }.also { delete = it }
        _state.update { it.copy(sending = GradeSending.Delete, confirmDelete = false, problem = null, deleteProblem = null) }
        viewModelScope.launch {
            val failure = sendOnce(command.expected) { command.send() }
            val http = failure?.error as? ApiError.Http
            // 404: đã bị xóa ở máy khác, đúng việc người dùng muốn.
            if (failure == null || http?.httpStatus == 404) {
                _state.update { it.copy(sending = null, saveUnsure = false, deleteUnsure = false, done = GradeFormDone.Deleted) }
                return@launch
            }
            if (failure.maybeApplied) command.maybeSent = true
            if (command.maybeSent && !settlesLostWrite(failure.error)) {
                _state.update { it.copy(sending = null, deleteUnsure = true) }
                return@launch
            }
            if (http != null && !http.retryable) delete = null
            val graded = http?.code == ApiError.GRADE_ITEM_HAS_GRADES
            if (graded) lockScale(http)
            val closed = http?.let(::closedBy)
            _state.update {
                it.copy(
                    sending = null,
                    deleteUnsure = false,
                    confirmDelete = graded,
                    problem = closed,
                    deleteProblem = if (graded) null else closed ?: retryLater(http),
                )
            }
        }
    }
}
