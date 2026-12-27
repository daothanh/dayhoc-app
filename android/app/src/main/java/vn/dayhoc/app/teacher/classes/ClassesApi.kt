package vn.dayhoc.app.teacher.classes

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import vn.dayhoc.app.teacher.onboarding.RulesRequest

// DTO viết tay theo teachhub-backend/contracts/openapi.json (tag classes, schedule). Chỉ khai trường màn T06L, T06c dùng.
// Body tạo/sửa là JsonObject: PATCH phải gửi được `null` để xóa trường (Json của app bỏ giá trị mặc định).

interface ClassesApi {
    /** [status] = `active` | `archived`. */
    @GET("classes")
    suspend fun list(@Query("status") status: String, @Query("pageSize") pageSize: Int = PAGE_SIZE): ClassPageDto

    @GET("classes/{id}")
    suspend fun get(@Path("id") id: String): ClassDetailDto

    /** Body có `id` do app sinh: gửi lại sau khi mất mạng không tạo lớp thứ hai. */
    @POST("classes")
    suspend fun create(@Header("Idempotency-Key") key: String, @Body body: JsonObject): ClassDetailDto

    /** Body có `dryRun: true` thì server chạy thử rồi rollback (J06); [key] `null` = không gửi header (chỉ khi chạy thử). */
    @PATCH("classes/{id}")
    suspend fun update(@Path("id") id: String, @Header("Idempotency-Key") key: String?, @Body body: JsonObject): ClassDetailDto

    /** [RulesRequest.dryRun] = xem trước tác động (J04), không ghi gì; [key] `null` = không gửi header (chỉ khi chạy thử). */
    @PUT("classes/{id}/schedule-rules")
    suspend fun putRules(@Path("id") id: String, @Header("Idempotency-Key") key: String?, @Body body: RulesRequest): ScheduleRulesResultDto

    /** Gửi lại an toàn; 422 khi lớp không còn cảnh báo này. */
    @POST("classes/{id}/warning-acknowledgements")
    suspend fun acknowledgeWarning(@Path("id") id: String, @Header("Idempotency-Key") key: String, @Body body: AcknowledgeRequest)

    @POST("classes/{id}/archive")
    suspend fun archive(@Path("id") id: String, @Header("Idempotency-Key") key: String)

    /** Học viên đang ghi danh (active, paused) kèm trạng thái mời phụ huynh. Không phân trang. */
    @GET("classes/{id}/roster")
    suspend fun roster(@Path("id") id: String): RosterDto

    /** [T07] Hồ sơ học sinh tổng hợp (US-1.4, US-1.7): thông tin + phụ huynh, ghi danh và học phí riêng, lịch sử trạng thái, công nợ. */
    @GET("students/{id}")
    suspend fun studentProfile(@Path("id") studentId: String): StudentProfileDto

    /**
     * [T07f] Sửa hồ sơ. Có `guardians` thì server thay CẢ danh sách: người có `id` được sửa, không có `id` là thêm mới, thiếu trong
     * danh sách là bị gỡ; thiếu `phone`, `email` là xóa. Đổi SĐT, email thì lời mời đang chờ bị thu hồi.
     */
    @PATCH("students/{id}")
    suspend fun updateStudent(@Path("id") studentId: String, @Header("Idempotency-Key") key: String, @Body body: JsonObject)

    /** Bật/tắt nhắc nợ của một ghi danh đang mở; theo học sinh thì gọi cho từng ghi danh. Gọi lặp cùng giá trị vô hại, không có khóa. */
    @PUT("enrollments/{id}/dunning")
    suspend fun setDunning(@Path("id") enrollmentId: String, @Body body: DunningRequest)

    /**
     * [T07e] Thay CẢ mức riêng của một ghi danh: trường thiếu là như lớp. Body có `dryRun: true` thì chỉ xem trước; [key] `null` = không
     * gửi header (chỉ khi xem trước).
     */
    @PUT("enrollments/{id}/fee-override")
    suspend fun putFeeOverride(@Path("id") enrollmentId: String, @Header("Idempotency-Key") key: String?, @Body body: JsonObject): FeeOverrideResultDto

    /** Tạm nghỉ, nghỉ hẳn, học lại, rời lớp. `dryRun` thì không ghi, không gửi [key]; bỏ trống ngày thì server chọn ngày mặc định. */
    @POST("students/{id}/changes")
    suspend fun changeStudent(@Path("id") studentId: String, @Header("Idempotency-Key") key: String?, @Body body: StudentChangeRequest): StudentChangeResultDto

