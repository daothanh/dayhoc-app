package vn.dayhoc.app.teacher.compliance

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import vn.dayhoc.app.teacher.fees.RevenueEntryPage

// DTO viết tay theo contracts/openapi.json (tag compliance). Chỉ khai trường T13 dùng; `percent`, `completedCount`, `nextItemKey` của
// checklist tính cả mục chưa làm được nên không đọc.

interface ComplianceApi {
    /** [year] `null` = năm hiện tại theo múi giờ tenant ở server. Mặc định một dòng sổ: T13 chỉ cần lũy kế. */
    @GET("compliance/revenue-book")
    suspend fun revenueBook(@Query("year") year: Int? = null, @Query("page") page: Int = 1, @Query("pageSize") pageSize: Int = 1): RevenueBookDto

    /** Gọi lại trên cảnh báo đã đóng vẫn thành công nên không cần `Idempotency-Key`. */
    @POST("compliance/tax-alerts/{id}/dismiss")
    suspend fun dismissAlert(@Path("id") id: String)

    @GET("compliance/checklist")
    suspend fun checklist(): ChecklistDto

    @PATCH("compliance/checklist/{itemKey}")
    suspend fun updateItem(@Path("itemKey") itemKey: String, @Header("Idempotency-Key") key: String, @Body body: UpdateItemRequest): ChecklistDto
}

@Serializable
data class RevenueBookDto(
    val year: Int,
    val cumulativeAmount: Long,
    val thresholds: List<TaxThresholdDto> = emptyList(),
    val alerts: List<TaxAlertDto> = emptyList(),
    val entries: RevenueEntryPage,
)

/** [status] below | warning | exceeded, đọc qua [level]. [progressPercent] quá 100 khi vượt ngưỡng. */
@Serializable
data class TaxThresholdDto(val thresholdAmount: Long, val warnAmount: Long, val progressPercent: Double, val status: String)

@Serializable
data class TaxAlertDto(val id: String, val thresholdAmount: Long, val dismissedAt: String? = null)

@Serializable
data class ChecklistDto(val items: List<ChecklistItemDto> = emptyList())

/** [status] todo | done | not_applicable; giá trị lạ coi như chưa xong. */
@Serializable
data class ChecklistItemDto(
    val itemKey: String,
    val title: String,
    val description: String = "",
    val status: String = "todo",
    val data: RegistrationDto? = null,
) {
    val done get() = status == DONE
}

/** Số giấy chứng nhận: không ghi log, không đưa vào route hay SavedState. */
@Serializable
data class RegistrationDto(val registrationNo: String? = null)

/** [data] chỉ gửi khi lưu số giấy. */
@Serializable
data class UpdateItemRequest(val status: String, val data: RegistrationDto? = null)

const val REGISTERED = "business_registration"
const val REGISTRATION_NO = "registration_number"
const val DONE = "done"
const val TODO = "todo"
