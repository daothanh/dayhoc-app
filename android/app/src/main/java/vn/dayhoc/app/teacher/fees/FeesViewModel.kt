package vn.dayhoc.app.teacher.fees

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys

/** Kết quả "Chốt & gửi", màn báo một lần rồi gọi [FeesViewModel.noticeShown]. */
sealed interface FeesNotice {
    data class Sent(val count: Int) : FeesNotice
    data class Failed(val error: IssueError) : FeesNotice

    /** Kiểm lại trước khi mở T10b thì không còn bản nháp nào để gửi. */
    data object NothingToIssue : FeesNotice

    /** "Mở" ở banner hóa đơn thay thế: không tìm được hóa đơn để mở. */
    data object ReplacementOpenFailed : FeesNotice

    /** "Mở" ở banner nhưng các hóa đơn thay thế vừa được chốt hoặc hủy ở nơi khác. */
    data object ReplacementGone : FeesNotice
}

data class FeesUiState(
    /** Kỳ mới nhất, hoặc kỳ mở từ thông báo; `null` khi chưa có kỳ nào (A30) hoặc chưa tải xong. */
    val period: BillingPeriodDto? = null,
    /** [period] không phải kỳ mới nhất: thẻ kỳ có "Về kỳ mới nhất". */
    val older: Boolean = false,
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
    /** Hộp thoại T10b đang mở: kỳ sẽ chốt với số vừa tính lại, không đổi theo lần tải danh sách. */
    val confirmPeriod: BillingPeriodDto? = null,
    val sending: Boolean = false,
    val notice: FeesNotice? = null,
    /** Hóa đơn bị bỏ qua ở lần chốt gần nhất (banner). */
    val skipped: List<IssueSkippedDto> = emptyList(),
    /** Hóa đơn thay thế chưa chốt ở kỳ cũ, hoặc ở kỳ mới nhất đã chốt. */
    val replacement: ReplacementBanner? = null,
    val openingReplacement: Boolean = false,
    /** Hóa đơn vừa sửa hoặc hủy ở T10a: dòng tô nổi (Figma A14) tới khi đổi chip hoặc sửa hóa đơn khác. */
    val highlightId: String? = null,
) {
    val hasMore: Boolean get() = invoices.size < total
    val confirming: Boolean get() = confirmPeriod != null
}

/** [T10] Tab Học phí, mục Kỳ này: kỳ mới nhất, hóa đơn của kỳ (phân trang, lọc theo trạng thái), "Chốt & gửi" (T10b). */
class FeesViewModel(private val api: FeesApi, private val saved: SavedStateHandle = SavedStateHandle()) : ViewModel() {
    private val _state = MutableStateFlow(FeesUiState())
    val state: StateFlow<FeesUiState> = _state.asStateFlow()

    /** Một khóa cho mỗi lần xác nhận; giữ nguyên khi thử lại sau lỗi mạng, khóa mới sau lỗi server từ chối hẳn (vd. CONFLICT_STALE). */
    private val keys = IdempotencyKeys()
    private var job: Job? = null
    private var moreJob: Job? = null
    private var nameJob: Job? = null

    /** Kỳ mở từ thông báo hoặc Tổng quan; `null` = kỳ mới nhất. Hệ thống tắt app rồi mở lại vẫn đúng kỳ đang xem. */
    private var wanted: String?
        get() = saved["period"]
        set(value) {
            saved["period"] = value
        }