    /** Hủy lịch chưa tới ngày; đã hủy rồi gọi lại vẫn thành công. */
    @POST("student-changes/{id}/cancel")
    suspend fun cancelStudentChange(@Path("id") changeId: String, @Header("Idempotency-Key") key: String): StudentChangeDto

    /** Mời phụ huynh lần đầu (hoặc sau khi thu hồi). Phản hồi duy nhất có `url` và `shortCode`. 409 `CONFLICT_STALE`: đã kích hoạt, hoặc [familyAccessEnded]. */
    @POST("students/{id}/invites")
    suspend fun createInvite(@Path("id") studentId: String, @Header("Idempotency-Key") key: String, @Body body: CreateInviteRequest): InviteCreatedDto

    /** Gửi lại lời mời hết hạn: cấp link và mã mới. */
    @POST("invites/{id}/resend")
    suspend fun resendInvite(@Path("id") inviteId: String, @Header("Idempotency-Key") key: String): InviteCreatedDto

    /**
     * [T07c] Nhập học sinh từ file (US-1.5): app đọc file, gửi các dòng. `commit = false` chỉ kiểm tra và trả bản xem
     * trước (không ghi gì); `commit = true` tạo + ghi danh trong một giao dịch (còn dòng lỗi → 422, vượt gói → 402).
     */
    @POST("classes/{id}/student-imports")
    suspend fun importStudents(
        @Path("id") classId: String,
        @Header("Idempotency-Key") key: String,
        @Body body: StudentImportRequest,
    ): StudentImportResultDto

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
    /** Lớp chỉ đọc vì vượt gói (như [ClassDetailDto.readOnly]). */
    val readOnly: Boolean = false,
)

/** `weekday` theo ISO 8601: 1 = Thứ Hai … 7 = Chủ Nhật; `startTime` là `HH:mm`. */
@Serializable
data class ClassRuleDto(val weekday: Int, val startTime: String, val durationMin: Int)

@Serializable
data class FeeRulesDto(
    val chargeExcused: Boolean = true,
    val chargeUnexcused: Boolean = true,
    val deductCancelled: Boolean = false,
    val installments: Int = 1,
)

/** `GET /classes/{id}`: đủ trường để điền form sửa lớp. */
@Serializable
data class ClassDetailDto(
    val id: String,
    val name: String,
    val subject: String,
    val grade: Int,
    val mode: String,
    val location: String? = null,
    val capacity: Int? = null,
    val startDate: String,
    val endDate: String? = null,
    /** `per_session` | `monthly` | `course`; `null` = lớp chưa có học phí. */
    val feeType: String? = null,
    val feeAmount: Long? = null,
    val feeRules: FeeRulesDto? = null,
    val scheduleRules: List<ClassRuleDto> = emptyList(),
    val notificationSettings: NotificationSettingsDto = NotificationSettingsDto(),
    /** Nhắc giáo viên và học sinh trước buổi (US-2.5): 15/30/60/120 phút; `null` = tắt. Thiếu khóa (server cũ) = 60. */
    val reminderMinutes: Int? = DEFAULT_REMINDER_MINUTES,
    /** Bản tin tuần cho phụ huynh lúc 19:00 Chủ nhật (US-6.4). */
    val weeklyDigest: Boolean = true,
    /** Ngày buổi sớm nhất đã điểm danh; khác `null` thì khóa ngày bắt đầu (J02). */
    val firstAttendedOn: String? = null,
    /** Lớp chỉ đọc vì vượt giới hạn gói sau khi hết Pro (D35, I22); [readOnlyReason] `plan_limit` | `null`. */
    val readOnly: Boolean = false,
    val readOnlyReason: String? = null,
    /** `active` | `archived`. */
    val status: String = "active",
    val warnings: List<ClassWarningDto> = emptyList(),
    /** Chỉ có trong phản hồi `PATCH` (`ClassUpdated`) khi body có trường học phí; `null` ở mọi chỗ khác. */
    val feeChange: FeeChangeDto? = null,
)

/** Học phí trước/sau một lần sửa (J06). */
@Serializable
data class FeeSnapshotDto(val feeType: String? = null, val feeAmount: Long? = null, val feeRules: FeeRulesDto? = null)

/** [appliesFromPeriod] `YYYY-MM`: kỳ đầu chưa tạo bản nháp; [overrideCount] ghi danh đang có giá riêng (đếm trước lần sửa). */
@Serializable
data class FeeChangeDto(
    val before: FeeSnapshotDto,
    val after: FeeSnapshotDto,
    val appliesFromPeriod: String,
    val overrideCount: Int = 0,
)

