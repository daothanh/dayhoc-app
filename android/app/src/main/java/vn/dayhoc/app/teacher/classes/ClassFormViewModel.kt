package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys
import vn.dayhoc.app.teacher.onboarding.OnboardingViewModel
import vn.dayhoc.app.teacher.onboarding.RulesRequest
import vn.dayhoc.app.teacher.onboarding.ScheduleRow
import vn.dayhoc.app.teacher.onboarding.Snack

/** Kết quả đóng màn: danh sách lớp báo một lần. */
enum class ClassFormDone { Created, Saved, Archived }

data class ClassFormUiState(
    val fields: ClassFields = ClassFields(),
    /** Sửa lớp: đang tải lớp từ server. */
    val loading: Boolean = false,
    val loadFailed: Boolean = false,
    /** Đã bấm lưu một lần: từ đó hiện lỗi theo trường. */
    val showErrors: Boolean = false,
    val saving: Boolean = false,
    val snack: Snack? = null,
    val done: ClassFormDone? = null,
    /** Lớp đang mở khác, để cảnh báo trùng giờ. */
    val others: List<ClassDto> = emptyList(),
) {
    val errors: List<FormError> get() = if (showErrors) formErrors(fields) else emptyList()
}

/**
 * [T06c] Tạo và sửa lớp. Tạo: `POST /classes` (id do app sinh) → `PUT schedule-rules` → `PATCH` học phí.
 * Sửa: chỉ gửi phần đã đổi, theo thứ tự thông tin → lịch → học phí (Trọn khóa cần ngày kết thúc và lịch đã lưu).
 * Bước nào thành công thì ghi nhận; lỗi giữa chừng, bấm lưu lần nữa chạy tiếp từ bước lỗi, không tạo trùng.
 */