    /** Xem kỳ [periodId], kể cả kỳ cũ hơn [FeesApi.PERIODS] kỳ gần nhất; kỳ không còn thì hiện kỳ mới nhất. `null` = về kỳ mới nhất. */
    fun showPeriod(periodId: String?) {
        if (wanted == periodId) return
        wanted = periodId
        val shown = _state.value.period?.id
        if (shown != null && shown != periodId) _state.update { FeesUiState(sending = it.sending) }
        load(force = true)
    }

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
        nameJob?.cancel()
        val before = _state.value
        val chip = before.chip
        // Trang kế tải lỗi hoặc đang tải dở: tải lại gồm cả trang đó, kẻo cuối danh sách không còn gì để tải tiếp.
        // Giữ `loadingMore` trong lúc tải để lượt tải khác thay lượt này vẫn biết.
        val morePending = before.loadMoreFailed || before.loadingMore
        _state.update {
            it.copy(loading = !it.loaded, refreshing = pull && it.loaded, failed = false, refreshError = false, listFailed = false, loadingMore = morePending, loadMoreFailed = false)
        }
        job = viewModelScope.launch {
            try {
                val periods = apiCall { api.periods() }.items
                val period = periods.firstOrNull { it.id == wanted } ?: wanted?.let { olderPeriod(it) } ?: periods.firstOrNull()
                val banner = replacementBanner(periods)
                val page = period?.let { p -> loadPages(p.id, chip, if (p.id == before.period?.id) before.page + (if (morePending) 1 else 0) else 1) }
                _state.update {
                    if (it.chip != chip) {
                        it
                    } else {
                        it.copy(
                            period = period,
                            older = period != null && period.id != periods.firstOrNull()?.id,
                            invoices = page?.items.orEmpty(),
                            total = page?.total ?: 0,
                            page = page?.page ?: 1,
                            loading = false,
                            loaded = true,
                            listLoading = false,
                            refreshing = false,
                            loadingMore = false,
                            // Cùng kỳ, cùng số: giữ tên đang hiện trong lúc tải lại tên.
                            replacement = banner?.copy(studentName = it.replacement?.takeIf { old -> old.copy(studentName = null) == banner }?.studentName),
                        )
                    }
                }
                if (banner != null) loadReplacementName(banner.periodId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update {
                    when {
                        it.chip != chip -> it
                        // Đổi chip lỗi: danh sách rỗng không có nghĩa là "không có hóa đơn".
                        it.listLoading -> it.copy(listLoading = false, listFailed = true)
                        it.loaded -> it.copy(refreshing = false, refreshError = true, loadingMore = false, loadMoreFailed = morePending)
                        else -> it.copy(loading = false, failed = true)
                    }
                }
            }
        }
    }

    /** `null` = kỳ không còn. Lỗi khác thì ném lại: hiện nhầm kỳ mới nhất là dễ chốt nhầm. */
    private suspend fun olderPeriod(id: String): BillingPeriodDto? = try {
        apiCall { api.periodTotals(id) }
    } catch (e: ApiError.Http) {
        if (e.httpStatus == 404) null else throw e
    }

    /** Tải lại đủ [pages] trang đã mở, để quay về từ màn khác vẫn đúng vị trí cuộn; danh sách ngắn đi thì dừng sớm. */
    private suspend fun loadPages(periodId: String, chip: FeeChip, pages: Int): InvoicePage {
        val items = mutableListOf<InvoiceSummaryDto>()
        var total: Int
        var n = 0
        do {
            n++
            val next = apiCall { api.period(periodId, n, chipStatus(chip)) }.invoices
            items += next.items
            total = next.total
        } while (n < pages && items.size < total)
        return InvoicePage(items.distinctBy { it.id }, total, n)
    }

    /** Tên trên banner; lỗi thì banner bỏ tên, phần còn lại của T10 không ảnh hưởng. */
    private fun loadReplacementName(periodId: String) {
        nameJob = viewModelScope.launch {
            val name = try {
                findReplacement(periodId)?.studentName
            } catch (e: ApiError) {
                null
            }
            _state.update { it.copy(replacement = it.replacement?.copy(studentName = name)) }
        }
    }

    /**
     * Hóa đơn thay thế chốt được của kỳ, theo `issuable`; bỏ qua bản không chốt được (mở nó thì banner không bao giờ hết).
     * Server cũ không trả `issuable`: tổng > 0 thì chắc chắn chốt được, chỉ còn bản 0 đ thì đọc từng hóa đơn.
     * shortcut: chỉ đọc 100 bản nháp đầu của kỳ, thêm phân trang khi có kỳ cũ còn hơn 100 bản nháp.
     */
    private suspend fun findReplacement(periodId: String): InvoiceSummaryDto? {
        val drafts = apiCall { api.period(periodId, 1, InvoiceStatus.Draft.wire, FeesApi.MAX_PAGE_SIZE) }.invoices.items.filter { it.replacesInvoiceId != null }
        return drafts.firstOrNull { it.issuable ?: (it.totalAmount > 0) }
            ?: drafts.firstOrNull { it.issuable == null && issueMode(apiCall { api.invoice(it.id) }) != IssueMode.Blocked }
    }

