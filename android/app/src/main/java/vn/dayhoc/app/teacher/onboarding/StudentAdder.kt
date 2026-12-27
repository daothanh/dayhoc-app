package vn.dayhoc.app.teacher.onboarding

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

/**
 * Thêm từng học viên vào một lớp: `POST /students` (id do app sinh, hỏi lại khi trùng họ tên) rồi
 * `POST /classes/{id}/enrollments`. Dùng chung cho onboarding bước 2 (B08) và [T06a] nhập thủ công.
 * Form nằm trong state của ViewModel gọi; [form]/[setForm] đọc và ghi phần đó.
 */
class StudentAdder(
    private val api: OnboardingApi,
    private val scope: CoroutineScope,
    private val classId: () -> String?,
    private val form: () -> StudentsForm,
    private val setForm: ((StudentsForm) -> StudentsForm) -> Unit,
    private val snack: (Snack) -> Unit,
    /** Hôm nay theo múi giờ tenant. */
    private val today: () -> LocalDate,
) {
    private val keys = IdempotencyKeys()

    /** Học viên đang tạo (id do app sinh) và học viên đã tạo chờ ghi danh. */
    private var draftStudentId: String? = null
    private var pendingStudent: AddedStudent? = null
    private var pendingStudentId: String? = null

    /** Ngày vào lớp giáo viên đã đồng ý cho em đang chờ; `null` = hôm nay. */
    private var pendingJoinedOn: LocalDate? = null
    private var guardianName: String = ""

    /** Không còn học viên đang tạo dở hay chờ ghi danh. */
    val idle get() = !form().busy && pendingStudentId == null

    fun update(name: String? = null, phone: String? = null) = setForm {
        it.copy(name = name ?: it.name, phone = phone ?: it.phone)
    }

    /** Số chọn từ danh bạ; liên hệ không có số dùng được thì báo, vẫn gõ tay được. */
    fun pickedPhone(raw: String?) {
        val phone = normalizePhone(raw)
        if (phone == null) snack(Snack(R.string.contacts_no_phone)) else update(phone = phone)
    }

    fun contactsUnavailable() = snack(Snack(R.string.contacts_no_app))

    /**
     * [guardian] = "Phụ huynh của <tên>": form chỉ hỏi SĐT (Figma B08). Trả về việc đang gửi để chờ xong
     * (lưu lần lượt danh sách nháp); `null` khi không gửi (đang bận, còn em chờ ghi danh, form sai).
     */
    fun add(guardian: String, confirmNew: Boolean = false): Job? {
        val f = form()
        // Còn học viên đã tạo mà chưa ghi danh: xử lý xong (Thử lại) rồi mới thêm em khác.
        if (f.busy || classId() == null || pendingStudentId != null) return null
        val phone = f.phone.takeIf { it.isNotBlank() }?.let(::normalizePhone)
        if (f.name.isBlank() || (f.phone.isNotBlank() && phone?.let(::isValidPhone) != true)) {
            setForm { it.copy(showErrors = true) }
            return null
        }
        guardianName = guardian
        val retry = draftStudentId != null
        val id = draftStudentId ?: UUID.randomUUID().toString().also { draftStudentId = it }
        val body = CreateStudentRequest(
            id = id,
            fullName = f.name.trim(),
            guardians = phone?.let { listOf(GuardianInput(guardian, "guardian", it)) },
            confirmNew = if (confirmNew) true else null,
        )
        setForm { it.copy(busy = true, showErrors = false, duplicates = null) }
        return scope.launch {
            val created = try {
                keys.run("student", body) { apiCall { api.createStudent(it, body) } }
            } catch (e: ApiError) {
                when {
                    // Lần trước lỗi mạng nhưng server đã tạo học viên với id này: ghi danh tiếp, không tạo thêm.
                    retry && e is ApiError.Http && e.code == ApiError.CONFLICT_STALE -> StudentDto(id, body.fullName)
                    e is ApiError.Http && e.code == ApiError.STUDENT_POSSIBLE_DUPLICATE -> {
                        setForm { it.copy(busy = false, duplicates = candidates(e)) }
                        return@launch
                    }
                    else -> {
                        if (!e.retryable) draftStudentId = null
                        setForm { it.copy(busy = false) }
                        snack(studentError(e))
                        return@launch
                    }
                }
            }
            draftStudentId = null
            pendingStudentId = created.id
            pendingStudent = AddedStudent(created.fullName, phone)
            enroll()
        }
    }

    /** "Đúng, là em này": ghi danh hồ sơ có sẵn, không tạo mới. */
    fun pickExisting(candidate: StudentCandidate) {
        if (form().busy || pendingStudentId != null) return
        draftStudentId = null
        pendingStudentId = candidate.id
        pendingStudent = AddedStudent(candidate.fullName, form().normalizedPhone)
        setForm { it.copy(duplicates = null, busy = true) }
        scope.launch { enroll() }
    }

    fun confirmNew() {
        add(guardianName, confirmNew = true)
    }

    fun dismissDuplicates() = setForm { it.copy(duplicates = null) }

    fun retryEnroll() {
        if (pendingStudentId == null || form().busy) return
        setForm { it.copy(busy = true, enrollFailed = false) }
        scope.launch { enroll() }
    }

    /** "Cho vào lớp từ 01/01": gửi lại với ngày đề nghị; nội dung đổi nên khóa cũng mới. */
    fun joinLater() {
        val from = form().blocked?.from ?: return
        pendingJoinedOn = from
        setForm { it.copy(blocked = null, busy = true) }
        scope.launch { enroll() }
    }

    /** "Để sau": thôi em này, phần đã nhập còn nguyên. */
    fun dismissBlocked() {
        forgetPending()
        setForm { it.copy(blocked = null) }
    }

    private fun forgetPending() {
        pendingStudentId = null
        pendingStudent = null
        pendingJoinedOn = null
    }

    private suspend fun enroll() {
        val classId = classId()
        val studentId = pendingStudentId
        if (classId == null || studentId == null) {
            setForm { it.copy(busy = false) }
            return
        }
        val body = EnrollRequest(studentId, pendingJoinedOn?.toString())
        val enrolled = try {
            keys.run("enroll", classId to body) { apiCall { api.enroll(classId, it, body) } }
        } catch (e: ApiError) {
            val dateError = (e as? ApiError.Http)?.takeIf { "joinedOn" in it.errors }?.firstFieldError()
            if (e.retryable) {
                setForm { it.copy(busy = false, enrollFailed = true) }
            } else if (dateError != null) {
                // Đã gửi lại với ngày đề nghị mà vẫn bị chặn: chỉ báo, không đề nghị nữa.
                val from = if (pendingJoinedOn == null) earliestJoin(dateError, today()) else null
                setForm { it.copy(busy = false, enrollFailed = false, blocked = EnrollBlock(dateError, from)) }
            } else {
                // Server từ chối hẳn (hết hạn mức gói, lớp đã lưu trữ…): báo lý do, thôi giữ em này để thêm em khác.
                forgetPending()
                setForm { it.copy(busy = false, enrollFailed = false) }
                snack(studentError(e))
            }
            return
        }
        val added = pendingStudent
        forgetPending()
        // Thêm xong: form trống cho học viên tiếp theo.
        setForm { StudentsForm(added = it.added + listOfNotNull(added)) }
        // Chưa tới ngày thì danh sách lớp chưa có em: nói rõ để giáo viên không thêm lại.
        val joinedOn = enrolled.joinedOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (added != null && joinedOn != null && joinedOn > today()) {
            snack(Snack(R.string.student_joins_from, args = listOf(added.name, DAY_MONTH.format(joinedOn))))
        }
    }

    private fun candidates(e: ApiError.Http): List<StudentCandidate> = try {
        (e.details["candidates"] as? JsonArray)
            ?.map { candidateJson.decodeFromJsonElement(StudentCandidate.serializer(), it) }
            .orEmpty()
    } catch (ex: IllegalArgumentException) {
        emptyList()
    }

    private fun studentError(e: ApiError): Snack = when {
        e is ApiError.Http && e.code == ApiError.PLAN_LIMIT_EXCEEDED -> Snack(R.string.students_error_limit)
        e is ApiError.Http && e.code == ApiError.READONLY_PLAN_LIMIT -> Snack(R.string.class_settings_read_only)
        e is ApiError.Http && e.httpStatus == 422 -> e.firstFieldError()?.let { Snack(text = it) }
            ?: Snack(R.string.onboarding_error_validation)
        else -> Snack(
            when {
                e == ApiError.Network || e == ApiError.Timeout -> R.string.error_network
                e is ApiError.Http && e.httpStatus == 409 -> R.string.onboarding_error_busy
                else -> R.string.onboarding_error_generic
            },
        )
    }

    private companion object {
        val candidateJson = Json { ignoreUnknownKeys = true }
    }
}

internal val DAY_MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM")
