package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.teacher.onboarding.OnboardingApi
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.onboarding.StudentAdder
import vn.dayhoc.app.teacher.onboarding.StudentsForm
import vn.dayhoc.app.teacher.onboarding.normalizePhone
import vn.dayhoc.app.teacher.plan.PlanClient
import vn.dayhoc.app.teacher.plan.PlanGate
import vn.dayhoc.app.teacher.plan.SaveNote

/** Học sinh nháp lấy từ một liên hệ: tên sửa được trước khi lưu (US-1.4 AC2). */
data class StudentDraft(val key: Int, val name: String, val phone: String?)

data class AddStudentUiState(
    val form: StudentsForm = StudentsForm(),
    val drafts: List<StudentDraft> = emptyList(),
    /** Nháp từ danh bạ đang nằm trong form. */
    val formSource: StudentDraft? = null,
    /** Đang lưu lần lượt danh sách nháp. */
    val savingAll: Boolean = false,
    val snack: Snack? = null,
    /** Số em đã thêm trước lượt "Lưu n học sinh" này. */
    val addedBefore: Int = 0,
) {
    private val formFilled get() = form.name.isNotBlank() || form.phone.isNotBlank()

    /** Số em đã lưu trong lượt này. */
    val savedCount get() = form.added.size - addedBefore

    /** Số em sẽ lưu khi bấm "Lưu": các nháp + em đang nằm trong form (nháp bị dừng giữa chừng hoặc gõ tay). */
    val pendingCount get() = drafts.size + if (formFilled) 1 else 0

    val fromContacts get() = drafts.isNotEmpty() || (formSource != null && formFilled)

    /** Rời màn sẽ mất: còn nháp hoặc ô họ tên / SĐT đang có chữ. */
    val unsaved get() = drafts.isNotEmpty() || formFilled
}

/** [T06a] Nhập thủ công / chọn từ danh bạ: thêm học sinh vào lớp [classId], cùng luồng với onboarding bước 2. */
class AddStudentViewModel(api: OnboardingApi, plan: PlanClient, classId: String, today: () -> LocalDate = LocalDate::now) : ViewModel() {
    private val _state = MutableStateFlow(AddStudentUiState())
    val state: StateFlow<AddStudentUiState> = _state.asStateFlow()

    private var nextKey = 0

    val gate = PlanGate(plan, viewModelScope)

    /** Tên phụ huynh mặc định của lượt "Lưu n học sinh" chưa xong; `null` = không có lượt nào. */
    private var batch: ((String) -> String)? = null

    val adder = StudentAdder(
        api,
        viewModelScope,
        classId = { classId },
        form = { _state.value.form },
        setForm = { change -> _state.update { it.withForm(change(it.form)) } },
        snack = { s -> _state.update { it.copy(snack = s) } },
        gate = gate,
        today = today,
        waiting = { if (batch == null) 0 else _state.value.drafts.size },
        resume = { again -> batch?.let { saveRest(it, again) } ?: again() },
    )

    fun snackShown() = _state.update { it.copy(snack = null) }

    fun notify(snack: Snack) = _state.update { it.copy(snack = snack) }

    private fun AddStudentUiState.withForm(next: StudentsForm): AddStudentUiState {
        // Liên hệ không có số thì xóa tên có thể chỉ là để gõ lại tên.
        val cleared = next.name.isBlank() && next.phone.isBlank() && formSource?.phone != null
        return copy(form = next, formSource = formSource.takeUnless { cleared || next.added.size > form.added.size })
    }

    /** Liên hệ đã chọn (tên, số thô) thành nháp; số chuẩn hóa về 0xxx, số không đọc được thì bỏ. */
    fun addDrafts(contacts: List<Pair<String, String?>>) = edit { s ->
        val known = s.drafts.map { it.name to it.phone }.toSet()
        val fresh = contacts
            .map { (name, raw) -> name.trim().take(120) to normalizePhone(raw) }
            .filter { it.first.isNotEmpty() && it !in known }
            .distinct()
            .map { (name, phone) -> StudentDraft(nextKey++, name, phone) }
        s.copy(drafts = s.drafts + fresh)
    }

    fun renameDraft(key: Int, name: String) = edit { s ->
        s.copy(drafts = s.drafts.map { if (it.key == key) it.copy(name = name.take(120)) else it })
    }

    fun removeDraft(key: Int) = edit { s -> s.copy(drafts = s.drafts.filterNot { it.key == key }) }

    private fun edit(change: (AddStudentUiState) -> AddStudentUiState) {
        gate.edited()
        _state.update(change)
    }

    /**
     * Lưu lần lượt: em đang trong form trước, rồi từng nháp. Dừng ở em trùng tên, lỗi hoặc sai số (em đó nằm lại
     * trong form để sửa); bấm "Lưu" lần nữa thì chạy tiếp. [guardian] = "Phụ huynh của <tên>".
     */
    fun saveAll(guardian: (String) -> String) {
        if (_state.value.savingAll) return
        if (batch == null) _state.update { it.copy(addedBefore = it.form.added.size) }
        batch = guardian
        saveRest(guardian)
    }

    /** [first]: lệnh của em đang dở, chạy trước. */
    private fun saveRest(guardian: (String) -> String, first: (() -> Job?)? = null) {
        _state.update { it.copy(savingAll = true) }
        viewModelScope.launch {
            try {
                var again = first
                while (true) {
                    val s = _state.value
                    if (again == null && s.form.name.isBlank() && s.form.phone.isBlank()) {
                        val next = s.drafts.firstOrNull() ?: break
                        _state.update {
                            it.copy(
                                drafts = it.drafts.drop(1),
                                form = it.form.copy(name = next.name, phone = next.phone.orEmpty()),
                                formSource = next,
                            )
                        }
                    }
                    val before = _state.value.form.added.size
                    val job = if (again != null) again() else adder.add(guardian(_state.value.form.name.trim()))
                    again = null
                    job?.join() ?: break
                    if (_state.value.form.added.size == before) break
                }
            } finally {
                val left = _state.value.pendingCount > 0
                if (!left) batch = null
                gate.paused(SaveNote.Partly.takeIf { left })
                _state.update { it.copy(savingAll = false) }
            }
        }
    }
}
