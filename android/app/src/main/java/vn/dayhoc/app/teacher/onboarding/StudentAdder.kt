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
import vn.dayhoc.app.teacher.plan.LimitKind
import vn.dayhoc.app.teacher.plan.PlanGate
import vn.dayhoc.app.teacher.plan.SaveNote
import vn.dayhoc.app.teacher.plan.isPlanLimit
import vn.dayhoc.app.teacher.plan.planLimit
import vn.dayhoc.app.teacher.plan.waitInProgress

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
    private val gate: PlanGate,
    /** Hôm nay theo múi giờ tenant. */
    private val today: () -> LocalDate,
    /** Số em khác còn chờ lưu trong cùng lượt. */
    private val waiting: () -> Int = { 0 },
    /** Vừa có Pro: chạy lại lệnh của em đang dở, rồi lưu nốt các em còn chờ. */
    private val resume: (again: () -> Job?) -> Unit = { it() },
) {
    private val keys = IdempotencyKeys()

    /** Học viên đang chờ ghi danh trong phiên này. */
    private var pendingStudent: AddedStudent? = null
    private var pendingStudentId: String? = null

    /** Ngày vào lớp giáo viên đã đồng ý cho em đang chờ; `null` = hôm nay. */
    private var pendingJoinedOn: LocalDate? = null
    private var guardianName: String = ""

    /** Hồ sơ đã tạo nhưng bị chặn khi vào lớp; dùng lại nếu gửi đúng form này. */
    private data class LimitedEnrollment(
        val classId: String,
        val name: String,
        val phone: String?,
        val existingStudentId: String?,
        val student: AddedStudent?,
        val joinedOn: LocalDate?,
    )

    private var limitedEnrollment: LimitedEnrollment? = null

    /** Không còn học viên đang tạo dở hay chờ ghi danh. */
    val idle get() = !form().busy && !form().readingPhone && pendingStudentId == null

    fun update(name: String? = null, phone: String? = null) {
        val current = form()
        val next = current.copy(name = name ?: current.name, phone = phone ?: current.phone)
        if (current.busy || current.enrollFailed || next == current) return
        val sameStudent = next.normalizedName == current.normalizedName && next.normalizedPhone == current.normalizedPhone
        if (!sameStudent) limitedEnrollment = null
        gate.edited()
        setForm { next.copy(creation = current.creation.takeIf { sameStudent }) }
    }

    /** Số chọn từ danh bạ; liên hệ không có số dùng được thì báo, vẫn gõ tay được. */
    suspend fun pickedPhone(read: suspend () -> String?) {
        val before = form()
        if (before.busy || before.enrollFailed || before.readingPhone) return
        val reading = before.copy(readingPhone = true)
        setForm { reading }
        try {
            val phone = normalizePhone(read())
            if (form() != reading) return
            if (phone == null) snack(Snack(R.string.contacts_no_phone)) else update(phone = phone)
        } finally {
            setForm { it.copy(readingPhone = false) }
        }
    }

    fun contactsUnavailable() = snack(Snack(R.string.contacts_no_app))

    /**
     * [guardian] = "Phụ huynh của <tên>": form chỉ hỏi SĐT (Figma B08). Trả về việc đang gửi để chờ xong
     * (lưu lần lượt danh sách nháp); `null` khi không gửi (đang bận, còn em chờ ghi danh, form sai).
     */
    fun add(guardian: String, confirmNew: Boolean = false): Job? {
        val f = form()
        val classId = classId() ?: return null
        // Chờ đọc số xong; còn học viên đã tạo mà chưa ghi danh thì xử lý xong (Thử lại) rồi mới thêm em khác.
        if (f.busy || f.readingPhone || pendingStudentId != null) return null
        val phone = f.normalizedPhone
        if (f.name.isBlank() || (f.phone.isNotBlank() && phone?.let(::isValidPhone) != true)) {
            setForm { it.copy(showErrors = true) }
            return null
        }
        val limited = limitedEnrollment
        limitedEnrollment = null
        val limitedId = limited?.existingStudentId ?: f.creation?.takeIf { it.created }?.id
        if (limited != null && limitedId != null && limited.classId == classId && limited.name == f.normalizedName && limited.phone == phone) {
            pendingStudentId = limitedId
            pendingStudent = limited.student
            pendingJoinedOn = limited.joinedOn
            gate.edited()
            setForm { it.copy(busy = true, showErrors = false, duplicates = null) }
            return scope.launch { enroll() }
        }
        guardianName = guardian
        val creation = f.creation ?: StudentCreation(UUID.randomUUID().toString())
        val id = creation.id
        val body = CreateStudentRequest(
            id = id,
            fullName = f.normalizedName,
            guardians = phone?.let { listOf(GuardianInput(guardian, "guardian", it)) },
            confirmNew = if (confirmNew) true else null,
        )
        gate.edited()
        setForm { it.copy(busy = true, showErrors = false, duplicates = null, creation = creation) }
        return scope.launch {
            val created = if (creation.created) StudentDto(id, body.fullName) else try {
                keys.run("student", body) { key -> waitInProgress { apiCall { api.createStudent(key, body) } } }
            } catch (e: ApiError) {
                val duplicates = (e as? ApiError.Http)?.takeIf { it.code == ApiError.STUDENT_POSSIBLE_DUPLICATE }?.let(::candidates)
                val own = duplicates?.firstOrNull { it.id == id }
                when {
                    // Server kiểm trùng tên trước khi chèn: nếu thấy đúng ID đang gửi thì hồ sơ đã được tạo.
                    own != null -> StudentDto(own.id, own.fullName)
                    // Lần trước lỗi mạng nhưng server đã tạo học viên với id này: ghi danh tiếp, không tạo thêm.
                    f.creation != null && e is ApiError.Http && e.code == ApiError.CONFLICT_STALE -> StudentDto(id, body.fullName)
                    duplicates != null -> {
                        pause()
                        setForm { it.copy(busy = false, duplicates = duplicates) }
                        return@launch
                    }
                    isPlanLimit(e) -> {
                        // Server chưa tạo hồ sơ: lần gửi sau là hồ sơ mới.
                        setForm { it.copy(creation = null) }
                        overLimit(e) { add(guardian, confirmNew) }
                        return@launch
                    }
                    else -> {
                        setForm { it.copy(busy = false, creation = it.creation.takeIf { e.retryable }) }
                        failed(e)
                        return@launch
                    }
                }
            }
            if (!creation.created) setForm { it.copy(creation = StudentCreation(created.id, created = true)) }
            pendingStudentId = created.id
            pendingStudent = AddedStudent(created.fullName, phone)
            enroll()
        }
    }

    /** "Đúng, là em này": ghi danh hồ sơ có sẵn, không tạo mới. */
    fun pickExisting(candidate: StudentCandidate) {
        if (form().busy || form().readingPhone || pendingStudentId != null) return
        pendingStudentId = candidate.id
        pendingStudent = AddedStudent(candidate.fullName, form().normalizedPhone)
        setForm { it.copy(duplicates = null, busy = true, creation = null) }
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

    /** "Để sau": thôi em này, phần đã nhập còn nguyên; lưu lại đúng tên và số thì chỉ ghi danh hồ sơ đã có. */
    fun dismissBlocked() {
        keepLimited()
        setForm { it.copy(blocked = null) }
    }

    /** Hồ sơ đã có mà chưa vào được lớp: nhớ theo form hiện tại để [add] dùng lại, không tạo trùng. */
    private fun keepLimited() {
        val classId = classId()
        val studentId = pendingStudentId
        if (classId != null && studentId != null) {
            val f = form()
            val existingId = studentId.takeUnless { f.creation?.id == it }
            limitedEnrollment = LimitedEnrollment(classId, f.normalizedName, f.normalizedPhone, existingId, pendingStudent, pendingJoinedOn)
        }
        forgetPending()
    }

    private suspend fun overLimit(e: ApiError, again: () -> Job?) {
        val saveNow = gate.open(planLimit(e, LimitKind.Student, unsaved = waiting() + 1)) { resume(again) }
        setForm { it.copy(busy = false) }
        if (saveNow) again()?.join()
    }

    private fun failed(e: ApiError) {
        val reason = studentError(e)
        if (!gate.failed(e, reason)) snack(reason)
    }

    /** Dừng lại hỏi giáo viên giữa lúc tự lưu. */
    private fun pause() = gate.paused(SaveNote.Partly.takeIf { waiting() > 0 })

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
            keys.run("enroll", classId to body) { key -> waitInProgress { apiCall { api.enroll(classId, key, body) } } }
        } catch (e: ApiError) {
            val dateError = (e as? ApiError.Http)?.takeIf { "joinedOn" in it.errors }?.firstFieldError()
            if (e.retryable) {
                pause()
                setForm { it.copy(busy = false, enrollFailed = true) }
            } else if (dateError != null) {
                // Đã gửi lại với ngày đề nghị mà vẫn bị chặn: chỉ báo, không đề nghị nữa.
                pause()
                val from = if (pendingJoinedOn == null) earliestJoin(dateError, today()) else null
                setForm { it.copy(busy = false, enrollFailed = false, blocked = EnrollBlock(dateError, from)) }
            } else if (isPlanLimit(e)) {
                keepLimited()
                overLimit(e) { add(guardianName) }
            } else {
                // Server từ chối hẳn (lớp đã lưu trữ…): báo lý do, thôi giữ em này để thêm em khác.
                forgetPending()
                setForm { it.copy(busy = false, enrollFailed = false) }
                failed(e)
            }
            return
        }
        val added = pendingStudent
        forgetPending()
        // Thêm xong: form trống cho học viên tiếp theo.
        setForm { StudentsForm(added = it.added + listOfNotNull(added)) }
        // Chưa tới ngày thì danh sách lớp chưa có em: nói rõ để giáo viên không thêm lại.
        val joinedOn = enrolled.joinedOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val pro = waiting() == 0 && gate.saved()
        if (added != null && joinedOn != null && joinedOn > today()) {
            val message = if (pro) R.string.plan_saved_student_from else R.string.student_joins_from
            snack(Snack(message, args = listOf(added.name, DAY_MONTH.format(joinedOn))))
        } else if (pro) {
            snack(Snack(R.string.plan_saved_student))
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
