package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.attendance.PendingAttendance
import vn.dayhoc.app.teacher.attendance.WaitingSession
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.plan.LimitKind
import vn.dayhoc.app.teacher.plan.PlanClient
import vn.dayhoc.app.teacher.plan.PlanGate
import vn.dayhoc.app.teacher.plan.isPlanLimit
import vn.dayhoc.app.teacher.plan.planLimit
import vn.dayhoc.app.teacher.plan.waitInProgress

sealed interface ChangeProblem {
    data object SaveFailed : ChangeProblem

    /** Mất phản hồi: bấm lại thì gửi lại cùng khóa. */
    data object Unsure : ChangeProblem
    data object RateLimited : ChangeProblem

    /** Máy khác vừa đổi hồ sơ; form đã tải lại, lệnh vẫn còn hợp. */
    data object Conflict : ChangeProblem

    /** Học lại vượt số học sinh của gói, biết ngay lúc xem trước. */
    data object PlanLimit : ChangeProblem

    /** Lớp định học lại vừa thành chỉ đọc. */
    data object ReadOnlyClass : ChangeProblem

    /** Lớp chuyển tới vừa lưu trữ, thành chỉ đọc hoặc đã có em: danh sách đã tải lại, phải chọn lại. */
    data class ClassChanged(val name: String) : ChangeProblem
    data class Rejected(val message: String) : ChangeProblem
}

data class StudentChangeUiState(
    val kind: String,
    /** Lớp muốn rời, khi rời lớp hoặc chuyển lớp. */
    val enrollmentId: String? = null,
    /** Hồ sơ vừa tải; `null` = đang tải, trừ khi [loadFailed]. */
    val profile: StudentProfileDto? = null,
    val loadFailed: Boolean = false,
    /** Lớp để học lại hoặc chuyển tới; `null` = không phải chọn lớp (lệnh khác, và học lại từ tạm nghỉ). */
    val classes: List<ReturnClass>? = null,
    val classId: String? = null,
    /** Công tắc "Giữ giảm trừ" khi chuyển lớp; chỉ có nghĩa khi [asksDiscounts]. */
    val keepDiscounts: Boolean = true,
    /** Đang tạm nghỉ mà lớp giữ chỗ chỉ đọc: chưa học lại được. */
    val lockedClass: String? = null,
    /** Ngày đang chọn; `null` = chưa có ngày mặc định của server. */
    val date: LocalDate? = null,
    /** Giáo viên đã tự chọn ngày. */
    val datePicked: Boolean = false,
    val earliestOn: String? = null,
    val latestOn: String? = null,
    val dateBlock: DateBlock? = null,
    /** Đổi lớp làm ngày đang chọn hết hợp lệ nên về mặc định. */
    val dateMoved: Boolean = false,
    val previewing: Boolean = false,
    val previewFailed: Boolean = false,
    /** Bản xem trước của ngày, lớp và lựa chọn giữ giảm trừ hiện tại. */
    val impact: StudentChangeImpactDto? = null,
    val reason: LeaveReason? = null,
    val reasonText: String = "",
    val showErrors: Boolean = false,
    /** Điểm danh có em còn trên máy, từ [date] trở đi: phải gửi trước. */
    val waiting: List<WaitingSession> = emptyList(),
    /** Ngày các buổi cũ hơn [date] mà chưa gửi được. */
    val missing: List<LocalDate> = emptyList(),
    val sending: Boolean = false,
    val sendFailed: Boolean = false,
    /** Hộp xác nhận đang mở. */
    val confirming: Boolean = false,
    val saving: Boolean = false,
    /** Có lần gửi mất phản hồi: lệnh có thể đã vào server. */
    val unsure: Boolean = false,
    val problem: ChangeProblem? = null,
    val result: EditResult? = null,
) {
    val name get() = profile?.fullName.orEmpty()
    val picked get() = classes?.firstOrNull { it.classId == classId }
    val leaving get() = profile?.enrollments?.firstOrNull { it.enrollmentId == enrollmentId }
    val leavingName get() = leaving?.className

    /** Giảm trừ em đang có ở lớp sắp chuyển đi. */
    val discounts get() = if (kind == ChangeKind.TRANSFER) leaving?.feeOverride?.discounts.orEmpty() else emptyList()

    val asksDiscounts get() = discounts.isNotEmpty() && picked?.keepsDiscounts == true
    val reasonRequired get() = kind == ChangeKind.LEAVE
    val reasonMissing get() = reasonRequired && (reason == null || (reason == LeaveReason.Other && reasonText.isBlank()))
    val locked get() = saving || sending || result != null
    val dirty get() = datePicked || classId != null || reason != null || reasonText.isNotBlank()
    val unsaved get() = dirty || unsure

    /** Số xem trước đúng với ngày đang chọn và không còn điểm danh chặn. */
    val ready get() = impact != null && !previewing && waiting.isEmpty() && dateBlock == null

    /** Vượt gói nên server chưa trả ngày và học phí: nút vẫn bấm được để xem trước lại (P25). */
    val overLimit get() = problem == ChangeProblem.PlanLimit && impact == null && !previewing
    val canSubmit get() = !locked && lockedClass == null && (ready || overLimit) && problem != ChangeProblem.ReadOnlyClass
}

