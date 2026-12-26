package vn.dayhoc.app.core.notifications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

data class NotificationsUiState(
    val items: List<NotificationItem> = emptyList(),
    val nextCursor: String? = null,
    val unreadCount: Int = 0,
    /** Mã tin chưa đọc mà app không hiển thị (type lạ): server vẫn đếm trong [unreadCount], "Đọc hết" phải gửi cả các mã này. */
    val hiddenUnreadIds: Set<String> = emptySet(),
    /** Lần tải đầu, chưa có dữ liệu: skeleton. */
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    /** Lần tải đầu lỗi: trạng thái lỗi + Thử lại. */
    val failed: Boolean = false,
    /** Tải thêm / làm mới lỗi khi đã có dữ liệu: giữ dữ liệu cũ, không báo (kéo lại là thử lại). */
    val loaded: Boolean = false,
    /** Lần làm mới gần nhất lỗi vì mất mạng: màn có thể hiện banner ngoại tuyến. */
    val offline: Boolean = false,
    /** Tin của push vừa chạm, có màn đích: màn mở rồi gọi [NotificationsViewModel.opened]. */
    val open: NotificationItem? = null,
)

/**
 * [T03b] Thông báo của vai trò đang mở (giáo viên, phụ huynh): danh sách phân trang theo con trỏ, chạm dòng hoặc
 * "Đọc hết" để đánh dấu đã đọc. [onError] nhận lỗi API khi làm mới (phụ huynh: 403 `CONSENT_REQUIRED` → P01a).
 */
class NotificationsViewModel(
    private val api: NotificationsApi,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val onError: (ApiError) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(NotificationsUiState())
    val state: StateFlow<NotificationsUiState> = _state.asStateFlow()

    private var job: Job? = null

    /** Tin của push vừa chạm, chờ trang đầu tải xong. */
    private var pushed: String? = null

    /** Chạm push: tải lại trang đầu rồi mở tin [id]. Không thấy tin (của không gian khác, đã cũ) thì ở lại danh sách. */
    fun openPushed(id: String) {
        pushed = id
        job?.cancel()
        refresh()
    }

    fun opened() = _state.update { it.copy(open = null) }

    /** Trang đầu: lần đầu, kéo để làm mới, Thử lại. Đang tải thì bỏ qua. */
    fun refresh() {
        if (job?.isActive == true) return
        val first = !_state.value.loaded
        _state.update { it.copy(loading = first, refreshing = !first, failed = false) }
        job = viewModelScope.launch {
            try {
                val page = apiCall { api.list() }
                val items = page.items.mapNotNull { d -> toNotificationItem(d, zone) }
                val open = items.firstOrNull { it.id == pushed && it.claim != null }
                pushed = null
                _state.update {
                    NotificationsUiState(
                        items = items,
                        // Tin trước chưa kịp mở thì giữ.
                        open = open ?: it.open,
                        hiddenUnreadIds = hiddenUnread(page),
                        nextCursor = page.nextCursor,
                        unreadCount = page.unreadCount,
                        loading = false,
                        loaded = true,
                    )
                }
                open?.let { markRead(it.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val offline = e == ApiError.Network || e == ApiError.Timeout
                _state.update { if (it.loaded) it.copy(refreshing = false, offline = offline) else it.copy(loading = false, failed = true, offline = offline) }
                if (e is ApiError) onError(e)
            }
        }
    }

    /** Cuộn gần cuối: nạp trang kế bằng `nextCursor`. */
    fun loadMore() {
        val s = _state.value
        val cursor = s.nextCursor
        if (cursor == null || !s.loaded || s.loadingMore || job?.isActive == true) return
        _state.update { it.copy(loadingMore = true) }
        job = viewModelScope.launch {
            try {
                val page = apiCall { api.list(cursor) }
                _state.update { cur ->
                    val known = cur.items.map { it.id }.toSet()
                    cur.copy(
                        items = cur.items + page.items.mapNotNull { d -> toNotificationItem(d, zone) }.filter { it.id !in known },
                        hiddenUnreadIds = cur.hiddenUnreadIds + hiddenUnread(page),
                        nextCursor = page.nextCursor,
                        unreadCount = page.unreadCount,
                        loadingMore = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Giữ con trỏ cũ: cuộn tiếp sẽ thử lại.
                _state.update { it.copy(loadingMore = false) }
            }
        }
    }

    /**
     * Chạm dòng: đánh dấu đã đọc ngay (lạc quan); server lỗi thì trả dòng về chưa đọc, không báo gì.
     * Màn đích theo loại do nơi gọi mở (`NotificationsList.onOpen`): hóa đơn của phụ huynh, lần báo chuyển khoản của giáo viên đã có; shortcut: kỳ học phí, buổi học chưa có màn đích.
     */
    fun markRead(id: String) {
        if (_state.value.items.none { it.id == id && it.unread }) return
        setRead(listOf(id), true)
        viewModelScope.launch {
            try {
                val r = apiCall { api.markRead(UUID.randomUUID().toString(), MarkReadRequest(listOf(id))) }
                _state.update { it.copy(unreadCount = r.unreadCount) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setRead(listOf(id), false)
            }
        }
    }

    /**
     * "Đọc hết": gửi mọi mã chưa đọc đã tải (mỗi lô ≤ 100). Lỗi lô nào thì trả đúng các dòng của lô đó về chưa đọc.
     * shortcut: tin chưa đọc ở trang chưa tải vẫn chưa đọc (API chỉ nhận id); thêm endpoint "đọc hết" ở backend nếu cần.
     */
    fun markAllRead() {
        val ids = _state.value.items.filter { it.unread }.map { it.id } + _state.value.hiddenUnreadIds
        if (ids.isEmpty()) return
        setRead(ids, true)
        viewModelScope.launch {
            for (chunk in ids.chunked(MAX_IDS)) {
                try {
                    val r = apiCall { api.markRead(UUID.randomUUID().toString(), MarkReadRequest(chunk)) }
                    _state.update { it.copy(unreadCount = r.unreadCount, hiddenUnreadIds = it.hiddenUnreadIds - chunk.toSet()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    setRead(chunk, false)
                }
            }
        }
    }

    private fun hiddenUnread(page: NotificationPageDto) =
        page.items.filter { it.readAt == null && toNotificationItem(it, zone) == null }.map { it.id }.toSet()

    private fun setRead(ids: List<String>, read: Boolean) = _state.update { s ->
        val set = ids.toSet()
        val changed = s.items.count { it.id in set && it.unread == read }
        s.copy(
            items = s.items.map { if (it.id in set) it.copy(unread = !read) else it },
            unreadCount = (s.unreadCount + if (read) -changed else changed).coerceAtLeast(0),
        )
    }

    private companion object {
        const val MAX_IDS = 100
    }
}
