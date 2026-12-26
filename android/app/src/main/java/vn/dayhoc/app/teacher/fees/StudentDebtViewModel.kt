package vn.dayhoc.app.teacher.fees

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import vn.dayhoc.app.core.format.amountDigits
import vn.dayhoc.app.core.localdb.PaymentAttempt
import vn.dayhoc.app.core.localdb.PaymentAttemptStore
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.classes.ReceivableEnrollmentDto
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys

data class StudentDebtUiState(
    /** `null` = đang tải lần đầu, trừ khi [failed] hoặc [notFound]. */
    val debt: StudentReceivableHistoryDto? = null,
    val failed: Boolean = false,
    val notFound: Boolean = false,
    /** Tải lại lỗi khi đã có dữ liệu: màn báo rồi gọi [StudentDebtViewModel.refreshErrorShown]. */
    val refreshError: Boolean = false,
    /** Hộp "Hủy khoản thu" (T11e) đang mở cho khoản này. */
    val voiding: ReceivablePaymentDto? = null,
    /** Hóa đơn của [voiding]; `null` = chưa tải được, hộp nói hậu quả chung. */
    val voidInvoice: ReceivableInvoiceDto? = null,
    val voidReason: String = "",
    val voidProblem: FieldProblem? = null,
    /** Hộp "Gửi lời nhắc" (T11f) đang mở cho hóa đơn này. */
    val reminding: ReceivableInvoiceDto? = null,
    /** Hộp "Chưa gửi lời nhắc". */
    val rejection: RemindRejection? = null,
    /** Đang gửi lệnh của hộp đang mở: khóa hộp. */
    val sending: Boolean = false,
    /** Lỗi hiện trong hộp đang mở. */
    val writeError: InvoiceWriteError? = null,
    val notice: DebtNotice? = null,
    val loading: Boolean = false,
    /** Lần tải gần nhất thành công và bắt đầu sau lần gửi gần nhất: mục Khoản thu đủ mới để đối chiếu. */
    val fresh: Boolean = false,
    /** Sheet "Đánh dấu đã thu" (T11a). Hóa đơn của nó có dấu mà không [RecordForm.sending] thì sheet hiện lần ghi chưa rõ (TR21). */
    val record: RecordForm? = null,
    /** Lần ghi thu chưa rõ kết quả của học sinh này (L16b). */
    val attempts: List<UnsureAttempt> = emptyList(),
    /** Không đọc được dấu trên máy: chưa biết có lần ghi nào treo không nên không cho ghi thu, nhắc. */
    val attemptsUnread: Boolean = false,
    /** Hóa đơn đang gửi lại lần ghi trước. */
    val resending: String? = null,
    /** Hộp "Bỏ lần ghi" (TR67). */
    val discarding: UnsureAttempt? = null,
    val dunning: DunningSwitch = DunningSwitch(),
) {
    fun attemptFor(invoiceId: String): UnsureAttempt? = attempts.firstOrNull { it.mark.invoiceId == invoiceId }

    /** "Đã thấy khoản này" và "Không có, bỏ lần ghi này" bấm được. */
    val canReconcile: Boolean get() = fresh && resending == null
}

/** Công tắc nhắc nợ của em (V23). [busy]: đang gửi hoặc đang tải lại để kết luận. */
data class DunningSwitch(
    val busy: Boolean = false,
    /** Có lớp lỗi mà tải lại cũng lỗi: khóa công tắc tới khi tải được. */
    val unknown: Boolean = false,
    /** Lớp chưa theo lần bật ([on]) hoặc tắt vừa rồi. */
    val unsaved: List<ReceivableEnrollmentDto> = emptyList(),
    val on: Boolean = false,
)

