package vn.dayhoc.app.teacher.onboarding

import androidx.annotation.StringRes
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
import vn.dayhoc.app.R
import vn.dayhoc.app.core.format.amountInput
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.classes.WarningAnswer
import vn.dayhoc.app.teacher.classes.WarningAsk
import vn.dayhoc.app.teacher.classes.WarningPrompt
import vn.dayhoc.app.teacher.classes.needsAcknowledge
import vn.dayhoc.app.teacher.plan.PlanClient
import vn.dayhoc.app.teacher.plan.PlanGate

/** Thông báo một lần (snackbar): chuỗi của app, hoặc lời server trả theo trường. */
data class Snack(@param:StringRes val res: Int? = null, val text: String? = null, val args: List<Any> = emptyList())

data class ClassForm(
    val name: String = "",
    val subject: String = "",
    val grade: Int? = null,
    val feeType: String = FeeTypes.PER_SESSION,
    val amount: String = "",
    val endDate: LocalDate? = null,
) {
    val valid
        get() = name.isNotBlank() && subject.isNotEmpty() && grade != null &&
            (parseVnd(amount) ?: 0) in 1..CLASS_FEE_MAX && (feeType != FeeTypes.COURSE || endDate != null)
}

@Serializable
data class AddedStudent(val name: String, val phone: String?)

@Serializable
data class StudentCreation(val id: String, val created: Boolean = false)

data class StudentsForm(
    val name: String = "",
    val phone: String = "",
    val showErrors: Boolean = false,
    val added: List<AddedStudent> = emptyList(),
    /** Đang tạo hoặc ghi danh học viên. */
    val busy: Boolean = false,
    /** Học viên đã tạo nhưng ghi danh vào lớp lỗi: hiện "Thử lại". */
    val enrollFailed: Boolean = false,
    val duplicates: List<StudentCandidate>? = null,
    /** Server không nhận ngày vào lớp: hộp thoại hỏi hoặc báo lý do. */
    val blocked: EnrollBlock? = null,
    /** ID dùng lại cho tên và số đang nhập; [StudentCreation.created] cho phép tiếp tục ghi danh. */
    val creation: StudentCreation? = null,
    /** Đang đọc số vừa chọn từ danh bạ. */
    val readingPhone: Boolean = false,
) {
    val normalizedName get() = name.trim()
    val normalizedPhone get() = normalizePhone(phone)
    val nameError get() = showErrors && name.isBlank()
    val phoneError get() = showErrors && phone.isNotBlank() && normalizedPhone?.let(::isValidPhone) != true
}

/** [message]: câu của server. [from]: ngày vào lớp được đề nghị; `null` thì chỉ báo. */
data class EnrollBlock(val message: String, val from: LocalDate?)

data class OnboardingUiState(
    val loading: Boolean = true,
    val loadFailed: Boolean = false,
    val step: OnboardingStep? = null,
    /** Đã xử lý hết 3 bước: màn đóng và vào không gian giáo viên. */
    val finished: Boolean = false,
    /** Đang ghi bước hoặc đang lưu dữ liệu của bước. */
    val saving: Boolean = false,
    /** Dữ liệu đã lưu nhưng ghi bước lỗi: "Đã lưu. Chưa ghi nhận được bước này." + Thử lại. */
    val recordFailed: Boolean = false,
    val snack: Snack? = null,
    /** Đang tải phần đã lưu của bước (lớp, học viên) trước khi hiện form. */
    val stepLoading: Boolean = false,
    val stepLoadFailed: Boolean = false,
    /** Lớp đang làm. Bước 1: khác `null` = lớp đã có, chỉ còn ghi bước. Bước 2, 3: nhiều lớp mà chưa chọn thì [classChoices] khác rỗng. */
    val classItem: ClassDto? = null,
    val classChoices: List<ClassDto> = emptyList(),
    val noClass: Boolean = false,
    val classForm: ClassForm = ClassForm(),
    val students: StudentsForm = StudentsForm(),
    val rows: List<ScheduleRow> = emptyList(),
    /** Bước 3: học phí Trọn khóa đang chờ lịch của lớp này (nhắc giáo viên: bỏ qua thì chưa ghi học phí). */
    val pendingCourseFee: Long? = null,
    /** "Sửa lớp" ở hộp Thông tư 29: màn mở J02 của lớp này. */
    val editClass: String? = null,
) {
    /** Bước hiện tại có phần đã gõ mà chưa gửi. */
    val hasInput: Boolean
        get() = when (step) {
            OnboardingStep.CreateClass -> classItem == null && classForm != ClassForm()
            OnboardingStep.AddStudents -> students.name.isNotBlank() || students.phone.isNotBlank()
            OnboardingStep.SetSchedule -> classItem != null && rows.map { Triple(it.weekday, it.start, it.duration) } !=
                initialRules(classItem).map { Triple(it.weekday, it.startTime, it.durationMin) }
            null -> false
        }
}

