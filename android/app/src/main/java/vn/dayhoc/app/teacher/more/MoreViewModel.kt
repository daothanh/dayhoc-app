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
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.core.billing.bankShortName
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.payout.PayoutApi
import vn.dayhoc.app.teacher.payout.last4

/** Dòng "Tài khoản nhận tiền". */
sealed interface PayoutRow {
    data object Loading : PayoutRow
    data object Missing : PayoutRow
    data object Failed : PayoutRow

    /** [bank] `null` khi chưa tra được tên: hiện BIN. */
    data class Primary(val bank: String?, val bin: String, val last4: String) : PayoutRow
}

/** [plan] `null` và không [failed] = đang tải lần đầu. */
data class MoreUiState(val plan: PlanView? = null, val failed: Boolean = false, val payout: PayoutRow = PayoutRow.Loading)

/** [T15] Tab Thêm. */
class MoreViewModel(
    private val api: MoreApi,
    private val zone: ZoneId,
    private val payoutApi: PayoutApi,
    private val loadBanks: suspend () -> List<BankDto>,
) : ViewModel() {
    private val _state = MutableStateFlow(MoreUiState())
    val state: StateFlow<MoreUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var payoutJob: Job? = null

    /** Mỗi lần mở tab. Đã có gói thì giữ khi tải lại lỗi. */
    fun refresh() {
        refreshPayout()
        if (job?.isActive == true) return
        _state.update { it.copy(failed = false) }
        job = viewModelScope.launch {
            try {
                val plan = planView(apiCall { api.planUsage() }.plan, zone)
                _state.update { it.copy(plan = plan) }
            } catch (e: ApiError) {
                _state.update { it.copy(failed = it.plan == null) }
            }
        }
    }

    /** Vừa đổi ở T17 về thì lần tải cũ bị bỏ, không ghi đè. */
    private fun refreshPayout() {
        payoutJob?.cancel()
        payoutJob = viewModelScope.launch {
            val row = try {
                val primary = apiCall { payoutApi.list() }.items.firstOrNull()
                if (primary == null) PayoutRow.Missing else PayoutRow.Primary(bankName(primary.bankBin), primary.bankBin, last4(primary.accountNoMasked))
            } catch (e: ApiError) {
                PayoutRow.Failed
            }
            _state.update { it.copy(payout = row) }
        }
    }

    private suspend fun bankName(bin: String): String? = try {
        bankShortName(loadBanks(), bin)
    } catch (e: ApiError) {
        null
    }
}
