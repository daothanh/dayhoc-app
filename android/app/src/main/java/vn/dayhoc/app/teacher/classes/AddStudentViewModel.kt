package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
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

/** Học sinh nháp lấy từ một liên hệ: tên sửa được trước khi lưu (US-1.4 AC2). */
data class StudentDraft(val key: Int, val name: String, val phone: String?)

data class AddStudentUiState(
    val form: StudentsForm = StudentsForm(),
    val drafts: List<StudentDraft> = emptyList(),
    /** Đang lưu lần lượt danh sách nháp. */
    val savingAll: Boolean = false,
    val snack: Snack? = null,
) {
    /** Số em sẽ lưu khi bấm "Lưu": các nháp + em đang nằm trong form (nháp bị dừng giữa chừng hoặc gõ tay). */
    val pendingCount get() = drafts.size + if (form.name.isNotBlank()) 1 else 0

    /** Rời màn sẽ mất: còn nháp hoặc ô họ tên / SĐT đang có chữ. */
    val unsaved get() = drafts.isNotEmpty() || form.name.isNotBlank() || form.phone.isNotBlank()
}

/** [T06a] Nhập thủ công / chọn từ danh bạ: thêm học sinh vào lớp [classId], cùng luồng với onboarding bước 2. */
class AddStudentViewModel(api: OnboardingApi, classId: String, today: () -> LocalDate = LocalDate::now) : ViewModel() {
    private val _state = MutableStateFlow(AddStudentUiState())
    val state: StateFlow<AddStudentUiState> = _state.asStateFlow()

    private var nextKey = 0

    val adder = StudentAdder(
        api,
        viewModelScope,
        classId = { classId },
        form = { _state.value.form },
        setForm = { change -> _state.update { it.copy(form = change(it.form)) } },
        snack = { s -> _state.update { it.copy(snack = s) } },
        today = today,
    )

    fun snackShown() = _state.update { it.copy(snack = null) }

    fun notify(snack: Snack) = _state.update { it.copy(snack = snack) }

    /** Liên hệ đã chọn (tên, số thô) thành nháp; số chuẩn hóa về 0xxx, số không đọc được thì bỏ. */
    fun addDrafts(contacts: List<Pair<String, String?>>) = _state.update { s ->
        val known = s.drafts.map { it.name to it.phone }.toSet()
        val fresh = contacts
            .map { (name, raw) -> name.trim().take(120) to normalizePhone(raw) }
            .filter { it.first.isNotEmpty() && it !in known }
            .distinct()
            .map { (name, phone) -> StudentDraft(nextKey++, name, phone) }
        s.copy(drafts = s.drafts + fresh)
    }

    fun renameDraft(key: Int, name: String) = _state.update { s ->
        s.copy(drafts = s.drafts.map { if (it.key == key) it.copy(name = name.take(120)) else it })
    }

    fun removeDraft(key: Int) = _state.update { s -> s.copy(drafts = s.drafts.filterNot { it.key == key }) }

    /**
     * Lưu lần lượt: em đang trong form trước, rồi từng nháp. Dừng ở em trùng tên, lỗi hoặc sai số (em đó nằm lại
     * trong form để sửa); bấm "Lưu" lần nữa thì chạy tiếp. [guardian] = "Phụ huynh của <tên>".
     */
    fun saveAll(guardian: (String) -> String) {
        if (_state.value.savingAll) return
        _state.update { it.copy(savingAll = true) }
        viewModelScope.launch {
            try {
                while (true) {
                    val s = _state.value
                    if (s.form.name.isBlank()) {
                        val next = s.drafts.firstOrNull() ?: break
                        _state.update {
                            it.copy(drafts = it.drafts.drop(1), form = it.form.copy(name = next.name, phone = next.phone.orEmpty()))
                        }
                    }
                    val before = _state.value.form.added.size
                    adder.add(guardian(_state.value.form.name.trim()))?.join() ?: break
                    if (_state.value.form.added.size == before) break
                }
            } finally {
                _state.update { it.copy(savingAll = false) }
            }
        }
    }
}
