package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys
import vn.dayhoc.app.teacher.onboarding.Snack

/** Link mời vừa tạo, chờ mở bảng chia sẻ của hệ thống. */
data class ShareInvite(val studentName: String, val url: String, val shortCode: String)

data class ClassDetailUiState(
    val detail: ClassDetailDto? = null,
    val rows: List<StudentRow> = emptyList(),
    /** Lần tải đầu, chưa có dữ liệu. */
    val loading: Boolean = true,
    val failed: Boolean = false,
    val refreshing: Boolean = false,
    val query: String = "",
    val notActivatedOnly: Boolean = false,
    /** Học sinh đang tạo link mời (nút ở trạng thái Loading). */
    val inviting: Set<String> = emptySet(),
    val share: ShareInvite? = null,
    val snack: Snack? = null,
    val archiving: Boolean = false,
    /** Lưu trữ xong: màn rời về danh sách lớp. */
    val archived: Boolean = false,
    /** "Sửa lớp" ở hộp Thông tư 29: màn mở J02. */
    val editInfo: Boolean = false,
    /** Lưu trữ lớp này thì một lớp chỉ xem mở lại. */
    val archiveReopens: Boolean = false,
) {
    val visible get() = filterRows(rows, query, notActivatedOnly)
    val notActivatedCount get() = rows.count { it.state != InviteState.Activated }

    /** Lối vào "Mời phụ huynh cả lớp": 0 = ẩn. Lớp chỉ đọc không mời được. */
    val inviteAllCount get() = if (detail?.readOnly != false || query.isNotBlank()) 0 else rows.sumOf { it.pendingGuardians }
}

/**
 * [T06] Chi tiết lớp. Tab Học sinh: thông tin lớp + roster tải song song; mời / gửi lại link phụ huynh (US-1.6).
 * Tab Cài đặt ([T06f]): công tắc đổi ngay trên màn rồi PATCH; lỗi thì trả công tắc về như cũ.
 */
