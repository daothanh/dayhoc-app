package vn.dayhoc.app.parent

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

data class InvoicesUiState(
    val items: List<FamilyInvoiceSummaryDto> = emptyList(),
    val nextCursor: String? = null,
    /** Lọc theo con (chip khi có ≥ 2 con); `null` = mọi con. */
    val studentId: String? = null,
    /** Chưa có dữ liệu cho bộ lọc hiện tại: skeleton. */
    val loading: Boolean = true,
    val loaded: Boolean = false,
    val loadingMore: Boolean = false,
    /** Lần tải trang kế gần nhất lỗi: màn hiện dòng "Thử lại". */
    val loadMoreFailed: Boolean = false,
    /** Lần tải đầu lỗi: trạng thái lỗi + Thử lại. Làm mới lỗi khi đã có dữ liệu thì giữ dữ liệu cũ. */
    val failed: Boolean = false,
    val offline: Boolean = false,
)

/**
 * [P03] Tab Học phí: danh sách hóa đơn của các con, phân trang con trỏ, lọc theo con.
 * [onError] nhận lỗi API (403 `CONSENT_REQUIRED` → P01a qua [ParentViewModel.onApiError]).
 */
class InvoicesViewModel(private val api: ParentApi, private val onError: (ApiError) -> Unit = {}) : ViewModel() {
    private val _state = MutableStateFlow(InvoicesUiState())
    val state: StateFlow<InvoicesUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var moreJob: Job? = null

    /** Trang đầu của bộ lọc hiện tại: mở tab, quay lại từ chi tiết, Thử lại. Đang tải trang đầu thì bỏ qua; đang tải trang kế thì hủy (trang đầu thay cả danh sách). */
    fun refresh() {
        if (job?.isActive == true) return
        moreJob?.cancel()
        val filter = _state.value.studentId
        _state.update { it.copy(loading = !it.loaded, failed = false, loadingMore = false, loadMoreFailed = false) }
        job = viewModelScope.launch {
            try {
                val page = apiCall { api.invoices(filter) }
                _state.update { InvoicesUiState(page.items, page.nextCursor, filter, loading = false, loaded = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update { if (it.loaded) it.copy(offline = e.isOffline()) else it.copy(loading = false, failed = true, offline = e.isOffline()) }
                onError(e)
            }
        }
    }

    /** Chọn chip con (`null` = Tất cả): bỏ trang đang tải của bộ lọc cũ rồi tải lại từ đầu. */
    fun select(studentId: String?) {
        if (studentId == _state.value.studentId) return
        job?.cancel()
        moreJob?.cancel()
        _state.value = InvoicesUiState(studentId = studentId)
        refresh()
    }

    /** Cuộn gần cuối hoặc "Thử lại" ở cuối danh sách: trang kế bằng `nextCursor`. Lỗi thì giữ con trỏ và bật [InvoicesUiState.loadMoreFailed]. */
    fun loadMore() {
        val s = _state.value
        val cursor = s.nextCursor
        if (cursor == null || !s.loaded || job?.isActive == true || moreJob?.isActive == true) return
        _state.update { it.copy(loadingMore = true, loadMoreFailed = false) }
        moreJob = viewModelScope.launch {
            try {
                val page = apiCall { api.invoices(s.studentId, cursor) }
                _state.update { cur ->
                    val known = cur.items.map { it.id }.toSet()
                    cur.copy(items = cur.items + page.items.filter { it.id !in known }, nextCursor = page.nextCursor, loadingMore = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update { it.copy(loadingMore = false, loadMoreFailed = true) }
                onError(e)
            }
        }
    }
}

data class InvoiceDetailUiState(
    val invoice: FamilyInvoiceDto? = null,
    val loading: Boolean = true,
    val failed: Boolean = false,
    /** 404: không phải hóa đơn của con đã liên kết. */
    val notFound: Boolean = false,
    val offline: Boolean = false,
    /** 403 `CONSENT_REQUIRED`: đóng màn, tab của phụ huynh tải lại và mở P01a. */
    val consentRequired: Boolean = false,
    /** Vừa sao chép: màn báo một lần rồi gọi [InvoiceDetailViewModel.copiedShown]. */
    val copied: CopyField? = null,
)

/**
 * [P03] Chi tiết hóa đơn kèm VietQR (Figma C07, C09, C10, C23).
 * [onError] nhận 403 `CONSENT_REQUIRED` để không gian phụ huynh mở P01a ([ParentViewModel.onApiError]); màn tự đóng.
 */
class InvoiceDetailViewModel(
    private val api: ParentApi,
    private val invoiceId: String,
    private val onError: (ApiError) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(InvoiceDetailUiState())
    val state: StateFlow<InvoiceDetailUiState> = _state.asStateFlow()

    private var job: Job? = null

    init {
        load()
    }

    /** Lần đầu, Thử lại (cả khi chưa tạo được mã QR). */
    fun load() {
        if (job?.isActive == true) return
        _state.update { it.copy(loading = it.invoice == null, failed = false, notFound = false) }
        job = viewModelScope.launch {
            try {
                val invoice = apiCall { api.invoice(invoiceId) }
                _state.update { it.copy(invoice = invoice, loading = false, offline = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                val http = e as? ApiError.Http
                if (http?.httpStatus == 403 && http.code == ParentApi.CONSENT_REQUIRED) onError(e)
                _state.update {
                    when {
                        http?.httpStatus == 403 && http.code == ParentApi.CONSENT_REQUIRED -> it.copy(loading = false, consentRequired = true)
                        http?.httpStatus == 404 -> it.copy(loading = false, notFound = true)
                        it.invoice != null -> it.copy(loading = false, offline = e.isOffline())
                        else -> it.copy(loading = false, failed = true, offline = e.isOffline())
                    }
                }
            }
        }
    }

    /** Giá trị đưa vào clipboard cho [field]; `null` khi chưa có (không báo). */
    fun copy(field: CopyField): String? {
        val value = _state.value.invoice?.let { copyValue(it, field) } ?: return null
        _state.update { it.copy(copied = field) }
        return value
    }

    fun copiedShown() = _state.update { it.copy(copied = null) }
}
