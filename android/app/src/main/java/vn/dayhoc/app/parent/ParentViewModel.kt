package vn.dayhoc.app.parent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.core.notifications.GradeRef
import vn.dayhoc.app.core.notifications.NotificationTarget

enum class ParentPhase { Loading, Consent, Failed, Ready }

/** Thứ mở từ thông báo không còn xem được. */
sealed interface Gone {
    data class Child(val name: String?) : Gone

    /** [studentId]: em của hóa đơn, để lọc tab Học phí. */
    data class Invoice(val studentId: String?) : Gone

    /** Lớp của tin "có điểm mới" không còn điểm nào để xem. */
    data object Grade : Gone
}

data class ParentUiState(
    val phase: ParentPhase = ParentPhase.Loading,
    /** Phiên bản điều khoản phụ huynh đang đọc ở P01a. */
    val termsVersion: String? = null,
    val accepting: Boolean = false,
    val consentError: ConsentError? = null,
    val children: List<FamilyStudentDto> = emptyList(),
    val selectedId: String? = null,
    val week: WeekView? = null,
    /** Một ngày trong tuần đang xem khi mở từ tin đổi lịch; `null` = tuần này. */
    val weekDay: LocalDate? = null,
    val weekLoading: Boolean = false,
    val weekFailed: Boolean = false,
    /** Lần gọi gần nhất lỗi vì mất mạng: banner ngoại tuyến (tính năng gia đình chỉ chạy khi có mạng). */
    val offline: Boolean = false,
    /** "Thử lại" ở màn mất mạng đang chạy: giữ màn, nút quay. */
    val retrying: Boolean = false,
    /** Báo vắng đang hiệu lực của con đang xem (C15), buổi gần nhất trước. */
    val absences: List<AbsenceDto> = emptyList(),
    /** Báo vắng đang hủy (nút "Hủy" quay). */
    val cancelling: String? = null,
    /** Lỗi hủy báo vắng; màn báo một lần rồi gọi [ParentViewModel.noticeShown]. */
    val notice: AbsenceError? = null,
    /** P05a đang gửi mã mời ("Đang kiểm tra…"). */
    val redeeming: Boolean = false,
    val inviteError: InviteError? = null,
    /** 429 `INVITE_CODE_LOCKED` (B29): khóa nhập tới lúc này, màn đếm ngược. */
    val lockedUntil: Instant? = null,
    /** Tên con vừa thêm bằng lời mời: màn báo "Đã thêm …" một lần rồi gọi [ParentViewModel.addedShown]. */
    val added: String? = null,
    /** Màn báo một lần rồi gọi [ParentViewModel.goneShown]. */
    val gone: Gone? = null,
    /** Tin "có điểm mới" của con đang chọn: màn mở P20 rồi gọi [ParentViewModel.gradeOpened]. */
    val openGrade: GradeRef? = null,
) {
    val selected: FamilyStudentDto? get() = children.firstOrNull { it.id == selectedId }
}

/**
 * Không gian phụ huynh (NA-11a): tab Con (P02 rút gọn) và P01a. Gọi thẳng các API `family`; 403 `CONSENT_REQUIRED`
 * ở bất kỳ lời gọi nào thì chuyển sang P01a, đồng ý xong thì tải lại.
 * [selectedChild] sống theo phiên app (AppContainer) để đổi vai trò rồi quay lại vẫn đúng con đang xem.
 */
