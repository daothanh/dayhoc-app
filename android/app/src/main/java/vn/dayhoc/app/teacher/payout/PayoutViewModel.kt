package vn.dayhoc.app.teacher.payout

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.otp.OtpEntry

enum class PayoutStep {
    /** M11, M12. */
    List,

    /** M13, M16. */
    Form,

    /** M15. */
    Review,

    /** Nhập mã, bố cục M08. */
    Code,
}

/** Báo một lần bằng snackbar. */
enum class PayoutMessage { Added, Saved, PrimaryChanged, Deleted, Gone, LimitReached, ListChanged, DeleteUnknown, LoadFailed, NotSent, Rate, Failed }

/** Dòng lỗi ở màn đang mở. */
enum class PayoutNotice { NotSent, Rate, Failed, Unknown, CodeUsed }

sealed interface PayoutDialog {
    /** Bỏ nội dung đang nhập rồi làm [next]. */
    data class Discard(val next: AfterDiscard) : PayoutDialog

    /** M17. */
    data class Delete(val op: PayoutOp.Delete) : PayoutDialog
}

enum class AfterDiscard { Close, MakePrimary, Delete }

data class PayoutUiState(
    /** `null` = đang tải hoặc [failed]. */
    val items: List<PayoutAccountDto>? = null,
    val failed: Boolean = false,
    val banks: List<BankDto>? = null,
    val banksFailed: Boolean = false,
    val email: String? = null,
    val step: PayoutStep = PayoutStep.List,
    /** Tài khoản đang sửa; `null` = đang thêm. */
    val editing: PayoutAccountDto? = null,
    val form: PayoutForm = PayoutForm(),
    val showErrors: Boolean = false,
    val op: PayoutOp? = null,
    val submitting: Boolean = false,
    /** Chưa rõ lệnh đã lưu chưa: khóa ô mã, chỉ cho "Thử lại". */
    val unknown: Boolean = false,
    val notice: PayoutNotice? = null,
    val dialog: PayoutDialog? = null,
    val message: PayoutMessage? = null,
    /** Tài khoản đã lưu từ lần gửi trước (`CONFLICT_STALE`). */
    val savedBefore: String? = null,
    /** Khác `null` = đóng màn; `true` = vì vừa thêm xong. Chỉ khi mở thẳng màn thêm (M18). */
    val closed: Boolean? = null,
)

/**
 * [T17] Tài khoản nhận tiền. Số đầy đủ chỉ nằm trong [PayoutUiState.form], xóa ngay khi rời lần nhập.
 * [adding]: mở thẳng màn thêm từ Học phí (M18), lùi hoặc thêm xong thì đóng màn chứ không về danh sách.
 */
