package vn.dayhoc.app.teacher.classes

import androidx.annotation.StringRes
import java.text.Normalizer
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import vn.dayhoc.app.R
import vn.dayhoc.app.teacher.onboarding.FeeTypes
import vn.dayhoc.app.core.format.formatVnd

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
    /** Số phụ huynh chưa kích hoạt của em. */
    val pendingGuardians: Int,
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
    return StudentRow(d.studentId, d.fullName, state, d.studentStatus == "paused", d.feeOverride != null, daysAgo, action, d.guardians.count { it.inviteStatus != "activated" })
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

fun feeSummary(d: ClassDetailDto) = feeSummary(d.feeType, d.feeAmount, d.feeRules)

fun feeSummary(type: String?, amount: Long?, rules: FeeRulesDto?): FeeSummary? {
    type ?: return null
    amount ?: return null
    val r = rules ?: FeeRulesDto()
    return FeeSummary(type, amount, r.chargeExcused, r.chargeUnexcused, if (type == FeeTypes.COURSE) r.installments else 1)
}

/** Lấy chuỗi theo id tài nguyên: màn truyền `Resources.getString`, test truyền bản giả. */
typealias Str = (id: Int, args: List<Any>) -> String

/** "Toán · Khối 9 · Tại chỗ" (App Bar D07); [withCapacity] thêm "· tối đa 20 HS" cho dòng Thông tin lớp ở tab Cài đặt (I17). */
fun infoLine(d: ClassDetailDto, withCapacity: Boolean, str: Str): String {
    val mode = str(if (d.mode == "online") R.string.classes_mode_online else R.string.classes_mode_offline, emptyList())
    val info = str(R.string.classes_info, listOf(d.subject, d.grade, mode))
    val cap = d.capacity?.takeIf { withCapacity } ?: return info
    return "$info · " + str(R.string.class_settings_capacity_max, listOf(cap))
}

/**
 * "200.000 đ/buổi · tính tiền cả buổi vắng" (thẻ tóm tắt D07); [withType] thêm kiểu thu ở đầu ("Theo buổi · …")
 * cho dòng Học phí ở tab Cài đặt (I17). Lớp chưa có học phí: "Chưa đặt học phí".
 */
fun feeLine(d: ClassDetailDto, withType: Boolean, str: Str): String = feeLine(feeSummary(d), withType, str)

fun feeLine(f: FeeSummary?, withType: Boolean, str: Str): String {
    f ?: return str(R.string.class_detail_fee_none, emptyList())
    val amount = formatVnd(f.amount)
    val fee = when (f.type) {
        FeeTypes.MONTHLY -> str(R.string.class_detail_fee_monthly, listOf(amount))
        FeeTypes.COURSE -> str(R.string.class_detail_fee_course, listOf(amount, f.installments))
        else -> str(R.string.class_detail_fee_per_session, listOf(amount)) + " · " + str(
            when {
                f.excused && f.unexcused -> R.string.class_detail_rule_all
                f.excused -> R.string.class_detail_rule_excused
                f.unexcused -> R.string.class_detail_rule_unexcused
                else -> R.string.class_detail_rule_none
            },
            emptyList(),
        )
    }
    if (!withType) return fee
    return str(feeTypeName(f.type), emptyList()) + " · " + fee
}

@StringRes
fun feeTypeName(type: String) = when (type) {
    FeeTypes.MONTHLY -> R.string.fee_type_monthly
    FeeTypes.COURSE -> R.string.fee_type_course
    else -> R.string.fee_type_per_session
}

/** Dòng đầu sheet J06: "Theo buổi → Theo tháng" (cùng kiểu thì một tên) và "200.000 đ/buổi → 800.000 đ/tháng". */
fun feeChangeLines(c: FeeChangeDto, str: Str): Pair<String, String> {
    val a = c.before.let { feeSummary(it.feeType, it.feeAmount, it.feeRules) }
    val b = c.after.let { feeSummary(it.feeType, it.feeAmount, it.feeRules) }
    val names = listOfNotNull(a, b).map { str(feeTypeName(it.type), emptyList()) }.distinct()
    val title = names.joinToString(" → ").ifEmpty { str(R.string.class_detail_fee_none, emptyList()) }
    return title to feeLine(a, false, str) + " → " + feeLine(b, false, str)
}

/** Kỳ thu `2027-01` → "01/2027"; [monthsBack] = 1 cho kỳ trước ("Hóa đơn 12/2026 giữ mức cũ"). Sai định dạng thì trả nguyên. */
fun periodLabel(period: String, monthsBack: Long = 0): String =
    runCatching { YearMonth.parse(period).minusMonths(monthsBack).format(MONTH_YEAR) }.getOrDefault(period)

private val MONTH_YEAR = DateTimeFormatter.ofPattern("MM/yyyy")

/** Nút sửa, mời, thêm học sinh và công tắc cài đặt của lớp chỉ đọc bị khóa (D35, I22); lưu trữ vẫn được. */
fun editable(d: ClassDetailDto) = !d.readOnly

/**
 * Sáu loại thông báo cho phụ huynh (US-6.2), theo thứ tự của Figma I18; [key] là khóa của API, [title] là tên loại.
 * shortcut: Figma đổi Bài tập thành "Bài chưa nộp · 1 giờ sau hạn nộp" nhưng backend chưa có thông báo đó; giữ tên và nghĩa
 * "Bài tập" (bài mới, sắp hết hạn) tới khi backend gửi nhắc bài chưa nộp.
 */
enum class ParentNotice(val key: String, @param:StringRes val title: Int) {
    Absence("absence", R.string.notice_absence),
    Grade("grade", R.string.notice_grade),
    Homework("homework", R.string.notice_homework),
    Invoice("invoice", R.string.notice_invoice),
    Dunning("dunning", R.string.notice_dunning),
    Schedule("schedule", R.string.notice_schedule),
}

/**
 * Dòng tóm tắt "Thông báo cho phụ huynh" ở tab Cài đặt (Figma I17): "5/6 loại đang bật · đã tắt: Bài tập".
 * Bật hết: "Đang bật cả 6 loại"; tắt hết: "Đã tắt cả 6 loại".
 */
fun noticeSummary(s: NotificationSettingsDto, str: Str): String {
    val all = ParentNotice.entries
    val off = all.filterNot { s.isOn(it) }
    return when (off.size) {
        0 -> str(R.string.class_settings_notify_all_on, listOf(all.size))
        all.size -> str(R.string.class_settings_notify_all_off, listOf(all.size))
        else -> str(
            R.string.class_settings_notify_summary,
            listOf(all.size - off.size, all.size, off.joinToString(", ") { str(it.title, emptyList()) }),
        )
    }
}

/** Tắt thông báo hóa đơn mới phải xác nhận (Figma I19): phụ huynh dễ đóng trễ. Bật, hay loại khác, đổi ngay. */
fun confirmsNotice(n: ParentNotice, on: Boolean) = n == ParentNotice.Invoice && !on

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
