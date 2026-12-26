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
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys

/** Kết quả "Chốt & gửi", màn báo một lần rồi gọi [FeesViewModel.noticeShown]. */
sealed interface FeesNotice {
    data class Sent(val count: Int) : FeesNotice
    data class Failed(val error: IssueError) : FeesNotice

    /** Kiểm lại trước khi mở T10b thì không còn bản nháp nào để gửi. */
    data object NothingToIssue : FeesNotice
}

data class FeesUiState(
    /** Kỳ mới nhất; `null` khi chưa có kỳ nào (A30) hoặc chưa tải xong. */
    val period: BillingPeriodDto? = null,
    val invoices: List<InvoiceSummaryDto> = emptyList(),
    /** Tổng số hóa đơn của bộ lọc hiện tại (server). */
    val total: Int = 0,
    val page: Int = 0,
    val chip: FeeChip = FeeChip.All,
    /** Chưa có dữ liệu: skeleton. */
    val loading: Boolean = true,
    val loaded: Boolean = false,
    /** Kéo làm mới khi đã có dữ liệu. */
    val refreshing: Boolean = false,
    /** Đổi chip: thẻ kỳ giữ nguyên, danh sách đang tải. */
    val listLoading: Boolean = false,
    /** Đổi chip mà tải danh sách lỗi: dòng lỗi + Thử lại thay cho "Không có hóa đơn". */
    val listFailed: Boolean = false,
    /** Lần tải đầu lỗi: trạng thái lỗi + Thử lại. */
    val failed: Boolean = false,
    /** Làm mới lỗi khi đã có dữ liệu: giữ dữ liệu cũ, màn báo một lần rồi gọi [FeesViewModel.refreshErrorShown]. */
    val refreshError: Boolean = false,
    val loadingMore: Boolean = false,
    val loadMoreFailed: Boolean = false,
    /** Đang tải lại kỳ trước khi mở T10b (số N, tổng tiền phải là số hiện tại). */
    val checking: Boolean = false,
    /** Hộp thoại T10b đang mở. */
    val confirming: Boolean = false,
    val sending: Boolean = false,
    val notice: FeesNotice? = null,
    /** Hóa đơn bị bỏ qua ở lần chốt gần nhất (banner). */
    val skipped: SkippedSummary? = null,
    /** Hóa đơn vừa sửa hoặc hủy ở T10a: dòng tô nổi (Figma A14) tới khi đổi chip hoặc sửa hóa đơn khác. */
    val highlightId: String? = null,
) {
    val hasMore: Boolean get() = invoices.size < total
}

/** [T10] Tab Học phí, mục Kỳ này: kỳ mới nhất, hóa đơn của kỳ (phân trang, lọc theo trạng thái), "Chốt & gửi" (T10b). */
class FeesViewModel(private val api: FeesApi) : ViewModel() {
    private val _state = MutableStateFlow(FeesUiState())
    val state: StateFlow<FeesUiState> = _state.asStateFlow()

    /** Một khóa cho mỗi lần xác nhận; giữ nguyên khi thử lại sau lỗi mạng, khóa mới sau lỗi server từ chối hẳn (vd. CONFLICT_STALE). */
    private val keys = IdempotencyKeys()
    private var job: Job? = null
    private var moreJob: Job? = null

    /** Mở tab, Thử lại. Đang tải thì bỏ qua. */
    fun refresh() = load(force = false)

    /** Người dùng kéo để làm mới: hiện vòng xoay của PullToRefresh. */
    fun pull() = load(force = false, pull = true)