/** Tác động của lần thay lịch (J04). [firstAffectedOn] `null` = không buổi nào đổi. */
@Serializable
data class ScheduleImpactDto(
    val sessionsChanged: Int = 0,
    val sessionsRemoved: Int = 0,
    val sessionsAdded: Int = 0,
    val sessionsKept: Int = 0,
    val firstAffectedOn: String? = null,
    val parentsToNotify: Int = 0,
) {
    val changesAnything get() = sessionsChanged + sessionsRemoved + sessionsAdded > 0
}

/** Phản hồi `PUT schedule-rules`; server cũ không có [impact]. */
@Serializable
data class ScheduleRulesResultDto(val impact: ScheduleImpactDto? = null)

const val DEFAULT_REMINDER_MINUTES = 60

/** Các mốc của sheet [T06h], theo thứ tự hiển thị; `null` = Tắt. */
val REMINDER_OPTIONS = listOf(null, 15, 30, 60, 120)

/** Bật/tắt 6 loại thông báo cho phụ huynh của lớp (US-6.2). Thiếu khóa coi như bật. */
@Serializable
data class NotificationSettingsDto(
    val absence: Boolean = true,
    val schedule: Boolean = true,
    val homework: Boolean = true,
    val grade: Boolean = true,
    val invoice: Boolean = true,
    val dunning: Boolean = true,
)

/** `not_invited` | `invited` | `activated` | `expired` (US-1.6 AC4). */
@Serializable
data class LatestInviteDto(val id: String, val expiresAt: String)

@Serializable
data class RosterGuardianDto(
    val id: String,
    val fullName: String,
    val inviteStatus: String,
    val latestInvite: LatestInviteDto? = null,
    /** `father` | `mother` | `guardian`. */
    val relation: String = "guardian",
)

@Serializable
data class RosterItemDto(
    val studentId: String,
    val fullName: String,
    /** `active` | `paused`. */
    val studentStatus: String,
    /** Gộp theo phụ huynh: activated > invited > expired > not_invited. */
    val inviteStatus: String,
    val guardians: List<RosterGuardianDto> = emptyList(),
    /** Khác null = học sinh có giá riêng (US-1.3 AC2). Chỉ cần biết có hay không. */
    val feeOverride: JsonObject? = null,
)

@Serializable
data class RosterDto(val items: List<RosterItemDto>)

@Serializable
data class DunningRequest(val enabled: Boolean)

@Serializable
data class CreateInviteRequest(val guardianId: String)

@Serializable
data class InviteCreatedDto(val url: String, val shortCode: String)

@Serializable
data class StudentImportRequest(val commit: Boolean, val rows: List<ImportRow>)

@Serializable
data class StudentImportResultDto(
    val committed: Boolean,
    val total: Int,
    val valid: Int,
    val invalid: Int,
    val rows: List<ImportRowResult>,
    val plan: ImportPlanDto,
    val created: Int = 0,
    val enrolled: Int = 0,
)

/** [status]: `new` · `existing` (dùng lại hồ sơ có sẵn) · `already_enrolled` (bỏ qua) · `invalid`. */
@Serializable
data class ImportRowResult(
    val row: Int,
    val status: String,
    val errors: List<ImportRowError> = emptyList(),
    val studentId: String? = null,
    /** Em đã nghỉ học lại bằng hồ sơ cũ; `null` = không phải, hoặc server cũ. */
    val returning: ImportReturningDto? = null,
)

/** [leftOn]: ngày nghỉ gần nhất. */
@Serializable
data class ImportReturningDto(val leftOn: String? = null, val effectiveOn: String? = null)

@Serializable
data class ImportRowError(val field: String, val code: String, val message: String)

@Serializable
data class ImportPlanDto(val limit: Int? = null, val current: Int, val adding: Int, val exceeds: Boolean)

