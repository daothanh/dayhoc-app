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

data class RevenueListUiState(
    /** Tổng tiền của mọi trang (server); `null` = chưa tải được. */
    val totalAmount: Long? = null,
    val total: Int = 0,
    val entries: List<RevenueEntryDto> = emptyList(),
    val page: Int = 0,
    /** Lỗi khi chưa có gì để hiện. */
    val error: ApiError? = null,
    val loadingMore: Boolean = false,
    val moreFailed: Boolean = false,
    val refreshError: Boolean = false,
) {
    /** Tính theo trang: danh sách đổi giữa hai lần tải thì vẫn dừng được. */
    val hasMore get() = page * ReportsApi.PAGE_SIZE < total
}

/** Danh sách khoản thu phân trang: khoản thu của tháng (T12b), Sổ doanh thu của năm (T13b). [fetch] tải một trang, đếm từ 1. */
class RevenueListViewModel(private val fetch: suspend (page: Int) -> RevenueEntryPage) : ViewModel() {
    private val _state = MutableStateFlow(RevenueListUiState())
    val state: StateFlow<RevenueListUiState> = _state.asStateFlow()

    private var job: Job? = null

    /** Mở màn, quay về từ hóa đơn, Thử lại: tải lại đủ số trang đang có để giữ chỗ đang đọc. */
    fun refresh() {
        job?.cancel()
        _state.update { it.copy(error = null, refreshError = false, loadingMore = false, moreFailed = false) }
        job = viewModelScope.launch {
            try {
                reload(_state.value.page.coerceAtLeast(1))
            } catch (e: ApiError) {
                _state.update { if (it.totalAmount == null) it.copy(error = e) else it.copy(refreshError = true) }
            }
        }
    }

    fun more() {
        val s = _state.value
        if (!s.hasMore || job?.isActive == true) return
        _state.update { it.copy(loadingMore = true, moreFailed = false) }
        job = viewModelScope.launch {
            try {
                val next = apiCall { fetch(s.page + 1) }
                // Có khoản vừa ghi hoặc vừa hủy: các trang đã lệch, tải lại từ đầu.
                if (next.movedFrom(s.total, s.totalAmount)) reload(s.page + 1) else show(s.entries + next.items, next, s.page + 1)
            } catch (e: ApiError) {
                _state.update { it.copy(loadingMore = false, moreFailed = true) }
            }
        }
    }

    /** Số đổi giữa hai trang thì đọc lại từ đầu, một lần thôi: số đổi liên tục vẫn phải dừng. */
    private suspend fun reload(pages: Int, again: Boolean = true) {
        val entries = mutableListOf<RevenueEntryDto>()
        var page = 0
        var last: RevenueEntryPage? = null
        do {
            val next = apiCall { fetch(++page) }
            if (again && last != null && next.movedFrom(last.total, last.totalAmount)) return reload(pages, again = false)
            last = next
            entries += last.items
        } while (page < pages && page * ReportsApi.PAGE_SIZE < last.total)
        show(entries, last, page)
    }

    private fun RevenueEntryPage.movedFrom(oldTotal: Int, oldAmount: Long?) = total != oldTotal || totalAmount != oldAmount

    private fun show(entries: List<RevenueEntryDto>, last: RevenueEntryPage, page: Int) = _state.update {
        it.copy(totalAmount = last.totalAmount, total = last.total, entries = entries.distinctBy { e -> e.id }, page = page, loadingMore = false)
    }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }
}
