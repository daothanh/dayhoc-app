package vn.dayhoc.app.parent

import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.billing.PayoutDto

/** ParentApi giả: trả lời theo hàm gán, ghi lại lời gọi và khóa idempotency. */
class FakeParentApi : ParentApi {
    var status: () -> ConsentStatusDto = { ConsentStatusDto("2026-12-01") }
    var accept: (ConsentRequest) -> ConsentDto = { ConsentDto("c1", it.termsVersion) }
    var students: () -> FamilyStudentListDto = { FamilyStudentListDto(emptyList()) }
    var attendance: (String) -> FamilyWeekDto = { week(it) }
    /** (studentId, week) → tuần, thay [attendance] khi gán; `week` = `null` là tuần hiện tại. */
    var attendanceWeek: ((String, String?) -> FamilyWeekDto)? = null
    var absenceList: (String) -> List<AbsenceDto> = { emptyList() }

    /** Gán thì `absences()` chờ tới khi hoàn tất (giả lập mạng chậm). */
    var absenceGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var report: (AbsenceRequestBody) -> AbsenceDto = { absence(it.sessionId, reason = it.reason) }
    var cancel: (String) -> Unit = {}
    var redeem: (InviteInput) -> InviteAcceptedDto = { InviteAcceptedDto("m1", "new", "Nguyễn Minh") }
    val inviteKeys = mutableListOf<String>()
    val calls = mutableListOf<String>()
    val consentKeys = mutableListOf<String>()
    val reportKeys = mutableListOf<String>()
    val reportBodies = mutableListOf<AbsenceRequestBody>()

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
        calls += if (week == null) "attendance:$studentId" else "attendance:$studentId:$week"
        return attendanceWeek?.invoke(studentId, week) ?: attendance.invoke(studentId)
    }

    var grades: suspend (String) -> FamilyGradesDto = { FamilyGradesDto(emptyList()) }

    override suspend fun grades(studentId: String): FamilyGradesDto {
        calls += "grades:$studentId"
        return grades.invoke(studentId)
    }

    override suspend fun absences(studentId: String): AbsenceListDto {
        calls += "absences:$studentId"
        absenceGate?.await()
        return AbsenceListDto(absenceList(studentId))
    }

    override suspend fun reportAbsence(key: String, body: AbsenceRequestBody): AbsenceDto {
        calls += "report"
        reportKeys += key
        reportBodies += body
        return report(body)
    }

    override suspend fun cancelAbsence(id: String) {
        calls += "cancel:$id"
        cancel(id)
    }

    override suspend fun redeemCode(key: String, body: RedeemCodeRequest): InviteAcceptedDto {
        calls += "redeem:${body.code}"
        inviteKeys += key
        return redeem(InviteInput.Code(body.code))
    }

    var preview: suspend (String) -> InvitePreviewDto = { InvitePreviewDto("Cô Minh Hạnh", "Nam", "2026-12-30T10:30:00.000Z") }

    override suspend fun previewInvite(body: InviteTokenRequest): InvitePreviewDto {
        calls += "preview:${body.token}"
        return preview(body.token)
    }

    override suspend fun acceptInvite(key: String, body: InviteTokenRequest): InviteAcceptedDto {
        calls += "acceptInvite:${body.token}"
        inviteKeys += key
        return redeem(InviteInput.Token(body.token))
    }

    /** (studentId, cursor) → trang hóa đơn. */
    var invoicePage: (String?, String?) -> FamilyInvoiceListDto = { _, _ -> FamilyInvoiceListDto(emptyList(), null) }
    var invoiceFor: (String) -> FamilyInvoiceDto = { invoiceDetail(it) }

    override suspend fun invoices(studentId: String?, cursor: String?): FamilyInvoiceListDto {
        calls += "invoices:$studentId:$cursor"
        return invoicePage(studentId, cursor)
    }

    override suspend fun invoice(id: String): FamilyInvoiceDto {
        calls += "invoice:$id"
        return invoiceFor(id)
    }

    var claim: (PaymentClaimBody) -> PaymentClaimDto = { PaymentClaimDto("pc1", "i1", "pending", it.amount ?: 0) }
    val claimKeys = mutableListOf<String>()
    val claimBodies = mutableListOf<PaymentClaimBody>()

    override suspend fun paymentClaim(invoiceId: String, key: String, body: PaymentClaimBody): PaymentClaimDto {
        calls += "claim:$invoiceId"
        claimKeys += key
        claimBodies += body
        return claim(body)
    }

    /** Lời gọi bỏ phần báo vắng (để các test cũ của tab Con không phụ thuộc vào nó). */
    val familyCalls get() = calls.filterNot { it.startsWith("absences:") }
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

fun absence(sessionId: String, id: String = "ab-$sessionId", reason: String = "sick", startsAt: String = "2026-12-18T11:00:00Z") =
    AbsenceDto(id, sessionId, "a", "k1", "Toán 9A", startsAt, reason, null, "2026-12-16T01:02:00Z")

/** ConnectivityMonitor giả, đổi được trạng thái. */
class FakeOnline(online: Boolean = true) : vn.dayhoc.app.core.network.ConnectivityMonitor {
    override val online = kotlinx.coroutines.flow.MutableStateFlow(online)
}

fun invoiceSummary(id: String, status: String = "issued", studentId: String = "a", dueDate: String = "2026-12-10") = FamilyInvoiceSummaryDto(
    id, "TH-25K7Q9", status, studentId, "Nguyễn Nam", "Cô Lan", "2026-11-01", 2_500_000, 0, 0, if (status == "void") 0 else 2_500_000, dueDate,
)

const val SAMPLE_QR = "00020101021238570010A000000727012700069704360113000000000000102080QRIBFTTA53037045407250000054025802VN62130809TH 25K7Q963047A1B"

fun invoiceDetail(
    id: String,
    status: String = "issued",
    qrPayload: String? = if (status == "void") null else SAMPLE_QR,
    payments: List<FamilyPaymentDto> = emptyList(),
    paid: Long = 0,
) = FamilyInvoiceDto(
    id = id, code = "TH-25K7Q9", status = status, studentId = "a", studentName = "Nguyễn Nam", teacherName = "Cô Lan",
    periodMonth = "2026-11-01", totalAmount = 2_500_000, paidAmount = paid, carriedAmount = 0,
    remainingAmount = if (status == "void" || status == "paid") 0 else 2_500_000 - paid, dueDate = "2026-12-05",
    lines = listOf(FamilyInvoiceLineDto("session", "Toán 9A", "12 buổi × 200.000 đ", 2_400_000), FamilyInvoiceLineDto("discount", null, "Giảm trừ anh chị em", -100_000)),
    payments = payments, transferNote = "TH 25K7Q9", qrPayload = qrPayload,
    payout = if (status == "void") null else PayoutDto("970436", "Vietcombank", "0000000000001", "NGUYEN VAN A"),
    voidedAt = if (status == "void") "2026-12-02T03:00:00Z" else null,
)