/** [T07] Hồ sơ học sinh tổng hợp (US-1.4, US-1.7). */
@Serializable
data class StudentProfileDto(
    val id: String,
    val fullName: String,
    val dob: String? = null,
    val school: String? = null,
    val schoolClass: String? = null,
    val note: String? = null,
    /** `active` | `paused` | `left`. */
    val status: String,
    val statusEffectiveOn: String? = null,
    val leftReason: String? = null,
    /** Hồ sơ chỉ đọc (khóa sửa). */
    val isReadonly: Boolean = false,
    val guardians: List<GuardianDto> = emptyList(),
    /** Ghi danh hiện tại và đã qua; mới nhất trước. */
    val enrollments: List<StudentProfileEnrollmentDto> = emptyList(),
    /** Lịch sử đổi trạng thái; mới nhất trước. */
    val statusHistory: List<StudentStatusChangeDto> = emptyList(),
    val receivables: StudentReceivableHistoryDto,
    /** Lịch đổi trạng thái chưa tới ngày. */
    val pendingChange: StudentChangeDto? = null,
    /** Mọi lần đổi, gồm lịch chờ và đã hủy; mới nhất trước. `null` = server cũ, chưa đổi được trạng thái. */
    val changes: List<StudentChangeDto>? = null,
    /** Lớp đã rời; trống ở server cũ. */
    val pastEnrollments: List<PastEnrollmentDto> = emptyList(),
)

/** [kind] theo [ChangeKind]; [effectiveOn] của nghỉ, rời là ngày đầu tiên KHÔNG học. */
@Serializable
data class StudentChangeDto(
    val id: String,
    val kind: String,
    val effectiveOn: String,
    val reason: String? = null,
    val changedByName: String? = null,
    val createdAt: String = "",
    val cancelledAt: String? = null,
    val cancelledByName: String? = null,
    val fromClassName: String? = null,
    val toClassName: String? = null,
)

/** Lớp đã rời; vào lại thì dùng [feeOverride] cũ. */
@Serializable
data class PastEnrollmentDto(
    val enrollmentId: String,
    val classId: String,
    val className: String,
    val classStatus: String = "active",
    val leftOn: String? = null,
    val feeOverride: FeeOverrideDto? = null,
)

@Serializable
data class StudentChangeRequest(
    val kind: String,
    val effectiveOn: String? = null,
    val reason: String? = null,
    /** Lớp muốn rời, khi rời lớp hoặc chuyển lớp. */
    val enrollmentId: String? = null,
    /** Lớp học lại, khi đã nghỉ hẳn. */
    val classId: String? = null,
    /** Lớp chuyển tới. */
    val toClassId: String? = null,
    /** Chỉ khi chuyển lớp; `null` = không có gì để hỏi. */
    val keepDiscounts: Boolean? = null,
    val dryRun: Boolean = false,
)

@Serializable
data class StudentChangeResultDto(val change: StudentChangeDto? = null, val impact: StudentChangeImpactDto)

/** [earliestOn] `null` = không gì chặn, sau [latestOn] = chưa chọn được ngày nào; [latestOn] = ngày mai theo giờ của giáo viên. */
@Serializable
data class StudentChangeImpactDto(
    val effectiveOn: String,
    val earliestOn: String? = null,
    val latestOn: String,
    val outstandingAmount: Long = 0,
    val creditAmount: Long = 0,
    val months: List<ImpactMonthDto> = emptyList(),
    val leavingClasses: List<LeavingClassDto> = emptyList(),
)

/** Số của tháng `YYYY-MM` chưa chốt; [state] `draft` (đã có hóa đơn nháp) | `projected`. */
@Serializable
data class ImpactMonthDto(val month: String, val amount: Long, val state: String = "projected")

@Serializable
data class LeavingClassDto(val classId: String, val className: String)

/** `relation`: `father` | `mother` | `guardian`; `inviteStatus`: `not_invited` | `invited` | `activated` | `expired`. */
@Serializable
data class GuardianDto(
    val id: String,
    val fullName: String,
    val relation: String,
    val phone: String? = null,
    val email: String? = null,
    val inviteStatus: String,
    val latestInvite: LatestInviteDto? = null,
)

/** Ghi danh kèm học phí của lớp và mức riêng; `mode`: `offline` | `online`; `classStatus`: `active` | `archived`. */
@Serializable
data class StudentProfileEnrollmentDto(
    val enrollmentId: String,
    val classId: String,
    val className: String,
    val subject: String,
    val mode: String,
    val classStatus: String,
    val joinedOn: String,
    /** Ngày rời lớp; `null` = đang học. */
    val leftOn: String? = null,
    val dunningEnabled: Boolean = false,
    /** `per_session` | `monthly` | `course`; `null` = lớp chưa đặt học phí. */
    val feeType: String? = null,
    val classFeeAmount: Long? = null,
    val feeOverrideAmount: Long? = null,
    /** `null` = lớp chưa có học phí, hoặc server cũ chưa trả (khi đó [feeOverride] cũng thiếu). */
    val classFeeRules: FeeRulesDto? = null,
    /** Mức riêng đầy đủ; `null` = như lớp. */
    val feeOverride: FeeOverrideDto? = null,
)

