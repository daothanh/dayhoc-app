package vn.dayhoc.app.teacher.grades

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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

    /** Lớp vừa thành chỉ xem: không nhận lệnh mới, chỉ gửi lại được lệnh chưa rõ. */
    val closed get() = problem == GradeProblem.ReadOnly || problem == GradeProblem.Archived
    val canSave get() = !locked && (saveUnsure || !closed && (base == null || dirty))
}

/** Một lệnh ghi: gửi lại luôn đúng khóa và nội dung này. [itemId] `null` = tạo; [maybeSent]: có thể đã tới máy chủ. */
@Serializable
private data class Command(val key: String, val itemId: String?, val body: JsonObject? = null, val force: Boolean = false, val maybeSent: Boolean = false)

/** Phần giữ lại khi hệ thống dừng app. */
@Serializable
private data class KeptGradeItem(
    val name: String,
    val kind: String,
    val date: String,
    val scale: String,
    val weight: String,
    /** Ngày lúc mở form thêm, để biết form đã bị sửa chưa. */
    val openedOn: String,
    val base: GradeItemDto?,
    val save: Command?,
    val delete: Command?,
    val done: GradeFormDone?,
)

/**
 * [T20a] Thêm, sửa, xóa đầu điểm. Lần gửi chưa rõ kết quả giữ nguyên khóa và nội dung tới khi máy chủ trả lời chắc chắn ([settlesLostWrite]);
 * bấm Thử lại thì gửi lại đúng lần đó trước, rồi mới gửi phần sửa thêm (A21). Hệ thống dừng app thì khôi phục từ [saved] (L11).
 */