class ClassDetailViewModel(
    private val api: ClassesApi,
    private val classId: String,
    /** Vừa hỏi ở màn tạo lớp: lần mở này không hỏi lại. */
    warned: Boolean = false,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
    private val _state = MutableStateFlow(ClassDetailUiState())
    val state: StateFlow<ClassDetailUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var inviteKeys = IdempotencyKeys()

    /** Thông tư 29 (E3): mỗi lần mở lớp hỏi một lần; hỏi lại khi khối, môn vừa đổi hoặc vừa chọn "Sửa lớp". */
    val warning = WarningAsk(viewModelScope, api::acknowledgeWarning)
    private var skipFirst = warned
    private var askedFor: Pair<Int, String>? = null

    private fun askWarning(d: ClassDetailDto) {
        val now = d.grade to d.subject
        val skip = skipFirst || askedFor == now
        skipFirst = false
        askedFor = now
        if (skip || d.readOnly || d.status == "archived" || !needsAcknowledge(d.warnings)) return
        warning.ask(WarningPrompt(d.id, d.name, created = false)) { answer ->
            if (answer != WarningAnswer.Edit) return@ask
            askedFor = null
            _state.update { it.copy(editInfo = true) }
        }
    }

    fun editInfoShown() = _state.update { it.copy(editInfo = false) }

    /** PATCH lần lượt (thứ tự trên server = thứ tự bấm). Chỉ đọc/ghi trên luồng chính. */
    private val patchLock = Mutex()
    private var patching = 0
    private var settingsGen = 0

    /** Lần đổi mới nhất của từng trường: lỗi của lần cũ không kéo công tắc về khi đã có lần đổi sau. */
    private val latest = mutableMapOf<String, Int>()

    init {
        refresh()
    }

    /** Lần đầu, kéo để làm mới, quay lại từ form sửa. Đang tải thì bỏ qua. */
    fun refresh() {
        if (job?.isActive == true) return
        val first = _state.value.detail == null
        val gen = settingsGen
        _state.update { it.copy(loading = first, refreshing = !first, failed = false) }
        job = viewModelScope.launch {
            try {
                val (detail, roster) = coroutineScope {
                    val d = async { apiCall { api.get(classId) } }
                    val r = async { apiCall { api.roster(classId) } }
                    d.await() to r.await()
                }
                // Đã thấy trạng thái mời mới nhất: khóa cũ có thể trả lại link đã bị thu hồi vì vừa sửa SĐT ở T07.
                inviteKeys = IdempotencyKeys()
                val t = now()
                // Cài đặt vừa đổi trong lúc tải (PATCH đang chạy hoặc mới xong): bản tải về có thể cũ, giữ cài đặt trên màn.
                val stale = patching > 0 || gen != settingsGen
                _state.update {
                    val d = it.detail
                    val fresh = if (stale && d != null) {
                        detail.copy(
                            notificationSettings = d.notificationSettings,
                            feeRules = d.feeRules,
                            reminderMinutes = d.reminderMinutes,
                            weeklyDigest = d.weeklyDigest,
                        )
                    } else {
                        detail
                    }
                    it.copy(detail = fresh, rows = roster.items.map { r -> toStudentRow(r, t) }, loading = false, refreshing = false)
                }
                askWarning(detail)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    if (it.detail == null) {
                        it.copy(loading = false, failed = true)
                    } else {
                        it.copy(refreshing = false, snack = Snack(R.string.today_refresh_failed))
                    }
                }
            }
        }
    }

    fun setQuery(q: String) = _state.update { it.copy(query = q) }

    fun setNotActivatedOnly(on: Boolean) = _state.update { it.copy(notActivatedOnly = on) }

    fun snackShown() = _state.update { it.copy(snack = null) }

    fun shareShown() = _state.update { it.copy(share = null) }

    /** Tab Cài đặt: có lớp chỉ xem khác thì lưu trữ lớp này sẽ mở lại một lớp. Không tải được thì chỉ thiếu câu đó. */
    fun settingsShown() {
        if (_state.value.detail?.readOnly != false) return
        viewModelScope.launch {
            val any = try {
                apiCall { api.list("active") }.items.any { it.readOnly }
            } catch (e: ApiError) {
                false
            }
            _state.update { it.copy(archiveReopens = any) }
        }
    }

    /** Lớp chỉ đọc (D35, I22): màn đã khóa nút, đây là chốt chặn cuối; báo snackbar như khi server từ chối. */
    private fun readOnlyBlocked(): Boolean {
        if (_state.value.detail?.readOnly != true) return false
        _state.update { it.copy(snack = Snack(R.string.class_settings_read_only)) }
        return true
    }

    /** "Mời" / "Gửi lại": tạo link mới rồi mở bảng chia sẻ; xong tải lại roster để phụ đề thành "đã mời". */
    fun invite(row: StudentRow) {
        val action = row.action ?: return
        if (readOnlyBlocked()) return
        if (row.id in _state.value.inviting) return
        if (action == InviteAction.NoGuardian) {
            _state.update { it.copy(snack = Snack(R.string.class_detail_no_guardian)) }
            return
        }
        _state.update { it.copy(inviting = it.inviting + row.id) }
        viewModelScope.launch {
            try {
                // Thử lại sau lỗi mạng dùng lại khóa: server trả link đã tạo, không tạo link thứ hai.
                val created = inviteKeys.run("invite-${row.id}", action) { key ->
                    apiCall {
                        when (action) {
                            is InviteAction.Create -> api.createInvite(row.id, key, CreateInviteRequest(action.guardianId))
                            is InviteAction.Resend -> api.resendInvite(action.inviteId, key)
                            InviteAction.NoGuardian -> error("unreachable")
                        }
                    }
                }
                _state.update {
                    it.copy(
                        inviting = it.inviting - row.id,
                        share = ShareInvite(row.name, created.url, created.shortCode),
                        snack = Snack(R.string.class_detail_invite_created),
                    )
                }
                refresh()
            } catch (e: ApiError) {
                // Phụ huynh vừa kích hoạt ở máy khác: tải lại để nút biến mất.
                val stale = e is ApiError.Http && e.code == ApiError.CONFLICT_STALE
                val res = when {
                    e == ApiError.Network || e == ApiError.Timeout -> R.string.error_network
                    familyAccessEnded(e) -> R.string.invite_family_ended
                    stale -> R.string.class_detail_invite_stale
                    e is ApiError.Http && e.code == ApiError.READONLY_PLAN_LIMIT -> R.string.class_settings_read_only
                    else -> R.string.onboarding_error_generic
                }
                _state.update { it.copy(inviting = it.inviting - row.id, snack = Snack(res, args = if (familyAccessEnded(e)) listOf(row.name) else emptyList())) }
                if (stale) refresh()
            }
        }
    }

    /** Bật/tắt một loại thông báo cho phụ huynh (US-6.2). */
    fun setNotice(n: ParentNotice, on: Boolean) {
        val d = _state.value.detail ?: return
        if (readOnlyBlocked()) return
        if (d.notificationSettings.isOn(n) == on) return
        editDetail { it.copy(notificationSettings = it.notificationSettings.with(n, on)) }
        patch("notice-${n.key}", noticeBody(n, on)) { it.copy(notificationSettings = it.notificationSettings.with(n, !on)) }
    }

    /** [T06h] Nhắc trước buổi; `null` = tắt. Áp dụng từ lượt nhắc kế tiếp (server quét 5 phút một lần). */
    fun setReminder(minutes: Int?) {
        val d = _state.value.detail ?: return
        if (readOnlyBlocked()) return
        val old = d.reminderMinutes
        if (old == minutes) return
        editDetail { it.copy(reminderMinutes = minutes) }
        patch("reminder", reminderBody(minutes)) { it.copy(reminderMinutes = old) }
    }

    fun setWeeklyDigest(on: Boolean) {
        val d = _state.value.detail ?: return
        if (readOnlyBlocked()) return
        if (d.weeklyDigest == on) return
        editDetail { it.copy(weeklyDigest = on) }
        patch("digest", weeklyDigestBody(on)) { it.copy(weeklyDigest = !on) }
    }

    private val keys = IdempotencyKeys()

    fun archive() {
        if (_state.value.archiving) return
        _state.update { it.copy(archiving = true) }
        viewModelScope.launch {
            try {
                keys.run("archive", classId) { apiCall { api.archive(classId, it) } }
                _state.update { it.copy(archiving = false, archived = true) }
            } catch (e: ApiError) {
                _state.update { it.copy(archiving = false, snack = settingsError(e)) }
            }
        }
    }

    private fun editDetail(change: (ClassDetailDto) -> ClassDetailDto) = _state.update { it.copy(detail = it.detail?.let(change)) }

    /** Mỗi lần đổi một khóa mới: hai công tắc bấm liền nhau là hai thay đổi khác nhau, không phải gửi lại. */
    private fun patch(field: String, body: JsonObject, revert: (ClassDetailDto) -> ClassDetailDto) {
        val gen = ++settingsGen
        latest[field] = gen
        patching++
        viewModelScope.launch {
            try {
                patchLock.withLock { apiCall { api.update(classId, UUID.randomUUID().toString(), body) } }
            } catch (e: ApiError) {
                if (latest[field] == gen) editDetail(revert)
                _state.update { it.copy(snack = settingsError(e)) }
            } finally {
                patching--
                settingsGen++
            }
        }
    }

    private fun settingsError(e: ApiError) = Snack(
        when {
            e == ApiError.Network || e == ApiError.Timeout -> R.string.error_network
            e is ApiError.Http && e.code == ApiError.READONLY_PLAN_LIMIT -> R.string.class_settings_read_only
            e is ApiError.Http && e.httpStatus == 409 -> R.string.class_form_error_archived
            else -> R.string.onboarding_error_generic
        },
    )
}
