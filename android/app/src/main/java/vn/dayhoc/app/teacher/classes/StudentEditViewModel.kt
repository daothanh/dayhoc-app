package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys
import vn.dayhoc.app.teacher.onboarding.Snack

enum class SaveProblem { Unsure, RateLimited, GuardiansStale, Generic }

/** Form đóng và T07 phải tải lại. */
sealed interface EditResult {
    /** [reinvite]: người có link vừa hết hiệu lực vì đổi SĐT hoặc email. */
    data class Saved(val reinvite: List<String>) : EditResult

    /** Lưu xong ở màn khác ([T07e]), kèm câu báo. */
    data class Done(val snack: Snack) : EditResult

    /** Chưa rõ đã lưu chưa, hoặc hồ sơ không còn: chỉ tải lại, để T07 cho biết. */
    data object Unknown : EditResult
}

data class StudentEditUiState(
    /** Hồ sơ trên server lúc mở form (hoặc lúc tải lại phụ huynh). */
    val base: StudentProfileDto,
    val edit: StudentEdit = studentEditOf(base),
    val showErrors: Boolean = false,
    val serverErrors: Map<EditField, String> = emptyMap(),
    /** Ô cần cuộn tới và đặt con trỏ. */
    val focus: EditField? = null,
    /** Đang hỏi lại vì có gỡ người đã kích hoạt. */
    val confirming: Boolean = false,
    val saving: Boolean = false,
    /** Có lần lưu mất phản hồi: thay đổi có thể đã vào server, dù sau đó đã sửa tiếp. */
    val unsure: Boolean = false,
    val problem: SaveProblem? = null,
    /** Đang tải lại phụ huynh. */
    val reloading: Boolean = false,
    val result: EditResult? = null,
    val snack: Snack? = null,
) {
    val dirty get() = edit != studentEditOf(base)
    val locked get() = saving || reloading || result != null
    val canSave get() = (dirty || unsure) && !locked && problem != SaveProblem.GuardiansStale
    val errors get() = if (showErrors) editErrors(edit) else emptyList()
}

/** [T07f] Sửa hồ sơ và phụ huynh. [profile] vừa tải ngay trước khi mở form (A2). Không gửi gì tới khi bấm Lưu. */
class StudentEditViewModel(private val api: ClassesApi, profile: StudentProfileDto) : ViewModel() {
    private val _state = MutableStateFlow(StudentEditUiState(profile))
    val state: StateFlow<StudentEditUiState> = _state.asStateFlow()

    private val keys = IdempotencyKeys()

    // Khóa 0, 1 là của phụ huynh có sẵn.
    private var nextKey = MAX_GUARDIANS

    /** Lần lưu chưa rõ đã gửi phụ huynh: từ đó luôn gửi cả danh sách, kẻo sửa về như cũ mà server giữ bản đã gửi. */
    private var guardiansSent = false

    /** Id người có thể đã mất link ở lần lưu chưa rõ: nhắc mời lại dù sau đó trả số về như cũ. */
    private val maybeLost = mutableSetOf<String>()

    /** Nội dung đã được đồng ý gỡ người: gửi lại thì không hỏi nữa. */
    private var confirmedEdit: StudentEdit? = null

    fun update(field: EditField, change: (StudentEdit) -> StudentEdit) = _state.update {
        if (it.locked) it else it.copy(edit = change(it.edit), serverErrors = it.serverErrors - field)
    }

    fun updateGuardian(key: Int, name: String, change: (GuardianEdit) -> GuardianEdit) = update(EditField(name, key)) { e ->
        e.copy(guardians = e.guardians.map { if (it.key == key) change(it) else it })
    }

    fun addGuardian() = _state.update {
        if (it.locked || it.edit.kept.size >= MAX_GUARDIANS) it else it.copy(edit = it.edit.copy(guardians = it.edit.guardians + GuardianEdit(nextKey++)))
    }

    /** Người có sẵn: đánh dấu, gỡ khi lưu. Người vừa thêm: bỏ hẳn. */
    fun removeGuardian(key: Int) = _state.update { s ->
        if (s.locked) return@update s
        s.copy(edit = s.edit.copy(guardians = s.edit.guardians.mapNotNull { if (it.key != key) it else if (it.original == null) null else it.copy(removed = true) }))
    }

