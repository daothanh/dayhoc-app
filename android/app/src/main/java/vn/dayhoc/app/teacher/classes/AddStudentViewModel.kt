package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import vn.dayhoc.app.R
import vn.dayhoc.app.teacher.onboarding.AddedStudent
import vn.dayhoc.app.teacher.onboarding.OnboardingApi
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.onboarding.StudentAdder
import vn.dayhoc.app.teacher.onboarding.StudentsForm
import vn.dayhoc.app.teacher.onboarding.normalizePhone

/** Tên và số gốc của liên hệ (số đã chuẩn hóa): nhận ra người đã chọn dù giáo viên đã sửa tên. */
@Serializable
data class ContactSource(val name: String, val phone: String?)

/** Học sinh nháp lấy từ một liên hệ: tên sửa được trước khi lưu (US-1.4 AC2). [phoneCount]: liên hệ có mấy số khác nhau. */
@Serializable
data class StudentDraft(val key: Int, val name: String, val source: ContactSource, val phoneCount: Int = 1) {
    val phone get() = source.phone
}

data class AddStudentUiState(
    val form: StudentsForm = StudentsForm(),
    val drafts: List<StudentDraft> = emptyList(),
    /** Liên hệ của nháp đang nằm trong form (bị dừng giữa chừng). */
    val formSource: ContactSource? = null,
    /** Liên hệ của các em đã thêm xong ở màn này. */
    val addedSources: List<ContactSource> = emptyList(),
    /** Đang lưu lần lượt danh sách nháp. */
    val savingAll: Boolean = false,
    val snack: Snack? = null,
) {
    private val formFilled get() = form.name.isNotBlank() || form.phone.isNotBlank()

    /** Số em sẽ lưu khi bấm "Lưu": các nháp + em đang nằm trong form (nháp bị dừng giữa chừng hoặc gõ tay). */
    val pendingCount get() = drafts.size + if (formFilled) 1 else 0

    /** Còn em từ danh bạ chưa lưu, kể cả em đang ở form: nút đáy là "Lưu". */
    val fromContacts get() = drafts.isNotEmpty() || (formSource != null && formFilled)

    /** Rời màn sẽ mất: còn nháp hoặc ô họ tên / SĐT đang có chữ. */
    val unsaved get() = drafts.isNotEmpty() || formFilled
}

/**
 * Phần giữ lại khi hệ thống dừng app lúc bộ chọn liên hệ đang mở. Không giữ trạng thái đang gửi: lưu lại mà em đã được tạo
 * thì server báo trùng tên, giáo viên chọn đúng hồ sơ đó.
 */
@Serializable
private data class KeptStudents(
    val name: String,
    val phone: String,
    val added: List<AddedStudent>,
    val drafts: List<StudentDraft>,
    val formSource: ContactSource?,
    val addedSources: List<ContactSource>,
)

/** [T06a] Nhập thủ công / chọn từ danh bạ: thêm học sinh vào lớp [classId], cùng luồng với onboarding bước 2. */
class AddStudentViewModel(
    api: OnboardingApi,
    classId: String,
    private val saved: SavedStateHandle = SavedStateHandle(),
    today: () -> LocalDate = LocalDate::now,
) : ViewModel() {
    private val _state = MutableStateFlow(restore())
    val state: StateFlow<AddStudentUiState> = _state.asStateFlow()

    private var nextKey = (_state.value.drafts.maxOfOrNull { it.key } ?: -1) + 1

    val adder = StudentAdder(
        api,
        viewModelScope,
        classId = { classId },
        form = { _state.value.form },
        setForm = { change -> update { it.withForm(change(it.form)) } },
        snack = { s -> _state.update { it.copy(snack = s) } },
        today = today,
    )

    fun snackShown() = _state.update { it.copy(snack = null) }

    fun notify(snack: Snack) = _state.update { it.copy(snack = snack) }

    private fun restore(): AddStudentUiState = try {
        saved.get<String>(KEPT)?.let { Json.decodeFromString<KeptStudents>(it) }
    } catch (e: IllegalArgumentException) {
        null
    }?.run { AddStudentUiState(StudentsForm(name, phone, added = added), drafts, formSource, addedSources) } ?: AddStudentUiState()

    /** Mọi thay đổi cần giữ qua việc hệ thống dừng app đều đi qua đây. */
    private fun update(change: (AddStudentUiState) -> AddStudentUiState) {
        _state.update(change)
        saved[KEPT] = with(_state.value) {
            Json.encodeToString(KeptStudents(form.name, form.phone, form.added, drafts, formSource, addedSources))
        }
    }

    private fun AddStudentUiState.withForm(next: StudentsForm) = when {
        next.added.size > form.added.size -> copy(form = next, formSource = null, addedSources = addedSources + listOfNotNull(formSource))
        // Xóa cả tên lẫn số là bỏ em này. Liên hệ không có số thì có thể chỉ đang gõ lại tên.
        next.name.isBlank() && next.phone.isBlank() && formSource?.phone != null -> copy(form = next, formSource = null)
        else -> copy(form = next)
    }

    /** Đọc kết quả của bộ chọn rồi thêm vào nháp; đọc lỗi hoặc không có ai thì báo. */
    fun pick(read: suspend () -> List<PickedContact>) {
        viewModelScope.launch {
            val contacts = try {
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }.filter { it.name.isNotBlank() }
            if (contacts.isEmpty()) notify(Snack(R.string.contacts_read_failed)) else addDrafts(contacts)
        }
    }

    /** Liên hệ vừa chọn thành nháp, nằm trên cùng. Mỗi người một nháp với số đầu tiên; người đã chọn trước đó thì chỉ báo. */
    fun addDrafts(contacts: List<PickedContact>) {
        val s = _state.value
        val known = (s.drafts.map { it.source } + s.addedSources + listOfNotNull(s.formSource)).toMutableSet()
        val repeated = mutableListOf<String>()
        val fresh = contacts.mapNotNull { c ->
            val phones = c.phones.mapNotNull(::normalizePhone).distinct()
            val source = ContactSource(c.name.trim().take(120), phones.firstOrNull())
            if (known.add(source)) {
                StudentDraft(nextKey++, source.name, source, phones.size)
            } else {
                repeated += source.name
                null
            }
        }
        update { it.copy(drafts = fresh + it.drafts) }
        when (repeated.size) {
            0 -> Unit
            1 -> notify(Snack(R.string.contacts_already_one, args = repeated.toList()))
            else -> notify(Snack(R.string.contacts_already_many, args = listOf(repeated.size)))
        }
    }

    fun renameDraft(key: Int, name: String) = update { s ->
        s.copy(drafts = s.drafts.map { if (it.key == key) it.copy(name = name.take(120)) else it })
    }

    fun removeDraft(key: Int) = update { s -> s.copy(drafts = s.drafts.filterNot { it.key == key }) }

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
                    if (s.form.name.isBlank() && s.form.phone.isBlank()) {
                        val next = s.drafts.firstOrNull() ?: break
                        update {
                            it.copy(drafts = it.drafts.drop(1), form = it.form.copy(name = next.name, phone = next.phone.orEmpty()), formSource = next.source)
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

    internal companion object {
        const val KEPT = "students"
    }
}
