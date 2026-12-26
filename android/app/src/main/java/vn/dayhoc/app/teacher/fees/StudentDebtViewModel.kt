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
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

data class StudentDebtUiState(
    /** `null` = đang tải lần đầu, trừ khi [failed] hoặc [notFound]. */
    val debt: StudentReceivableHistoryDto? = null,
    val failed: Boolean = false,
    val notFound: Boolean = false,
    /** Tải lại lỗi khi đã có dữ liệu: màn báo rồi gọi [StudentDebtViewModel.refreshErrorShown]. */
    val refreshError: Boolean = false,
)

/** [T11d] Công nợ của một học sinh, chỉ xem. */
class StudentDebtViewModel(private val api: ReceivablesApi, private val studentId: String) : ViewModel() {
    private val _state = MutableStateFlow(StudentDebtUiState())
    val state: StateFlow<StudentDebtUiState> = _state.asStateFlow()

    private var job: Job? = null

    /** Màn gọi mỗi lần hiện ra (mở, quay về từ T10a) và khi Thử lại. Bỏ lượt đang bay: số trong đó có thể đã cũ. */
    fun refresh() {
        job?.cancel()
        _state.update { it.copy(failed = false, notFound = false, refreshError = false) }
        job = viewModelScope.launch {
            try {
                val debt = apiCall { api.studentDebt(studentId) }
                _state.update { it.copy(debt = debt) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                _state.update {
                    when {
                        (e as? ApiError.Http)?.httpStatus == 404 -> it.copy(debt = null, notFound = true)
                        it.debt != null -> it.copy(refreshError = true)
                        else -> it.copy(failed = true)
                    }
                }
            }
        }
    }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }
}
