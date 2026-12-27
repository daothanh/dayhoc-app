package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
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
import vn.dayhoc.app.teacher.onboarding.StudentCreation
import vn.dayhoc.app.teacher.onboarding.StudentsForm
import vn.dayhoc.app.teacher.onboarding.normalizePhone
import vn.dayhoc.app.teacher.plan.PlanClient
import vn.dayhoc.app.teacher.plan.PlanGate
import vn.dayhoc.app.teacher.plan.SaveNote

private const val MAX_PENDING = 200

/** Tên và số gốc của liên hệ (số đã chuẩn hóa): nhận ra người đã chọn dù giáo viên đã sửa tên. */
@Serializable
data class ContactSource(val name: String, val phone: String?)

/** Học sinh nháp lấy từ một liên hệ: tên sửa được trước khi lưu (US-1.4 AC2). [phoneCount]: liên hệ có mấy số khác nhau. */
@Serializable
data class StudentDraft(val key: Int, val source: ContactSource, val name: String = source.name, val phoneCount: Int = 1) {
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
    val saveStops: Int = 0,
    val snack: Snack? = null,
    /** Số em đã thêm trước lượt "Lưu n học sinh" này. */
    val addedBefore: Int = 0,
) {
    /** Số em đã lưu trong lượt này. */
    val savedCount get() = form.added.size - addedBefore

    val hasFormStudent get() = formSource != null || form.name.isNotBlank() || form.phone.isNotBlank()
    val canEditForm get() = hasFormStudent || drafts.size < MAX_PENDING

    /** Số em sẽ lưu khi bấm "Lưu": các nháp + em đang nằm trong form (nháp bị dừng giữa chừng hoặc gõ tay). */
    val pendingCount get() = drafts.size + if (hasFormStudent) 1 else 0

    /** Còn em từ danh bạ chưa lưu, kể cả em đang ở form: nút đáy là "Lưu". */
    val fromContacts get() = drafts.isNotEmpty() || formSource != null

    /** Rời màn sẽ mất: còn nháp hoặc ô họ tên / SĐT đang có chữ. */
    val unsaved get() = pendingCount > 0
}

/** Phần giữ lại khi hệ thống dừng app, gồm ID tạo hồ sơ của đúng tên và số trong form. */
@Serializable
private data class KeptStudents(
    val name: String,
    val phone: String,
    val added: List<AddedStudent>,
    val drafts: List<StudentDraft>,
    val formSource: ContactSource?,
    val addedSources: List<ContactSource> = emptyList(), // Đọc lại trạng thái cũ.
    val addedSourceRefs: List<KeptAddedSource> = emptyList(),
    val creation: StudentCreation? = null,
)

/** Liên hệ gốc trùng với em đã thêm thì chỉ lưu vị trí trong [KeptStudents.added]. */
@Serializable
private data class KeptAddedSource(val addedIndex: Int? = null, val source: ContactSource? = null)

