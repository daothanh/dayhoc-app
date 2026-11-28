package vn.dayhoc.app.teacher.classes

import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Query

// DTO viết tay theo teachhub-backend/contracts/openapi.json (classes_list). Chỉ khai trường màn T06L dùng.

interface ClassesApi {
    /** [status] = `active` | `archived`. */
    @GET("classes")
    suspend fun list(@Query("status") status: String, @Query("pageSize") pageSize: Int = PAGE_SIZE): ClassPageDto

    companion object {
        // shortcut: chỉ tải trang đầu 100 lớp (tối đa của API); thêm phân trang khi có giáo viên vượt mức này.
        const val PAGE_SIZE = 100
    }
}

@Serializable
data class ClassPageDto(val items: List<ClassDto>, val total: Int = 0)

@Serializable
data class ClassDto(
    val id: String,
    val name: String,
    val subject: String,
    val grade: Int,
    /** `offline` | `online`. */
    val mode: String,
    val capacity: Int? = null,
    val enrolledCount: Int = 0,
    val scheduleRules: List<ClassRuleDto> = emptyList(),
)

/** `weekday` theo ISO 8601: 1 = Thứ Hai … 7 = Chủ Nhật; `startTime` là `HH:mm`. */
@Serializable
data class ClassRuleDto(val weekday: Int, val startTime: String, val durationMin: Int)
