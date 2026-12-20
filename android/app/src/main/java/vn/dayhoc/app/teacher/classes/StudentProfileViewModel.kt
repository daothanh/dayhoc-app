package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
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
    val refreshing: Boolean = false,
    /** Phụ huynh đang tạo link mời (nút ở trạng thái Loading). */
    val invitingGuardianId: String? = null,
    val share: ShareInvite? = null,
    val snack: Snack? = null,
)

/**
 * [T07] Hồ sơ học sinh (US-1.4, US-1.7): chỉ đọc toàn bộ hồ sơ + mời / gửi lại link phụ huynh (US-1.6).
 * Các phần cần API khác (đổi trạng thái học, thêm phụ huynh thứ 2, chuyên cần) chưa có nên không đưa vào màn.
 */
class StudentProfileViewModel(
    private val api: ClassesApi,
    private val studentId: String,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
    private val _state = MutableStateFlow(StudentProfileUiState())
    val state: StateFlow<StudentProfileUiState> = _state.asStateFlow()

    private var job: Job? = null
    private val keys = IdempotencyKeys()

    init {
        refresh()
    }

    /** Lần đầu, kéo để làm mới, quay lại sau khi mời. Đang tải thì bỏ qua. */
    fun refresh() {
        if (job?.isActive == true) return
        val first = _state.value.profile == null
        _state.update { it.copy(loading = first, refreshing = !first, failed = false) }
        job = viewModelScope.launch {
            try {
                val profile = apiCall { api.studentProfile(studentId) }
                _state.update { it.copy(profile = profile, loading = false, refreshing = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    if (it.profile == null) it.copy(loading = false, failed = true) else it.copy(refreshing = false, snack = Snack(R.string.today_refresh_failed))
                }
            }
        }
    }

    fun snackShown() = _state.update { it.copy(snack = null) }

    fun shareShown() = _state.update { it.copy(share = null) }

    /** "Mời" / "Gửi lại" cho một phụ huynh: tạo link mới rồi mở bảng chia sẻ; xong tải lại để chip đổi trạng thái. */
    fun invite(g: GuardianDto) {
        val action = inviteActionFor(g) ?: return
        if (_state.value.invitingGuardianId != null) return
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
                refresh()
            } catch (e: ApiError) {
                // Phụ huynh vừa kích hoạt ở máy khác: tải lại để nút biến mất.
                val stale = e is ApiError.Http && e.code == ApiError.CONFLICT_STALE
                val res = when {
                    e == ApiError.Network || e == ApiError.Timeout -> R.string.error_network
                    stale -> R.string.class_detail_invite_stale
                    e is ApiError.Http && e.code == ApiError.READONLY_PLAN_LIMIT -> R.string.class_settings_read_only
                    else -> R.string.onboarding_error_generic
                }
                _state.update { it.copy(invitingGuardianId = null, snack = Snack(res)) }
                if (stale) refresh()
            }
        }
    }
}
