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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import vn.dayhoc.app.R
import vn.dayhoc.app.core.format.amountInput
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.CLASS_FEE_MAX
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys
import vn.dayhoc.app.teacher.onboarding.OnboardingViewModel
import vn.dayhoc.app.teacher.onboarding.RulesRequest
import vn.dayhoc.app.teacher.onboarding.ScheduleRow
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.plan.LimitKind
import vn.dayhoc.app.teacher.plan.PlanClient
import vn.dayhoc.app.teacher.plan.PlanGate
import vn.dayhoc.app.teacher.plan.isPlanLimit
import vn.dayhoc.app.teacher.plan.planLimit
import vn.dayhoc.app.teacher.plan.waitInProgress

/** Kết quả đóng màn: danh sách lớp báo một lần. [CreatedWithPro]: vừa bật dùng thử vì vượt gói. [Archived] đến từ tab Cài đặt của chi tiết lớp. */
enum class ClassFormDone { Created, CreatedWithPro, Saved, Archived }

/** [pro]: vừa bật dùng thử vì vượt gói. */
data class CreatedClass(val id: String, val edit: Boolean, val pro: Boolean = false)

data class ClassFormUiState(
    val fields: ClassFields = ClassFields(),
    /** Màn sửa đang mở; `null` = tạo lớp (đủ ba khối). */
    val section: ClassSection? = null,
    /** Sửa lớp: đang tải lớp từ server. */
    val loading: Boolean = false,
    val loadFailed: Boolean = false,
    /** Đã bấm lưu một lần: từ đó hiện lỗi theo trường. */
    val showErrors: Boolean = false,
    val saving: Boolean = false,
    val snack: Snack? = null,
    val done: ClassFormDone? = null,
    /** Vừa tạo lớp và đã trả lời hộp Thông tư 29: vào lớp đó, [CreatedClass.edit] thì mở luôn J02. */
    val created: CreatedClass? = null,
    /** Lớp đang mở khác, để cảnh báo trùng giờ. */
    val others: List<ClassDto> = emptyList(),
    /** Lớp đã có buổi điểm danh: khóa ngày bắt đầu (J02, `firstAttendedOn` hoặc 409 `CLASS_HAS_ATTENDANCE`). */
    val startLocked: Boolean = false,
    /** Sheet J04: tác động của lịch mới (chạy thử), chờ "Lưu lịch mới". */
    val schedulePreview: ScheduleImpactDto? = null,
    /** Sheet J06: học phí cũ → mới (chạy thử), chờ "Lưu học phí mới". */
    val feePreview: FeeChangeDto? = null,
    /** J06: bỏ giá riêng của học sinh (`feeOverrides = clear`); mặc định giữ. */
    val clearOverrides: Boolean = false,
) {
    val errors: List<FormError> get() = if (showErrors) formErrors(fields, section) else emptyList()
}

/**
 * [T06c] Tạo và sửa lớp. Tạo: `POST /classes` (id do app sinh) → `PUT schedule-rules` → `PATCH` học phí.
 * Sửa: mỗi màn [ClassSection] chỉ sửa được khối của nó nên chỉ khối đó có thể khác bản đã lưu và được gửi
 * (thông tin: `PATCH` [infoPatch], lịch: `PUT schedule-rules`, học phí: `PATCH` [feePatch]); lỗi ở khối khác không chặn lưu.
 * Bước nào thành công thì ghi nhận; lỗi giữa chừng, bấm lưu lần nữa chạy tiếp từ bước lỗi, không tạo trùng.
 * Sửa lịch và học phí chạy thử trước (`dryRun`): có tác động thì dừng ở sheet J04/J06, "Lưu …" mới gửi thật
 * ([confirmSchedule], [confirmFee]); không có tác động thì lưu thẳng.
 */
