package vn.dayhoc.app.teacher.plan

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

enum class PlanLoadError { Offline, Other }

/** [plan] `null` và không [error] = đang tải lần đầu. */
data class PlanUiState(
    val plan: PlanView? = null,
    val error: PlanLoadError? = null,
    val refreshing: Boolean = false,
    val starting: Boolean = false,
    val problem: TrialProblem? = null,
    /** Vừa bật dùng thử: số ngày còn lại, báo một lần. */
    val started: Int? = null,
)

/** [T14] Gói của bạn. */
class PlanViewModel(private val client: PlanClient, private val zone: ZoneId) : ViewModel() {
    private val _state = MutableStateFlow(PlanUiState())
    val state: StateFlow<PlanUiState> = _state.asStateFlow()

    private var job: Job? = null

    init {
        refresh()
    }

    /** Tải lỗi thì bỏ cả số cũ: không để số cũ trông như số mới. */
    fun refresh() {
        if (job?.isActive == true || _state.value.starting) return
        _state.update { it.copy(refreshing = it.plan != null, error = null) }
        job = viewModelScope.launch {
            try {
                val usage = client.usage()
                _state.update { it.copy(plan = planView(usage, zone), refreshing = false, problem = null) }
            } catch (e: ApiError) {
                _state.value = PlanUiState(error = loadError(e))
            }
        }
    }

    private fun loadError(e: ApiError) = if (e == ApiError.Network || e == ApiError.Timeout) PlanLoadError.Offline else PlanLoadError.Other

    fun startTrial() {
        val s = _state.value
        if (s.starting || s.plan?.canTry != true) return
        job?.cancel()
        _state.update { it.copy(starting = true, refreshing = false, problem = null) }
        viewModelScope.launch {
            when (val r = client.startTrial { _state.update { it.copy(problem = TrialProblem.InProgress) } }) {
                is TrialResult.Active -> {
                    val plan = planView(r.usage, zone)
                    _state.value = PlanUiState(plan, started = plan.daysLeft.takeIf { plan.kind == PlanKind.Trial })
                }
                is TrialResult.Used -> _state.value = PlanUiState(r.usage?.let { planView(it, zone) } ?: s.plan.copy(trialAvailable = false))
                is TrialResult.Stale -> {
                    _state.value = PlanUiState(r.usage?.let { planView(it, zone) }, problem = TrialProblem.Changed)
                    if (r.usage == null) refresh()
                }
                is TrialResult.Failed -> _state.update { it.copy(starting = false, problem = r.problem) }
            }
        }
    }

    fun startedShown() = _state.update { it.copy(started = null) }
}
