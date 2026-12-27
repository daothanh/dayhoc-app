package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

/** Đang tạo link thứ [done] + 1 trên [total]. */
data class LinkProgress(val done: Int, val total: Int)

data class InviteAllUiState(
    /** `null` = đang tải lần đầu, trừ khi [failed]. */
    val plan: InvitePlan? = null,
    val failed: Boolean = false,
    /** Dòng đã bấm tạo trong lần mở màn này, giữ nguyên thứ tự. */
    val links: List<LinkRow> = emptyList(),
    /** Đang tải lại danh sách trước khi tạo hàng loạt. */
    val preparing: Boolean = false,
    val progress: LinkProgress? = null,
    /** Lượt đang chạy là tạo cả lớp (V11); tạo lẻ và tạo lại thì vẫn ở V12. */
    val batchRunning: Boolean = false,
    /** Đã chạy tạo cả lớp: chỉ còn các dòng vừa tạo (V12). */
    val batchRun: Boolean = false,
    val elsewhere: Set<String> = emptySet(),
    /** Phụ huynh đang mở bảng chia sẻ. */
    val sharing: String? = null,
    val snack: Snack? = null,
) {
    val busy get() = preparing || progress != null
    private val taken get() = links.map { it.who.guardianId }.toSet()
    val toCreate get() = plan?.toCreate.orEmpty().filter { it.guardianId !in taken }
    val invited get() = plan?.invited.orEmpty().filter { it.guardianId !in taken }

    /** Định tạo lại thì thấy máy khác vừa mời: vẫn phải hiện ở V12 để giáo viên tự quyết "Tạo link mới". */
    val invitedElsewhere get() = invited.filter { it.guardianId in elsewhere }
    val retryable get() = links.filter { canRetry(it.state) }
}

/**
 * [T06i] Mời phụ huynh cả lớp (A5, A6): tạo link lần lượt, lỗi một người không chặn người khác. Link chỉ lấy được một lần nên chỉ
 * giữ trong bộ nhớ của màn; app bị đóng thì mở lại thấy người đó ở "Đã mời" với nút "Tạo link mới".
 */
