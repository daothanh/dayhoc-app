package vn.dayhoc.app.teacher.compliance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys

sealed interface ComplianceNotice {
    data object RefreshFailed : ComplianceNotice
    data object DismissFailed : ComplianceNotice
    data object MarkFailed : ComplianceNotice
    data object MarkInProgress : ComplianceNotice

    /** Kèm nút gửi lại đúng lệnh [done]. */
    data class MarkUnsure(val done: Boolean) : ComplianceNotice
    data object NumberSaved : ComplianceNotice
    data object NumberRemoved : ComplianceNotice
}

/** T13a. Chỉ nằm trong bộ nhớ. */
data class NumberForm(
    val saved: String?,
    val text: String,
    val sending: Boolean = false,
    val error: WriteError? = null,
    /** Có lần gửi chưa rõ kết quả: server có thể đang giữ số khác [saved]. */
    val unsure: Boolean = false,
    /** Đang hỏi "Bỏ thay đổi?". */
    val closing: Boolean = false,
    /** Đang hỏi "Bỏ số giấy đã lưu?"; [error] khi đó là lỗi của lệnh bỏ. */
    val removing: Boolean = false,
) {
    val value get() = text.trim()
    val dirty get() = unsure || value != saved.orEmpty()
    val canSave get() = !sending && dirty && value.isNotEmpty()
}

data class ComplianceUiState(
    /** Năm của thông báo đã mở màn; `null` = mở từ tab Thêm. */
    val notifiedYear: Int? = null,
    /** Năm nay theo server; `null` = chưa biết. */
    val nowYear: Int? = null,
    /** Năm đang xem; `null` = chưa có trả lời đầu tiên. */
    val year: Int? = notifiedYear,
    /** Của [year]; `null` = đang tải, trừ khi có [bookError]. */
    val book: RevenueBookDto? = null,
    val bookError: ApiError? = null,
    val checklist: ChecklistDto? = null,
    val checklistError: ApiError? = null,
    val refreshing: Boolean = false,
    val dismissed: Set<String> = emptySet(),
    val dismissing: Boolean = false,
    val marking: Boolean = false,
    val number: NumberForm? = null,
    val notice: ComplianceNotice? = null,
) {
    val years: List<Int> get() = yearOptions(nowYear, notifiedYear, year)
    val canReturnToNow: Boolean get() = notifiedYear != null && nowYear != null && notifiedYear != nowYear && year != nowYear

    /** Hai mốc cùng lúc thì chỉ hiện mốc cao. */
    val banner: TaxThresholdDto? get() = book?.let { openAlerts(it, dismissed).lastOrNull()?.second }

    /** Mất mạng mà chưa có gì để hiện. */
    val offline: Boolean get() = book == null && checklist == null && bookError == ApiError.Network && checklistError != null
}

/** [T13] Tuân thủ & thuế. */
class ComplianceViewModel(private val api: ComplianceApi, notifiedYear: Int?, private val online: StateFlow<Boolean>) : ViewModel() {
    private val _state = MutableStateFlow(ComplianceUiState(notifiedYear))
    val state: StateFlow<ComplianceUiState> = _state.asStateFlow()

    private var bookJob: Job? = null
    private var listJob: Job? = null
    private var refreshJob: Job? = null
    private var refreshFailed = false
    private val keys = IdempotencyKeys()

    /** Có lần đánh dấu chưa rõ kết quả, tới khi server trả checklist: lỗi của lần thử lại không nói gì về lần đó. */
    private var markUnsure = false

    /** Mỗi lần màn hiện, kéo để làm mới, và Thử lại khi mất mạng. Lỗi thì giữ số cũ và báo một lần. */
    fun refresh(pull: Boolean = false) {
        refreshJob?.cancel()
        refreshFailed = false
        _state.update { it.copy(refreshing = pull) }
        loadBook()
        loadChecklist()
        refreshJob = viewModelScope.launch {
            listOfNotNull(bookJob, listJob).joinAll()
            _state.update { it.copy(refreshing = false, notice = if (refreshFailed) ComplianceNotice.RefreshFailed else it.notice) }
        }
    }

    fun select(year: Int) {
        if (year == _state.value.year) return
        _state.update { it.copy(year = year, book = null) }
        loadBook(checkNow = false)
    }

    /** Năm đang xem là năm nay (hoặc chưa biết) thì gọi không kèm năm để biết năm nay theo server. */
    fun loadBook(checkNow: Boolean = true) {
        bookJob?.cancel()
        val asked = _state.value.year
        val other = asked != null && asked != _state.value.nowYear
        _state.update { it.copy(bookError = null) }
        bookJob = viewModelScope.launch {
            if (other && checkNow) launch {
                try {
                    val now = apiCall { api.revenueBook() }.year
                    _state.update { it.copy(nowYear = now) }
                } catch (e: ApiError) {
                    // Chưa biết năm nay: chỉ có năm của thông báo, làm mới thì thử lại.
                }
            }
            try {
                var book = apiCall { api.revenueBook(asked.takeIf { other }) }
                if (!other) {
                    _state.update { it.copy(nowYear = book.year) }
                    // Vừa sang năm mới: vẫn xem năm cũ.
                    if (asked != null && book.year != asked) book = apiCall { api.revenueBook(asked) }
                }
                _state.update { it.copy(year = asked ?: book.year, book = book) }
            } catch (e: ApiError) {
                if (_state.value.book == null) _state.update { it.copy(bookError = e) } else refreshFailed = true
            }
        }
    }