    private fun load(force: Boolean, pull: Boolean = false) {
        if (job?.isActive == true) {
            if (!force) return
            job?.cancel()
        }
        moreJob?.cancel()
        val chip = _state.value.chip
        _state.update {
            it.copy(loading = !it.loaded, refreshing = pull && it.loaded, failed = false, listFailed = false, loadingMore = false, loadMoreFailed = false)
        }
        job = viewModelScope.launch {
            try {
                val period = apiCall { api.periods() }.items.firstOrNull()
                val page = period?.let { p -> apiCall { api.period(p.id, 1, chipStatus(chip)) }.invoices }
                _state.update {
                    if (it.chip != chip) {
                        it
                    } else {
                        it.copy(
                            period = period,
                            invoices = page?.items.orEmpty(),
                            total = page?.total ?: 0,
                            page = 1,
                            loading = false,
                            loaded = true,
                            listLoading = false,
                            refreshing = false,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update {
                    when {
                        it.chip != chip -> it
                        // Đổi chip lỗi: danh sách rỗng không có nghĩa là "không có hóa đơn".
                        it.listLoading -> it.copy(listLoading = false, listFailed = true)
                        it.loaded -> it.copy(refreshing = false, refreshError = true)
                        else -> it.copy(loading = false, failed = true)
                    }
                }
            }
        }
    }

    /** T10a vừa lưu điều chỉnh hoặc hủy [invoiceId]: tô dòng, tải lại thẻ kỳ và danh sách. */
    fun markChanged(invoiceId: String) {
        _state.update { it.copy(highlightId = invoiceId) }
        load(force = true)
    }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }

    /** Chọn chip trạng thái: tải lại trang đầu theo bộ lọc mới. */
    fun select(chip: FeeChip) {
        if (chip == _state.value.chip) return
        _state.update { it.copy(chip = chip, invoices = emptyList(), total = 0, page = 0, listLoading = it.loaded, highlightId = null) }
        load(force = true)
    }

    /** Cuộn gần cuối hoặc "Thử lại" ở cuối danh sách. */
    fun loadMore() {
        val s = _state.value
        val period = s.period ?: return
        if (!s.loaded || !s.hasMore || job?.isActive == true || moreJob?.isActive == true) return
        _state.update { it.copy(loadingMore = true, loadMoreFailed = false) }
        moreJob = viewModelScope.launch {
            try {
                val page = apiCall { api.period(period.id, s.page + 1, chipStatus(s.chip)) }.invoices
                _state.update { cur ->
                    val known = cur.invoices.map { it.id }.toSet()
                    cur.copy(
                        invoices = cur.invoices + page.items.filter { it.id !in known },
                        total = page.total,
                        page = s.page + 1,
                        loadingMore = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update { it.copy(loadingMore = false, loadMoreFailed = true) }
            }
        }
    }

    /**
     * Chạm "Chốt & gửi N hóa đơn": tải lại kỳ rồi mới mở T10b, vì `invoiceIds: null` chốt mọi bản nháp đang có lúc gửi.
     * Không còn bản nháp thì báo và tải lại; lỗi tải thì báo làm mới lỗi, không mở hộp thoại.
     */
    fun askIssue() {
        val s = _state.value
        if (!canIssue(s.period, s.sending || s.checking)) return
        _state.update { it.copy(checking = true) }
        viewModelScope.launch {
            try {
                val fresh = apiCall { api.periods() }.items.firstOrNull()
                val ok = issueCount(fresh) > 0
                _state.update { it.copy(checking = false, period = fresh, confirming = ok, notice = if (ok) it.notice else FeesNotice.NothingToIssue) }
                if (!ok || fresh?.id != s.period?.id) load(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update { it.copy(checking = false, refreshError = true) }
            }
        }
    }

    fun dismissIssue() = _state.update { it.copy(confirming = false) }

    /** "Chốt & gửi" trong T10b: chốt mọi bản nháp của kỳ rồi tải lại. */
    fun issue() {
        val s = _state.value
        val period = s.period ?: return
        if (!canIssue(period, s.sending)) return
        _state.update { it.copy(confirming = false, sending = true, skipped = null) }
        viewModelScope.launch {
            val body = IssueRequest(invoiceIds = null)
            try {
                val result = keys.run("issue:${period.id}", body) { key -> apiCall { api.issue(period.id, key, body) } }
                _state.update {
                    it.copy(
                        // Hết bản nháp ngay trên máy: nút tắt cho tới khi tải lại xong.
                        period = it.period?.copy(draftCount = 0),
                        sending = false,
                        notice = if (result.issuedCount > 0) FeesNotice.Sent(result.issuedCount) else null,
                        skipped = skippedSummary(result.skipped),
                    )
                }
                load(force = true)
            } catch (e: ApiError) {
                val error = issueError(e)
                _state.update { it.copy(sending = false, notice = FeesNotice.Failed(error)) }
                // Kỳ đã đổi, không còn, hoặc chưa rõ đã gửi chưa (lỗi kết nối, giữ khóa): tải lại cho đúng số liệu.
                if (error == IssueError.Stale || error == IssueError.NotFound || error == IssueError.Network) load(force = true)
            }
        }
    }

    fun noticeShown() = _state.update { it.copy(notice = null) }
}
