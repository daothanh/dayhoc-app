package vn.dayhoc.app.teacher.fees

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

data class PendingClaimsUiState(
    /** Báo lâu nhất lên trước; `null` = chưa tải xong lần đầu. */
    val items: List<PendingClaimDto>? = null,
    val failed: Boolean = false,
    /** Làm mới lỗi khi đã có dữ liệu: màn báo rồi gọi [PendingClaimsViewModel.refreshErrorShown]. */
    val refreshError: Boolean = false,
)

/** [T11] Mục "Phụ huynh báo đã chuyển". Tách khỏi [ReceivablesViewModel]: bên này lỗi thì bên kia vẫn dùng được (D2). */
class PendingClaimsViewModel(private val api: TransferClaimApi) : ViewModel() {
    private val _state = MutableStateFlow(PendingClaimsUiState())
    val state: StateFlow<PendingClaimsUiState> = _state.asStateFlow()

    private var job: Job? = null

    /** Mở mục, quay lại từ màn khác, kéo để làm mới, Thử lại. Bỏ lượt đang bay: có thể còn lần báo vừa xử lý. */
    fun refresh() {
        job?.cancel()
        _state.update { it.copy(failed = false, refreshError = false) }
        job = viewModelScope.launch {
            try {
                val items = fetchAll()
                _state.update { it.copy(items = items) }
            } catch (e: ApiError) {
                _state.update { it.copy(failed = it.items == null, refreshError = it.items != null) }
            }
        }
    }

    /** Server trả mới trước nên phải đủ trang mới thấy lần báo lâu nhất. Danh sách đổi giữa hai trang thì tải lại một lần. */
    private suspend fun fetchAll(): List<PendingClaimDto> {
        val (rows, total) = fetchPages()
        return (if (rows.size == total) rows else fetchPages().first).asReversed()
    }

    private suspend fun fetchPages(): Pair<List<PendingClaimDto>, Int> {
        var page = 1
        var last = apiCall { api.pendingClaims(page) }
        val rows = last.items.toMutableList()
        while (last.items.isNotEmpty() && page * CLAIMS_PAGE_SIZE < last.total) {
            page++
            last = apiCall { api.pendingClaims(page) }
            rows += last.items
        }
        return rows.distinctBy { it.id } to last.total
    }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }
}
