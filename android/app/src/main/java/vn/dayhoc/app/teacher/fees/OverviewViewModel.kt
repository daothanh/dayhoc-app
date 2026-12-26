package vn.dayhoc.app.teacher.fees

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.YearMonth
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

/** Một khối của màn, tải và lỗi riêng. Làm mới lỗi thì [data] cũ còn nguyên. */
data class Block<T>(val data: T? = null, val error: ApiError? = null) {
    val failed get() = data == null && error != null
}

/** Hai ô theo tháng đang xem. */
data class MonthNumbers(val billed: Billed, val collected: Long)

/** Hai ô "Hiện tại": không theo tháng nên giữ khi đổi tháng. */
data class NowNumbers(val debt: Long, val students: Int)

data class OverviewUiState(
    /** Tháng đang xem và tháng hiện tại ở server, `YYYY-MM`; `null` = chưa có trả lời nào. */
    val month: String? = null,
    val current: String? = null,
    val numbers: Block<MonthNumbers> = Block(),
    val now: NowNumbers? = null,
    val classes: Block<List<ClassRevenueDto>> = Block(),
    val chart: Block<List<MonthRevenueDto>> = Block(),
    /** Tháng của cột đang chạm. */
    val picked: String? = null,
    val refreshing: Boolean = false,
    /** Làm mới lỗi khi đã có số: màn báo rồi gọi [OverviewViewModel.refreshErrorShown]. */
    val refreshError: Boolean = false,
) {
    val canGoBack get() = month != null
    val canGoForward get() = month != null && current != null && month < current
    private val errors get() = listOf(numbers.error, classes.error, chart.error)

    /** Chưa có số nào và cả ba báo cáo đều lỗi: màn lỗi thay cả nội dung. */
    val dead get() = now == null && numbers.failed && classes.failed && chart.failed
    val offline get() = errors.all { it == ApiError.Network }
}

/** [T12] Tổng quan. Tháng luôn theo server, không theo đồng hồ máy. Nơi gọi gọi [refresh] mỗi lần mục hiện ra. */
class OverviewViewModel(private val api: ReportsApi) : ViewModel() {
    private val _state = MutableStateFlow(OverviewUiState())
    val state: StateFlow<OverviewUiState> = _state.asStateFlow()

    private var numbersJob: Job? = null
    private var classesJob: Job? = null
    private var chartJob: Job? = null

    fun refresh() {
        refreshErrorShown()
        retryNumbers()
        retryClasses()
        retryChart()
    }

    fun pull() {
        refresh()
        _state.update { it.copy(refreshing = true) }
        val jobs = listOfNotNull(numbersJob, classesJob, chartJob)
        viewModelScope.launch {
            jobs.joinAll()
            _state.update { it.copy(refreshing = false) }
        }
    }

    fun previous() = go(-1)

    fun next() {
        if (_state.value.canGoForward) go(1)
    }

    private fun go(by: Long) {
        val month = shiftMonth(_state.value.month ?: return, by)
        _state.update { it.copy(month = month, numbers = Block(), classes = Block(), picked = null) }
        retryNumbers()
        retryClasses()
    }

    /** Chạm cột: chỉ xem số của tháng đó, không đổi tháng của màn. */
    fun pick(month: String) = _state.update { it.copy(picked = month) }

    fun refreshErrorShown() = _state.update { it.copy(refreshError = false) }

    fun retryNumbers() {
        numbersJob = load(numbersJob, { it.numbers }, { s, b -> s.copy(numbers = b) }) {
            coroutineScope {
                // Đã biết tháng thì hỏi kỳ cùng lúc; lần đầu phải chờ server cho biết tháng.
                val early = _state.value.month?.let { m -> async { periodsOf(m) } }
                val r = ofMonth(api::monthOverview) { it.month }
                val periods = early?.await() ?: periodsOf(r.month)
                _state.update { it.copy(now = NowNumbers(r.outstandingAmount, r.activeStudentCount)) }
                MonthNumbers(billedOf(r.month, r.billedAmount, periods.items), r.collectedAmount)
            }
        }
    }

    fun retryClasses() {
        classesJob = load(classesJob, { it.classes }, { s, b -> s.copy(classes = b) }) { ofMonth(api::revenueByClass) { it.month }.items }
    }

    fun retryChart() {
        chartJob = load(chartJob, { it.chart }, { s, b -> s.copy(chart = b) }) {
            val months = apiCall { api.revenue12m() }.months
            settle(months.lastOrNull()?.month)
            months
        }
    }

    /** Lần tải mới hủy lần cũ của cùng khối, nên trả lời của tháng trước về muộn không ghi đè. */
    private fun <T> load(old: Job?, read: (OverviewUiState) -> Block<T>, write: (OverviewUiState, Block<T>) -> OverviewUiState, fetch: suspend () -> T): Job {
        old?.cancel()
        _state.update { write(it, read(it).copy(error = null)) }
        return viewModelScope.launch {
            try {
                val data = fetch()
                _state.update { write(it, Block(data)) }
            } catch (e: ApiError) {
                _state.update {
                    val b = read(it).copy(error = e)
                    write(it, b).copy(refreshError = it.refreshError || b.data != null)
                }
            }
        }
    }

    /** Báo cáo của tháng đang xem. Chưa biết tháng thì để server chọn; khối khác vừa chốt tháng khác (qua nửa đêm) thì hỏi lại đúng tháng đó. */
    private suspend fun <T> ofMonth(call: suspend (String?) -> T, monthOf: (T) -> String): T {
        val asked = _state.value.month
        val r = apiCall { call(asked) }
        if (asked != null) return r
        settle(monthOf(r))
        val month = _state.value.month
        return if (monthOf(r) == month) r else apiCall { call(month) }
    }

    /** Trả lời của lệnh không kèm tháng cho biết tháng hiện tại của server; tháng đang xem chỉ đặt ở lần đầu. */
    private fun settle(serverMonth: String?) {
        if (serverMonth == null || runCatching { YearMonth.parse(serverMonth) }.isFailure) throw ApiError.InvalidResponse
        _state.update { it.copy(month = it.month ?: serverMonth, current = maxOf(it.current ?: serverMonth, serverMonth)) }
    }

    /** [items] `null` = tra lỗi. */
    private class Periods(val items: List<BillingPeriodDto>?)

    private suspend fun periodsOf(month: String): Periods = try {
        Periods(apiCall { api.periodsOf(month) }.items)
    } catch (e: ApiError) {
        Periods(null)
    }
}
