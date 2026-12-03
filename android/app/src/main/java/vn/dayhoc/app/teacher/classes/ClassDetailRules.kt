package vn.dayhoc.app.teacher.classes

import java.text.Normalizer
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import vn.dayhoc.app.teacher.onboarding.FeeTypes

/** Trạng thái mời phụ huynh của một học sinh (gộp theo các phụ huynh, US-1.6 AC4). */
enum class InviteState { NotInvited, Invited, Activated, Expired }

fun inviteState(wire: String) = when (wire) {
    "activated" -> InviteState.Activated
    "invited" -> InviteState.Invited
    "expired" -> InviteState.Expired
    else -> InviteState.NotInvited
}

/** Việc nút "Mời"/"Gửi lại" phải làm với học sinh này. */
sealed interface InviteAction {
    data class Create(val guardianId: String) : InviteAction
    data class Resend(val inviteId: String) : InviteAction

    /** Học sinh chưa có phụ huynh: chưa mời được. */
    data object NoGuardian : InviteAction
}

/** Một dòng học sinh của [T06] (Figma D07, I16). */
data class StudentRow(
    val id: String,
    val name: String,
    val state: InviteState,
    val paused: Boolean,
    val customFee: Boolean,
    /** Đã mời: số ngày từ lúc tạo lời mời (= hạn − 7 ngày); 0 = trong 24 giờ qua. */
    val invitedDaysAgo: Long?,
    val action: InviteAction?,
)

/** Lời mời sống 7 ngày (server): ngày tạo = hạn − 7 ngày, roster không trả ngày tạo. */
private const val INVITE_DAYS = 7L

fun toStudentRow(d: RosterItemDto, now: Instant): StudentRow {
    val state = inviteState(d.inviteStatus)
    val daysAgo = d.guardians.filter { it.inviteStatus == "invited" }
        .mapNotNull { g -> g.latestInvite?.let { runCatching { OffsetDateTime.parse(it.expiresAt).toInstant() }.getOrNull() } }
        .maxOrNull()
        ?.let { exp -> Duration.between(exp.minus(Duration.ofDays(INVITE_DAYS)), now).toDays().coerceIn(0, INVITE_DAYS) }
    // Nút chỉ hiện khi chưa ai kích hoạt và không còn lời mời hiệu lực: ưu tiên gửi lại link hết hạn, rồi mời người chưa mời.
    val action = when (state) {
        InviteState.Expired, InviteState.NotInvited ->
            d.guardians.firstOrNull { it.inviteStatus == "expired" && it.latestInvite != null }
                ?.let { InviteAction.Resend(it.latestInvite!!.id) }
                ?: d.guardians.firstOrNull { it.inviteStatus == "not_invited" }?.let { InviteAction.Create(it.id) }
                ?: InviteAction.NoGuardian
        else -> null
    }
    return StudentRow(d.studentId, d.fullName, state, d.studentStatus == "paused", d.feeOverride != null, daysAgo, action)
}

/** [T07] Việc nút "Mời"/"Gửi lại" phải làm với một phụ huynh; `null` = đã kích hoạt, không còn nút. */
fun inviteActionFor(g: GuardianDto): InviteAction? = when (g.inviteStatus) {
    "not_invited" -> InviteAction.Create(g.id)
    // Đã mời hoặc hết hạn: gửi lại bằng lời mời gần nhất (server cấp link, mã mới).
    "invited", "expired" -> g.latestInvite?.let { InviteAction.Resend(it.id) }
    else -> null
}

/** Bỏ dấu, chữ thường: "Nguyễn" khớp "nguyen". */
fun fold(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('đ', 'd').replace('Đ', 'D').lowercase()

/** Lọc theo ô tìm và chip "PH chưa kích hoạt". */
fun filterRows(rows: List<StudentRow>, query: String, notActivatedOnly: Boolean): List<StudentRow> {
    val q = fold(query.trim())
    return rows.filter { (!notActivatedOnly || it.state != InviteState.Activated) && (q.isEmpty() || q in fold(it.name)) }
}

/** Học phí trên thẻ tóm tắt; lớp chưa có học phí thì `null`. */
data class FeeSummary(val type: String, val amount: Long, val excused: Boolean, val unexcused: Boolean, val installments: Int)

fun feeSummary(d: ClassDetailDto): FeeSummary? {
    val type = d.feeType ?: return null
    val amount = d.feeAmount ?: return null
    val r = d.feeRules ?: FeeRulesDto()
    return FeeSummary(type, amount, r.chargeExcused, r.chargeUnexcused, if (type == FeeTypes.COURSE) r.installments else 1)
}

/** Sáu loại thông báo cho phụ huynh của tab Cài đặt (US-6.2), theo thứ tự hiển thị; [key] là khóa của API. */
enum class ParentNotice(val key: String) {
    Absence("absence"),
    Schedule("schedule"),
    Homework("homework"),
    Grade("grade"),
    Invoice("invoice"),
    Dunning("dunning"),
}

fun NotificationSettingsDto.isOn(n: ParentNotice) = when (n) {
    ParentNotice.Absence -> absence
    ParentNotice.Schedule -> schedule
    ParentNotice.Homework -> homework
    ParentNotice.Grade -> grade
    ParentNotice.Invoice -> invoice
    ParentNotice.Dunning -> dunning
}

fun NotificationSettingsDto.with(n: ParentNotice, on: Boolean) = when (n) {
    ParentNotice.Absence -> copy(absence = on)
    ParentNotice.Schedule -> copy(schedule = on)
    ParentNotice.Homework -> copy(homework = on)
    ParentNotice.Grade -> copy(grade = on)
    ParentNotice.Invoice -> copy(invoice = on)
    ParentNotice.Dunning -> copy(dunning = on)
}

/** PATCH chỉ gửi khóa đổi, server gộp với giá trị đã lưu. */
fun noticeBody(n: ParentNotice, on: Boolean) = buildJsonObject { putJsonObject("notificationSettings") { put(n.key, on) } }

fun reminderBody(minutes: Int?) = buildJsonObject { put("reminderMinutes", minutes) }

fun weeklyDigestBody(on: Boolean) = buildJsonObject { put("weeklyDigest", on) }

/** `feeRules` của PATCH thay toàn bộ quy tắc: gửi đủ bốn trường để không trường nào rơi về mặc định. */
fun feeRulesBody(r: FeeRulesDto) = buildJsonObject {
    putJsonObject("feeRules") {
        put("chargeExcused", r.chargeExcused)
        put("chargeUnexcused", r.chargeUnexcused)
        put("deductCancelled", r.deductCancelled)
        put("installments", r.installments)
    }
}