    fun undoRemove(key: Int) = _state.update { s ->
        if (s.locked || s.edit.kept.size >= MAX_GUARDIANS) return@update s
        s.copy(edit = s.edit.copy(guardians = s.edit.guardians.map { if (it.key == key) it.copy(removed = false) else it }))
    }

    fun focused() = _state.update { it.copy(focus = null) }

    fun snackShown() = _state.update { it.copy(snack = null) }

    fun dismissConfirm() = _state.update { it.copy(confirming = false) }

    fun confirmRemove() {
        confirmedEdit = _state.value.edit
        dismissConfirm()
        save()
    }

    fun save() {
        val s = _state.value
        if (!s.canSave) return
        val wrong = editErrors(s.edit)
        if (wrong.isNotEmpty()) {
            _state.update { it.copy(showErrors = true, focus = wrong.first()) }
            return
        }
        if (removedActivated(s.edit).isNotEmpty() && confirmedEdit != s.edit) {
            _state.update { it.copy(confirming = true) }
            return
        }
        val body = studentPatch(s.base, s.edit, guardiansSent)
        _state.update { it.copy(saving = true, problem = null, serverErrors = emptyMap(), confirming = false) }
        viewModelScope.launch {
            try {
                // Cùng nội dung thì cùng khóa; đã sửa thì khóa mới.
                keys.run("save", body) { apiCall { api.updateStudent(s.base.id, it, body) } }
                _state.update { it.copy(saving = false, result = EditResult.Saved(s.edit.kept.filter { g -> losesInvite(g) || g.original?.id in maybeLost }.map { g -> g.fullName.trim() })) }
            } catch (e: ApiError) {
                failed(e, s.edit, "guardians" in body)
            }
        }
    }

    private fun failed(e: ApiError, sent: StudentEdit, withGuardians: Boolean) {
        val http = e as? ApiError.Http
        // 401 và 429 bị chặn trước khi tới lệnh: lần này chắc chắn chưa lưu.
        val blocked = http?.httpStatus == 401 || http?.httpStatus == 429
        val unsure = e.retryable && !blocked
        if (unsure && withGuardians) {
            guardiansSent = true
            maybeLost += sent.guardians.filter(::losesInvite).mapNotNull { it.original?.id }
        }
        val fields = if (http?.httpStatus == 422) serverFieldErrors(http.errors, sent.kept) else emptyMap()
        _state.update {
            it.copy(
                saving = false,
                unsure = it.unsure || unsure,
                serverErrors = fields,
                focus = fields.keys.firstOrNull(),
                result = if (http?.httpStatus == 404) EditResult.Unknown else null,
                problem = when {
                    unsure -> SaveProblem.Unsure
                    http?.httpStatus == 429 -> SaveProblem.RateLimited
                    http?.httpStatus == 422 && guardiansStale(http.errors) -> SaveProblem.GuardiansStale
                    http?.httpStatus == 404 || fields.isNotEmpty() -> null
                    else -> SaveProblem.Generic
                },
            )
        }
    }

    /** Phụ huynh vừa đổi ở máy khác: lấy danh sách mới, giữ thông tin học sinh đang nhập. */
    fun reloadGuardians() {
        if (_state.value.locked) return
        _state.update { it.copy(reloading = true) }
        viewModelScope.launch {
            try {
                val fresh = apiCall { api.studentProfile(_state.value.base.id) }
                guardiansSent = false
                maybeLost.retainAll(fresh.guardians.filter { it.inviteStatus == "not_invited" }.map { it.id }.toSet())
                _state.update {
                    it.copy(
                        base = fresh,
                        edit = it.edit.copy(guardians = studentEditOf(fresh).guardians),
                        reloading = false,
                        problem = null,
                        // Vừa thấy đúng bản trên server.
                        unsure = false,
                    )
                }
            } catch (e: ApiError) {
                val gone = (e as? ApiError.Http)?.httpStatus == 404
                _state.update { it.copy(reloading = false, result = if (gone) EditResult.Unknown else null, snack = if (gone) null else Snack(R.string.today_refresh_failed)) }
            }
        }
    }
}
