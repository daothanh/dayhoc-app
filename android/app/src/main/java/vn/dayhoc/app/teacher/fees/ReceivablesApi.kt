package vn.dayhoc.app.teacher.fees

import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

// DTO viết tay theo teachhub-backend/contracts/openapi.json (Receivables, StudentReceivableHistory).
// Chỉ khai trường màn Công nợ dùng; Json của app bỏ qua trường lạ.

interface ReceivablesApi {
    /** Mỗi dòng một học viên còn nợ. `summary` không theo [agingBucket] và [overdue]. [overdue] chỉ nhận `"true"`, bỏ trống = không lọc. */
    @GET("receivables")
    suspend fun receivables(
        @Query("page") page: Int,
        @Query("sortField") sortField: String,
        @Query("sortOrder") sortOrder: String,
        @Query("agingBucket") agingBucket: String?,
        @Query("overdue") overdue: String?,
        @Query("pageSize") pageSize: Int = PAGE_SIZE,
    ): ReceivablesDto

    /** Học viên hết nợ vẫn xem được; không thuộc tenant thì 404. */
    @GET("receivables/{studentId}")
    suspend fun studentDebt(@Path("studentId") studentId: String): StudentReceivableHistoryDto

    companion object {
        /** Trần của server: gần như mọi giáo viên chỉ cần một trang. */
        const val PAGE_SIZE = 100
    }
}

@Serializable
data class ReceivablesDto(val items: List<ReceivableRowDto> = emptyList(), val total: Int = 0, val summary: ReceivablesSummaryDto)

/** [oldestDueDate] `null` = chưa rõ hạn (server cũ), không có nghĩa là chưa quá hạn. */
@Serializable
data class ReceivableRowDto(
    val studentId: String,
    val studentName: String,
    val classNames: List<String> = emptyList(),
    val outstandingAmount: Long,
    val oldestDueDate: String? = null,
    val overdueDays: Int = 0,
)

/** [overdue] `null` khi server cũ. */
@Serializable
data class ReceivablesSummaryDto(val totalAmount: Long, val buckets: List<AgingBucketDto> = emptyList(), val overdue: OverdueDebtDto? = null)

/** [agingBucket] `0-30` | `31-60` | `over-60`. */
@Serializable
data class AgingBucketDto(val agingBucket: String, val studentCount: Int, val totalAmount: Long)

@Serializable
data class OverdueDebtDto(val studentCount: Int, val totalAmount: Long)
