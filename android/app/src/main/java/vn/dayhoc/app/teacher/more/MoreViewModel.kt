package vn.dayhoc.app.teacher.more

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.ZoneId
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

/** [plan] `null` và không [failed] = đang tải lần đầu. */
data class MoreUiState(val plan: PlanView? = null, val failed: Boolean = false)

/** [T15] Tab Thêm. */
class MoreViewModel(private val api: MoreApi, private val zone: ZoneId) : ViewModel() {
    private val _state = MutableStateFlow(MoreUiState())
    val state: StateFlow<MoreUiState> = _state.asStateFlow()

    private var job: Job? = null

    /** Mỗi lần mở tab. Đã có gói thì giữ khi tải lại lỗi. */
    fun refresh() {
        if (job?.isActive == true) return
        _state.update { it.copy(failed = false) }
        job = viewModelScope.launch {
            try {
                val plan = planView(apiCall { api.planUsage() }.plan, zone)
                _state.value = MoreUiState(plan)
            } catch (e: ApiError) {
                _state.update { it.copy(failed = it.plan == null) }
            }
        }
    }
}
