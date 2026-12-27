package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys
import vn.dayhoc.app.teacher.onboarding.Snack

data class StudentProfileUiState(
    val profile: StudentProfileDto? = null,
    /** Lần tải đầu, chưa có dữ liệu. */
    val loading: Boolean = true,
    val failed: Boolean = false,
    /** Hồ sơ không còn (404). */
    val notFound: Boolean = false,
    val refreshing: Boolean = false,
    /** Phụ huynh đang tạo link mời (nút ở trạng thái Loading). */
    val invitingGuardianId: String? = null,
    /** Đang tải lại để mở form sửa. */
    val opening: Boolean = false,
    /** Đã có bản mới nhất: màn mở form rồi gọi [StudentProfileViewModel.editOpened]. */
    val editReady: Boolean = false,
    val dunning: DunningSwitch = DunningSwitch(),
    /** Đang hủy lịch chờ. */
    val cancelling: Boolean = false,
    /** Mọi lớp đang mở của em đều chỉ xem (vượt gói): khóa Mời / Gửi lại. */
    val inviteLocked: Boolean = false,
    val share: ShareInvite? = null,
    val snack: Snack? = null,
) {
    /** Mỗi lúc một việc: link vừa tạo mà sửa SĐT ngay thì chết trước khi kịp gửi. */
    val busy get() = invitingGuardianId != null || opening || dunning.busy || cancelling
}

/**
 * [T07] Hồ sơ học sinh (US-1.4, US-1.7): xem hồ sơ, mời / gửi lại link phụ huynh (US-1.6), bật tắt nhắc nợ của em, mở form sửa [T07f].
 */