    /** "Mở" ở banner: tải lại rồi trả id hóa đơn thay thế cần mở; `null` = đang tìm hoặc không mở được (đã báo qua `notice`). */
    suspend fun openReplacement(): String? {
        if (_state.value.openingReplacement) return null
        _state.update { it.copy(openingReplacement = true) }
        try {
            val banner = replacementBanner(apiCall { api.periods() }.items)
            val found = banner?.let { findReplacement(it.periodId) }
            if (found != null) return found.id
            _state.update { it.copy(notice = if (banner == null) FeesNotice.ReplacementGone else FeesNotice.ReplacementOpenFailed) }
            if (banner == null) load(force = true)
        } catch (e: ApiError) {
            _state.update { it.copy(notice = FeesNotice.ReplacementOpenFailed) }
        } finally {
            _state.update { it.copy(openingReplacement = false) }
        }
        return null
    }

    /** T10a vừa điều chỉnh, chốt hoặc hủy [invoices] (cũ trước): tô dòng cuối cùng, tải lại thẻ kỳ và danh sách. */
    fun markChanged(invoices: List<InvoiceDto>) {
        _state.update {
            it.copy(
                highlightId = invoices.lastOrNull()?.id ?: it.highlightId,
                skipped = invoices.fold(it.skipped, ::dropSkipped),
                // Số trong hộp thoại lấy trước khi hóa đơn đổi.
                confirmPeriod = null,
            )
        }
        load(force = true)
    }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }

    /** Chọn chip trạng thái: tải lại trang đầu theo bộ lọc mới. */
    fun select(chip: FeeChip) {
        if (chip == _state.value.chip) return
        _state.update { it.copy(chip = chip, invoices = emptyList(), total = 0, page = 0, loadingMore = false, loadMoreFailed = false, listLoading = it.loaded, highlightId = null) }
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
     * Chạm "Chốt & gửi N hóa đơn": tính lại số liệu của kỳ rồi mới mở T10b, vì `invoiceIds: null` chốt mọi bản nháp đang có lúc gửi.
     * Không còn bản nháp thì báo và tải lại; lỗi tải thì báo làm mới lỗi, không mở hộp thoại.
     */
    fun askIssue() {
        val s = _state.value
        val period = s.period ?: return
        if (!canIssue(period, s.sending || s.checking)) return
        _state.update { it.copy(checking = true) }
        viewModelScope.launch {
            try {
                val fresh = apiCall { api.periodTotals(period.id) }
                val ok = issueCount(fresh) > 0
                _state.update {
                    when {
                        // Danh sách vừa tải lại đã sang kỳ mới: không mở hộp thoại của kỳ cũ.
                        it.period?.id != fresh.id -> it.copy(checking = false)
                        ok -> it.copy(checking = false, period = fresh, confirmPeriod = fresh)
                        else -> it.copy(checking = false, period = fresh, notice = FeesNotice.NothingToIssue)
                    }
                }
                if (!ok) load(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update { it.copy(checking = false, refreshError = true) }
            }
        }
    }

    fun dismissIssue() = _state.update { it.copy(confirmPeriod = null) }

    /** "Chốt & gửi" trong T10b: chốt mọi bản nháp của kỳ rồi tải lại. */
    fun issue() {
        val s = _state.value
        val period = s.confirmPeriod ?: return
        if (!canIssue(period, s.sending)) return
        _state.update { it.copy(confirmPeriod = null, sending = true, skipped = emptyList()) }
        viewModelScope.launch {
            val body = IssueRequest(invoiceIds = null)
            try {
                // Khóa gắn với số liệu trong hộp thoại: lần trước mất phản hồi rồi kỳ đổi (hủy kèm hóa đơn thay thế) thì không được nhận kết quả cũ.
                val result = keys.run("issue:${period.id}", body to period) { key -> apiCall { api.issue(period.id, key, body) } }
                _state.update {
                    it.copy(
                        // Hết bản nháp ngay trên máy: nút tắt cho tới khi tải lại xong.
                        period = it.period?.let { p -> if (p.id == period.id) p.copy(draftCount = 0) else p },
                        sending = false,
                        notice = if (result.issuedCount > 0) FeesNotice.Sent(result.issuedCount) else null,
                        skipped = result.skipped,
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
