package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.plan.LimitKind
import vn.dayhoc.app.teacher.plan.PlanClient
import vn.dayhoc.app.teacher.plan.PlanGate
import vn.dayhoc.app.teacher.plan.PlanLimit
import vn.dayhoc.app.teacher.plan.isPlanLimit
import vn.dayhoc.app.teacher.plan.planLimit
import vn.dayhoc.app.teacher.plan.waitInProgress

data class StudentImportUiState(
    val fileName: String? = null,
    val rows: List<ImportRow> = emptyList(),
    val preview: StudentImportResultDto? = null,
    /** Đang đọc file hoặc chờ bản xem trước. */
    val loading: Boolean = false,
    val saving: Boolean = false,
    /** Lỗi đọc file (chưa có bản xem trước). */
    val fileError: ImportFileResult.Reason? = null,
    /** Lỗi mạng khi xem trước: hiện "Thử lại". */
    val previewFailed: Boolean = false,
    /** Đã nhập xong: số học sinh vào lớp. */
    val done: Int? = null,
    val snack: Snack? = null,
) {
    private fun status(s: String) = preview?.rows.orEmpty().filter { it.status == s }
    val invalid get() = status("invalid")
    val enrolled get() = status("already_enrolled")
    val valid get() = preview?.rows.orEmpty().filter { it.status == "new" || it.status == "existing" }
    fun row(n: Int) = rows.firstOrNull { it.row == n }
}

/**
 * [T07c] Nhập học sinh từ Excel/CSV (US-1.5): đọc file trên máy → server kiểm tra, trả bản xem trước (không ghi gì)
 * → giáo viên sửa dòng lỗi hoặc "Nhập n học sinh" (chỉ gửi dòng hợp lệ; dòng đã trong lớp bỏ qua).
 */
class StudentImportViewModel(
    private val api: ClassesApi,
    plan: PlanClient,
    private val classId: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _state = MutableStateFlow(StudentImportUiState())
    val state: StateFlow<StudentImportUiState> = _state.asStateFlow()

    private val keys = IdempotencyKeys()
    val gate = PlanGate(plan, viewModelScope)

    fun snackShown() = _state.update { it.copy(snack = null) }

    fun notify(snack: Snack) = _state.update { it.copy(snack = snack) }

    private var loadJob: Job? = null
    private var previewJob: Job? = null

    /** Đọc và phân tích file ngoài luồng chính; [read] trả `null` khi không mở được hoặc quá lớn. */
    fun load(fileName: String, read: () -> ByteArray?) {
        loadJob?.cancel()
        previewJob?.cancel()
        _state.update { StudentImportUiState(fileName = fileName, loading = true) }
        loadJob = viewModelScope.launch {
            val r = withContext(io) {
                try {
                    readImportFile(read() ?: ByteArray(0), fileName)
                } catch (e: OutOfMemoryError) {
                    ImportFileResult.Failed(ImportFileResult.Reason.TooLarge)
                }
            }
            when (r) {
                is ImportFileResult.Failed -> _state.update { StudentImportUiState(fileName = fileName, fileError = r.reason) }
                is ImportFileResult.Ok -> {
                    _state.update { StudentImportUiState(fileName = fileName, rows = r.rows) }
                    preview()
                }
            }
        }
    }

    /** Sửa một dòng lỗi rồi kiểm tra lại cả danh sách. */
    fun edit(updated: ImportRow) {
        if (_state.value.saving) return
        _state.update { s -> s.copy(rows = s.rows.map { if (it.row == updated.row) updated else it }) }
        preview()
    }

    /** Xem trước không ghi gì: mỗi lần một khóa mới. Lần mới hủy lần cũ, kẻo trả lời cũ về sau đè bản mới. */
    fun preview() {
        gate.edited()
        check()
    }

    private fun check(then: () -> Unit = {}) {
        val rows = _state.value.rows
        if (rows.isEmpty()) return
        previewJob?.cancel()
        _state.update { it.copy(loading = true, previewFailed = false) }
        previewJob = viewModelScope.launch {
            try {
                val result = apiCall { api.importStudents(classId, UUID.randomUUID().toString(), StudentImportRequest(false, rows)) }
                ensureActive()
                _state.update { it.copy(loading = false, preview = result) }
                then()
            } catch (e: ApiError) {
                ensureActive()
                _state.update { it.copy(loading = false, previewFailed = true, snack = Snack(errorRes(e))) }
            }
        }
    }

    /** "Nhập n học sinh": gửi các dòng hợp lệ; thử lại cùng nội dung dùng lại khóa (không nhập hai lần). */
    fun commit() = commit(recheckLimit = true)

    private fun commit(recheckLimit: Boolean) {
        val s = _state.value
        if (s.saving || s.loading || s.previewFailed) return
        val keep = s.valid.map { it.row }.toSet()
        val body = StudentImportRequest(true, s.rows.filter { it.row in keep })
        if (body.rows.isEmpty()) return
        gate.edited()
        val over = s.preview?.plan?.takeIf { it.exceeds && !gate.autoSaving }
        if (over != null && recheckLimit) {
            // Chỗ trống có thể đã thay đổi từ lúc xem trước.
            check { commit(recheckLimit = false) }
            return
        }
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            // Bản xem trước mới vẫn vượt gói: hỏi trước khi nhập (U4).
            if (over != null) {
                val limit = over.limit ?: 0
                if (!gate.open(PlanLimit(LimitKind.Import, limit, over.current, over.current + over.adding - limit, over.adding), ::commit)) {
                    _state.update { it.copy(saving = false) }
                    return@launch
                }
            }
            try {
                val result = keys.run("import", classId to body) { key -> waitInProgress { apiCall { api.importStudents(classId, key, body) } } }
                val snack = if (gate.saved()) Snack(R.string.plan_saved_import) else null
                _state.update { it.copy(saving = false, done = result.enrolled, snack = snack) }
            } catch (e: ApiError) {
                if (isPlanLimit(e)) {
                    val saveNow = gate.open(planLimit(e, LimitKind.Import), ::commit)
                    _state.update { it.copy(saving = false) }
                    if (saveNow) commit()
                    return@launch
                }
                val reason = Snack(errorRes(e))
                _state.update { it.copy(saving = false, snack = if (gate.failed(e, reason)) null else reason) }
                // Dữ liệu trên server đổi sau bản xem trước (vd em khác vừa vào lớp): xem lại.
                if (e is ApiError.Http && e.httpStatus == 422) check()
            }
        }
    }

    private fun errorRes(e: ApiError) = when {
        e == ApiError.Network || e == ApiError.Timeout -> R.string.error_network
        e is ApiError.Http && e.code == ApiError.READONLY_PLAN_LIMIT -> R.string.class_settings_read_only
        e is ApiError.Http && e.code == ApiError.CONFLICT_STALE -> R.string.import_error_archived
        e is ApiError.Http && e.httpStatus == 422 -> R.string.import_error_changed
        else -> R.string.onboarding_error_generic
    }
}