class StudentProfileViewModel(
    private val api: ClassesApi,
    private val studentId: String,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
    private val _state = MutableStateFlow(StudentProfileUiState())
    val state: StateFlow<StudentProfileUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var lockJob: Job? = null
    private var keys = IdempotencyKeys()

    /** Riêng với khóa mời vì phải còn sau khi tải lại. */
    private val cancelKeys = IdempotencyKeys()

    /** Lần đổi nhắc nợ chờ dữ liệu mới để kết luận. */
    private var dunningChange: DunningChange? = null

    init {
        refresh()
    }

    /** Lần đầu, kéo để làm mới, quay lại sau khi mời. Đang tải hoặc đang đổi nhắc nợ thì bỏ qua. */
    fun refresh() {
        if (job?.isActive == true) return
        val first = _state.value.profile == null
        _state.update { it.copy(loading = first, refreshing = !first, failed = false) }
        job = viewModelScope.launch {
            try {
                loaded(apiCall { api.studentProfile(studentId) })
            } catch (e: ApiError) {
                when {
                    gone(e) -> Unit
                    _state.value.profile == null -> _state.update { it.copy(loading = false, failed = true) }
                    else -> _state.update { it.copy(refreshing = false, snack = Snack(R.string.today_refresh_failed)) }
                }
            }
        }
    }

    /** Chạy riêng để hồ sơ hiện ngay và không chặn lần tải sau; lỗi thì để mở, server vẫn chặn. */
    private fun updateInviteLock(p: StudentProfileDto) {
        lockJob?.cancel()
        lockJob = viewModelScope.launch {
            val locked = p.guardians.any { it.inviteStatus != "activated" } && try {
                allClassesReadOnly(p, apiCall { api.list("active") }.items.filter { it.readOnly }.map { it.id }.toSet())
            } catch (_: ApiError) {
                false
            }
            _state.update { it.copy(inviteLocked = locked) }
        }
    }

    private fun loaded(p: StudentProfileDto) {
        // Đã thấy trạng thái mời mới nhất. Giữ khóa của lần mời mất phản hồi thì sau khi đổi SĐT, server trả lại link đã bị thu hồi.
        keys = IdempotencyKeys()
        _state.update { it.copy(profile = p, loading = false, refreshing = false) }
        concludeDunning(p)
        updateInviteLock(p)
    }

    private fun gone(e: ApiError): Boolean {
        if ((e as? ApiError.Http)?.httpStatus != 404) return false
        dunningChange = null
        _state.update { StudentProfileUiState(loading = false, notFound = true) }
        return true
    }

    /** "Sửa": tải lại rồi mới mở form, vì lưu phụ huynh là thay cả danh sách (A2). */
    fun openEdit() {
        if (_state.value.busy || _state.value.profile == null) return
        job?.cancel()
        _state.update { it.copy(opening = true, refreshing = false) }
        job = viewModelScope.launch {
            try {
                loaded(apiCall { api.studentProfile(studentId) })
                _state.update { it.copy(opening = false, editReady = true) }
            } catch (e: ApiError) {
                if (!gone(e)) _state.update { it.copy(opening = false, snack = Snack(R.string.student_edit_open_failed)) }
            }
        }
    }

    fun editOpened() = _state.update { it.copy(editReady = false) }

    /** Form đóng sau khi đã gửi: bỏ bản đang có, kẻo tải lại lỗi mà màn vẫn hiện hồ sơ cũ. */
    fun edited(result: EditResult) {
        job?.cancel()
        val names = (result as? EditResult.Saved)?.reinvite.orEmpty()
        _state.value = StudentProfileUiState(
            snack = when {
                result is EditResult.Done -> result.snack
                result !is EditResult.Saved -> null
                names.isEmpty() -> Snack(R.string.student_edit_done)
                else -> Snack(R.string.student_edit_done_reinvite, args = listOf(names.joinToString(", ")))
            },
        )
        refresh()
    }

    /** Bật/tắt nhắc nợ cho mọi lớp chưa đúng. Có lỗi nào cũng tải lại rồi mới kết luận: lệnh mất phản hồi có thể đã vào, em có thể vừa rời lớp. */
    fun setDunning(on: Boolean) {
        val s = _state.value
        val targets = s.dunning.targets(on, s.profile?.receivables)
        if (s.busy || targets.isEmpty() || s.profile?.let(::transferDate) != null) return
        job?.cancel()
        _state.update { it.copy(dunning = it.dunning.started(on), refreshing = false) }
        job = viewModelScope.launch {
            val change = sendDunning(on, targets, api::setDunning)
            dunningChange = change
            val fresh = try {
                if (change.clean) _state.value.profile?.let { it.copy(receivables = it.receivables.withDunning(change.targets, on)) } else apiCall { api.studentProfile(studentId) }
            } catch (e: ApiError) {
                if (!gone(e)) _state.update { it.copy(dunning = DunningSwitch(unknown = true)) }
                return@launch
            } ?: return@launch
            _state.update { it.copy(profile = fresh) }
            concludeDunning(fresh)
        }
    }

    /** "Hủy lịch" đã xác nhận. Có lỗi nào cũng tải lại: lịch có thể vừa có hiệu lực, hoặc máy khác vừa hủy. */
    fun cancelChange() {
        val s = _state.value
        val change = s.profile?.pendingChange ?: return
        if (s.busy) return
        job?.cancel()
        _state.update { it.copy(cancelling = true, refreshing = false) }
        job = viewModelScope.launch {
            val snack = try {
                cancelKeys.run("cancel", change.id) { key -> apiCall { api.cancelStudentChange(change.id, key) } }
                Snack(R.string.change_cancel_done)
            } catch (e: ApiError) {
                cancelError(e, change)
            }
            try {
                loaded(apiCall { api.studentProfile(studentId) })
                _state.update { it.copy(cancelling = false, snack = snack) }
            } catch (e: ApiError) {
                // Không rõ hồ sơ giờ ra sao: bỏ bản cũ, kẻo vẫn hiện lịch đã hủy.
                if (!gone(e)) _state.value = StudentProfileUiState(loading = false, failed = true, snack = snack)
            }
        }
    }

    private fun cancelError(e: ApiError, c: StudentChangeDto): Snack {
        val http = e as? ApiError.Http
        val name = if (c.kind == ChangeKind.TRANSFER) c.toClassName else c.fromClassName
        return when {
            http?.httpStatus == 429 -> Snack(R.string.invite_rate_limited)
            http?.httpStatus == 404 -> Snack(R.string.change_cancel_failed)
            e.retryable && http?.httpStatus != 401 -> Snack(R.string.change_cancel_unsure)
            http?.detailString("reason") == "already_applied" -> Snack(R.string.change_cancel_applied)
            http?.detailString("reason") == "class_archived" ->
                if (name == null) Snack(R.string.change_cancel_archived_any) else Snack(R.string.change_cancel_archived, args = listOf(name))
            else -> Snack(R.string.change_cancel_failed)
        }
    }

    private fun concludeDunning(p: StudentProfileDto) {
        val change = dunningChange
        dunningChange = null
        val outcome = change?.let { dunningOutcome(it, p.receivables) }
        val snack = when (outcome) {
            DunningOutcome.Done -> Snack(if (change.on) R.string.student_dunning_done_on else R.string.student_dunning_done_off, args = listOf(p.fullName))
            DunningOutcome.Failed -> Snack(R.string.student_dunning_failed)
            is DunningOutcome.Partial, null -> null
        }
        _state.update { it.copy(dunning = it.dunning.concluded(change, outcome, p.receivables), snack = snack ?: it.snack) }
    }

    fun snackShown() = _state.update { it.copy(snack = null) }

    fun shareShown() = _state.update { it.copy(share = null) }

    /** "Mời" / "Gửi lại" cho một phụ huynh: tạo link mới rồi mở bảng chia sẻ; xong tải lại để chip đổi trạng thái. */
    fun invite(g: GuardianDto) {
        val action = inviteActionFor(g) ?: return
        if (_state.value.busy || _state.value.inviteLocked) return
        _state.update { it.copy(invitingGuardianId = g.id) }
        viewModelScope.launch {
            try {
                // Thử lại sau lỗi mạng dùng lại khóa: server trả link đã tạo, không tạo link thứ hai.
                val created = keys.run("invite-${g.id}", action) { key ->
                    apiCall {
                        when (action) {
                            is InviteAction.Create -> api.createInvite(studentId, key, CreateInviteRequest(action.guardianId))
                            is InviteAction.Resend -> api.resendInvite(action.inviteId, key)
                            InviteAction.NoGuardian -> error("unreachable")
                        }
                    }
                }
                _state.update {
                    it.copy(
                        invitingGuardianId = null,
                        share = ShareInvite(it.profile?.fullName.orEmpty(), created.url, created.shortCode),
                        snack = Snack(R.string.class_detail_invite_created),
                    )
                }
                // Bản đang tải dở có thể đọc từ trước khi có link.
                job?.cancel()
                refresh()
            } catch (e: ApiError) {
                // Phụ huynh vừa kích hoạt ở máy khác: tải lại để nút biến mất.
                val stale = e is ApiError.Http && e.code == ApiError.CONFLICT_STALE
                val readOnly = e is ApiError.Http && e.code == ApiError.READONLY_PLAN_LIMIT
                val res = when {
                    e == ApiError.Network || e == ApiError.Timeout -> R.string.error_network
                    familyAccessEnded(e) -> R.string.invite_family_ended
                    stale -> R.string.class_detail_invite_stale
                    readOnly -> R.string.class_settings_read_only
                    else -> R.string.onboarding_error_generic
                }
                _state.update {
                    it.copy(
                        invitingGuardianId = null,
                        inviteLocked = it.inviteLocked || readOnly,
                        snack = Snack(res, args = if (familyAccessEnded(e)) listOf(it.profile?.fullName.orEmpty()) else emptyList()),
                    )
                }
                if (stale) refresh()
            }
        }
    }
}
