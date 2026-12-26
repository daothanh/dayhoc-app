package vn.dayhoc.app.teacher.fees

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

data class ReceivablesUiState(
    /** `null` = chưa tải xong lần đầu: skeleton, hoặc lỗi khi [failed]. */
    val summary: ReceivablesSummaryDto? = null,
    val rows: List<ReceivableRowDto> = emptyList(),
    /** Tổng số học viên của chip hiện tại (server). */
    val total: Int = 0,
    /** Số trang đã tải. */
    val page: Int = 0,
    val chip: DebtChip = DebtChip.All,
    val sort: DebtSort = DebtSort.Amount,
    val failed: Boolean = false,
    /** Đang tải lại từ đầu, kể cả tải ngầm. */
    val updating: Boolean = false,
    /** Người dùng kéo để làm mới. */
    val refreshing: Boolean = false,
    /** Đổi chip hoặc sắp xếp: giữ thẻ tổng, danh sách đang tải. */
    val listLoading: Boolean = false,
    val listFailed: Boolean = false,
    /** Làm mới lỗi khi đã có dữ liệu: màn báo rồi gọi [ReceivablesViewModel.refreshErrorShown]. */
    val refreshError: Boolean = false,
    val loadingMore: Boolean = false,
    val loadMoreFailed: Boolean = false,
) {
    /** Tính theo trang: danh sách đổi giữa hai lần tải thì vẫn dừng được. */
    val hasMore: Boolean get() = page * ReceivablesApi.PAGE_SIZE < total
}

/** [T11] Mục Công nợ của tab Học phí: học viên còn nợ, lọc theo tuổi nợ hoặc quá hạn, sắp xếp, phân trang. */
class ReceivablesViewModel(private val api: ReceivablesApi) : ViewModel() {
    private val _state = MutableStateFlow(ReceivablesUiState())
    val state: StateFlow<ReceivablesUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var moreJob: Job? = null

    /** Mở mục, quay lại từ màn khác, Thử lại. Bỏ lượt đang bay: số trong đó có thể lấy trước khi hóa đơn đổi. */
    fun refresh() = load()

    fun pull() = load(pull = true)

    fun select(chip: DebtChip) {
        if (chip == _state.value.chip) return
        preselect(chip)
        load()
    }

    /** Đặt chip trước khi mở mục (từ Hôm nay); mục tự tải khi hiện ra. */
    fun preselect(chip: DebtChip) {
        if (chip != _state.value.chip) resetList { it.copy(chip = chip) }
    }

    fun sortBy(sort: DebtSort) {
        if (sort == _state.value.sort) return
        resetList { it.copy(sort = sort) }
        load()
    }

    private fun resetList(change: (ReceivablesUiState) -> ReceivablesUiState) {
        job?.cancel()
        moreJob?.cancel()
        _state.update { change(it).copy(rows = emptyList(), total = 0, page = 0, listLoading = it.summary != null, listFailed = false) }
    }

    /** Tải lại đủ số trang đang có, để quay về từ T11d vẫn giữ được vị trí cuộn. */
    private fun load(pull: Boolean = false) {
        job?.cancel()
        moreJob?.cancel()
        _state.update {
            it.copy(
                failed = false, updating = true, refreshing = pull, refreshError = false,
                listLoading = it.listLoading || it.listFailed, listFailed = false, loadingMore = false, loadMoreFailed = false,
            )
        }
        val pages = _state.value.page.coerceAtLeast(1)
        job = viewModelScope.launch {
            try {
                var last = fetch(1)
                val rows = last.items.toMutableList()
                var page = 1
                while (page < pages && page * ReceivablesApi.PAGE_SIZE < last.total) {
                    last = fetch(++page)
                    rows += last.items
                }
                _state.update {
                    it.copy(
                        summary = last.summary, rows = rows.distinctBy { r -> r.studentId }, total = last.total, page = page,
                        updating = false, refreshing = false, listLoading = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update {
                    it.copy(
                        updating = false, refreshing = false, listLoading = false,
                        failed = it.summary == null, listFailed = it.listLoading, refreshError = it.summary != null && !it.listLoading,
                    )
                }
            }
        }
    }

    /** Cuộn tới cuối hoặc "Thử lại" ở cuối danh sách. */
    fun loadMore() {
        val s = _state.value
        if (s.updating || s.loadingMore || !s.hasMore) return
        _state.update { it.copy(loadingMore = true, loadMoreFailed = false) }
        moreJob = viewModelScope.launch {
            try {
                val next = fetch(s.page + 1)
                _state.update {
                    it.copy(
                        summary = next.summary, rows = (it.rows + next.items).distinctBy { r -> r.studentId }, total = next.total,
                        page = s.page + 1, loadingMore = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update { it.copy(loadingMore = false, loadMoreFailed = true) }
            }
        }
    }

    private suspend fun fetch(page: Int): ReceivablesDto {
        val s = _state.value
        return apiCall {
            api.receivables(page, s.sort.field, s.sort.order, s.chip.bucket, if (s.chip == DebtChip.Overdue) "true" else null)
        }
    }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }
}
