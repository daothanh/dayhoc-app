package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.apiCall

data class ClassesUiState(
    val active: List<ClassCard> = emptyList(),
    val archived: List<ClassCard> = emptyList(),
    /** Số trên chip, lấy `total` của server. */
    val activeTotal: Int = 0,
    val archivedTotal: Int = 0,
    /** Lần tải đầu, chưa có dữ liệu: skeleton. */
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    /** Lần tải đầu lỗi: trạng thái lỗi + Thử lại. */
    val failed: Boolean = false,
    /** Làm mới lỗi khi đã có dữ liệu: giữ dữ liệu cũ, báo một lần. */
    val refreshError: Boolean = false,
    val loaded: Boolean = false,
)

/**
 * [T06L] Danh sách lớp: tải song song lớp đang mở và đã lưu trữ để chip có đủ số đếm.
 * [onAllWritable]: tải xong mà không lớp đang mở nào chỉ đọc (đã nâng cấp): gửi lại điểm danh chờ vì lớp chỉ đọc.
 */
class ClassesViewModel(private val api: ClassesApi, private val onAllWritable: () -> Unit = {}) : ViewModel() {
    private val _state = MutableStateFlow(ClassesUiState())
    val state: StateFlow<ClassesUiState> = _state.asStateFlow()

    private var job: Job? = null

    fun refresh() {
        if (job?.isActive == true) return
        val first = !_state.value.loaded
        _state.update { it.copy(loading = first, refreshing = !first, failed = false, refreshError = false) }
        job = viewModelScope.launch {
            try {
                // coroutineScope: một lời gọi lỗi thì hủy lời gọi kia và ném ra catch bên dưới, không làm sập launch.
                val (a, r) = coroutineScope {
                    val active = async { apiCall { api.list("active") } }
                    val archived = async { apiCall { api.list("archived") } }
                    active.await() to archived.await()
                }
                _state.value = ClassesUiState(
                    active = a.items.map(::toClassCard),
                    archived = r.items.map(::toClassCard),
                    activeTotal = a.total,
                    archivedTotal = r.total,
                    loading = false,
                    loaded = true,
                )
                if (a.items.none { it.readOnly }) onAllWritable()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    if (it.loaded) it.copy(refreshing = false, refreshError = true) else it.copy(loading = false, failed = true)
                }
            }
        }
    }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }
}
