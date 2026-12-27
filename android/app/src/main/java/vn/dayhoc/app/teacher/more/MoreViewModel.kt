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
import vn.dayhoc.app.teacher.compliance.ComplianceApi
import vn.dayhoc.app.teacher.compliance.TaxThresholdDto
import vn.dayhoc.app.teacher.compliance.highestAlerting
import vn.dayhoc.app.teacher.payout.PayoutApi
import vn.dayhoc.app.teacher.payout.last4
import vn.dayhoc.app.teacher.plan.PlanClient
import vn.dayhoc.app.teacher.plan.PlanView
import vn.dayhoc.app.teacher.plan.planView
import vn.dayhoc.app.teacher.settings.DunningSettingsDto
import vn.dayhoc.app.teacher.settings.QuietHoursDto
import vn.dayhoc.app.teacher.settings.SettingsApi
import vn.dayhoc.app.teacher.settings.checked

/** Dòng "Tài khoản nhận tiền". */
sealed interface PayoutRow {
    data object Loading : PayoutRow
    data object Missing : PayoutRow
    data object Failed : PayoutRow

    /** [bank] `null` khi chưa tra được tên: hiện BIN. */
    data class Primary(val bank: String?, val bin: String, val last4: String) : PayoutRow
}

/** Dòng cài đặt chung: đang tải, lỗi (bỏ phụ đề, vẫn mở được), hoặc giá trị. */
sealed interface SettingRow<out T> {
    data object Loading : SettingRow<Nothing>
    data object Failed : SettingRow<Nothing>
    data class Loaded<T>(val value: T) : SettingRow<T>
}

/** [plan] `null` và không [failed] = đang tải lần đầu. */
data class MoreUiState(
    val plan: PlanView? = null,
    val failed: Boolean = false,
    val payout: PayoutRow = PayoutRow.Loading,
    val dunning: SettingRow<DunningSettingsDto> = SettingRow.Loading,
    val quiet: SettingRow<QuietHoursDto> = SettingRow.Loading,
    /** Ngưỡng cao nhất ở mức cảnh báo hoặc đã đạt trong năm nay; `null` = chưa tới, đang tải hoặc lỗi: dòng không có phụ đề. */
    val tax: TaxThresholdDto? = null,
)

/** [T15] Tab Thêm. */
class MoreViewModel(
    private val plan: PlanClient,
    private val zone: ZoneId,
    private val payoutApi: PayoutApi,
    private val settingsApi: SettingsApi,
    private val complianceApi: ComplianceApi,
    private val loadBanks: suspend () -> List<BankDto>,
) : ViewModel() {
    private val _state = MutableStateFlow(MoreUiState())
    val state: StateFlow<MoreUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var payoutJob: Job? = null
    private var settingsJob: Job? = null
    private var taxJob: Job? = null

    /** Mỗi lần mở tab. Đã có gói thì giữ khi tải lại lỗi. */
    fun refresh() {
        refreshPayout()
        refreshSettings()
        refreshTax()
        if (job?.isActive == true) return
        _state.update { it.copy(failed = false) }
        job = viewModelScope.launch {
            try {
                val view = planView(plan.usage(), zone)
                _state.update { it.copy(plan = view) }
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

    /** Như [refreshPayout]: vừa lưu ở T18, T19 về thì bỏ lần tải cũ. */
    private fun refreshSettings() {
        settingsJob?.cancel()
        settingsJob = viewModelScope.launch {
            launch {
                val row = settingRow { settingsApi.dunning() }
                _state.update { it.copy(dunning = row) }
            }
            val row = settingRow { checked(settingsApi.quietHours()) }
            _state.update { it.copy(quiet = row) }
        }
    }

    private fun refreshTax() {
        taxJob?.cancel()
        taxJob = viewModelScope.launch {
            val tax = try {
                highestAlerting(apiCall { complianceApi.revenueBook() }.thresholds)
            } catch (e: ApiError) {
                null
            }
            _state.update { it.copy(tax = tax) }
        }
    }

    private suspend fun <T> settingRow(load: suspend () -> T): SettingRow<T> = try {
        SettingRow.Loaded(apiCall(load))
    } catch (e: ApiError) {
        SettingRow.Failed
    }

    private suspend fun bankName(bin: String): String? = try {
        bankShortName(loadBanks(), bin)
    } catch (e: ApiError) {
        null
    }
}