/** Mức riêng của một ghi danh; trường `null` = theo lớp. */
@Serializable
data class FeeOverrideDto(
    val feeAmount: Long? = null,
    val chargeExcused: Boolean? = null,
    val chargeUnexcused: Boolean? = null,
    val deductCancelled: Boolean? = null,
    val installments: Int? = null,
    val discounts: List<FeeDiscountDto> = emptyList(),
)

/** [kind] `percent` có [percent]; `amount` có [amount] (đồng, mỗi tháng hoặc mỗi đợt). */
@Serializable
data class FeeDiscountDto(val kind: String, val description: String, val percent: Int? = null, val amount: Long? = null)

/**
 * [refreshedPeriods]: các kỳ `YYYY-MM` có nháp vừa tính lại; [appliesFromMonth]: tháng sớm nhất chưa chốt mà mức mới áp vào, trống =
 * server cũ.
 */
@Serializable
data class FeeOverrideResultDto(val refreshedPeriods: List<String> = emptyList(), val appliesFromMonth: String = "")

@Serializable
data class StudentStatusChangeDto(val fromStatus: String, val toStatus: String, val changedAt: String)

/** Lịch sử hóa đơn, thanh toán và nhắc nợ của học viên (US-8.3 AC3). */
@Serializable
data class StudentReceivableHistoryDto(
    val studentId: String,
    val studentName: String,
    val outstandingAmount: Long,
    val invoiceOutstandingAmount: Long,
    /** Số dư sổ: dương = nợ cũ chưa vào hóa đơn, âm = trả thừa. */
    val ledgerBalanceAmount: Long,
    /** Hạn gốc của khoản nợ cũ nhất. `null` dù còn nợ = chưa rõ hạn (đọc xen giữa lúc ghi thu, server cũ), không phải chưa quá hạn. */
    val oldestDueDate: String? = null,
    val overdueDays: Int = 0,
    /** Công tắc nhắc nợ của tenant; `null` = server cũ không trả. */
    val tenantDunningEnabled: Boolean? = null,
    val dunningEnabled: Boolean = false,
    val enrollments: List<ReceivableEnrollmentDto> = emptyList(),
    val invoices: List<ReceivableInvoiceDto> = emptyList(),
    val payments: List<ReceivablePaymentDto> = emptyList(),
    val reminders: List<ReceivableReminderDto> = emptyList(),
)

@Serializable
data class ReceivableEnrollmentDto(val enrollmentId: String, val classId: String, val className: String, val dunningEnabled: Boolean = false)

/** `status`: `draft` | `issued` | `pending_confirmation` | `partially_paid` | `paid` | `void`. */
@Serializable
data class ReceivableInvoiceDto(
    val id: String,
    val code: String? = null,
    val periodMonth: String,
    val status: String,
    val totalAmount: Long,
    val paidAmount: Long,
    val remainingAmount: Long,
    val dueDate: String,
    /** Phần nợ đã chuyển sang hóa đơn kỳ sau. */
    val carriedAmount: Long = 0,
    /** Lúc phát hành (ISO); `null` = server cũ không trả. */
    val issuedAt: String? = null,
)

/** `method`: `bank_transfer` | `cash`. */
@Serializable
data class ReceivablePaymentDto(
    val id: String,
    val invoiceId: String,
    val amount: Long,
    val method: String,
    val paidOn: String,
    val note: String? = null,
    val recordedAt: String,
    val recordedBy: PaymentActorDto? = null,
    val voidedAt: String? = null,
    val voidedBy: PaymentActorDto? = null,
    val voidReason: String? = null,
    val invoiceCode: String? = null,
)

/** `status`: `pending` | `sent` | `cancelled`; [kind] `auto` | `manual`, thiếu hoặc lạ coi như `auto`; [offsetDays] so với hạn, âm = trước hạn. */
@Serializable
data class ReceivableReminderDto(
    val invoiceId: String,
    val invoiceCode: String? = null,
    val offsetDays: Int,
    val scheduledFor: String,
    val status: String,
    val sentAt: String? = null,
    val kind: String = "auto",
)

/** Người ghi/hủy thanh toán; `null` khi chưa có. */
@Serializable
data class PaymentActorDto(val id: String, val name: String)
