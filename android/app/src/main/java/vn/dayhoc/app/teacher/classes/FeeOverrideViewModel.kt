package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.format.amountInput
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.CLASS_FEE_MAX
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys
import vn.dayhoc.app.teacher.onboarding.Snack

sealed interface FeeProblem {
    data object PreviewFailed : FeeProblem
    data object SaveFailed : FeeProblem

    /** Mất phản hồi: bấm lại thì gửi lại cùng khóa. */
    data object Unsure : FeeProblem
    data object RateLimited : FeeProblem

    /** Máy khác vừa đổi học phí của em: phải tải lại. */
    data object Conflict : FeeProblem

    /** Server nêu lý do từ chối (vd tổng hóa đơn nháp vượt trần). */
    data class Rejected(val message: String) : FeeProblem
}

/** Bản xem trước của server; bấm Lưu thì gửi đúng [after] này. */
data class FeePreview(val after: FeeOverrideDto, val result: FeeOverrideResultDto)

data class FeeOverrideUiState(
    val studentName: String = "",
    /** Ghi danh trong bản tải mới nhất; `null` = đang tải, trừ khi [failed]. */
    val base: StudentProfileEnrollmentDto? = null,
    val failed: Boolean = false,
    /** Lớp chỉ đọc vì vượt gói. */
    val readOnly: Boolean = false,
    val edit: FeeEdit = FeeEdit(),
    val showErrors: Boolean = false,
    /** Sheet thêm giảm trừ đang mở. */
    val adding: DiscountDraft? = null,
    val previewing: Boolean = false,
    val preview: FeePreview? = null,
    val saving: Boolean = false,
    /** Có lần lưu mất phản hồi: thay đổi có thể đã vào server. */
    val unsure: Boolean = false,
    val problem: FeeProblem? = null,
    val result: EditResult? = null,
) {
    val dirty get() = base != null && edit != feeEditOf(overrideOf(base))
    val unsaved get() = dirty || unsure || adding.let { it != null && (it.name.isNotBlank() || it.value.isNotEmpty()) }
    val locked get() = readOnly || previewing || saving || result != null
    val canPreview get() = base != null && (dirty || unsure) && !locked && problem != FeeProblem.Conflict
    val after get() = base?.let { overrideAfter(overrideOf(it), edit) }
}

/** [T07e] Học phí riêng của em ở một lớp. Lệnh lưu thay cả bộ nên luôn dựng trên bản vừa tải (D2-38). */
class FeeOverrideViewModel(private val api: ClassesApi, private val studentId: String, private val enrollmentId: String) : ViewModel() {
    private val _state = MutableStateFlow(FeeOverrideUiState())
    val state: StateFlow<FeeOverrideUiState> = _state.asStateFlow()

    private val keys = IdempotencyKeys()

    /** Bản đã gửi mà mất phản hồi: tải lại thấy đúng bản này là do chính mình lưu, không phải máy khác. */
    private var lost: FeeOverrideDto? = null
    private var loading = false

    init {
        load()
    }

    /** Lần đầu, "Thử lại", và "Tải lại" sau khi máy khác vừa đổi. */
    fun load() {
        if (loading || _state.value.saving || _state.value.previewing) return
        loading = true
        _state.update { FeeOverrideUiState(studentName = it.studentName) }
        viewModelScope.launch {
            try {
                val profile = apiCall { api.studentProfile(studentId) }
                val e = enrollment(profile) ?: return@launch
                val readOnly = apiCall { api.get(e.classId) }.readOnly
                lost = null
                keys.forget("fee")
                _state.value = FeeOverrideUiState(profile.fullName, e, readOnly = readOnly, edit = feeEditOf(overrideOf(e)))
            } catch (e: ApiError) {
                if (!gone(e)) _state.update { it.copy(failed = true) }
            } finally {
                loading = false
            }
        }
    }

    /** `null` = em đã rời lớp, đang chờ chuyển lớp, hoặc server chưa đủ trường: đóng form, T07 tải lại. */
    private fun enrollment(p: StudentProfileDto): StudentProfileEnrollmentDto? {
        val e = currentEnrollments(p).firstOrNull { it.enrollmentId == enrollmentId && canEditFee(it) }?.takeIf { transferDate(p) == null }
        if (e == null) _state.update { it.copy(previewing = false, saving = false, result = EditResult.Unknown) }
        return e
    }

    private fun gone(e: ApiError): Boolean {
        if ((e as? ApiError.Http)?.httpStatus != 404) return false
        _state.update { it.copy(previewing = false, saving = false, preview = null, result = EditResult.Unknown) }
        return true
    }

    private fun edit(change: (FeeEdit) -> FeeEdit) = _state.update {
        if (it.locked || it.base == null) return@update it
        // Báo lỗi của nội dung cũ thì thôi; máy khác vừa đổi thì vẫn phải tải lại.
        it.copy(edit = change(it.edit), problem = it.problem.takeIf { p -> p == FeeProblem.Conflict || p == FeeProblem.Unsure })
    }

    fun setAmount(text: String) = edit { it.copy(amount = amountInput(text, it.amount, CLASS_FEE_MAX)) }

    fun setChargeExcused(on: Boolean) = edit { it.copy(chargeExcused = ruleAfter(on, classRules().chargeExcused)) }

    fun setChargeUnexcused(on: Boolean) = edit { it.copy(chargeUnexcused = ruleAfter(on, classRules().chargeUnexcused)) }

    private fun classRules() = _state.value.base?.classFeeRules ?: FeeRulesDto()

    fun removeDiscount(index: Int) = edit { it.copy(discounts = it.discounts.filterIndexed { i, _ -> i != index }) }