sealed interface DebtNotice {
    data class DunningChanged(val on: Boolean) : DebtNotice
    data object DunningFailed : DebtNotice
    data class PaymentVoided(val amount: Long) : DebtNotice
    data object PaymentGone : DebtNotice
    data object ReminderSent : DebtNotice
    data object InvoiceGone : DebtNotice
    data class PaymentRecorded(val amount: Long) : DebtNotice
    /** Gửi lại mới biết lần trước đã vào, nhưng khoản đó đã bị hủy. */
    data object RecordedThenVoided : DebtNotice
    /** [why] `null` = server không cho biết. */
    data class NotRecorded(val why: RecordBlock?) : DebtNotice
    data class AttemptSeen(val amount: Long) : DebtNotice
    data class AttemptDiscarded(val amount: Long) : DebtNotice
    data object ResendOffline : DebtNotice
    /** Không đọc hoặc xóa được dấu trên máy. */
    data object StoreFailed : DebtNotice
}

/** [T11d] Công nợ của một học sinh: xem, ghi thu (T11a), hủy khoản thu ghi nhầm (T11e), gửi lời nhắc (T11f). */
class StudentDebtViewModel(
    private val api: ReceivablesApi,
    private val studentId: String,
    private val store: PaymentAttemptStore,
    /** Người dùng và tenant đang mở; `null` = chưa xác định được, không cho ghi thu. */
    private val owner: suspend () -> OutboxOwner?,
    /** Theo múi giờ tenant. */
    private val clock: Clock,
    val online: StateFlow<Boolean> = MutableStateFlow(true),
) : ViewModel() {
    private val _state = MutableStateFlow(StudentDebtUiState())
    val state: StateFlow<StudentDebtUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var invoiceJob: Job? = null

    /** Thử lại cùng nội dung sau khi mất phản hồi thì dùng lại khóa: không hủy, không nhắc hai lần. */
    private val keys = IdempotencyKeys()

    /** Lần nhắc chưa rõ kết quả: id hóa đơn → lời nhắc tay đã có trước khi gửi. */
    private val unsureReminds = mutableMapOf<String, Set<String>>()

    /** Mỗi lúc một thao tác trên dấu, để danh sách đọc trước không đè lên thay đổi sau. */
    private val marks = Mutex()

    /** Lần gửi lại vừa thành công (mã khoản thu, số tiền): báo sau khi tải lại, vì khoản đó có thể đã bị hủy. */
    private var resent: Pair<String, Long>? = null

    /** Lần đổi nhắc nợ chờ dữ liệu mới để kết luận. */
    private var dunningChange: DunningChange? = null

    /** Màn gọi mỗi lần hiện ra (mở, quay về từ T10a) và khi Thử lại. Bỏ lượt đang bay: số trong đó có thể đã cũ. */
    fun refresh() {
        job?.cancel()
        _state.update { it.copy(failed = false, notFound = false, refreshError = false, loading = true, fresh = false) }
        job = viewModelScope.launch {
            // Dấu trước, số sau: không lúc nào hiện nút ghi thu mà chưa biết hóa đơn có lần ghi treo không.
            loadAttempts()
            try {
                val debt = apiCall { api.studentDebt(studentId) }
                accept(debt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                val recorded = takeResent(null)
                val change = dunningChange
                if (change?.clean == true) dunningChange = null
                _state.update { s ->
                    val it = s.copy(loading = false, notice = recorded ?: s.notice).notReloaded(change)
                    when {
                        (e as? ApiError.Http)?.httpStatus == 404 ->
                            it.copy(debt = null, notFound = true, dunning = DunningSwitch(), voiding = null, reminding = null, record = null, discarding = null)
                        // Sheet tự báo và có nút Tải lại.
                        it.record?.reload == Reload.Loading -> it.copy(record = it.record.copy(reload = Reload.Failed))
                        it.debt != null -> it.copy(refreshError = change == null)
                        else -> it.copy(failed = true)
                    }
                }
            }
        }
    }

    /** Lệnh mất phản hồi mà tải lại thấy đã vào (hoặc máy khác đã làm): đóng hộp và báo, không để gửi lại. */
    private fun accept(debt: StudentReceivableHistoryDto) {
        // Đang gửi lại thì khóa còn dùng, kết quả của lần gửi đó quyết định.
        val reminded = if (_state.value.sending) emptySet() else unsureReminds.filter { (id, before) -> (manualReminderTimes(debt, id) - before).isNotEmpty() }.keys.toSet()
        reminded.forEach(::settleRemind)
        val recorded = takeResent(debt)
        val change = dunningChange
        dunningChange = null
        val outcome = change?.let { dunningOutcome(it, debt) }
        _state.update { it.accepted(debt, reminded).rebased(debt).copy(loading = false, fresh = true).let { s -> if (recorded == null) s else s.copy(notice = recorded) }.concluded(change, outcome) }
    }

    private fun StudentDebtUiState.concluded(change: DunningChange?, outcome: DunningOutcome?): StudentDebtUiState = when (outcome) {
        // Máy khác vừa đổi nốt lớp còn lại thì banner không còn đúng.
        null -> copy(dunning = dunning.copy(unknown = false, unsaved = dunning.unsaved.filter { u -> debt?.enrollments.orEmpty().any { it.enrollmentId == u.enrollmentId && it.dunningEnabled != dunning.on } }))
        DunningOutcome.Done -> copy(dunning = DunningSwitch(), notice = DebtNotice.DunningChanged(change!!.on))
        // Thử lại vẫn lỗi hết thì giữ banner nêu lớp.
        DunningOutcome.Failed -> copy(dunning = dunning.copy(busy = false, unknown = false), notice = DebtNotice.DunningFailed)
        is DunningOutcome.Partial -> copy(dunning = DunningSwitch(unsaved = outcome.classes, on = change!!.on))
    }

    /** Tải lại lỗi sau khi đổi nhắc nợ: mọi lớp đã báo lưu thì vẫn là xong, còn lại thì chưa rõ. */
    private fun StudentDebtUiState.notReloaded(change: DunningChange?): StudentDebtUiState = when {
        change == null || debt == null -> this
        change.clean -> copy(
            debt = debt.copy(
                dunningEnabled = change.on,
                enrollments = debt.enrollments.map { if (it.enrollmentId in change.targets) it.copy(dunningEnabled = change.on) else it },
            ),
            dunning = DunningSwitch(),
            notice = DebtNotice.DunningChanged(change.on),
        )
        else -> copy(dunning = DunningSwitch(unknown = true))
    }

    /** Bật hoặc tắt nhắc nợ của em: gọi lần lượt từng ghi danh chưa đúng, rồi luôn tải lại mới kết luận. */
    fun setDunning(on: Boolean) {
        val s = _state.value
        val targets = s.debt?.enrollments.orEmpty().filter { it.dunningEnabled != on }
        if (s.dunning.busy || s.dunning.unknown || targets.isEmpty() || !online.value) return
        // Lượt tải đang bay mang trạng thái trước khi đổi.
        job?.cancel()
        _state.update { it.copy(loading = false, dunning = it.dunning.copy(busy = true, unsaved = if (it.dunning.on == on) it.dunning.unsaved else emptyList(), on = on)) }
        viewModelScope.launch {
            var change = DunningChange(on, targets.map { it.enrollmentId }.toSet())
            for (e in targets) {
                try {
                    apiCall { api.setDunning(e.enrollmentId, EnrollmentDunningRequest(on)) }
                } catch (error: ApiError) {
                    change = change.copy(clean = false)
                    if ((error as? ApiError.Http)?.httpStatus in setOf(404, 409)) change = change.copy(gone = change.gone + e.enrollmentId)
                    // Mất kết nối: các lớp sau cũng chờ hết giờ, để lần tải lại nói lớp nào còn thiếu.
                    if (error == ApiError.Network || error == ApiError.Timeout) break
                }
            }
            dunningChange = change
            refresh()
        }
    }

    private fun takeResent(debt: StudentReceivableHistoryDto?): DebtNotice? {
        val (id, amount) = resent ?: return null
        resent = null
        val voided = debt?.payments?.any { it.id == id && it.voidedAt != null } == true
        return if (voided) DebtNotice.RecordedThenVoided else DebtNotice.PaymentRecorded(amount)
    }

    /** Sheet ghi thu đang mở thì theo số mới; hóa đơn không còn ghi được thì đóng và nói lý do. */
    private fun StudentDebtUiState.rebased(debt: StudentReceivableHistoryDto): StudentDebtUiState {
        val form = record ?: return this
        // Đang gửi, hoặc đang hiện lần ghi chưa rõ: nội dung đã gửi không được đổi.
        if (form.sending || attemptFor(form.invoice.id) != null) return this
        val inv = debt.invoices.firstOrNull { it.id == form.invoice.id }
        return when {
            inv == null -> copy(record = null, notice = DebtNotice.InvoiceGone)
            canRecord(inv) -> copy(record = rebase(form, inv))
            else -> copy(record = null, notice = DebtNotice.NotRecorded(recordBlock(inv.status)))
        }
    }

    private fun settleRemind(invoiceId: String) {
        unsureReminds.remove(invoiceId)
        keys.forget("remind:$invoiceId")
    }

    private fun StudentDebtUiState.accepted(debt: StudentReceivableHistoryDto, reminded: Set<String>): StudentDebtUiState = let {
        val remindDone = it.reminding != null && it.reminding.id in reminded
        val done = !it.sending && it.voiding != null && debt.payments.any { p -> p.id == it.voiding.id && p.voidedAt != null }
        it.copy(
            debt = debt,
            voiding = if (done) null else it.voiding,
            writeError = if (done || remindDone) null else it.writeError,
            voidInvoice = it.voiding?.let { p -> debt.invoices.firstOrNull { inv -> inv.id == p.invoiceId } } ?: it.voidInvoice,
            reminding = if (remindDone) null else it.reminding?.let { r -> debt.invoices.firstOrNull { inv -> inv.id == r.id } ?: r },
            notice = when {
                done -> DebtNotice.PaymentVoided(it.voiding.amount)
                remindDone -> DebtNotice.ReminderSent
                else -> it.notice
            },
        )
    }

    fun askVoid(payment: ReceivablePaymentDto) {
        val s = _state.value
        if (s.sending || payment.voidedAt != null) return
        val invoice = s.debt?.invoices?.firstOrNull { it.id == payment.invoiceId }
        _state.update { it.copy(voiding = payment, voidInvoice = invoice, voidReason = "", voidProblem = null, writeError = null) }
        invoiceJob?.cancel()
        if (invoice != null) return
        invoiceJob = viewModelScope.launch {
            try {
                val i = apiCall { api.invoice(payment.invoiceId) }
                _state.update { it.copy(voidInvoice = ReceivableInvoiceDto(i.id, i.code, i.periodMonth, i.status, i.totalAmount, i.paidAmount, i.remainingAmount, i.dueDate)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ApiError) {
                // Hộp vẫn nói hậu quả chung, không chặn hủy.
            }
        }
    }

    fun dismissVoid() {
        if (_state.value.sending) return
        invoiceJob?.cancel()
        close { it.copy(voiding = null) }
    }

    /** Đóng hộp khi lệnh vừa lỗi: có thể đã vào server, tải lại để danh sách nói đúng. */
    private fun close(change: (StudentDebtUiState) -> StudentDebtUiState) {
        val failed = _state.value.writeError != null
        _state.update { change(it).copy(writeError = null) }
        if (failed) refresh()
    }

    fun setVoidReason(v: String) = _state.update { it.copy(voidReason = v, voidProblem = null) }

    fun confirmVoid() {
        val s = _state.value
        val payment = s.voiding ?: return
        if (s.sending) return
        val problem = textProblem(s.voidReason, REASON_MAX)
        if (problem != null) {
            _state.update { it.copy(voidProblem = problem) }
            return
        }
        val body = VoidPaymentRequest(s.voidReason.trim())
        _state.update { it.copy(sending = true, writeError = null) }
        viewModelScope.launch {
            try {
                keys.run("void:${payment.id}", body) { key -> apiCall { api.voidPayment(payment.id, key, body) } }
                _state.update { it.copy(sending = false, voiding = null, notice = DebtNotice.PaymentVoided(payment.amount)) }
                refresh()
            } catch (e: ApiError) {
                val error = invoiceWriteError(e)
                _state.update {
                    when (error) {
                        InvoiceWriteError.NotFound -> it.copy(sending = false, voiding = null, notice = DebtNotice.PaymentGone)
                        InvoiceWriteError.Validation -> it.copy(sending = false, voidProblem = FieldProblem.Invalid)
                        else -> it.copy(sending = false, writeError = error)
                    }
                }
                if (error == InvoiceWriteError.Network || error == InvoiceWriteError.NotFound) refresh()
            }
        }
    }

    fun askRemind(invoice: ReceivableInvoiceDto) {
        val s = _state.value
        // L20a: phụ huynh có thể vừa trả đúng khoản đang chưa rõ.
        if (s.sending || !canRemind(invoice) || s.attemptsUnread || s.attemptFor(invoice.id) != null) return
        _state.update { it.copy(reminding = invoice, writeError = null) }
    }

    fun dismissRemind() {
        if (_state.value.sending) return
        close { it.copy(reminding = null) }
    }

    fun confirmRemind() {
        val s = _state.value
        val invoice = s.reminding ?: return
        if (s.sending) return
        unsureReminds.getOrPut(invoice.id) { s.debt?.let { manualReminderTimes(it, invoice.id) }.orEmpty() }
        _state.update { it.copy(sending = true, writeError = null) }
        viewModelScope.launch {
            try {
                keys.run("remind:${invoice.id}", Unit) { key -> apiCall { api.remind(invoice.id, key) } }
                settleRemind(invoice.id)
                _state.update { it.copy(sending = false, reminding = null, notice = DebtNotice.ReminderSent) }
                refresh()
            } catch (e: ApiError) {
                if (!e.retryable) settleRemind(invoice.id)
                val rejection = remindRejection(e)
                val error = invoiceWriteError(e)
                _state.update {
                    when {
                        rejection != null -> it.copy(sending = false, reminding = null, rejection = rejection)
                        error == InvoiceWriteError.NotFound -> it.copy(sending = false, reminding = null, notice = DebtNotice.InvoiceGone)
                        else -> it.copy(sending = false, writeError = error)
                    }
                }
                if (rejection != null || error == InvoiceWriteError.Network || error == InvoiceWriteError.NotFound) refresh()
            }
        }
    }

    /** Làm [change] rồi đọc lại dấu của chủ đang gắn. Ném khi chưa biết chủ hoặc CSDL lỗi. */
    private suspend fun syncAttempts(change: suspend (OutboxOwner) -> Unit = {}) = marks.withLock {
        val owner = checkNotNull(owner()) { "Chưa biết chủ dữ liệu" }
        change(owner)
        val list = store.paymentAttempts(owner, studentId).map { unsureAttempt(it, clock.millis()) }
        _state.update { s ->
            val problems = s.attempts.associate { it.mark.idempotencyKey to it.problem }
            s.copy(attemptsUnread = false, attempts = list.map { it.copy(problem = problems[it.mark.idempotencyKey]) })
        }
    }

    /** `false` = CSDL lỗi hoặc chưa biết chủ, dấu trên máy giữ nguyên. */
    private suspend fun trySync(change: suspend (OutboxOwner) -> Unit = {}): Boolean = try {
        syncAttempts(change)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private suspend fun loadAttempts() {
        if (!trySync()) _state.update { it.copy(attemptsUnread = true) }
    }

    /** Xóa hỏng thì dấu còn và màn vẫn hiện là chưa rõ: gửi lại cũng chỉ tính một lần. */
    private suspend fun settle(mark: PaymentAttempt): Boolean = trySync { store.removePaymentAttempt(mark.idempotencyKey) }

    fun askRecord(invoice: ReceivableInvoiceDto) {
        val s = _state.value
        if (s.sending || s.record != null || !canRecord(invoice) || s.attemptsUnread || s.attemptFor(invoice.id) != null) return
        _state.update { it.copy(record = RecordForm(invoice, paidOn = LocalDate.now(clock))) }
    }

    fun dismissRecord() {
        val s = _state.value
        val id = s.record?.invoice?.id ?: return
        if (s.record.sending || s.resending == id) return
        _state.update { it.copy(record = null) }
        if (s.attemptFor(id) != null) refresh()
    }

    /** Sửa nội dung: xóa lỗi của [field], giữ banner "vừa đổi" tới lần ghi sau. */
    private fun edit(field: RecordField?, change: (RecordForm) -> RecordForm) = _state.update { s ->
        val f = s.record?.takeIf { !it.busy } ?: return@update s
        s.copy(record = change(f).copy(rejected = f.rejected - setOfNotNull(field), error = null))
    }

    fun setFull(full: Boolean) = edit(RecordField.Amount) { if (it.full == full) it else it.copy(full = full, typed = "", missing = false) }
    fun setAmount(v: String) = edit(RecordField.Amount) { it.copy(typed = amountDigits(v, PAYMENT_AMOUNT_MAX), missing = false) }
    fun setMethod(m: PayMethod) = edit(null) { it.copy(method = m) }
    fun setNote(v: String) = edit(RecordField.Note) { it.copy(note = v) }
    fun setPaidOn(d: LocalDate) = edit(RecordField.PaidOn) {
        if (canPayOn(it.invoice, d, LocalDate.now(clock), clock.zone)) it.copy(paidOn = d) else it
    }

    /** "Ghi đã thu X"; sau khi tải số mới lỗi thì nút này là "Tải lại". */
    fun submitRecord() {
        val s = _state.value
        val form = s.record ?: return
        val debt = s.debt ?: return
        if (form.busy || s.attemptFor(form.invoice.id) != null) return
        if (form.reload == Reload.Failed) {
            _state.update { it.copy(record = form.copy(reload = Reload.Loading)) }
            refresh()
            return
        }
        val checked = form.copy(missing = form.amount == 0L)
        if (recordHasProblem(checked, debt) || form.note.trim().length > PAYMENT_NOTE_MAX) {
            _state.update { it.copy(record = checked) }
            return
        }
        val inv = form.invoice
        val attempt = PaymentAttempt(inv.id, studentId, inv.code, UUID.randomUUID().toString(), encodeBody(recordRequest(form)), clock.millis())
        val sent = form.copy(error = null, stale = false, changedFrom = null)
        _state.update { it.copy(record = sent.copy(sending = true)) }
        viewModelScope.launch {
            if (!trySync { store.addPaymentAttempt(it, attempt) }) {
                // Có thể hóa đơn đã có dấu mà màn chưa biết.
                loadAttempts()
                _state.update { it.copy(record = sent.copy(error = RecordError.NotSaved)) }
                return@launch
            }
            try {
                apiCall { api.recordPayment(inv.id, attempt.idempotencyKey, wireBody(attempt)) }
                settle(attempt)
                _state.update { it.copy(record = null, notice = DebtNotice.PaymentRecorded(form.amount)) }
                refresh()
            } catch (e: ApiError) {
                val rejection = recordRejection(e)
                if (rejection == null) unsure(attempt, sent, e) else rejected(attempt, sent, rejection)
            }
        }
    }

    private fun unsure(attempt: PaymentAttempt, form: RecordForm, e: ApiError) {
        // Lượt tải bắt đầu trước khi biết mất phản hồi không dùng để đối chiếu được.
        job?.cancel()
        val body = recordRequest(form)
        _state.update { it.copy(record = form, loading = false, fresh = false).withProblem(attempt, resendProblem(e, body)) }
    }

    private suspend fun rejected(attempt: PaymentAttempt, form: RecordForm, rejection: RecordRejection) {
        settle(attempt)
        _state.update {
            when (rejection) {
                RecordRejection.Stale -> it.copy(record = form.copy(reload = Reload.Loading))
                is RecordRejection.Blocked -> it.copy(record = null, notice = DebtNotice.NotRecorded(rejection.why))
                RecordRejection.Gone -> it.copy(record = null, notice = DebtNotice.InvoiceGone)
                is RecordRejection.Fields -> it.copy(record = form.copy(rejected = rejection.fields))
                is RecordRejection.Failed -> it.copy(record = form.copy(error = rejection.error))
            }
        }
        if (rejection !is RecordRejection.Fields && rejection !is RecordRejection.Failed) refresh()
    }

    private fun StudentDebtUiState.withProblem(mark: PaymentAttempt, problem: ResendProblem?) =
        copy(attempts = attempts.map { if (it.mark.idempotencyKey == mark.idempotencyKey) it.copy(problem = problem) else it })

    /** "Gửi lại lần ghi trước": đúng nội dung và khóa cũ. */
    fun resend(invoiceId: String) {
        val s = _state.value
        val key = s.attemptFor(invoiceId)?.mark?.idempotencyKey ?: return
        if (s.resending != null || s.record?.sending == true) return
        _state.update { it.copy(resending = invoiceId) }
        viewModelScope.launch {
            // Đọc lại ngay trước khi gửi: đúng tài khoản, dấu chưa bị bỏ, chưa quá 47 giờ.
            val read = trySync()
            val attempt = _state.value.attemptFor(invoiceId)?.takeIf { read && it.resendable && it.mark.idempotencyKey == key }
            if (attempt == null) {
                _state.update { it.copy(resending = null, notice = if (read) it.notice else DebtNotice.StoreFailed) }
                return@launch
            }
            try {
                val result = apiCall { api.recordPayment(invoiceId, key, wireBody(attempt.mark)) }
                settle(attempt.mark)
                resent = result.payment.id to attempt.body.amount
                _state.update { it.copy(resending = null).closeRecord(invoiceId) }
                refresh()
            } catch (e: ApiError) {
                val problem = resendProblem(e, attempt.body)
                job?.cancel()
                _state.update {
                    val next = it.copy(resending = null, loading = false, fresh = false).withProblem(attempt.mark, problem)
                    when {
                        problem?.refused == true -> next.closeRecord(invoiceId)
                        problem == null && it.record?.invoice?.id != invoiceId -> next.copy(notice = DebtNotice.ResendOffline)
                        else -> next
                    }
                }
                // Sheet còn mở thì đóng nó mới tải lại.
                if (_state.value.record?.invoice?.id != invoiceId) refresh()
            }
        }
    }

    private fun StudentDebtUiState.closeRecord(invoiceId: String) = if (record?.invoice?.id == invoiceId) copy(record = null) else this

    /** "Đã thấy khoản này". */
    fun markSeen(invoiceId: String) {
        val attempt = _state.value.takeIf { it.canReconcile }?.attemptFor(invoiceId) ?: return
        dropAttempt(attempt, DebtNotice.AttemptSeen(attempt.body.amount))
    }

    /** "Không có, bỏ lần ghi này": hỏi lại trước. */
    fun askDiscard(invoiceId: String) {
        val attempt = _state.value.takeIf { it.canReconcile }?.attemptFor(invoiceId) ?: return
        _state.update { it.copy(discarding = attempt) }
    }

    fun dismissDiscard() = _state.update { it.copy(discarding = null) }

    fun confirmDiscard() {
        val attempt = _state.value.discarding ?: return
        dismissDiscard()
        dropAttempt(attempt, DebtNotice.AttemptDiscarded(attempt.body.amount))
    }

    private fun dropAttempt(attempt: UnsureAttempt, done: DebtNotice) {
        viewModelScope.launch {
            val removed = settle(attempt.mark)
            _state.update { it.copy(notice = if (removed) done else DebtNotice.StoreFailed) }
        }
    }

    fun dismissRejection() = _state.update { it.copy(rejection = null) }

    fun noticeShown() = _state.update { it.copy(notice = null) }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }
}