/** [T06a] Nhập thủ công / chọn từ danh bạ: thêm học sinh vào lớp [classId], cùng luồng với onboarding bước 2. */
class AddStudentViewModel(
    api: OnboardingApi,
    plan: PlanClient,
    classId: String,
    private val saved: SavedStateHandle = SavedStateHandle(),
    today: () -> LocalDate = LocalDate::now,
) : ViewModel() {
    private val _state = MutableStateFlow(restore())
    val state: StateFlow<AddStudentUiState> = _state.asStateFlow()

    private var nextKey = (_state.value.drafts.maxOfOrNull { it.key } ?: -1) + 1

    val gate = PlanGate(plan, viewModelScope)

    /** Tên phụ huynh mặc định của lượt "Lưu n học sinh" chưa xong; `null` = không có lượt nào. */
    private var batch: ((String) -> String)? = null

    val adder = StudentAdder(
        api,
        viewModelScope,
        classId = { classId },
        form = { _state.value.form },
        setForm = { change -> update { it.withForm(change(it.form)) } },
        snack = { s -> _state.update { it.copy(snack = s) } },
        gate = gate,
        today = today,
        waiting = { if (batch == null) 0 else _state.value.drafts.size },
        resume = { again -> batch?.let { saveRest(it, again) } ?: again() },
    )

    fun snackShown() = _state.update { it.copy(snack = null) }

    fun notify(snack: Snack) = _state.update { it.copy(snack = snack) }

    private fun restore(): AddStudentUiState = try {
        saved.get<String>(KEPT)?.let { Json.decodeFromString<KeptStudents>(it) }
    } catch (e: IllegalArgumentException) {
        null
    }?.run {
        val sources = addedSources + addedSourceRefs.mapNotNull { ref ->
            ref.source ?: ref.addedIndex?.let(added::getOrNull)?.let { ContactSource(it.name, it.phone) }
        }
        AddStudentUiState(StudentsForm(name, phone, added = added, creation = creation), drafts, formSource, sources)
    } ?: AddStudentUiState()

    /** Mọi thay đổi cần giữ qua việc hệ thống dừng app đều đi qua đây. */
    private fun update(change: (AddStudentUiState) -> AddStudentUiState) {
        _state.update(change)
        saved[KEPT] = with(_state.value) {
            val addedIndices = form.added.withIndex().associate { (index, student) -> ContactSource(student.name, student.phone) to index }
            val refs = addedSources.map { source ->
                addedIndices[source]?.let { KeptAddedSource(addedIndex = it) } ?: KeptAddedSource(source = source)
            }
            Json.encodeToString(KeptStudents(form.name, form.phone, form.added, drafts, formSource, addedSourceRefs = refs, creation = form.creation))
        }
    }

    private fun AddStudentUiState.withForm(next: StudentsForm) = when {
        !canEditForm && (next.name.isNotBlank() || next.phone.isNotBlank()) -> this
        next.added.size > form.added.size -> copy(form = next, formSource = null, addedSources = addedSources + listOfNotNull(formSource))
        // Xóa cả tên lẫn số là bỏ em này, kể cả liên hệ vốn không có số.
        next.name.isBlank() && next.phone.isBlank() && (next.name != form.name || next.phone != form.phone) ->
            copy(form = next, formSource = null)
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
        if (!canPickMore()) return
        val s = _state.value
        val room = MAX_PENDING - s.pendingCount
        val known = (s.drafts.map { it.source } + s.addedSources + listOfNotNull(s.formSource)).toMutableSet()
        val repeated = mutableListOf<String>()
        val fresh = mutableListOf<StudentDraft>()
        var limitReached = false
        for (c in contacts) {
            val name = c.name.trim().take(120)
            if (name.isEmpty()) continue
            val phones = c.phones.mapNotNull(::normalizePhone).distinct()
            val source = ContactSource(name, phones.firstOrNull())
            when {
                !known.add(source) -> repeated += source.name
                fresh.size == room -> {
                    limitReached = true
                    break
                }
                else -> fresh += StudentDraft(nextKey++, source, phoneCount = phones.size)
            }
        }
        if (fresh.isNotEmpty()) edit { it.copy(drafts = fresh + it.drafts) }
        when {
            limitReached -> notify(Snack(R.string.contacts_pending_limit))
            repeated.size == 1 -> notify(Snack(R.string.contacts_already_one, args = repeated.toList()))
            repeated.isNotEmpty() -> notify(Snack(R.string.contacts_already_many, args = listOf(repeated.size)))
        }
    }

    fun canPickMore(): Boolean {
        if (_state.value.pendingCount < MAX_PENDING) return true
        notify(Snack(R.string.contacts_pending_limit))
        return false
    }

    fun renameDraft(key: Int, name: String) = edit { s ->
        s.copy(drafts = s.drafts.map { if (it.key == key) it.copy(name = name.take(120)) else it })
    }

    fun removeDraft(key: Int) = edit { s -> s.copy(drafts = s.drafts.filterNot { it.key == key }) }

    private fun edit(change: (AddStudentUiState) -> AddStudentUiState) {
        gate.edited()
        update(change)
    }

    /**
     * Lưu lần lượt: em đang trong form trước, rồi từng nháp. Dừng ở em trùng tên, lỗi hoặc sai số (em đó nằm lại
     * trong form để sửa); bấm "Lưu" lần nữa thì chạy tiếp. [guardian] = "Phụ huynh của <tên>".
     */
    fun saveAll(guardian: (String) -> String) {
        val current = _state.value
        if (current.savingAll || current.form.busy || current.form.readingPhone) return
        if (batch == null) _state.update { it.copy(addedBefore = it.form.added.size) }
        batch = guardian
        saveRest(guardian)
    }

    /** [first]: lệnh của em đang dở, chạy trước. */
    private fun saveRest(guardian: (String) -> String, first: (() -> Job?)? = null) {
        _state.update { it.copy(savingAll = true) }
        viewModelScope.launch {
            var stopped = false
            try {
                var again = first
                while (true) {
                    val s = _state.value
                    if (again == null && !s.hasFormStudent) {
                        val next = s.drafts.firstOrNull() ?: break
                        update {
                            it.copy(drafts = it.drafts.drop(1), form = it.form.copy(name = next.name, phone = next.phone.orEmpty()), formSource = next.source)
                        }
                    }
                    val before = _state.value.form.added.size
                    val job = if (again != null) again() else adder.add(guardian(_state.value.form.normalizedName))
                    again = null
                    job?.join()
                    if (_state.value.form.added.size == before) {
                        stopped = true
                        break
                    }
                }
            } finally {
                val left = _state.value.pendingCount > 0
                if (!left) batch = null
                gate.paused(SaveNote.Partly.takeIf { left })
                _state.update { it.copy(savingAll = false, saveStops = it.saveStops + if (stopped) 1 else 0) }
            }
        }
    }

    internal companion object {
        const val KEPT = "students"
    }
}