/** Figma: mặc định "T2 · 17:30 · 90 phút". */
private fun initialRules(cls: ClassDto) = cls.scheduleRules.ifEmpty { listOf(RuleDto(1, "17:30", 90)) }

/**
 * [T02] Onboarding giáo viên 3 bước (US-0.2, Figma B07–B09). Server là nguồn sự thật: mỗi bước lưu
 * khi bấm nút chính rồi ghi `PATCH /onboarding/steps`; mở lại app thì `GET /onboarding` trả bước dở
 * và dữ liệu đã lưu được tải lại. Phần đang gõ mà chưa gửi thì mất (Owner chốt 23/11/2026).
 * Lệnh tạo lớp, học viên gửi `id` do app sinh và giữ `Idempotency-Key` khi thử lại: không tạo trùng.
 */
class OnboardingViewModel(
    private val api: OnboardingApi,
    plan: PlanClient,
    private val pendingFee: PendingFeeStore,
    /** Mở thẳng một bước đã bỏ qua (banner ở T03); chỉ áp cho lần tải đầu, sau đó theo server. */
    private val startStep: OnboardingStep? = null,
    private val today: () -> LocalDate = LocalDate::now,
) : ViewModel() {
    private val _state = MutableStateFlow(OnboardingUiState())
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    private val keys = IdempotencyKeys()

    /** Lớp của bước 1 đã được server nhận (chỉ còn đặt học phí, ghi bước). */
    private var createdClassId: String? = null
    private var draftClassId: String? = null

    /** Thông tư 29 (V16). Hỏi xong mới ghi bước 1 và sang bước 2. */
    val warning = WarningAsk(viewModelScope, api::acknowledgeWarning)
    private var warned = false

    /** Bước 2: thêm từng học viên vào lớp đang làm. */
    val gate = PlanGate(plan, viewModelScope)
    val adder = StudentAdder(
        api,
        viewModelScope,
        classId = { _state.value.classItem?.id },
        form = { _state.value.students },
        setForm = ::setStudents,
        snack = { s -> _state.update { it.copy(snack = s) } },
        gate = gate,
        today = today,
    )

    private var nextRowKey = 0

    init {
        load()
    }

    fun load() {
        _state.update { OnboardingUiState() }
        viewModelScope.launch {
            try {
                show(apiCall { api.get() }, startStep)
            } catch (e: ApiError) {
                _state.update { it.copy(loading = false, loadFailed = true) }
            }
        }
    }

    private var editing = false

    fun editClassShown() {
        editing = true
        _state.update { it.copy(editClass = null) }
    }

    /** Màn hiện lại: vừa sửa lớp ở J02 thì tải lại tên, lịch của lớp. Đang ghi bước 1 thì bước sau tự tải. */
    fun shown() {
        val s = _state.value
        if (editing && !s.saving && s.step != OnboardingStep.CreateClass) retryStep()
        editing = false
    }

    fun snackShown() = _state.update { it.copy(snack = null) }

    fun skip() {
        val step = _state.value.step ?: return
        // Đang thêm học viên dở: chờ xong, kẻo kết quả về sau ghi vào bước kế.
        if (!step.skippable || _state.value.saving || !adder.idle) return
        mark(step, "skipped")
    }

    /** "Thử lại" khi dữ liệu đã lưu mà ghi bước lỗi. */
    fun retryRecord() {
        if (_state.value.saving) return
        _state.value.step?.let { mark(it, "done") }
    }

    fun retryStep() {
        _state.value.step?.let(::enter)
    }

    // ─────────────────────────── Bước 1 ───────────────────────────

    fun updateClassForm(change: (ClassForm) -> ClassForm) = _state.update { it.copy(classForm = change(it.classForm)) }

    fun setAmount(v: String) = updateClassForm { it.copy(amount = amountInput(v, it.amount, CLASS_FEE_MAX)) }

    fun createClass() {
        val s = _state.value
        val f = s.classForm
        if (!f.valid || s.saving) return
        val amount = parseVnd(f.amount)!!
        val course = f.feeType == FeeTypes.COURSE
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                val id = createdClassId ?: run {
                    val retry = draftClassId != null
                    val draftId = draftClassId ?: UUID.randomUUID().toString().also { draftClassId = it }
                    val body = CreateClassRequest(
                        id = draftId,
                        name = f.name.trim(),
                        subject = f.subject,
                        grade = f.grade!!,
                        mode = "offline",
                        startDate = today().toString(),
                        endDate = if (course) f.endDate.toString() else null,
                    )
                    try {
                        warned = needsAcknowledge(keys.run("class", body) { apiCall { api.createClass(it, body) } }.warnings)
                    } catch (e: ApiError) {
                        // Lần trước lỗi mạng nhưng server đã tạo lớp với id này; giáo viên sửa form nên body khác
                        // và server trả CONFLICT_STALE: coi như đã tạo, không sinh lớp thứ hai.
                        if (!(retry && e is ApiError.Http && e.code == ApiError.CONFLICT_STALE)) throw e
                    }
                    draftId.also { createdClassId = it }
                }
                if (course) {
                    // Trọn khóa cần lịch để server tính tổng buổi: ghi ở bước 3.
                    if (!pendingFee.set(id, amount)) {
                        _state.update { it.copy(saving = false, snack = Snack(R.string.onboarding_error_generic)) }
                        return@launch
                    }
                } else {
                    val fee = FeePatch(f.feeType, amount)
                    warned = needsAcknowledge(keys.run("fee", id to fee) { apiCall { api.setFee(id, it, fee) } }.warnings)
                }
            } catch (e: ApiError) {
                // Server từ chối hẳn lệnh tạo: lần bấm sau là lớp mới (id mới).
                if (createdClassId == null && !e.retryable) draftClassId = null
                _state.update { it.copy(saving = false, snack = classError(e)) }
                return@launch
            }
            // Lớp đã có: ẩn form để không tạo lần nữa, chỉ còn ghi bước.
            val cls = ClassDto(createdClassId!!, f.name.trim(), today().toString())
            _state.update { it.copy(classItem = cls) }
            if (warned) {
                warning.ask(WarningPrompt(cls.id, cls.name, created = true)) { answer ->
                    if (answer == WarningAnswer.Edit) _state.update { it.copy(editClass = cls.id) }
                    mark(OnboardingStep.CreateClass, "done")
                }
            } else {
                markNow(OnboardingStep.CreateClass)
            }
        }
    }

    // ─────────────────────────── Bước 2 ───────────────────────────

    fun finishStudents() {
        val s = _state.value
        if (s.students.added.isEmpty() || !adder.idle || s.saving) return
        mark(OnboardingStep.AddStudents, "done")
    }

    // ─────────────────────────── Bước 3 ───────────────────────────

    fun chooseClass(c: ClassDto) {
        val step = _state.value.step ?: return
        _state.update { it.copy(classChoices = emptyList()) }
        useClass(step, c)
    }

    fun updateRow(index: Int, change: (ScheduleRow) -> ScheduleRow) =
        _state.update { s -> s.copy(rows = s.rows.mapIndexed { i, r -> if (i == index) change(r) else r }) }

    /** Figma: hàng mới chép giờ và thời lượng của hàng cuối, thứ để trống; tối đa 14 buổi một tuần. */
    fun addRow() = _state.update { s ->
        if (s.rows.size >= MAX_RULES) return@update s
        val last = s.rows.lastOrNull()
        s.copy(rows = s.rows + ScheduleRow(nextRowKey++, null, last?.start ?: "17:30", last?.duration ?: 90))
    }

    fun removeRow(index: Int) = _state.update { s ->
        if (s.rows.size <= 1) s else s.copy(rows = s.rows.filterIndexed { i, _ -> i != index })
    }

    fun saveSchedule() {
        val s = _state.value
        val cls = s.classItem ?: return
        if (s.saving || !rowsValid(s.rows)) return
        val body = RulesRequest(s.rows.map { RuleDto(it.weekday!!, it.start, it.duration) })
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                keys.run("rules", cls.id to body) { apiCall { api.putRules(cls.id, it, body) } }
                // Học phí Trọn khóa chọn ở bước 1 ghi cùng lịch (cần lịch để tính).
                pendingFee.get(cls.id)?.let { amount ->
                    val fee = FeePatch(FeeTypes.COURSE, amount)
                    keys.run("fee", cls.id to fee) { apiCall { api.setFee(cls.id, it, fee) } }
                    pendingFee.clear()
                }
            } catch (e: ApiError) {
                _state.update { it.copy(saving = false, snack = classError(e)) }
                return@launch
            }
            markNow(OnboardingStep.SetSchedule)
        }
    }

    // ─────────────────────────── Chung ───────────────────────────

    private fun mark(step: OnboardingStep, status: String) {
        _state.update { it.copy(saving = true, recordFailed = false) }
        viewModelScope.launch {
            try {
                show(setStep(step, status))
            } catch (e: ApiError) {
                // Bỏ qua lỗi: snackbar. Ghi `done` lỗi (dữ liệu đã lưu): thông báo kèm Thử lại.
                _state.update {
                    if (status == "done") it.copy(saving = false, recordFailed = true) else it.copy(saving = false, snack = stepError(e))
                }
            }
        }
    }

    private suspend fun markNow(step: OnboardingStep) {
        _state.update { it.copy(saving = true, recordFailed = false) }
        try {
            show(setStep(step, "done"))
        } catch (e: ApiError) {
            _state.update { it.copy(saving = false, recordFailed = true) }
        }
    }

    /** `PATCH /onboarding/steps` bắt buộc `Idempotency-Key`; thử lại cùng bước, cùng trạng thái dùng lại khóa. */
    private suspend fun setStep(step: OnboardingStep, status: String): OnboardingDto {
        val body = StepStatusRequest(status)
        return keys.run("step", step to body) { apiCall { api.setStep(step.wire, it, body) } }
    }

    private fun show(onboarding: OnboardingDto, override: OnboardingStep? = null) {
        val step = override ?: onboarding.current
        val changed = step != _state.value.step
        _state.update {
            it.copy(loading = false, loadFailed = false, saving = false, recordFailed = false, step = step, finished = step == null)
        }
        if (step != null && changed) enter(step)
    }

    /** Vào một bước: tải lại phần server đã lưu cho bước đó. */
    private fun enter(step: OnboardingStep) {
        _state.update {
            it.copy(
                stepLoading = true,
                stepLoadFailed = false,
                classItem = null,
                classChoices = emptyList(),
                noClass = false,
                students = StudentsForm(),
            )
        }
        viewModelScope.launch {
            val classes = try {
                apiCall { api.classes() }.items
            } catch (e: ApiError) {
                _state.update { it.copy(stepLoading = false, stepLoadFailed = true) }
                return@launch
            }
            when {
                step == OnboardingStep.CreateClass -> {
                    // Lớp đã tạo mà chưa ghi được bước (kill app giữa chừng): chỉ ghi lại bước, không tạo lớp thứ hai.
                    _state.update { it.copy(stepLoading = false, classItem = classes.firstOrNull()) }
                    if (classes.isNotEmpty()) markNow(OnboardingStep.CreateClass)
                }
                classes.isEmpty() -> _state.update { it.copy(stepLoading = false, noClass = true) }
                classes.size == 1 -> useClass(step, classes.single())
                else -> _state.update { it.copy(stepLoading = false, classChoices = classes) }
            }
        }
    }

    private fun useClass(step: OnboardingStep, cls: ClassDto) {
        when (step) {
            OnboardingStep.SetSchedule -> _state.update {
                val rows = initialRules(cls).map { r -> ScheduleRow(nextRowKey++, r.weekday, r.startTime, r.durationMin) }
                it.copy(stepLoading = false, classItem = cls, rows = rows)
            }.also { viewModelScope.launch { _state.update { it.copy(pendingCourseFee = pendingFee.get(cls.id)) } } }
            OnboardingStep.AddStudents -> {
                _state.update { it.copy(stepLoading = true, classItem = cls) }
                viewModelScope.launch {
                    try {
                        val added = apiCall { api.students(cls.id) }.items.map { st ->
                            AddedStudent(st.fullName, st.guardians.firstNotNullOfOrNull { g -> g.phone })
                        }
                        _state.update { it.copy(stepLoading = false, students = StudentsForm(added = added)) }
                    } catch (e: ApiError) {
                        _state.update { it.copy(stepLoading = false, stepLoadFailed = true) }
                    }
                }
            }
            OnboardingStep.CreateClass -> Unit
        }
    }

    private fun setStudents(change: (StudentsForm) -> StudentsForm) =
        _state.update { it.copy(students = change(it.students)) }

    private fun classError(e: ApiError): Snack =
        (e as? ApiError.Http)?.firstFieldError()?.let { Snack(text = it) } ?: stepError(e)

    private fun stepError(e: ApiError) = Snack(
        when {
            e == ApiError.Network || e == ApiError.Timeout -> R.string.error_network
            e is ApiError.Http && e.httpStatus == 409 -> R.string.onboarding_error_busy
            e is ApiError.Http && e.httpStatus == 422 -> R.string.onboarding_error_validation
            else -> R.string.onboarding_error_generic
        },
    )

    companion object {
        const val MAX_RULES = 14
    }
}

/**
 * `Idempotency-Key` theo lệnh ghi: thử lại cùng nội dung dùng lại khóa (server phát lại kết quả, không ghi hai lần);
 * nội dung đổi, server từ chối hẳn, hoặc thành công thì lần sau là khóa mới.
 */
internal class IdempotencyKeys {
    private val pending = mutableMapOf<String, Pair<Any, String>>()

    suspend fun <T> run(op: String, payload: Any, call: suspend (key: String) -> T): T {
        val key = pending[op]?.takeIf { it.first == payload }?.second ?: UUID.randomUUID().toString()
        pending[op] = payload to key
        return try {
            call(key).also { pending.remove(op) }
        } catch (e: ApiError) {
            if (!e.retryable) pending.remove(op)
            throw e
        }
    }

    /** Đã biết lệnh trước vào rồi (tải lại thấy): lần sau là lệnh mới, không nhận lại kết quả cũ. */
    fun forget(op: String) {
        pending.remove(op)
    }
}