class PayoutViewModel(
    private val api: PayoutApi,
    private val writeApi: PayoutWriteApi,
    private val sender: PayoutSender,
    private val loadBanks: suspend () -> List<BankDto>,
    private val loadEmail: suspend () -> String,
    sendOtp: suspend (email: String) -> Unit,
    now: () -> Long = SystemClock::elapsedRealtime,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val adding: Boolean = false,
) : ViewModel() {
    private val _state = MutableStateFlow(PayoutUiState(step = if (adding) PayoutStep.Form else PayoutStep.List))
    val state: StateFlow<PayoutUiState> = _state.asStateFlow()

    val otp = OtpEntry(viewModelScope, ::email, sendOtp, now)

    /** Lệnh có mã chưa rõ kết quả. Còn nó thì không mở việc mới: gửi lại đúng yêu cầu cũ trước. */
    private var pending: PayoutCommand? = null

    /** Lệnh chỉ đổi tên chưa rõ kết quả, kèm nội dung: lưu lại y nguyên thì dùng lại khóa. */
    private var pendingName: Pair<UpdatePayoutRequest, PayoutCommand>? = null

    /** Một id cho cả lần nhập, giữ qua mọi mã. */
    private var draftId = newId()
    private var loadJob: Job? = null
    private var banksJob: Job? = null

    init {
        load()
        retryBanks()
        viewModelScope.launch {
            try {
                email()
            } catch (e: ApiError) {
                // Màn xem lại bỏ dòng email; bước gửi mã sẽ tải lại.
            }
        }
    }

    private suspend fun email(): String = _state.value.email ?: loadEmail().also { e -> _state.update { it.copy(email = e) } }

    fun load() {
        loadJob?.cancel()
        _state.update { it.copy(failed = false) }
        loadJob = viewModelScope.launch {
            val items = reload()
            val p = pending
            if (items != null && p != null && !_state.value.submitting && isApplied(p.op, items)) finish(p.op, items)
            // Mở thẳng màn thêm mà đã có tài khoản (vd. tiến trình bị tắt sau khi server lưu): cho xem trước, không mời nhập trùng.
            _state.update {
                val untouched = it.step == PayoutStep.Form && it.editing == null && it.form == PayoutForm() && it.closed == null
                if (adding && untouched && !items.isNullOrEmpty()) it.toList(null) else it
            }
        }
    }

    fun retryBanks() {
        if (banksJob?.isActive == true) return
        _state.update { it.copy(banksFailed = false) }
        banksJob = viewModelScope.launch {
            try {
                val banks = loadBanks()
                _state.update { it.copy(banks = banks) }
            } catch (e: ApiError) {
                _state.update { it.copy(banksFailed = true) }
            }
        }
    }

    /** Danh sách mới nhất; lỗi thì `null` và bỏ danh sách cũ, không để người dùng quyết định theo dữ liệu cũ. */
    private suspend fun reload(): List<PayoutAccountDto>? = try {
        apiCall { api.list() }.items.also { items -> _state.update { it.copy(items = items, failed = false) } }
    } catch (e: ApiError) {
        _state.update { it.copy(items = null, failed = true) }
        null
    }

    /** Rời màn lúc này sẽ bỏ nội dung đang nhập, bước nhập mã, hoặc yêu cầu chưa rõ kết quả mà chỉ màn này gửi lại được. */
    fun hasUnsavedChanges(): Boolean {
        val s = _state.value
        if (s.closed != null) return false
        return resultUnknown() || s.step == PayoutStep.Code || s.step != PayoutStep.List && isDirty(s.form, s.editing)
    }

    /** Đang gửi lệnh. Thêm xong mà chờ đóng màn thì nút vẫn khóa ([PayoutUiState.submitting]) nhưng không còn gì đang gửi. */
    fun sending(): Boolean = _state.value.let { it.submitting && it.closed == null }

    /** Có lệnh đã gửi mà chưa rõ đã lưu chưa, kể cả khi đã lùi về danh sách. */
    fun resultUnknown(): Boolean {
        val name = pendingName?.second
        return pending != null || _state.value.step == PayoutStep.Form && name?.maybeSent == true && name.op == _state.value.editing?.let(PayoutOp::Edit)
    }

    fun openAdd() {
        val s = _state.value
        if (resumePending() || s.submitting || s.items == null || s.items.size >= MAX_PAYOUT_ACCOUNTS) return
        draftId = newId()
        open(null, PayoutForm())
    }

    fun openAccount(account: PayoutAccountDto) {
        if (resumePending() || _state.value.submitting) return
        open(account, formOf(account))
    }

    private fun open(editing: PayoutAccountDto?, form: PayoutForm) = _state.update {
        it.copy(step = PayoutStep.Form, editing = editing, form = form, showErrors = false, op = null, notice = null, savedBefore = null)
    }

    private fun resumePending(): Boolean {
        val p = pending ?: return false
        _state.update { it.copy(step = PayoutStep.Code, op = p.op, unknown = true, notice = PayoutNotice.Unknown) }
        return true
    }

    fun onBank(bin: String) = edit { pickBank(it, bin) }
    fun onNumber(input: String) = edit { it.copy(accountNo = cleanAccountNo(input)) }
    fun onName(input: String) = edit { it.copy(accountName = input.take(MAX_ACCOUNT_NAME)) }

    private fun edit(change: (PayoutForm) -> PayoutForm) {
        if (_state.value.submitting) return
        _state.update { it.copy(form = change(it.form), notice = null) }
    }

    /** "Xem lại" hoặc "Lưu". Trả ô sai đầu tiên để màn đưa con trỏ tới. */
    fun submitForm(): PayoutField? {
        if (_state.value.step != PayoutStep.Form || _state.value.submitting) return null
        _state.update { it.copy(form = it.form.copy(accountName = cleanAccountName(it.form.accountName))) }
        val s = _state.value
        invalidFields(s.form, s.editing).firstOrNull()?.let { first ->
            _state.update { it.copy(showErrors = true) }
            return first
        }
        val editing = s.editing
        when {
            editing == null -> review(PayoutOp.Add(draftId))
            changesTarget(s.form, editing) -> review(PayoutOp.Edit(editing))
            nameChanged(s.form, editing) -> saveName(editing, editBody(s.form, editing, null))
        }
        return null
    }

    private fun review(op: PayoutOp) = _state.update { it.copy(step = PayoutStep.Review, op = op, showErrors = false, notice = null) }

    private fun saveName(account: PayoutAccountDto, body: UpdatePayoutRequest) {
        val command = pendingName?.takeIf { it.first == body && it.second.op == PayoutOp.Edit(account) }?.second
            ?: PayoutCommand(PayoutOp.Edit(account), 200) { bearer, key -> writeApi.update(bearer, key, account.id, body) }
        pendingName = body to command
        run(command)
    }

    /** "Đúng rồi, gửi mã". */
    fun confirmReview() {
        if (_state.value.step != PayoutStep.Review) return
        _state.update { it.copy(step = PayoutStep.Code, notice = null) }
        otp.open()
    }

    fun onCodeChange(input: String) {
        if (locked()) return
        _state.update { it.copy(notice = null) }
        otp.onCodeChange(input)
    }

    fun resendCode() {
        if (locked()) return
        _state.update { it.copy(notice = null) }
        otp.sendCode()
    }

    private fun locked() = _state.value.submitting || _state.value.unknown

    /** Nút chính ở màn mã; đang chưa rõ kết quả thì là "Thử lại". */
    fun submitCode() {
        val s = _state.value
        if (s.step != PayoutStep.Code || s.submitting) return
        val waiting = pending
        if (waiting != null) return run(waiting)
        val code = otp.state.value.takeIf { it.canSubmit }?.code ?: return
        run(command(s.op ?: return, s.form, code))
    }

    private fun command(op: PayoutOp, form: PayoutForm, code: String?): PayoutCommand = when (op) {
        is PayoutOp.Add -> {
            val body = CreatePayoutRequest(op.id, form.bankBin.orEmpty(), form.accountNo, cleanAccountName(form.accountName), code.orEmpty())
            PayoutCommand(op, 201) { bearer, key -> writeApi.create(bearer, key, body) }
        }
        is PayoutOp.Edit -> {
            val body = editBody(form, op.account, code)
            PayoutCommand(op, 200) { bearer, key -> writeApi.update(bearer, key, op.account.id, body) }
        }
        is PayoutOp.MakePrimary -> PayoutCommand(op, 200) { bearer, key ->
            writeApi.update(bearer, key, op.account.id, UpdatePayoutRequest(isPrimary = true, otpCode = code))
        }
        is PayoutOp.Delete -> PayoutCommand(op, 204) { bearer, key -> writeApi.delete(bearer, key, op.account.id, DeletePayoutRequest(code)) }
    }

    fun makePrimary() {
        val s = _state.value
        val account = s.editing ?: return
        if (s.submitting) return
        if (isDirty(s.form, account)) return ask(PayoutDialog.Discard(AfterDiscard.MakePrimary))
        withFresh(account) { items, current ->
            // Máy khác vừa đặt làm chính rồi: không còn gì để đổi.
            if (current.isPrimary) toList(PayoutMessage.ListChanged)
            else copy(
                step = PayoutStep.Review, op = PayoutOp.MakePrimary(current, items.firstOrNull { it.isPrimary }),
                editing = current, form = formOf(current), submitting = false,
            )
        }
    }

    fun askDelete() {
        val s = _state.value
        val account = s.editing ?: return
        if (s.submitting) return
        if (isDirty(s.form, account)) return ask(PayoutDialog.Discard(AfterDiscard.Delete))
        withFresh(account) { items, current ->
            toList(null).copy(dialog = PayoutDialog.Delete(PayoutOp.Delete(current, successorOf(items, current.id), last = items.size == 1)))
        }
    }

    /** Tải lại danh sách trước khi hỏi: phải nêu đúng số, ngân hàng và tài khoản bị thay hoặc lên thay ở server lúc này. */
    private fun withFresh(account: PayoutAccountDto, next: PayoutUiState.(items: List<PayoutAccountDto>, current: PayoutAccountDto) -> PayoutUiState) {
        loadJob?.cancel()
        _state.update { it.copy(submitting = true, notice = null) }
        viewModelScope.launch {
            val items = reload()
            val current = items?.firstOrNull { it.id == account.id }
            _state.update {
                when {
                    items == null -> it.copy(submitting = false, message = PayoutMessage.LoadFailed)
                    current == null -> it.toList(PayoutMessage.Gone)
                    else -> it.next(items, current)
                }
            }
        }
    }

    private fun formOf(account: PayoutAccountDto) = PayoutForm(bankBin = account.bankBin, accountName = account.accountName)

    fun confirmDelete() {
        val op = (_state.value.dialog as? PayoutDialog.Delete)?.op ?: return
        if (_state.value.submitting) return
        if (op.successor == null) return run(command(op, PayoutForm(), null))
        _state.update { it.copy(dialog = null, step = PayoutStep.Code, op = op, notice = null) }
        otp.open()
    }

    private fun ask(dialog: PayoutDialog) = _state.update { it.copy(dialog = dialog) }

    fun dismissDialog() {
        if (!_state.value.submitting) _state.update { it.copy(dialog = null) }
    }

    fun confirmDiscard() {
        val next = (_state.value.dialog as? PayoutDialog.Discard)?.next ?: return
        val editing = _state.value.editing
        _state.update {
            it.copy(dialog = null, showErrors = false, form = editing?.let(::formOf) ?: PayoutForm())
        }
        when (next) {
            AfterDiscard.Close -> closeForm()
            AfterDiscard.MakePrimary -> makePrimary()
            AfterDiscard.Delete -> askDelete()
        }
    }

    private fun closeForm() {
        if (adding && _state.value.editing == null) return _state.update { it.copy(closed = false) }
        _state.update { it.toList(null) }
        // Lần lưu tên chưa rõ kết quả: danh sách mới cho biết tên nào đang lưu.
        if (pendingName != null) load()
    }

    fun messageShown() = _state.update { it.copy(message = null) }

    /** `false` = đang ở danh sách, màn tự đóng. */
    fun back(): Boolean {
        val s = _state.value
        if (s.submitting) return true
        when (s.step) {
            PayoutStep.List -> return false
            PayoutStep.Form -> if (isDirty(s.form, s.editing)) ask(PayoutDialog.Discard(AfterDiscard.Close)) else closeForm()
            PayoutStep.Review -> _state.update { it.copy(step = PayoutStep.Form, op = null) }
            PayoutStep.Code -> {
                otp.close()
                if (s.unknown) {
                    // Danh sách cho biết đã lưu chưa; chưa rõ thì [pending] và nội dung vẫn giữ, mở lại là gửi tiếp yêu cầu cũ.
                    _state.update { it.toList(null).copy(form = s.form, editing = s.editing) }
                    load()
                } else {
                    _state.update { if (s.op is PayoutOp.Delete) it.toList(null) else it.copy(step = PayoutStep.Review, notice = null) }
                }
            }
        }
        return true
    }

    private fun PayoutUiState.toList(message: PayoutMessage?) = copy(
        step = PayoutStep.List, editing = null, form = PayoutForm(), showErrors = false, op = null,
        submitting = false, unknown = false, notice = null, dialog = null, message = message,
    )

    private fun run(command: PayoutCommand) {
        // Kết quả tải cũ không được ghi đè danh sách tải sau lệnh này.
        loadJob?.cancel()
        _state.update { it.copy(submitting = true, notice = null) }
        viewModelScope.launch {
            val refusal = command.refusal
            when (val r = if (refusal != null) SendResult.Refused(refusal) else sender.send(command)) {
                SendResult.Done -> finish(command.op, null)
                SendResult.NotSent -> stay(PayoutNotice.NotSent, PayoutMessage.NotSent)
                SendResult.Unknown -> unknown(command)
                is SendResult.Refused -> refused(command, r.error)
            }
        }
    }

    /** [items]: danh sách vừa tải; `null` = phải tải lại. */
    private fun finish(op: PayoutOp, items: List<PayoutAccountDto>?) {
        pending = null
        pendingName = null
        otp.close()
        otp.consumed()
        // Giữ màn đang mở, khóa nút, cho tới khi đóng hẳn; nội dung mất theo ViewModel.
        if (adding && op is PayoutOp.Add) return _state.update { it.copy(submitting = true, closed = true) }
        val message = when (op) {
            is PayoutOp.Add -> PayoutMessage.Added
            is PayoutOp.Edit -> PayoutMessage.Saved
            is PayoutOp.MakePrimary -> PayoutMessage.PrimaryChanged
            is PayoutOp.Delete -> PayoutMessage.Deleted
        }
        _state.update { it.toList(message).copy(items = items) }
        if (items == null) load()
    }

    /** Lỗi ở lại màn đang mở; ở danh sách thì báo bằng snackbar. */
    private fun stay(notice: PayoutNotice, message: PayoutMessage) {
        pending = null
        _state.update {
            if (it.step == PayoutStep.List) it.toList(message) else it.copy(submitting = false, unknown = false, notice = notice)
        }
    }

    private suspend fun unknown(command: PayoutCommand) {
        when (_state.value.step) {
            PayoutStep.Code -> {
                pending = command
                _state.update { it.copy(submitting = false, unknown = true, notice = PayoutNotice.Unknown) }
            }
            // Đổi tên: lưu lại y nguyên thì dùng lại khóa.
            PayoutStep.Form -> _state.update { it.copy(submitting = false, notice = PayoutNotice.Unknown) }
            // Xóa không cần mã: danh sách cho biết đã xóa chưa.
            else -> {
                val items = reload()
                if (items != null && isApplied(command.op, items)) finish(command.op, items)
                else _state.update { it.toList(PayoutMessage.DeleteUnknown) }
            }
        }
    }

    private suspend fun refused(command: PayoutCommand, error: ApiError.Http) {
        val op = command.op
        if (command.maybeSent || error.code !in CODE_ERRORS) {
            val items = reload()
            when {
                // Chưa đối chiếu được thì chưa cho xin mã mới; "Thử lại" chỉ tải lại danh sách.
                items == null && command.maybeSent && _state.value.step == PayoutStep.Code -> {
                    command.refusal = error
                    return unknown(command)
                }
                op is PayoutOp.Add && (items == null && error.code == ApiError.CONFLICT_STALE || items != null && isApplied(op, items)) -> {
                    val form = _state.value.form
                    val saved = items?.firstOrNull { it.id == op.id }
                    // Đúng số vừa xem lại thì coi như thêm xong; khác (bản lưu là lần nhập trước) thì phải cho giáo viên thấy.
                    if (adding && saved?.bankBin == form.bankBin && last4(saved?.accountNoMasked.orEmpty()) == last4(form.accountNo)) return finish(op, items)
                    pending = null
                    _state.update { it.toList(null).copy(savedBefore = op.id) }
                    return
                }
                error.httpStatus == 404 || op is PayoutOp.Delete && items != null && isApplied(op, items) -> {
                    if (op is PayoutOp.Delete && command.maybeSent) return finish(op, items)
                    return leave(PayoutMessage.Gone)
                }
                op is PayoutOp.Add && items != null && items.size >= MAX_PAYOUT_ACCOUNTS -> return leave(PayoutMessage.LimitReached)
                op is PayoutOp.Delete && error.code == ApiError.VALIDATION_FAILED -> return leave(PayoutMessage.ListChanged)
                // id đã có ở nơi khác: lần gửi sau dùng id mới.
                op is PayoutOp.Add && error.code == ApiError.CONFLICT_STALE -> {
                    draftId = newId()
                    _state.update { it.copy(op = PayoutOp.Add(draftId)) }
                }
            }
        }
        when (error.code) {
            ApiError.OTP_INVALID -> {
                val left = error.detailInt("attemptsLeft")
                otp.rejected(left)
                pending = null
                // Mã đã dùng ở lần gửi trước mà lệnh chưa lưu.
                val used = left == null && command.maybeSent
                _state.update { it.copy(submitting = false, unknown = false, notice = if (used) PayoutNotice.CodeUsed else null) }
            }
            ApiError.OTP_LOCKED -> {
                otp.locked(error.retryAfterSec)
                pending = null
                _state.update { it.copy(submitting = false, unknown = false, notice = null) }
            }
            ApiError.RATE_LIMITED -> stay(PayoutNotice.Rate, PayoutMessage.Rate)
            else -> stay(PayoutNotice.Failed, PayoutMessage.Failed)
        }
    }

    private fun leave(message: PayoutMessage) {
        pending = null
        otp.close()
        _state.update { it.toList(message) }
    }

    /** Danh sách cho thấy lệnh đã có hiệu lực. Đổi số thì không đối chiếu chắc được bằng 4 số cuối. */
    private fun isApplied(op: PayoutOp, items: List<PayoutAccountDto>): Boolean = when (op) {
        is PayoutOp.Add -> items.any { it.id == op.id }
        is PayoutOp.Edit -> false
        is PayoutOp.MakePrimary -> items.any { it.id == op.account.id && it.isPrimary }
        is PayoutOp.Delete -> items.none { it.id == op.account.id }
    }

    private companion object {
        /** Lỗi về mã hoặc tốc độ: chưa đụng tới tài khoản, không cần tải lại danh sách. */
        val CODE_ERRORS = setOf(ApiError.OTP_INVALID, ApiError.OTP_LOCKED, ApiError.RATE_LIMITED)
    }
}
