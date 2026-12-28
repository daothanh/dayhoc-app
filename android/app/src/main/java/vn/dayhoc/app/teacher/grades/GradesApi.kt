package vn.dayhoc.app.teacher.grades

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import vn.dayhoc.app.core.network.Network

// DTO viết tay theo contracts/openapi.json (tag grades).

interface GradesApi {
    /** Ngày mới nhất trước, không phân trang; lớp chỉ đọc hoặc đã lưu trữ vẫn xem được. */
    @GET("classes/{id}/grade-items")
    suspend fun list(@Path("id") classId: String): GradeItemListDto

    /** 201. */
    @POST("classes/{id}/grade-items")
    suspend fun create(@Path("id") classId: String, @Header("Idempotency-Key") key: String, @Body body: JsonObject): Response<GradeItemDto>

    /** 200. [body] chỉ gồm trường đổi; đổi `scale` khi đã có điểm → 409 `GRADE_ITEM_HAS_GRADES`. */
    @PATCH("grade-items/{id}")
    suspend fun update(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: JsonObject): Response<GradeItemDto>

    /** 204. Có điểm mà thiếu [force] → 409 `GRADE_ITEM_HAS_GRADES`. */
    @DELETE("grade-items/{id}")
    suspend fun delete(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Query("force") force: Boolean?): Response<Unit>
}

/** Lệnh ghi không tự gửi lại, để biết lần gửi đã rời máy chưa. */
fun gradesApi(network: Network): GradesApi {
    val noResend = network.noResendRetrofit.create(GradesApi::class.java)
    return object : GradesApi by network.retrofit.create(GradesApi::class.java) {
        override suspend fun create(classId: String, key: String, body: JsonObject) = noResend.create(classId, key, body)
        override suspend fun update(id: String, key: String, body: JsonObject) = noResend.update(id, key, body)
        override suspend fun delete(id: String, key: String, force: Boolean?) = noResend.delete(id, key, force)
    }
}

@Serializable
data class GradeItemListDto(val items: List<GradeItemDto>)

@Serializable
data class GradeItemDto(
    val id: String,
    val name: String,
    /** `homework` | `test` | `mock_exam`; loại lạ vẫn hiện, chỉ thiếu tên loại. */
    val kind: String,
    /** `YYYY-MM-DD`. */
    val date: String,
    val scale: Double,
    val weight: Double,
    /** Số em có điểm, gồm [gradedLeftCount] em đã rời lớp; em chỉ có nhận xét không tính. */
    val gradedCount: Int = 0,
    val gradedLeftCount: Int = 0,
    val commentCount: Int = 0,
    /** Đã có điểm: không đổi được [scale]. */
    val scaleLocked: Boolean = false,
)