/**
 * [T07h] nghỉ hẳn, tạm nghỉ, rời lớp, [T07i] học lại và [T07d] chuyển lớp. Ngày, khoảng ngày, nợ và học phí dự kiến đều do server tính (`dryRun`);
 * nghỉ hẳn, rời lớp và chuyển lớp còn hỏi lại bằng số vừa tính lại. Máy còn điểm danh của em từ ngày hiệu lực thì phải gửi trước (C9).
 */
class StudentChangeViewModel(
    private val api: ClassesApi,
    private val attendance: PendingAttendance,
    plan: PlanClient,
    private val studentId: String,
    private val kind: String,
    enrollmentId: String? = null,
    /** Chữ của lý do có sẵn, để gửi server. */
    private val label: (Int) -> String,
) : ViewModel() {
    private val _state = MutableStateFlow(StudentChangeUiState(kind, enrollmentId))
    val state: StateFlow<StudentChangeUiState> = _state.asStateFlow()

    private val keys = IdempotencyKeys()
    val gate = PlanGate(plan, viewModelScope)

    /** 402 của lần xem trước gần nhất, để lấy số cho hộp thoại. */
    private var overLimit: ApiError? = null

    /** [form] theo học phí tải muộn, còn [sent] giữ nguyên để gửi lại cùng khóa. */
    private data class LostChange(val sent: StudentChangeRequest, val form: StudentChangeRequest = sent)
    private var lost: LostChange? = null

    /** Xem trước vừa bị từ chối và đã tự tải lại hoặc tính lại: bị lần nữa thì dừng, chờ "Thử lại", không lặp mãi. */
    private var reloaded = false

    /** Tải hồ sơ hoặc xem trước; lần mới hủy lần cũ nên kết quả muộn không ghi đè. */
    private var job: Job? = null

    init {
        load()
    }

    fun load() = load(null)

    private fun load(problem: ChangeProblem?) {
        if (_state.value.saving || _state.value.sending) return
        job?.cancel()
        _state.update { it.copy(loadFailed = false, previewing = false, impact = null, confirming = false) }
        job = viewModelScope.launch {
            try {
                reload(problem)
            } catch (e: ApiError) {
                ensureActive()
                if (!gone(e)) _state.update { it.copy(profile = null, loadFailed = true) }
            }
        }
    }

    /** Lệnh không còn hợp với hồ sơ vừa tải thì về T07 kèm câu báo. */
    private suspend fun reload(problem: ChangeProblem?) {
        val p = apiCall { api.studentProfile(studentId) }
        currentCoroutineContext().ensureActive()
        if (!changeAllowed(p, kind, _state.value.enrollmentId)) {
            // Lần gửi mất phản hồi có thể chính là thay đổi này: chỉ tải lại, T07 cho biết.
            val result = if (lost != null) EditResult.Unknown else EditResult.Done(Snack(R.string.change_conflict, args = listOf(p.fullName)))
            _state.update { it.copy(result = result) }
            return
        }
        var classes: List<ReturnClass>? = null
        var lockedClass: String? = null
        if (kind == ChangeKind.TRANSFER) {
            val studying = currentEnrollments(p)
            classes = returnClasses(
                apiCall { api.list("active") }.items, studiedClasses(p),
                leaving = studying.first { it.enrollmentId == _state.value.enrollmentId }.classId, studying = studying.map { it.classId }.toSet(),
            )
        } else if (kind == ChangeKind.RETURN) {
            if (p.status == "left") {
                classes = returnClasses(apiCall { api.list("active") }.items, p.pastEnrollments)
            } else {
                // Không tải được danh sách lớp thì thôi: server vẫn từ chối khi có lớp chỉ đọc.
                val readOnly = try {
                    apiCall { api.list("active") }.items.filter { it.readOnly }.map { it.id }.toSet()
                } catch (e: ApiError) {
                    emptySet()
                }
                lockedClass = currentEnrollments(p).filter { it.classId in readOnly }.joinToString { it.className }.ifEmpty { null }
            }
        }
        currentCoroutineContext().ensureActive()
        _state.update { s ->
            s.copy(
                profile = p, classes = classes, lockedClass = lockedClass,
                classId = s.classId?.takeIf { id -> problem !is ChangeProblem.ClassChanged && classes?.any { it.classId == id && it.open } == true },
                impact = null, dateBlock = null, previewFailed = false,
                problem = problem,
            )
        }
        classes?.forEach(::loadFee)
        preview(_state.value.date, fallback = true)
    }

    /** Học phí của lớp chỉ để giáo viên dễ chọn: lỗi thì hàng đó không ghi. */
    private fun loadFee(c: ReturnClass) {
        if (!c.open) return
        viewModelScope.launch {
            val detail = try {
                apiCall { api.get(c.classId) }
            } catch (e: ApiError) {
                return@launch
            }
            val s = _state.value
            val classes = s.classes ?: return@launch
            // Tải lại danh sách hoặc lỗi 422 đã thay hàng này bằng dữ liệu mới hơn.
            if (classes.none { it === c } || (s.picked === c && s.saving)) return@launch
            val next = s.copy(classes = classes.map { if (it === c) it.copy(detail = detail, noFee = detail.feeType == null) else it })
            _state.value = next
            val before = request(s, s.date, dryRun = false)
            val after = request(next, next.date, dryRun = false)
            if (before != after) {
                val retry = lost
                if (retry != null && retry.form == before) {
                    lost = retry.copy(form = after)
                } else if (!s.sending) {
                    startPreview(next.date, fallback = true)
                }
            }
        }
    }

    private fun gone(e: ApiError): Boolean {
        if ((e as? ApiError.Http)?.httpStatus != 404) return false
        _state.update { it.copy(saving = false, confirming = false, previewing = false, result = EditResult.Unknown) }
        return true
    }

    private fun request(s: StudentChangeUiState, date: LocalDate?, dryRun: Boolean) = StudentChangeRequest(
        kind = kind,
        effectiveOn = date?.toString(),
        reason = if (dryRun) null else reasonOf(s),
        enrollmentId = s.enrollmentId,
        classId = s.classId.takeIf { kind == ChangeKind.RETURN },
        toClassId = s.classId.takeIf { kind == ChangeKind.TRANSFER },
        keepDiscounts = if (s.discounts.isEmpty()) null else s.asksDiscounts && s.keepDiscounts,
        dryRun = dryRun,
    )

    private fun reasonOf(s: StudentChangeUiState): String? = when {
        s.reasonRequired && s.reason != null && s.reason != LeaveReason.Other -> label(s.reason.label)
        else -> s.reasonText.trim().ifEmpty { null }
    }

    /** Hỏi server cho [date] (`null` = ngày mặc định). [fallback]: ngày không hợp lệ thì về mặc định. Chạy trong [job]. */
    private suspend fun preview(date: LocalDate?, fallback: Boolean = false) {
        val s = _state.value
        if (s.classes != null && s.classId == null) return
        val body = request(s, date, dryRun = true)
        _state.update {
            it.copy(
                previewing = true, previewFailed = false, impact = null, dateBlock = null, dateMoved = false,
                waiting = emptyList(), missing = emptyList(), sendFailed = false,
            )
        }
        try {
            var moved = false
            var impact = try {
                dryRun(body)
            } catch (e: ApiError) {
                currentCoroutineContext().ensureActive()
                if (!fallback || date == null || dateBlockOf(e) == null) throw e
                moved = true
                dryRun(body.copy(effectiveOn = null))
            }
            val on = LocalDate.parse(impact.effectiveOn)
            _state.update { it.copy(date = on, earliestOn = impact.earliestOn, latestOn = impact.latestOn, dateMoved = moved) }
            var waiting = attendance.of(studentId)
            // Buổi cũ hơn ngày hiệu lực: tự gửi rồi tính lại, vì số của tháng gồm cả buổi đó.
            if (waiting.any { !it.blocks(on) && !it.planLimited }) {
                attendance.send()
                val left = attendance.of(studentId)
                if (left != waiting) {
                    waiting = left
                    impact = dryRun(body.copy(effectiveOn = on.toString()))
                }
            }
            currentCoroutineContext().ensureActive()
            reloaded = false
            val earliest = impact.earliestOn
            _state.update {
                it.copy(
                    problem = it.problem.takeIf { p -> p != ChangeProblem.PlanLimit },
                    previewing = false, impact = impact, earliestOn = earliest, latestOn = impact.latestOn,
                    waiting = waiting.filter { w -> w.blocks(on) },
                    missing = waiting.filter { w -> !w.blocks(on) }.mapNotNull { w -> w.date },
                    // Chưa chọn được ngày nào.
                    dateBlock = if (earliest != null && earliest > impact.latestOn) DateBlock(earliest, impact.latestOn) else null,
                )
            }
        } catch (e: ApiError) {
            currentCoroutineContext().ensureActive()
            failed(e, saving = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // Outbox không đọc được: không biết còn điểm danh của em không nên không cho tiếp.
            _state.update { it.copy(previewing = false, previewFailed = true) }
        }
    }

    private suspend fun dryRun(body: StudentChangeRequest): StudentChangeImpactDto {
        val result = apiCall { api.changeStudent(studentId, null, body) }
        currentCoroutineContext().ensureActive()
        return result.impact
    }

    private fun startPreview(date: LocalDate?, fallback: Boolean = false, then: suspend () -> Unit = {}) {
        job?.cancel()
        val s = _state.value
        if (s.classes != null && s.classId == null) return
        _state.update { it.copy(previewing = true, impact = null, confirming = false) }
        job = viewModelScope.launch {
            preview(date, fallback)
            ensureActive()
            then()
        }
    }

    fun retryPreview() {
        reloaded = false
        val s = _state.value
        if (!s.locked && (s.classes == null || s.classId != null)) startPreview(s.date)
    }

    fun setDate(date: LocalDate) {
        val s = _state.value
        if (s.locked || s.confirming || date == s.date) return
        gate.edited()
        _state.update { it.copy(date = date, datePicked = true, problem = null) }
        startPreview(date)
    }

    fun pickClass(classId: String) {
        val s = _state.value
        if (s.locked || s.confirming || s.classId == classId || s.classes?.any { it.classId == classId && it.open } != true) return
        gate.edited()
        _state.update { it.copy(classId = classId, problem = null) }
        startPreview(s.date, fallback = true)
    }

    fun setKeepDiscounts(keep: Boolean) {
        val s = _state.value
        if (s.locked || s.confirming || !s.asksDiscounts || s.keepDiscounts == keep) return
        _state.update { it.copy(keepDiscounts = keep, problem = null) }
        startPreview(s.date)
    }

    fun setReason(reason: LeaveReason) = _state.update { if (it.locked || it.confirming) it else it.copy(reason = reason) }

    fun setReasonText(text: String) = _state.update { if (it.locked || it.confirming) it else it.copy(reasonText = text.take(CHANGE_REASON_MAX)) }

    /** "Gửi ngay". */
    fun sendWaiting() = clearWaiting { attendance.send() }

    /** "Bỏ điểm danh này" đã xác nhận: chỉ bỏ lô bị từ chối vì vượt gói. */
    fun discardWaiting() = clearWaiting { ids -> attendance.discard(ids) }

    private fun clearWaiting(act: suspend (Set<String>) -> Unit) {
        val s = _state.value
        val on = s.date ?: return
        if (s.locked || s.waiting.isEmpty()) return
        _state.update { it.copy(sending = true, sendFailed = false) }
        job?.cancel()
        job = viewModelScope.launch {
            val left = try {
                act(s.waiting.map { it.sessionId }.toSet())
                attendance.of(studentId).filter { it.blocks(on) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.waiting
            } finally {
                _state.update { it.copy(sending = false) }
            }
            _state.update { it.copy(waiting = left, sendFailed = left.isNotEmpty()) }
            if (left.isEmpty()) {
                val feeChanged = request(s, on, dryRun = true) != request(_state.value, on, dryRun = true)
                preview(on, fallback = feeChanged)
            }
        }
    }

    /** Nút chính. Nghỉ hẳn, rời lớp, chuyển lớp: tính lại rồi mở hộp xác nhận; tạm nghỉ, học lại: gửi luôn. */
    fun submit() {
        val s = _state.value
        if (!s.canSubmit || s.confirming || gate.state.value.opening) return
        if (s.overLimit) {
            gate.edited()
            return startPreview(s.date, fallback = true) { if (_state.value.overLimit) askPlan() }
        }
        if (s.reasonMissing) {
            _state.update { it.copy(showErrors = true) }
            return
        }
        val body = request(s, s.date, dryRun = false)
        // Xem trước lại có thể thấy lệnh đã vào server. Gửi lại nội dung cũ để nhận phản hồi của đúng lệnh.
        lost?.takeIf { it.form == body }?.let { return send(it.sent) }
        if (kind == ChangeKind.PAUSE || kind == ChangeKind.RETURN) return send(body)
        startPreview(s.date) { _state.update { if (it.ready && !it.locked && !it.reasonMissing) it.copy(confirming = true) else it } }
    }

    /** Có Pro rồi chỉ xem trước lại: giáo viên chưa thấy ngày và học phí nên không tự lưu. */
    private suspend fun askPlan() {
        val e = overLimit ?: return
        if (gate.open(planLimit(e, LimitKind.ReturnPreview), ::retryPreview)) retryPreview()
    }

    /** "Xem lại". */
    fun dismissConfirm() = _state.update { if (it.saving) it else it.copy(confirming = false) }

    fun confirm() {
        val s = _state.value
        if (s.confirming && s.ready && s.canSubmit) send(request(s, s.date, dryRun = false))
    }

    private fun send(body: StudentChangeRequest) {
        val s = _state.value
        gate.edited()
        _state.update { it.copy(saving = true, problem = null) }
        viewModelScope.launch {
            try {
                // Lô vừa lưu trên máy sau lần xem trước vẫn phải gửi trước.
                val waiting = if (body == lost?.sent) emptyList() else attendance.of(studentId).filter { it.blocks(LocalDate.parse(body.effectiveOn)) }
                if (waiting.isNotEmpty()) {
                    gate.paused()
                    _state.update { it.copy(saving = false, confirming = false, waiting = waiting) }
                    return@launch
                }
                val r = keys.run("change", body) { key -> waitInProgress { apiCall { api.changeStudent(studentId, key, body) } } }
                // saved() luôn gọi để xóa trạng thái gói; câu "đã lưu lịch học lại" chỉ đúng với học lại.
                val pro = gate.saved()
                val done = if (pro && kind == ChangeKind.RETURN) {
                    Snack(R.string.plan_saved_return)
                } else {
                    doneSnack(kind, s.name, if (kind == ChangeKind.TRANSFER) s.picked?.name else s.leavingName, r.impact)
                }
                _state.update { it.copy(saving = false, confirming = false, result = EditResult.Done(done)) }
            } catch (e: ApiError) {
                if (isPlanLimit(e)) {
                    lost = null
                    val saveNow = gate.open(planLimit(e, LimitKind.Return)) { send(body) }
                    _state.update { it.copy(saving = false, confirming = false, unsure = false) }
                    if (saveNow) send(body)
                    return@launch
                }
                failed(e, saving = true, sent = body)
                gate.paused()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                gate.paused()
                _state.update { it.copy(saving = false, confirming = false, problem = ChangeProblem.SaveFailed) }
            }
        }
    }

    private fun failed(e: ApiError, saving: Boolean, sent: StudentChangeRequest? = null) {
        if (gone(e)) return
        val http = e as? ApiError.Http
        // 401 và 429 bị chặn trước khi tới lệnh: lần này chắc chắn chưa lưu.
        val blocked = http?.httpStatus == 401 || http?.httpStatus == 429
        val unsure = saving && e.retryable && !blocked
        if (unsure && sent != null && sent != lost?.sent) lost = LostChange(sent)
        val picked = _state.value.picked.takeIf { kind == ChangeKind.TRANSFER }
        if (picked != null && (http?.code == ApiError.READONLY_PLAN_LIMIT || http?.detailString("reason") in TARGET_CHANGED)) {
            // Server trả lời rõ là không nhận: lệnh trước cũng không vào.
            if (saving) lost = null
            _state.update { it.copy(saving = false, confirming = false, unsure = lost != null) }
            load(ChangeProblem.ClassChanged(picked.name))
            return
        }
        if (picked != null && http?.httpStatus == 422 && "keepDiscounts" in http.errors && (saving || !reloaded)) {
            if (saving) lost = null else reloaded = true
            _state.update { s ->
                s.copy(
                    saving = false, confirming = false, unsure = lost != null,
                    classes = s.classes?.map { if (it.classId == picked.classId) it.copy(noFee = true) else it },
                    problem = if (saving) http.firstFieldError()?.let(ChangeProblem::Rejected) else s.problem,
                )
            }
            startPreview(_state.value.date)
            return
        }
        if (http?.code == ApiError.CONFLICT_STALE && (saving || !reloaded)) {
            if (!saving) reloaded = true
            _state.update { it.copy(saving = false, confirming = false, previewing = false) }
            load(ChangeProblem.Conflict)
            return
        }
        // Server trả lời rõ là không nhận: lệnh trước cũng không vào.
        if (saving && !unsure && !blocked) lost = null
        val block = dateBlockOf(e)
        if (isPlanLimit(e)) overLimit = e
        val problem = when {
            block != null -> null
            isPlanLimit(e) -> ChangeProblem.PlanLimit
            http?.code == ApiError.READONLY_PLAN_LIMIT -> ChangeProblem.ReadOnlyClass
            http?.httpStatus == 429 -> ChangeProblem.RateLimited
            !saving -> null
            unsure -> ChangeProblem.Unsure
            else -> http?.takeIf { it.httpStatus == 422 }?.firstFieldError()?.let(ChangeProblem::Rejected) ?: ChangeProblem.SaveFailed
        }
        val reason = (problem as? ChangeProblem.Rejected)?.let { Snack(text = it.message) } ?: Snack(R.string.fee_override_save_failed)
        // Vừa bật Pro rồi tự lưu mà hỏng: dòng báo của gói nói cả hai việc.
        val noted = saving && block == null && problem != ChangeProblem.ReadOnlyClass && gate.failed(e, reason)
        _state.update {
            it.copy(
                saving = false,
                previewing = false,
                // Hộp xác nhận không có chỗ nêu lỗi: đóng lại, lỗi nằm ngay trên nút.
                confirming = false,
                unsure = lost != null,
                problem = problem.takeIf { !noted },
                previewFailed = !saving && block == null && problem != ChangeProblem.PlanLimit && problem != ChangeProblem.ReadOnlyClass,
                impact = it.impact.takeIf { block == null },
                dateBlock = block,
                earliestOn = if (block != null) block.earliestOn else it.earliestOn,
                latestOn = block?.latestOn ?: it.latestOn,
            )
        }
    }

    private companion object {
        /** Lý do 409 nói về lớp chuyển tới. */
        val TARGET_CHANGED = setOf("already_in_class", "class_archived")
    }
}