class ClassFormViewModel(
    private val api: ClassesApi,
    plan: PlanClient,
    /** `null` = tạo lớp mới. */
    val classId: String?,
    /** Màn sửa; `null` = form đủ ba khối (tạo lớp). */
    val section: ClassSection? = null,
    private val today: () -> LocalDate = LocalDate::now,
) : ViewModel() {
    private val _state = MutableStateFlow(ClassFormUiState(section = section))
    val state: StateFlow<ClassFormUiState> = _state.asStateFlow()

    private val keys = IdempotencyKeys()

    /** Tạo lớp vượt gói. */
    val gate = PlanGate(plan, viewModelScope)

    /** Thông tư 29 (V16): hỏi sau khi lớp, lịch và học phí đã lưu xong. */
    val warning = WarningAsk(viewModelScope, api::acknowledgeWarning)
    private var warnings: List<ClassWarningDto> = emptyList()
    private var nextRowKey = 0

    /** Bản đã lưu trên server; so với form để biết phần nào cần gửi. `null` khi tạo mà lớp chưa tồn tại. */
    private var saved: ClassFields? = null
    private var id: String? = classId
    private var draftId: String? = null
    /** Form lúc mở (tạo) hoặc vừa tải (sửa): mốc hỏi "Bỏ thay đổi?". */
    private var initial = ClassFields()
    /** Body giáo viên đã xác nhận ở sheet: lần lưu tiếp với đúng body này không chạy thử lại. */
    private var confirmedRules: RulesRequest? = null
    private var confirmedFee: JsonObject? = null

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
                val d = apiCall { api.get(cid) }
                val f = fieldsOf(d) { nextRowKey++ }
                saved = f
                initial = f
                _state.update { it.copy(loading = false, fields = f, startLocked = d.firstAttendedOn != null) }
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

    fun update(change: (ClassFields) -> ClassFields) {
        gate.edited()
        _state.update { it.copy(fields = change(it.fields)) }
    }

    fun setAmount(v: String) = update { it.copy(amount = amountInput(v, it.amount, CLASS_FEE_MAX)) }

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

    fun setClearOverrides(on: Boolean) = _state.update { it.copy(clearOverrides = on) }

    /** Đóng sheet J04/J06 mà không lưu. */
    fun dismissPreview() = _state.update { it.copy(schedulePreview = null, feePreview = null) }

    /** "Lưu lịch mới" (J04): gửi thật đúng lịch vừa xem trước. */
    fun confirmSchedule() {
        confirmedRules = RulesRequest(rulesOf(_state.value.fields))
        _state.update { it.copy(schedulePreview = null) }
        save()
    }

    /** "Lưu học phí mới" (J06): gửi thật kèm lựa chọn giá riêng. */
    fun confirmFee() {
        confirmedFee = saved?.let { feePatch(it, _state.value.fields) }
        _state.update { it.copy(feePreview = null) }
        save()
    }

    /** Trả `false` khi form còn lỗi (màn cuộn tới lỗi đầu tiên). */
    fun save(): Boolean {
        val s = _state.value
        if (s.saving || s.loading) return true
        _state.update { it.copy(showErrors = true) }
        if (formErrors(s.fields, section).isNotEmpty()) return false
        val f = s.fields
        gate.edited()
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                val base = saved ?: createClass(f)
                val cid = id!!
                infoPatch(base, f)?.let { body ->
                    keys.run("info", body) { apiCall { api.update(cid, it, body) } }.also { warnings = it.warnings }
                    saved = base.copy(
                        name = f.name, subject = f.subject, grade = f.grade, online = f.online, location = f.location,
                        capacity = f.capacity, startDate = f.startDate, endDate = f.endDate,
                    )
                }
                val rules = rulesOf(f)
                if (rules != rulesOf(saved!!)) {
                    val body = RulesRequest(rules)
                    if (editing && body != confirmedRules) {
                        // Chạy thử không cần Idempotency-Key; lần thật dưới dùng khóa riêng của "rules".
                        val impact = apiCall { api.putRules(cid, null, body.copy(dryRun = true)) }.impact
                        if (impact != null && impact.changesAnything) {
                            _state.update { it.copy(saving = false, schedulePreview = impact) }
                            return@launch
                        }
                    }
                    keys.run("rules", body) { key -> waitInProgress { apiCall { api.putRules(cid, key, body) } } }
                    saved = saved!!.copy(rows = f.rows)
                }
                feePatch(saved!!, f)?.let { body ->
                    if (editing && body != confirmedFee) {
                        val change = apiCall { api.update(cid, null, JsonObject(body + ("dryRun" to JsonPrimitive(true)))) }.feeChange
                        if (change != null) {
                            _state.update { it.copy(saving = false, feePreview = change, clearOverrides = false) }
                            return@launch
                        }
                    }
                    val real = if (_state.value.clearOverrides && body == confirmedFee) {
                        JsonObject(body + ("feeOverrides" to JsonPrimitive("clear")))
                    } else {
                        body
                    }
                    keys.run("fee", real) { key -> waitInProgress { apiCall { api.update(cid, key, real) } } }
                    saved = f
                }
                val pro = gate.saved()
                if (!editing && needsAcknowledge(warnings)) {
                    _state.update { it.copy(saving = false) }
                    warning.ask(WarningPrompt(cid, f.name.trim(), created = true)) { answer ->
                        _state.update { it.copy(created = CreatedClass(cid, edit = answer == WarningAnswer.Edit, pro)) }
                    }
                    return@launch
                }
                _state.update { it.copy(saving = false, done = if (editing) ClassFormDone.Saved else if (pro) ClassFormDone.CreatedWithPro else ClassFormDone.Created) }
            } catch (e: ApiError) {
                if (!editing && isPlanLimit(e)) {
                    val saveNow = gate.open(planLimit(e, LimitKind.Class)) { save() }
                    _state.update { it.copy(saving = false) }
                    if (saveNow) save()
                    return@launch
                }
                if (e is ApiError.Http && e.code == ApiError.CLASS_HAS_ATTENDANCE) {
                    // Server khóa ngày bắt đầu: trả về ngày đã lưu và khóa ô, các trường khác giữ nguyên.
                    _state.update { it.copy(startLocked = true, fields = it.fields.copy(startDate = saved?.startDate ?: it.fields.startDate)) }
                }
                val reason = errorSnack(e)
                val noted = gate.failed(e, reason, partly = saved != null)
                _state.update { it.copy(saving = false, snack = reason.takeIf { !noted }) }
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
            warnings = keys.run("create", body) { key -> waitInProgress { apiCall { api.create(key, body) } } }.warnings
        } catch (e: ApiError) {
            // Lần trước mất mạng nhưng server đã tạo lớp id này; form đã sửa nên body khác → CONFLICT_STALE: coi như đã tạo.
            if (!(retry && e is ApiError.Http && e.code == ApiError.CONFLICT_STALE)) {
                if (!e.retryable) draftId = null
                throw e
            }
            // Server giữ body cũ: lấy bản server làm mốc để bước sửa gửi đúng phần khác (kể cả trường đã xóa).
            id = newId
            val base = try {
                fieldsOf(apiCall { api.get(newId) }.also { warnings = it.warnings }) { nextRowKey++ }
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

    private fun errorSnack(e: ApiError): Snack = when {
        e is ApiError.Http && e.code == ApiError.READONLY_PLAN_LIMIT -> Snack(R.string.class_settings_read_only)
        e is ApiError.Http && e.code == ApiError.CLASS_HAS_ATTENDANCE -> Snack(R.string.class_form_start_locked)
        e is ApiError.Http && e.httpStatus == 422 -> e.firstFieldError()?.let { Snack(text = it) } ?: Snack(R.string.onboarding_error_validation)
        e is ApiError.Http && e.httpStatus == 409 -> Snack(R.string.class_form_error_archived)
        e == ApiError.Network || e == ApiError.Timeout -> Snack(R.string.error_network)
        else -> Snack(R.string.onboarding_error_generic)
    }
}
