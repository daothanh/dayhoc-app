package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.CompletableDeferred
import vn.dayhoc.app.core.network.ApiError

/** Báo cáo giả: "bây giờ" ở server là [now], cố ý xa đồng hồ máy. Số tiền suy từ tháng nên lẫn tháng là thấy ngay. */
class FakeReportsApi : ReportsApi {
    var now = "2031-05"
    /** Khác `null`: riêng `revenue-by-class` đã sang tháng này khi gọi không kèm tháng. */
    var classNow: String? = null
    /** Khác `null`: trả nguyên thay cho lớp mẫu. */
    var classes: List<ClassRevenueDto>? = null
    val calls = mutableListOf<String>()
    var fail: (String) -> ApiError? = { null }
    /** Lời gọi của tháng này (`null` = không kèm tháng) chờ tới khi hoàn tất. */
    val gates = mutableMapOf<String?, CompletableDeferred<Unit>>()
    var periodGate: CompletableDeferred<Unit>? = null
    var periods: List<BillingPeriodDto> = emptyList()

    fun collected(month: String) = month.replace("-", "").toLong() * 1_000
    fun billed(month: String) = collected(month) * 2

    private suspend fun call(name: String, month: String?) {
        calls += "$name:$month"
        gates[month]?.await()
        fail("$name:$month")?.let { throw it }
    }

    override suspend fun monthOverview(month: String?): MonthOverviewDto {
        call("overview", month)
        val m = month ?: now
        return MonthOverviewDto(m, billed(m), collected(m), 9_150_000, 46)
    }

    override suspend fun revenueByClass(month: String?): RevenueByClassDto {
        call("class", month)
        val m = month ?: classNow ?: now
        return RevenueByClassDto(m, classes ?: listOf(ClassRevenueDto("c1", "Lớp $m", collectedAmount = collected(m), attendancePercent = 92.0)))
    }

    override suspend fun revenue12m(): Revenue12mDto {
        call("chart", null)
        return Revenue12mDto((11 downTo 0).map { shiftMonth(now, -it.toLong()) }.map { MonthRevenueDto(it, collected(it)) })
    }

    override suspend fun payments(month: String, page: Int, pageSize: Int): RevenueEntryPage = error("không dùng")

    override suspend fun periodsOf(month: String): BillingPeriodPage {
        call("period", month)
        periodGate?.await()
        return BillingPeriodPage(periods, periods.size)
    }
}

fun entry(id: String, kind: String = "payment", amount: Long = 1_000) =
    RevenueEntryDto(id, kind, "i-$id", "TH-MAU001", "Học viên $id", "bank_transfer", "2026-11-28", amount)