class ClassFormViewModel(
    private val api: ClassesApi,
    /** `null` = tạo lớp mới. */
    val classId: String?,
    private val today: () -> LocalDate = LocalDate::now,
) : ViewModel() {
    private val _state = MutableStateFlow(ClassFormUiState())
    val state: StateFlow<ClassFormUiState> = _state.asStateFlow()

    private val keys = IdempotencyKeys()
    private var nextRowKey = 0

    /** Bản đã lưu trên server; so với form để biết phần nào cần gửi. `null` khi tạo mà lớp chưa tồn tại. */
    private var saved: ClassFields? = null
    private var id: String? = classId
    private var draftId: String? = null
    /** Form lúc mở (tạo) hoặc vừa tải (sửa): mốc hỏi "Bỏ thay đổi?". */
    private var initial = ClassFields()

    val editing get() = classId != null

    init {
        if (classId == null) {
            initial = ClassFields(startDate = today(), rows = listOf(ScheduleRow(nextRowKey++, null)))
            _state.update { it.copy(fields = initial) }
        } else {
            load()
        }
        viewModelScope.launch {
            // Không có danh sách thì chỉ mất cảnh báo trùng giờ.
            try {
                val page = apiCall { api.list("active") }
                _state.update { it.copy(others = page.items) }
            } catch (e: ApiError) {
                // bỏ qua
            }
        }
    }

    fun load() {
        val cid = classId ?: return
        _state.update { it.copy(loading = true, loadFailed = false) }
        viewModelScope.launch {
            try {
                val f = fieldsOf(apiCall { api.get(cid) }) { nextRowKey++ }
                saved = f
                initial = f
                _state.update { it.copy(loading = false, fields = f) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // ApiError, hoặc ngày server trả sai định dạng (fieldsOf → LocalDate.parse).
                _state.update { it.copy(loading = false, loadFailed = true) }
            }
        }
    }

    /** Form khác bản đã lưu (hoặc bản lúc mở nếu chưa lưu gì). */
    fun hasUnsavedChanges(): Boolean = _state.value.fields != (saved ?: initial)

    fun update(change: (ClassFields) -> ClassFields) = _state.update { it.copy(fields = change(it.fields)) }

    fun updateRow(index: Int, change: (ScheduleRow) -> ScheduleRow) = update { f ->
        f.copy(rows = f.rows.mapIndexed { i, r -> if (i == index) change(r) else r })
    }

    fun addRow() = update { f ->
        if (f.rows.size >= OnboardingViewModel.MAX_RULES) return@update f
        val last = f.rows.lastOrNull()
        f.copy(rows = f.rows + ScheduleRow(nextRowKey++, null, last?.start ?: "17:30", last?.duration ?: 90))
    }

    fun removeRow(index: Int) = update { f -> f.copy(rows = f.rows.filterIndexed { i, _ -> i != index }) }

    fun snackShown() = _state.update { it.copy(snack = null) }

    /** Trả `false` khi form còn lỗi (màn cuộn tới lỗi đầu tiên). */
    fun save(): Boolean {
        val s = _state.value
        if (s.saving || s.loading) return true
        _state.update { it.copy(showErrors = true) }
        if (formErrors(s.fields).isNotEmpty()) return false
        val f = s.fields
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                val base = saved ?: createClass(f)
                val cid = id!!
                infoPatch(base, f)?.let { body ->
                    keys.run("info", body) { apiCall { api.update(cid, it, body) } }
                    saved = base.copy(
                        name = f.name, subject = f.subject, grade = f.grade, online = f.online, location = f.location,
                        capacity = f.capacity, startDate = f.startDate, endDate = f.endDate,
                    )
                }
                val rules = rulesOf(f)
                if (rules != rulesOf(saved!!)) {
                    val body = RulesRequest(rules)
                    keys.run("rules", body) { apiCall { api.putRules(cid, it, body) } }
                    saved = saved!!.copy(rows = f.rows)
                }
                feePatch(saved!!, f)?.let { body ->
                    keys.run("fee", body) { apiCall { api.update(cid, it, body) } }
                    saved = f
                }
                _state.update { it.copy(saving = false, done = if (editing) ClassFormDone.Saved else ClassFormDone.Created) }
            } catch (e: ApiError) {
                _state.update { it.copy(saving = false, snack = errorSnack(e)) }
            }
        }
        return true
    }

    /** Tạo lớp với phần thông tin; lịch và học phí đi tiếp như khi sửa. Trả bản server đang giữ. */
    private suspend fun createClass(f: ClassFields): ClassFields {
        val retry = draftId != null
        val newId = draftId ?: UUID.randomUUID().toString().also { draftId = it }
        val body = createBody(newId, f)
        try {
            keys.run("create", body) { apiCall { api.create(it, body) } }
        } catch (e: ApiError) {
            // Lần trước mất mạng nhưng server đã tạo lớp id này; form đã sửa nên body khác → CONFLICT_STALE: coi như đã tạo.
            if (!(retry && e is ApiError.Http && e.code == ApiError.CONFLICT_STALE)) {
                if (!e.retryable) draftId = null
                throw e
            }
            // Server giữ body cũ: lấy bản server làm mốc để bước sửa gửi đúng phần khác (kể cả trường đã xóa).
            id = newId
            val base = try {
                fieldsOf(apiCall { api.get(newId) }) { nextRowKey++ }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                forceAll(f)
            }
            return base.also { saved = it }
        }
        id = newId
        return f.copy(rows = emptyList(), amount = "").also { saved = it }
    }

    /** Mốc khác form ở mọi trường thông tin: bước sửa gửi lại đủ. Lịch, học phí chưa gửi nên server đang trống. */
    private fun forceAll(f: ClassFields) = ClassFields(
        name = "\uFFFF", subject = "\uFFFF", grade = -1, online = !f.online, location = "\uFFFF", capacity = "-1",
        startDate = LocalDate.MIN, endDate = LocalDate.MIN,
    )

    fun archive() {
        val cid = classId ?: return
        if (_state.value.saving) return
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                keys.run("archive", cid) { apiCall { api.archive(cid, it) } }
                _state.update { it.copy(saving = false, done = ClassFormDone.Archived) }
            } catch (e: ApiError) {
                _state.update { it.copy(saving = false, snack = errorSnack(e)) }
            }
        }
    }

    private fun errorSnack(e: ApiError): Snack = when {
        e is ApiError.Http && e.code == ApiError.PLAN_LIMIT_EXCEEDED -> Snack(R.string.class_form_error_limit)
        e is ApiError.Http && e.httpStatus == 422 -> e.firstFieldError()?.let { Snack(text = it) } ?: Snack(R.string.onboarding_error_validation)
        e is ApiError.Http && e.httpStatus == 409 -> Snack(R.string.class_form_error_archived)
        e == ApiError.Network || e == ApiError.Timeout -> Snack(R.string.error_network)
        else -> Snack(R.string.onboarding_error_generic)
    }
}