    /** Đang ghi hoặc đang mở T13a thì thôi: bản tải về có thể cũ hơn lệnh vừa gửi. */
    fun loadChecklist() {
        if (_state.value.run { marking || number != null }) return
        listJob?.cancel()
        _state.update { it.copy(checklistError = null) }
        listJob = viewModelScope.launch {
            try {
                val list = apiCall { api.checklist() }
                // Đã thấy server đang giữ gì: lệnh sau là lệnh mới.
                keys.forget(REGISTERED)
                keys.forget(REGISTRATION_NO)
                markUnsure = false
                _state.update { it.copy(checklist = list) }
            } catch (e: ApiError) {
                if (_state.value.checklist == null) _state.update { it.copy(checklistError = e) } else refreshFailed = true
            }
        }
    }

    /** Đóng mốc thấp trước, mốc cao sau; lỗi thì dừng, giữ banner. */
    fun dismissBanner() {
        val s = _state.value
        val alerts = s.book?.let { openAlerts(it, s.dismissed) }.orEmpty()
        if (s.dismissing || alerts.isEmpty()) return
        _state.update { it.copy(dismissing = true) }
        viewModelScope.launch {
            try {
                for ((alert) in alerts) {
                    apiCall { api.dismissAlert(alert.id) }
                    _state.update { it.copy(dismissed = it.dismissed + alert.id) }
                }
            } catch (e: ApiError) {
                if (e is ApiError.Http && e.httpStatus == 404) loadBook() else _state.update { it.copy(notice = ComplianceNotice.DismissFailed) }
            }
            _state.update { it.copy(dismissing = false) }
        }
    }

    /** Mục "Đăng ký hộ kinh doanh"; dấu chỉ đổi khi server nhận. */
    fun mark(done: Boolean) {
        val s = _state.value
        if (s.marking || s.number != null || s.checklist?.items?.firstOrNull { it.itemKey == REGISTERED }?.done == done) return
        fun failed() = if (markUnsure) ComplianceNotice.MarkUnsure(done) else ComplianceNotice.MarkFailed
        if (!online.value) return _state.update { it.copy(notice = failed()) }
        listJob?.cancel()
        _state.update { it.copy(marking = true) }
        viewModelScope.launch {
            try {
                val list = update(REGISTERED, UpdateItemRequest(if (done) DONE else TODO))
                markUnsure = false
                _state.update { it.copy(marking = false, checklist = list) }
            } catch (e: ApiError) {
                val error = writeError(e)
                if (error == WriteError.Unsure || error == WriteError.InProgress) markUnsure = true
                val notice = if (error == WriteError.InProgress) ComplianceNotice.MarkInProgress else failed()
                _state.update { it.copy(marking = false, notice = notice) }
            }
        }
    }

    private suspend fun update(itemKey: String, body: UpdateItemRequest) = keys.run(itemKey, body) { key -> apiCall { api.updateItem(itemKey, key, body) } }

    // --- T13a ---

    fun openNumber() {
        val s = _state.value
        if (s.number != null || s.marking || s.checklist == null) return
        listJob?.cancel()
        val saved = savedNumber(s.checklist)
        _state.update { it.copy(number = NumberForm(saved, saved.orEmpty())) }
    }

    private fun form(change: (NumberForm) -> NumberForm) = _state.update { s -> s.copy(number = s.number?.let(change)) }

    fun editNumber(text: String) = form { if (it.sending) it else it.copy(text = text.take(REGISTRATION_MAX), error = null) }

    fun saveNumber() {
        val f = _state.value.number ?: return
        if (f.canSave) send(UpdateItemRequest(DONE, RegistrationDto(f.value)), ComplianceNotice.NumberSaved)
    }

    fun askRemove() = form { if (it.sending) it else it.copy(removing = true, error = null) }

    fun removeNumber() {
        val f = _state.value.number ?: return
        if (f.removing && !f.sending) send(UpdateItemRequest(TODO), ComplianceNotice.NumberRemoved)
    }

    /** "Giữ lại": về sheet. Lệnh bỏ chưa rõ kết quả thì đóng hẳn và tải lại để thấy số còn hay không. */
    fun keepNumber() {
        val f = _state.value.number ?: return
        if (f.sending) return
        if (f.unsure) closeNumber() else form { it.copy(removing = false, error = null) }
    }

    private fun send(body: UpdateItemRequest, done: ComplianceNotice) {
        if (!online.value) return form { it.copy(error = WriteError.Offline) }
        form { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            try {
                val list = update(REGISTRATION_NO, body)
                markUnsure = false
                _state.update { it.copy(checklist = list, number = null, notice = done) }
            } catch (e: ApiError) {
                val error = writeError(e)
                // 422 là server từ chối hẳn. 401, 403, 429 bị chặn trước khi tra khóa: không nói gì về lần gửi trước.
                form { it.copy(sending = false, error = error, unsure = error == WriteError.Unsure || error == WriteError.InProgress || it.unsure && error !is WriteError.Invalid) }
            }
        }
    }

    /** Đóng, vuốt xuống hoặc Back ở T13a. */
    fun leaveNumber() {
        val f = _state.value.number ?: return
        when {
            f.sending -> Unit
            f.dirty -> form { it.copy(closing = true) }
            else -> closeNumber()
        }
    }

    fun stayInNumber() = form { it.copy(closing = false) }

    fun closeNumber() {
        val unsure = _state.value.number?.unsure == true
        _state.update { it.copy(number = null) }
        if (unsure || markUnsure) loadChecklist()
    }

    fun noticeShown() = _state.update { it.copy(notice = null) }
}