class ParentViewModel(
    private val api: ParentApi,
    private val selectedChild: MutableStateFlow<String?>,
    private val now: () -> Instant = Instant::now,
    /** shortcut: múi giờ máy vì vai trò phụ huynh không gắn tenant (membership.timezone = null); cần múi giờ theo lớp từ API nếu con học lớp ở múi giờ khác. */
    val zone: ZoneId = ZoneId.systemDefault(),
    /** Danh sách con để vào được tab Con khi mất mạng. */
    private val cache: FamilyCache? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(ParentUiState())
    val state: StateFlow<ParentUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var childrenJob: Job? = null
    private var weekJob: Job? = null
    private var absencesJob: Job? = null

    private val consent = ConsentSender(api)

    /** Em phải mở theo thông báo, chờ danh sách con tải xong. */
    private var opening: NotificationTarget.Child? = null

    /** `Idempotency-Key` của lần nhập mời gần nhất: chỉ dùng lại khi thử lại đúng mã đó sau lỗi có thể đã tới server. */
    private var inviteKey: String? = null
    private var lastCode: String? = null

    init {
        load()
    }

    /** Tải danh sách con: lần đầu, Thử lại, sau khi đồng ý điều khoản. */
    fun load() {
        if (job?.isActive == true) return
        childrenJob?.cancel()
        _state.update { if (it.phase == ParentPhase.Failed && it.offline) it.copy(retrying = true) else it.copy(phase = ParentPhase.Loading) }
        job = viewModelScope.launch {
            val slow = launch {
                delay(ApiError.CACHE_WAIT_MS)
                cache?.children()?.let { showChildren(it, fresh = false) }
            }
            try {
                val children = fetchChildren()
                slow.cancel()
                // Đã hủy (đăng xuất, rời không gian) thì không ghi lại con vào kho của phiên.
                ensureActive()
                if (_state.value.phase == ParentPhase.Ready) mergeChildren(children) else showChildren(children, fresh = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                slow.cancel()
                _state.update { it.copy(retrying = false) }
                if (toConsent(e)) return@launch
                val saved = if (e.allowsCache) cache?.children() else null
                when {
                    saved == null -> _state.update { it.copy(phase = ParentPhase.Failed, offline = e.isOffline()) }
                    _state.value.phase == ParentPhase.Ready -> _state.update { it.copy(offline = e.isOffline()) }
                    else -> showChildren(saved, fresh = false, offline = e.isOffline())
                }
            }
        }
    }

    /** Tải danh sách con và lưu lại. 403: không còn quyền xem con nào, bỏ bản lưu. */
    private suspend fun fetchChildren(): List<FamilyStudentDto> {
        val user = cache?.userId()
        try {
            return apiCall { api.students() }.items.also { cache?.saveChildren(user, it) }
        } catch (e: ApiError.Http) {
            if (e.httpStatus == 403) cache?.clear(user)
            throw e
        }
    }

    /** [fresh] `false` = bản lưu: em của thông báo chưa có trong đó thì có thể vừa được thêm, chờ bản mới chứ không báo mất. */
    private fun showChildren(children: List<FamilyStudentDto>, fresh: Boolean, offline: Boolean = false) {
        val target = opening
        val wanted = target?.let { childToOpen(it.studentIds, children, selectedChild.value) }
        if (fresh || wanted != null) opening = null
        val found = target.takeIf { wanted != null }
        val selected = wanted ?: childToOpen(emptyList(), children, selectedChild.value)
        // Bản lưu có thể thiếu con vừa thêm: chỉ đổi con đang chọn khi tin nói rõ con nào.
        if (fresh || selected in target?.studentIds.orEmpty()) selectedChild.value = selected
        _state.update {
            it.copy(
                phase = ParentPhase.Ready, children = children, selectedId = selected, offline = offline, retrying = false,
                week = null, weekDay = otherWeek(found?.day, today()), absences = if (selected == it.selectedId) it.absences else emptyList(),
                openGrade = found?.grade,
                gone = if (fresh && target != null && wanted == null && target.studentIds.isNotEmpty()) Gone.Child(target.name) else it.gone,
            )
        }
        selected?.let(::loadWeek)
    }

    /** Danh sách mới khi tab Con đang hiện: em đang xem còn đó thì giữ tuần, bị gỡ thì báo rồi sang em khác. */
    private fun mergeChildren(children: List<FamilyStudentDto>) {
        if (opening != null) return showChildren(children, fresh = true)
        // Con đã chọn chưa có trong bản lưu thì giờ mới sang được; không thì giữ con đang hiện.
        val selected = childToOpen(emptyList(), children, selectedChild.value.takeIf { id -> children.any { it.id == id } } ?: _state.value.selectedId)
        selectedChild.value = selected
        val before = _state.value.selected
        val after = children.firstOrNull { it.id == selected }
        val backOnline = _state.value.offline
        _state.update { it.copy(children = children, offline = false) }
        if (after?.id == before?.id && after?.away == before?.away) {
            if (backOnline && _state.value.weekFailed) retryWeek()
            return
        }
        weekJob?.cancel()
        absencesJob?.cancel()
        val gone = before?.takeIf { b -> children.none { it.id == b.id } }?.let { Gone.Child(it.fullName) }
        _state.update { it.copy(selectedId = selected, week = null, weekDay = null, absences = emptyList(), gone = gone ?: it.gone) }
        selected?.let(::loadWeek)
    }

    /** Mở em của thông báo. Luôn tải lại danh sách con: em có thể vừa đổi lớp, vừa được thêm hoặc vừa bị gỡ. */
    fun openChild(target: NotificationTarget.Child) {
        opening = target
        // Lời gọi đang treo không giải quyết được tin này khi nó lỗi.
        job?.cancel()
        load()
    }

    /** Tab Con hiện lại, app trở lại: máy khác có thể vừa gỡ hoặc thêm con. Tải ngầm, lỗi thì giữ danh sách cũ. */
    fun refreshChildren() {
        if (_state.value.phase != ParentPhase.Ready || childrenJob?.isActive == true) return
        childrenJob = viewModelScope.launch {
            try {
                val children = fetchChildren()
                ensureActive()
                // Lượt đầu có thể còn treo: lỗi muộn của nó không được báo ngoại tuyến đè lên bản mới.
                job?.cancel()
                mergeChildren(children)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                toConsent(e)
            }
        }
    }

    /** Rời tuần của tin đổi lịch. */
    fun showThisWeek() {
        _state.update { it.copy(week = null, weekDay = null) }
        retryWeek()
    }

    /** Hóa đơn mở từ thông báo trả 404. */
    fun invoiceGone(studentId: String?) = _state.update { it.copy(gone = Gone.Invoice(studentId)) }

    /** Lớp mở từ thông báo, hoặc đang xem ở P20, không còn điểm nào. */
    fun gradeGone() = _state.update { it.copy(gone = Gone.Grade) }

    fun gradeOpened() = _state.update { it.copy(openGrade = null) }

    /** Mạng vừa có lại. */
    fun reconnected() = if (_state.value.phase == ParentPhase.Failed) load() else refreshChildren()

    fun goneShown() = _state.update { it.copy(gone = null) }

    /** Chọn con ở sheet C18. */
    fun select(id: String) {
        if (_state.value.children.none { it.id == id }) return
        // Tự chọn con thì thôi sang em của thông báo, em vừa thêm còn đang chờ mạng.
        opening = null
        selectedChild.value = id
        if (id == _state.value.selectedId) return
        _state.update { it.copy(selectedId = id, week = null, weekDay = null, absences = emptyList()) }
        loadWeek(id)
    }

    fun retryWeek() {
        _state.value.selectedId?.let(::loadWeek)
    }

    /** Tải lại báo vắng của con đang xem: quay lại từ P04, sau khi hủy. Lỗi mạng giữ danh sách cũ. */
    fun refreshAbsences() {
        if (_state.value.phase != ParentPhase.Ready) return
        val id = _state.value.selected?.takeUnless { it.away }?.id ?: return
        absencesJob?.cancel()
        absencesJob = viewModelScope.launch {
            try {
                val items = apiCall { api.absences(id) }.items
                _state.update { if (it.selectedId == id) it.copy(absences = items) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                toConsent(e)
            }
        }
    }

    /** "Hủy báo vắng" sau khi xác nhận. 204 (cả khi đã hủy trước đó) → bỏ khỏi danh sách; 409 đã bắt đầu, 404 → báo và tải lại. */
    fun cancelAbsence(absenceId: String) {
        if (_state.value.cancelling != null) return
        // Danh sách đang tải có thể vẫn chứa dòng sắp hủy: bỏ kết quả đó.
        absencesJob?.cancel()
        _state.update { it.copy(cancelling = absenceId, notice = null) }
        viewModelScope.launch {
            try {
                apiCall { api.cancelAbsence(absenceId) }
                _state.update { s -> s.copy(cancelling = null, absences = s.absences.filterNot { it.id == absenceId }) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update { it.copy(cancelling = null) }
                if (toConsent(e)) return@launch
                val error = absenceError(e)
                _state.update { it.copy(notice = error) }
                if (error.needsRefresh()) refreshAbsences()
            }
        }
    }

    fun noticeShown() = _state.update { it.copy(notice = null) }

    /**
     * P05a "Tiếp tục" với mã ngắn (link đi qua thẻ lời mời, [InviteFlow]). Thành công thì tải lại danh sách con và chọn con mới.
     * Membership phụ huynh đã có sẵn (đang ở không gian phụ huynh) nên không cần tải lại danh sách vai trò.
     */
    fun redeem(raw: String) {
        val s = _state.value
        if (s.redeeming || s.lockedUntil?.isAfter(now()) == true) return
        val code = (parseInviteInput(raw) as? InviteInput.Code)?.code
        if (code == null) {
            _state.update { it.copy(inviteError = InviteError.Format) }
            return
        }
        val key = inviteKey?.takeIf { code == lastCode } ?: UUID.randomUUID().toString()
        inviteKey = key
        lastCode = code
        _state.update { it.copy(redeeming = true, inviteError = null, lockedUntil = null) }
        viewModelScope.launch {
            try {
                val accepted = apiCall { api.redeemCode(key, RedeemCodeRequest(code)) }
                inviteKey = null
                selectedChild.value = accepted.studentId
                _state.update { it.copy(redeeming = false, added = accepted.studentName) }
                job?.cancel()
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                val http = e as? ApiError.Http
                // 410 giữ khóa: gửi lại y hệt thì server phát lại 410 đã lưu, không tính thêm một lần sai.
                if (!e.retryable && http?.httpStatus != 410) inviteKey = null
                _state.update { it.copy(redeeming = false) }
                if (toConsent(e)) return@launch
                if (http?.httpStatus == 429 && http.code == ParentApi.INVITE_CODE_LOCKED) {
                    // Thiếu retryAfterSec thì khóa 15 phút như cửa sổ đếm sai của server.
                    _state.update { it.copy(lockedUntil = now().plusSeconds((http.retryAfterSec ?: 900).toLong())) }
                    return@launch
                }
                val error = when {
                    e.isOffline() -> InviteError.Network
                    http?.httpStatus == 410 -> InviteError.Invalid
                    http?.httpStatus == 422 && http.code == ApiError.VALIDATION_FAILED -> InviteError.Format
                    else -> InviteError.Generic
                }
                _state.update { it.copy(inviteError = error) }
            }
        }
    }

    /** Sửa ô nhập thì bỏ lỗi cũ. */
    fun clearInviteError() = _state.update { it.copy(inviteError = null) }

    /** Vừa nhận lời mời qua thẻ rồi mở không gian này: báo "Đã thêm …". */
    fun childAdded(name: String) = _state.update { it.copy(added = name) }

    fun addedShown() = _state.update { it.copy(added = null) }

    /** P01a "Đồng ý & tiếp tục". */
    fun accept() {
        val version = _state.value.termsVersion ?: return
        if (_state.value.accepting) return
        _state.update { it.copy(accepting = true, consentError = null) }
        viewModelScope.launch {
            val failure = consent.send(version)
            _state.update {
                it.copy(accepting = false, consentError = failure?.error, termsVersion = if (failure == null) null else failure.termsVersion ?: version)
            }
            if (failure == null) load()
        }
    }

    private fun loadWeek(id: String) {
        weekJob?.cancel()
        // Đang nghỉ: không có lịch, không có báo vắng để hỏi.
        if (_state.value.selected?.away == true) {
            absencesJob?.cancel()
            _state.update { it.copy(week = null, weekLoading = false, weekFailed = false, absences = emptyList()) }
            return
        }
        refreshAbsences()
        _state.update { it.copy(weekLoading = true, weekFailed = false) }
        val day = _state.value.weekDay?.toString()
        weekJob = viewModelScope.launch {
            try {
                val week = weekView(apiCall { api.attendance(id, day) }, now(), zone)
                _state.update { if (it.selectedId == id) it.copy(week = week, weekLoading = false, offline = false) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiError && toConsent(e)) return@launch
                // Ngày giờ sai định dạng cũng rơi về lỗi, không làm sập app.
                _state.update { it.copy(weekLoading = false, weekFailed = true, offline = e is ApiError && e.isOffline()) }
            }
        }
    }

    private fun today() = now().atZone(zone).toLocalDate()

    /** Lỗi từ màn khác của không gian phụ huynh (tab Thông báo): 403 `CONSENT_REQUIRED` → P01a, lỗi khác bỏ qua. */
    fun onApiError(e: ApiError) {
        viewModelScope.launch { toConsent(e) }
    }

    /** 403 `CONSENT_REQUIRED` → P01a với phiên bản từ lỗi (thiếu thì hỏi `consents/status`). `false` nếu không phải lỗi này. */
    private suspend fun toConsent(e: ApiError): Boolean {
        val version = (consent.needed(e) ?: return false).termsVersion
        weekJob?.cancel()
        _state.update {
            if (version == null) {
                it.copy(phase = ParentPhase.Failed, offline = false)
            } else {
                it.copy(phase = ParentPhase.Consent, termsVersion = version, consentError = null, weekLoading = false)
            }
        }
        return true
    }
}

internal fun ApiError.isOffline() = this == ApiError.Network || this == ApiError.Timeout
