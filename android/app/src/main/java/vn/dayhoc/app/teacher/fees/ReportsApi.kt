package vn.dayhoc.app.teacher.fees

import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Query

// DTO viết tay theo contracts/openapi.json (tag reports). `month` dạng `YYYY-MM`; `null` = tháng hiện tại theo múi giờ tenant ở server.

interface ReportsApi {
    @GET("reports/month-overview")
    suspend fun monthOverview(@Query("month") month: String? = null): MonthOverviewDto

    @GET("reports/revenue-by-class")
    suspend fun revenueByClass(@Query("month") month: String? = null): RevenueByClassDto

    /** Luôn gọi không kèm tháng: 12 tháng gần nhất, cột cuối là tháng hiện tại của server. */
    @GET("reports/revenue-12m")
    suspend fun revenue12m(): Revenue12mDto

    /** Từng khoản thu và khoản hủy của tháng, mới nhất trước. */
    @GET("reports/payments")
    suspend fun payments(@Query("month") month: String, @Query("page") page: Int, @Query("pageSize") pageSize: Int = PAGE_SIZE): RevenueEntryPage

    /** Kỳ thu của đúng một tháng: rỗng hoặc một phần tử. */
    @GET("billing-periods")
    suspend fun periodsOf(@Query("month") month: String): BillingPeriodPage

    companion object {
        const val PAGE_SIZE = 20
    }
}

@Serializable
data class MonthOverviewDto(
    val month: String,
    val billedAmount: Long,
    val collectedAmount: Long,
    val outstandingAmount: Long,
    val activeStudentCount: Int,
)

@Serializable
data class RevenueByClassDto(val month: String, val items: List<ClassRevenueDto> = emptyList())

/** [classId] `null` = dòng "Khác". [attendancePercent] `null` = chưa có buổi đã dạy. */
@Serializable
data class ClassRevenueDto(
    val classId: String? = null,
    val className: String? = null,
    val archived: Boolean = false,
    val collectedAmount: Long,
    val attendancePercent: Double? = null,
)

/** Cũ nhất trước. */
@Serializable
data class Revenue12mDto(val months: List<MonthRevenueDto>)

@Serializable
data class MonthRevenueDto(val month: String, val collectedAmount: Long)

/** [totalAmount] là tổng của mọi trang. */
@Serializable
data class RevenueEntryPage(val items: List<RevenueEntryDto>, val total: Int, val page: Int, val totalAmount: Long)

/** [kind] lạ coi như khoản thu. Dòng hủy: [amount] âm, [entryDate] là ngày của khoản thu gốc. */
@Serializable
data class RevenueEntryDto(
    val id: String,
    val kind: String,
    val invoiceId: String,
    val invoiceCode: String? = null,
    val studentName: String,
    val method: String,
    val entryDate: String,
    val amount: Long,
) {
    val reversal get() = kind == "reversal"
}