class InviteAllViewModel(
    private val api: ClassesApi,
    private val classId: String,
    private val online: () -> Boolean,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
    private val _state = MutableStateFlow(InviteAllUiState())
    val state: StateFlow<InviteAllUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private val keys = IdempotencyKeys()
    private var stopAsked = false

    /** Từng mất phản hồi: link đang chờ trên server là của lần đó, chưa ai cầm, nên được thay. */
    private val lostReply = mutableSetOf<String>()

    init {
        refresh()
    }

    /** Lần đầu, và khi quay lại từ hồ sơ (vừa thêm phụ huynh). */
    fun refresh() {
        if (_state.value.busy || loadJob?.isActive == true) return
        _state.update { it.copy(failed = false) }
        loadJob = viewModelScope.launch {
            try {
                val plan = load()
                _state.update { it.copy(plan = plan) }
            } catch (e: ApiError) {
                _state.update { if (it.plan == null) it.copy(failed = true) else it.copy(snack = Snack(R.string.today_refresh_failed)) }
            }
        }
    }

    private suspend fun load() = invitePlan(apiCall { api.roster(classId) }, now())

    /** Tải lại roster rồi mới tạo: ai vừa kích hoạt hoặc vừa được mời ở máy khác thì không tạo nữa. */
    fun createAll() {
        if (_state.value.busy) return
        loadJob?.cancel()
        stopAsked = false
        _state.update { it.copy(preparing = true) }
        viewModelScope.launch {
            val plan = try {
                load()
            } catch (e: ApiError) {
                _state.update { it.copy(preparing = false, snack = Snack(R.string.today_refresh_failed)) }
                return@launch
            }
            _state.update { it.copy(plan = plan, preparing = false) }
            val targets = _state.value.toCreate
            if (!stopAsked && targets.isNotEmpty()) run(targets, batch = true)
        }
    }

    /** "Tạo link mới", "Tạo", "Tạo lại" của một dòng. */
    fun create(who: Invitee) = createThese(listOf(who))

    /** "Tạo lại n link": chỉ các dòng chưa có link. */
    fun retryAll() = createThese(_state.value.retryable.map { it.who })

    private fun createThese(targets: List<Invitee>) {
        if (_state.value.busy || targets.isEmpty()) return
        loadJob?.cancel()
        stopAsked = false
        _state.update { it.copy(progress = LinkProgress(0, targets.size)) }
        viewModelScope.launch {
            val plan = try {
                load()
            } catch (e: ApiError) {
                _state.update { it.copy(progress = null, snack = Snack(R.string.today_refresh_failed)) }
                return@launch
            }
            val ready = reconcile(plan, targets)
            if (stopAsked || ready.isEmpty()) _state.update { it.copy(progress = null) } else run(ready, batch = false)
        }
    }

    /** Đối chiếu với roster vừa tải: bỏ người đã gỡ, đã kích hoạt, hoặc vừa được mời ở máy khác. */
    private fun reconcile(plan: InvitePlan, targets: List<Invitee>): List<Invitee> {
        val fresh = (plan.toCreate + plan.invited).associateBy { it.guardianId }
        val states = _state.value.links.associate { it.who.guardianId to it.state }
        val activated = targets.map { it.guardianId }.filter { it in plan.activatedIds }.toSet()
        val elsewhere = targets.filter { who ->
            val f = fresh[who.guardianId]
            f != null && f.state == InviteState.Invited && f.action != who.action && who.guardianId !in lostReply
        }.map { it.guardianId }.toSet()
        val ready = targets.filter { it.guardianId in fresh && it.guardianId !in elsewhere }
            // Chưa rõ thì gửi lại đúng lệnh cũ để nhận lại link đã tạo.
            .map { if (states[it.guardianId] == LinkState.Unsure) it else fresh.getValue(it.guardianId) }
        val dropped = targets.map { it.guardianId }.toSet() - activated - ready.map { it.guardianId }.toSet()
        _state.update { s ->
            s.copy(
                plan = plan,
                elsewhere = s.elsewhere + elsewhere,
                snack = if (elsewhere.isEmpty()) s.snack else Snack(R.string.invite_all_elsewhere),
                links = s.links.filter { it.who.guardianId !in dropped }.map { if (it.who.guardianId in activated) it.copy(state = LinkState.Activated) else it },
            )
        }
        return ready
    }

    /** Lùi lúc đang tạo: xong link hiện tại thì dừng, để không có link nào tạo ra mà giáo viên không thấy. */
    fun stop() {
        stopAsked = true
    }

    private suspend fun run(targets: List<Invitee>, batch: Boolean) {
        val before = _state.value.links.associate { it.who.guardianId to it.state }
        _state.update { s ->
            val byId = targets.associateBy { it.guardianId }
            s.copy(
                progress = LinkProgress(0, targets.size),
                batchRunning = batch,
                batchRun = s.batchRun || batch,
                links = s.links.map { row -> byId[row.who.guardianId]?.let { LinkRow(it, LinkState.Waiting) } ?: row } +
                    targets.filter { it.guardianId !in before }.map { LinkRow(it, LinkState.Waiting) },
            )
        }
        for ((i, who) in targets.withIndex()) {
            if (stopAsked || !online()) break
            set(who, LinkState.Creating)
            val (result, stop) = send(who, wasUnsure = before[who.guardianId] == LinkState.Unsure)
            set(who, result)
            _state.update { it.copy(progress = LinkProgress(i + 1, targets.size)) }
            if (stop) break
        }
        _state.update { s ->
            s.copy(
                progress = null,
                batchRunning = false,
                // Chưa tới lượt: trước đó chưa rõ thì vẫn là chưa rõ.
                links = s.links.map { if (it.state == LinkState.Waiting) it.copy(state = if (before[it.who.guardianId] == LinkState.Unsure) LinkState.Unsure else LinkState.NotCreated) else it },
            )
        }
    }

    /** Mất phản hồi thì tự gửi lại một lần cùng khóa: server trả đúng link đã tạo. `true` = dừng cả lượt. */
    private suspend fun send(who: Invitee, wasUnsure: Boolean): Pair<LinkState, Boolean> {
        var unsure = wasUnsure
        repeat(2) { attempt ->
            if (attempt > 0) delay(RESEND_DELAY_MS)
            try {
                val created = keys.run("invite-${who.guardianId}", who.action) { key ->
                    apiCall {
                        when (val a = who.action) {
                            is InviteAction.Resend -> api.resendInvite(a.inviteId, key)
                            else -> api.createInvite(who.studentId, key, CreateInviteRequest(who.guardianId))
                        }
                    }
                }
                return LinkState.Ready(ShareInvite(who.studentName, created.url, created.shortCode)) to false
            } catch (e: ApiError) {
                val http = e as? ApiError.Http
                when {
                    http?.httpStatus == 401 || http?.httpStatus == 429 -> {
                        _state.update { it.copy(snack = Snack(if (http.httpStatus == 429) R.string.invite_rate_limited else R.string.onboarding_error_generic)) }
                        return (if (unsure) LinkState.Unsure else LinkState.NotCreated) to true
                    }
                    familyAccessEnded(e) -> return LinkState.FamilyEnded to false
                    // Chưa rõ thì 409 có thể chỉ là link lần trước đã quá hạn phát lại: lần sau tạo link mới.
                    http?.code == ApiError.CONFLICT_STALE -> return (if (unsure) LinkState.Failed else LinkState.Activated) to false
                    // Bị từ chối lần này không xóa được chỗ chưa rõ của lần trước.
                    !e.retryable && unsure -> return LinkState.Unsure to false
                    http?.code == ApiError.READONLY_PLAN_LIMIT -> return LinkState.ReadOnly to false
                    !e.retryable -> return LinkState.Failed to false
                    else -> {
                        unsure = true
                        lostReply += who.guardianId
                    }
                }
            }
        }
        return LinkState.Unsure to false
    }

    private fun set(who: Invitee, state: LinkState) = _state.update { s ->
        s.copy(links = s.links.map { if (it.who.guardianId == who.guardianId) it.copy(state = state) else it })
    }

    fun openShare(guardianId: String) = _state.update { it.copy(sharing = guardianId) }

    /** Đóng bảng bằng ✕ hay vuốt xuống: chưa chia sẻ gì. */
    fun closeShare() = _state.update { it.copy(sharing = null) }

    fun shared(guardianId: String, way: ShareWay) = _state.update { s ->
        s.copy(links = s.links.map { if (it.who.guardianId == guardianId && it.state is LinkState.Ready) it.copy(state = it.state.copy(shared = way)) else it })
    }

    fun snackShown() = _state.update { it.copy(snack = null) }

    private companion object {
        const val RESEND_DELAY_MS = 1_000L
    }
}