    /** "Dùng giá của lớp": vẫn phải xem lại rồi mới lưu. */
    fun useClassFee() = edit { FeeEdit() }

    fun openDiscount() = _state.update { if (it.locked || it.edit.discounts.size >= MAX_DISCOUNTS) it else it.copy(adding = DiscountDraft()) }

    fun closeDiscount() = _state.update { it.copy(adding = null) }

    fun setDiscountName(name: String) = draft { it.copy(name = name.take(DISCOUNT_NAME_MAX)) }

    fun setDiscountPercent(percent: Boolean) = draft { if (it.percent == percent) it else it.copy(percent = percent, value = "", showErrors = false) }

    fun setDiscountValue(text: String) = draft { it.copy(value = amountInput(text, it.value, if (it.percent) 999 else DISCOUNT_AMOUNT_MAX)) }

    private fun draft(change: (DiscountDraft) -> DiscountDraft) = _state.update { it.copy(adding = it.adding?.let(change)) }

    fun addDiscount() {
        val d = _state.value.adding ?: return
        val discount = discountOf(d) ?: return draft { it.copy(showErrors = true) }
        closeDiscount()
        edit { if (it.discounts.size >= MAX_DISCOUNTS) it else it.copy(discounts = it.discounts + discount) }
    }

    /** "Xem thay đổi": tải lại để biết máy khác có vừa đổi không, rồi hỏi server các tháng bị ảnh hưởng. Lỗi thì không cho lưu. */
    fun preview() {
        val s = _state.value
        val base = s.base ?: return
        if (!s.canPreview) return
        if (feeAmountWrong(s.edit)) {
            _state.update { it.copy(showErrors = true) }
            return
        }
        _state.update { it.copy(previewing = true, problem = null) }
        viewModelScope.launch {
            try {
                val fresh = enrollment(apiCall { api.studentProfile(studentId) }) ?: return@launch
                if (feeChangedElsewhere(base, fresh, lost)) {
                    _state.update { it.copy(previewing = false, problem = FeeProblem.Conflict) }
                    return@launch
                }
                // Vừa đọc mức thật: lần lưu tới là lệnh mới, kẻo server phát lại kết quả cũ. PUT thay cả bộ nên gửi hai lần vẫn đúng.
                keys.forget("fee")
                val after = overrideAfter(overrideOf(fresh), s.edit)
                val result = apiCall { api.putFeeOverride(enrollmentId, null, feeOverrideBody(after, dryRun = true)) }
                _state.update {
                    // Không có tháng áp dụng thì không có gì để xác nhận.
                    if (result.appliesFromMonth.isEmpty()) it.copy(previewing = false, problem = FeeProblem.PreviewFailed)
                    else it.copy(previewing = false, base = fresh, preview = FeePreview(after, result))
                }
            } catch (e: ApiError) {
                failed(e, saving = false)
            }
        }
    }

    fun dismissPreview() = _state.update { if (it.saving) it else it.copy(preview = null) }

    fun save() {
        val s = _state.value
        val p = s.preview ?: return
        if (s.locked) return
        _state.update { it.copy(saving = true, problem = null) }
        viewModelScope.launch {
            val body = feeOverrideBody(p.after)
            try {
                val r = keys.run("fee", body) { key -> apiCall { api.putFeeOverride(enrollmentId, key, body) } }
                // Tháng vừa bị chốt ở máy khác: báo tháng thật theo phản hồi.
                val moved = r.appliesFromMonth.isNotEmpty() && r.appliesFromMonth != p.result.appliesFromMonth
                val snack = if (moved) {
                    Snack(R.string.fee_override_done_changed, args = listOf(s.studentName, periodLabel(r.appliesFromMonth)))
                } else {
                    Snack(R.string.fee_override_done, args = listOf(s.studentName))
                }
                _state.update { it.copy(saving = false, result = EditResult.Done(snack)) }
            } catch (e: ApiError) {
                failed(e, saving = true, sent = p.after)
            }
        }
    }

    private fun failed(e: ApiError, saving: Boolean, sent: FeeOverrideDto? = null) {
        if (gone(e)) return
        val http = e as? ApiError.Http
        // Máy khác vừa đặt lịch chuyển lớp: T07 nêu ngày được sửa lại.
        if (http?.detailString("reason") == "pending_change") {
            _state.update { it.copy(previewing = false, saving = false, preview = null, result = EditResult.Done(Snack(R.string.change_conflict, args = listOf(it.studentName)))) }
            return
        }
        // 401 và 429 bị chặn trước khi tới lệnh: lần này chắc chắn chưa lưu.
        val blocked = http?.httpStatus == 401 || http?.httpStatus == 429
        val unsure = saving && e.retryable && !blocked
        if (unsure) lost = sent
        val readOnly = http?.code == ApiError.READONLY_PLAN_LIMIT
        val problem = when {
            readOnly -> null
            http?.httpStatus == 429 -> FeeProblem.RateLimited
            unsure -> FeeProblem.Unsure
            http?.code == ApiError.CONFLICT_STALE -> FeeProblem.Conflict
            http?.httpStatus == 422 -> http.firstFieldError()?.let(FeeProblem::Rejected)
            else -> null
        } ?: if (saving) FeeProblem.SaveFailed else FeeProblem.PreviewFailed
        _state.update {
            it.copy(
                previewing = false,
                saving = false,
                unsure = it.unsure || unsure,
                readOnly = it.readOnly || readOnly,
                problem = problem.takeIf { !readOnly },
                // Gửi lại ngay trong sheet được, trừ khi phải sửa hoặc tải lại.
                preview = it.preview.takeIf { problem != FeeProblem.Conflict && problem !is FeeProblem.Rejected && !readOnly },
            )
        }
    }
}
