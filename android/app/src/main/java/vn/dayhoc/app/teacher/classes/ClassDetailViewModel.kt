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
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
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
) {
    val visible get() = filterRows(rows, query, notActivatedOnly)
    val notActivatedCount get() = rows.count { it.state != InviteState.Activated }
}

/** [T06] Chi tiết lớp, tab Học sinh: thông tin lớp + roster tải song song; mời / gửi lại link phụ huynh (US-1.6). */
class ClassDetailViewModel(
    private val api: ClassesApi,
    private val classId: String,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
    private val _state = MutableStateFlow(ClassDetailUiState())
    val state: StateFlow<ClassDetailUiState> = _state.asStateFlow()

    private var job: Job? = null

    init {
        refresh()
    }

    /** Lần đầu, kéo để làm mới, quay lại từ form sửa. Đang tải thì bỏ qua. */
    fun refresh() {
        if (job?.isActive == true) return
        val first = _state.value.detail == null
        _state.update { it.copy(loading = first, refreshing = !first, failed = false) }
        job = viewModelScope.launch {
            try {
                val (detail, roster) = coroutineScope {
                    val d = async { apiCall { api.get(classId) } }
                    val r = async { apiCall { api.roster(classId) } }
                    d.await() to r.await()
                }
                val t = now()
                _state.update {
                    it.copy(detail = detail, rows = roster.items.map { d -> toStudentRow(d, t) }, loading = false, refreshing = false)
                }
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

    /** "Mời" / "Gửi lại": tạo link mới rồi mở bảng chia sẻ; xong tải lại roster để phụ đề thành "đã mời". */
    fun invite(row: StudentRow) {
        val action = row.action ?: return
        if (row.id in _state.value.inviting) return
        if (action == InviteAction.NoGuardian) {
            _state.update { it.copy(snack = Snack(R.string.class_detail_no_guardian)) }
            return
        }
        _state.update { it.copy(inviting = it.inviting + row.id) }
        viewModelScope.launch {
            try {
                val key = UUID.randomUUID().toString()
                val created = apiCall {
                    when (action) {
                        is InviteAction.Create -> api.createInvite(row.id, key, CreateInviteRequest(action.guardianId))
                        is InviteAction.Resend -> api.resendInvite(action.inviteId, key)
                        InviteAction.NoGuardian -> error("unreachable")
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
                    stale -> R.string.class_detail_invite_stale
                    else -> R.string.onboarding_error_generic
                }
                _state.update { it.copy(inviting = it.inviting - row.id, snack = Snack(res)) }
                if (stale) refresh()
            }
        }
    }
}