class GradeItemViewModel(
    private val api: GradesApi,
    private val classId: String,
    item: GradeItemDto?,
    today: LocalDate,
    private val saved: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val kept = try {
        saved.get<String>(KEPT)?.let { Json.decodeFromString<KeptGradeItem>(it) }
    } catch (e: IllegalArgumentException) {
        null
    }
    private var save = kept?.save
    private var delete = kept?.delete
    private val openedOn = kept?.let { LocalDate.parse(it.openedOn) } ?: today

    private val _state = MutableStateFlow(
        kept?.run {
            GradeItemUiState(
                GradeFields(name, kind, LocalDate.parse(date), scale, weight), base, GradeFields(date = LocalDate.parse(openedOn)),
                saveUnsure = save?.maybeSent == true, deleteUnsure = delete?.maybeSent == true, done = done,
            )
        } ?: GradeItemUiState(item?.let { gradeFieldsOf(it, today) } ?: GradeFields(date = today), item),
    )
    val state: StateFlow<GradeItemUiState> = _state.asStateFlow()

    /** Mọi thay đổi của form và của hai lệnh đều đi qua đây để giữ được khi hệ thống dừng app. */
    private fun change(next: (GradeItemUiState) -> GradeItemUiState) {
        _state.update(next)
        saved[KEPT] = with(_state.value) {
            Json.encodeToString(
                KeptGradeItem(fields.name, fields.kind, fields.date.toString(), fields.scale, fields.weight, openedOn.toString(), base, save, delete, done),
            )
        }
    }

    fun update(edit: (GradeFields) -> GradeFields) = change {
        if (it.locked) return@change it
        val next = edit(it.fields)
        it.copy(fields = if (it.base?.scaleLocked == true) next.copy(scale = it.fields.scale) else next)
    }

    /** Trả `false` khi form còn lỗi (màn cuộn tới ô đầu tiên). */
    fun save(): Boolean {
        val s = _state.value
        if (!s.canSave) return true
        change { it.copy(showErrors = true) }
        if (gradeErrors(s.fields).isNotEmpty()) return false
        change { it.copy(sending = GradeSending.Save, problem = it.problem.takeIf { _ -> it.closed }, deleteProblem = null) }
        viewModelScope.launch {
            val lost = save?.takeIf { it.maybeSent }
            if (lost != null && !sendSave(lost, partly = false)) return@launch
            val next = nextSave()
            if (next != null && s.closed) {
                change { it.copy(sending = null) }
                return@launch
            }
            if (next != null && !sendSave(next, partly = lost != null)) return@launch
            change { it.copy(sending = null, done = GradeFormDone.Saved) }
        }
        return true
    }

    /** `null` = không còn gì khác bản trên máy chủ. Nội dung như lần chưa gửi được thì dùng lại khóa. */
    private fun nextSave(): Command? {
        val base = _state.value.base
        val body = gradeBody(base, _state.value.fields)?.takeIf { it.isNotEmpty() } ?: return null
        return save?.takeIf { it.body == body } ?: Command(UUID.randomUUID().toString(), base?.id, body)
    }

    private suspend fun sendSave(command: Command, partly: Boolean): Boolean {
        val body = command.body ?: return true
        // Ghi trước khi gửi: app bị dừng giữa chừng thì lần này cũng là chưa rõ.
        save = command.copy(maybeSent = true)
        change { it }
        var item: GradeItemDto? = null
        val failure = sendOnce(if (command.itemId == null) 201 else 200) {
            (if (command.itemId == null) api.create(classId, command.key, body) else api.update(command.itemId, command.key, body)).also { item = it.body() }
        }
        val answered = item
        if (failure == null && answered != null) {
            save = null
            change { it.copy(fields = afterSaved(it.fields, it.base, body, answered), base = answered, saveUnsure = false) }
            return true
        }
        val error = failure?.error ?: ApiError.InvalidResponse
        if ((command.maybeSent || failure == null || failure.maybeApplied) && !settlesLostWrite(error)) {
            change { it.copy(sending = null, saveUnsure = true) }
            return false
        }
        val http = error as? ApiError.Http
        // Máy chủ đã trả lời: lần bấm sau là lệnh mới. 401, 429 chưa tới lệnh nên giữ khóa.
        save = command.takeIf { http == null || http.retryable }
        if (http?.code == ApiError.GRADE_ITEM_HAS_GRADES) lockScale(http)
        change {
            it.copy(
                sending = null,
                saveUnsure = false,
                gone = http?.httpStatus == 404 && it.base != null,
                problem = when {
                    it.closed -> it.problem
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
    private fun lockScale(e: ApiError.Http) = change {
        val base = it.base ?: return@change it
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
        if (s.locked || s.closed && !s.deleteUnsure) return
        val force = base.gradedCount > 0
        val command = delete?.takeIf { it.maybeSent || it.force == force } ?: Command(UUID.randomUUID().toString(), base.id, force = force)
        // Ghi trước khi gửi, như [sendSave].
        delete = command.copy(maybeSent = true)
        change { it.copy(sending = GradeSending.Delete, confirmDelete = false, problem = it.problem.takeIf { _ -> it.closed }, deleteProblem = null) }
        viewModelScope.launch {
            val failure = sendOnce(204) { api.delete(base.id, command.key, if (command.force) true else null) }
            val http = failure?.error as? ApiError.Http
            // 404: đã bị xóa ở máy khác, đúng việc người dùng muốn.
            if (failure == null || http?.httpStatus == 404) {
                save = null
                delete = null
                change { it.copy(sending = null, saveUnsure = false, deleteUnsure = false, done = GradeFormDone.Deleted) }
                return@launch
            }
            if ((command.maybeSent || failure.maybeApplied) && !settlesLostWrite(failure.error)) {
                change { it.copy(sending = null, deleteUnsure = true) }
                return@launch
            }
            delete = command.takeIf { http == null || http.retryable }
            val graded = http?.code == ApiError.GRADE_ITEM_HAS_GRADES
            if (graded) lockScale(http)
            change {
                val closed = http?.let(::closedBy) ?: it.problem.takeIf { _ -> it.closed }
                it.copy(
                    sending = null,
                    deleteUnsure = false,
                    confirmDelete = graded && closed == null,
                    problem = closed,
                    deleteProblem = if (graded) closed else closed ?: retryLater(http),
                )
            }
        }
    }

    private companion object {
        const val KEPT = "grade_item"
    }
}
