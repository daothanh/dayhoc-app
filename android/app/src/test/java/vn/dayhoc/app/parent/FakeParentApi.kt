package vn.dayhoc.app.parent

import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import vn.dayhoc.app.core.network.ApiError

/** ParentApi giả: trả lời theo hàm gán, ghi lại lời gọi và khóa idempotency. */
class FakeParentApi : ParentApi {
    var status: () -> ConsentStatusDto = { ConsentStatusDto("2026-12-01") }
    var accept: (ConsentRequest) -> ConsentDto = { ConsentDto("c1", it.termsVersion) }
    var students: () -> FamilyStudentListDto = { FamilyStudentListDto(emptyList()) }
    var attendance: (String) -> FamilyWeekDto = { week(it) }
    val calls = mutableListOf<String>()
    val consentKeys = mutableListOf<String>()

    override suspend fun consentStatus(role: String): ConsentStatusDto {
        calls += "status"
        return status()
    }

    override suspend fun acceptConsent(key: String, body: ConsentRequest): ConsentDto {
        calls += "accept"
        consentKeys += key
        return accept(body)
    }

    override suspend fun students(): FamilyStudentListDto {
        calls += "students"
        return students.invoke()
    }

    override suspend fun attendance(studentId: String, week: String?): FamilyWeekDto {
        calls += "attendance:$studentId"
        return attendance.invoke(studentId)
    }
}

fun child(id: String, name: String = "Con $id") = FamilyStudentDto(id, name, listOf(FamilyClassDto("k$id", "Toán 9A", "Cô Lan")))

fun week(studentId: String, sessions: List<FamilySessionDto> = emptyList(), summary: FamilySummaryDto = FamilySummaryDto()) =
    FamilyWeekDto(studentId, "2026-12-14", "2026-12-20", summary, sessions)

val VN: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")

/** Buổi [hour]:00–[hour+1]:30 ngày [day]/12 giờ VN, gửi dạng UTC `…Z` như backend thật (`toISOString()`). */
fun session(day: Int, status: String = "taught", attendance: String? = null, hour: Int = 18) = FamilySessionDto(
    sessionId = "s$day$hour",
    classId = "k1",
    className = "Toán 9A",
    startsAt = LocalDateTime.of(2026, 12, day, hour, 0).atZone(VN).toInstant().toString(),
    endsAt = LocalDateTime.of(2026, 12, day, hour + 1, 30).atZone(VN).toInstant().toString(),
    sessionStatus = status,
    attendanceStatus = attendance,
)

fun consentRequired(version: String? = "2026-12-01") = ApiError.Http(
    ParentApi.CONSENT_REQUIRED,
    403,
    JsonObject(version?.let { mapOf("termsVersion" to JsonPrimitive(it)) } ?: emptyMap()),
)
