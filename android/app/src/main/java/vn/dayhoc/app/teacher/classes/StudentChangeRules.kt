package vn.dayhoc.app.teacher.classes

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import vn.dayhoc.app.R
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.attendance.WaitingSession
import vn.dayhoc.app.teacher.onboarding.DAY_MONTH
import vn.dayhoc.app.teacher.onboarding.FeeTypes
import vn.dayhoc.app.teacher.onboarding.Snack

// Nghỉ, học lại, rời lớp (Đợt 2 phần C). Mọi số tiền và khoảng ngày lấy từ server; ở đây chỉ dựng câu.

object ChangeKind {
    const val PAUSE = "pause"
    const val LEAVE = "leave"
    const val RETURN = "return"
    const val LEAVE_CLASS = "leave_class"
    const val TRANSFER = "transfer"
}

private fun day(iso: String?): LocalDate? = iso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

/** `dd/MM`; sai định dạng thì giữ nguyên. */
fun dayMonth(iso: String): String = day(iso)?.format(DAY_MONTH) ?: iso

private fun dayBefore(iso: String): String = day(iso)?.minusDays(1)?.format(DAY_MONTH) ?: iso

/** "Toán 9A và Lý 9"; từ ba lớp: "A, B và C". */
fun joinNames(names: List<String>, str: Str): String =
    if (names.size < 2) names.joinToString() else str(R.string.change_and, listOf(names.dropLast(1).joinToString(), names.last()))

/** Lớp em còn học hôm nay: lịch nghỉ chưa tới ngày thì server đã ghi `leftOn` nhưng em vẫn đang học. */
fun currentEnrollments(p: StudentProfileDto): List<StudentProfileEnrollmentDto> =
    p.enrollments.filter { it.leftOn == null || it.leftOn == p.pendingChange?.effectiveOn }

/** Ngày của lịch chuyển lớp đang chờ: khóa học phí riêng và nhắc nợ tới ngày đó (C10). */
fun transferDate(p: StudentProfileDto): String? = p.pendingChange?.takeIf { it.kind == ChangeKind.TRANSFER }?.effectiveOn

/** [transferDate] của một em, cho màn không có hồ sơ (T11d). */
suspend fun ClassesApi.transferOn(studentId: String): String? = transferDate(apiCall { studentProfile(studentId) })

/** Đặt được lệnh mới: server có hỗ trợ và không có lịch chờ. */
fun canChangeStatus(p: StudentProfileDto): Boolean = p.changes != null && p.pendingChange == null

/** Lệnh [kind] còn hợp với hồ sơ vừa tải. */
fun changeAllowed(p: StudentProfileDto, kind: String, enrollmentId: String?): Boolean = canChangeStatus(p) && when (kind) {
    ChangeKind.PAUSE -> p.status == "active"
    ChangeKind.LEAVE -> p.status != "left"
    ChangeKind.RETURN -> p.status != "active"
    ChangeKind.TRANSFER -> p.status == "active" && currentEnrollments(p).any { it.enrollmentId == enrollmentId && it.classStatus != "archived" }
    ChangeKind.LEAVE_CLASS -> p.status != "left" && currentEnrollments(p).let { list -> list.size > 1 && list.any { it.enrollmentId == enrollmentId } }
    else -> false
}

/** Dòng dưới tên lớp khi có lịch chờ; `null` = hiện học phí. */
fun classRowNote(p: StudentProfileDto, e: StudentProfileEnrollmentDto, str: Str): String? = when {
    e.leftOn != null -> str(R.string.class_until, listOf(dayBefore(e.leftOn)))
    p.pendingChange != null && e.joinedOn == p.pendingChange.effectiveOn -> str(R.string.class_from, listOf(dayMonth(e.joinedOn)))
    else -> null
}

enum class BannerAction { Cancel, Return }

data class StatusBanner(val title: String, val body: String?, val action: BannerAction?, val warning: Boolean)

/** Banner dưới tên em ở T07 (W11, W12, W13). */
fun statusBanner(p: StudentProfileDto, str: Str): StatusBanner? {
    val change = p.pendingChange
    if (change != null) return StatusBanner(changeTitle(change, str), pendingBody(p, change, str), BannerAction.Cancel, warning = false)
    val action = BannerAction.Return.takeIf { canChangeStatus(p) }
    val since = p.statusEffectiveOn
    return when {
        // Server cũ: giữ như trước, chỉ có nhãn trạng thái.
        p.changes == null -> null
        p.status == "paused" -> {
            val classes = currentEnrollments(p).map { it.className }
            StatusBanner(
                if (since == null) str(R.string.student_status_paused, emptyList()) else str(R.string.status_paused_title, listOf(dayMonth(since))),
                if (classes.isEmpty()) str(R.string.status_paused_body_no_class, emptyList()) else str(R.string.status_paused_body, listOf(joinNames(classes, str))),
                action, warning = true,
            )
        }
        p.status == "left" -> StatusBanner(
            if (since == null) str(R.string.student_status_left, emptyList()) else str(R.string.status_left_title, listOf(formatDay(since))),
            listOfNotNull(reasonLine(p.leftReason, str), str(R.string.status_left_body, emptyList())).joinToString(" "),
            action, warning = true,
        )
        else -> null
    }
}

private fun reasonLine(reason: String?, str: Str) = reason?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }?.let { str(R.string.status_reason, listOf(it)) }

private fun pendingBody(p: StudentProfileDto, c: StudentChangeDto, str: Str): String {
    val until = dayBefore(c.effectiveOn)
    val now = when (p.status) {
        "paused" -> str(R.string.status_until_paused, listOf(until))
        "left" -> str(R.string.status_until_left, listOf(until))
        else -> str(R.string.status_until_studying, listOf(until, p.fullName))
    }
    return listOfNotNull(reasonLine(c.reason, str), now).joinToString(" ")
}

/** "Nghỉ hẳn từ 28/12"; loại lạ của server mới hơn vẫn đọc được. */
fun changeTitle(c: StudentChangeDto, str: Str): String {
    val on = dayMonth(c.effectiveOn)
    return when (c.kind) {
        ChangeKind.PAUSE -> str(R.string.change_pause_from, listOf(on))
        ChangeKind.LEAVE -> str(R.string.change_leave_from, listOf(on))
        ChangeKind.RETURN -> str(R.string.change_return_from, listOf(on))
        ChangeKind.LEAVE_CLASS -> str(R.string.change_leave_class_from, listOf(c.fromClassName.orEmpty(), on))
        ChangeKind.TRANSFER -> str(R.string.change_transfer_from, listOf(c.toClassName.orEmpty(), on))
        else -> str(R.string.change_other_from, listOf(on))
    }
}

/** Một dòng lịch sử: tiêu đề, và "người đổi · ngày · lý do". */
fun historyLine(c: StudentChangeDto, pendingId: String?, zone: ZoneId, str: Str): Pair<String, String> {
    val title = if (c.kind == ChangeKind.TRANSFER && c.fromClassName != null) {
        str(R.string.change_transfer_done, listOf(c.fromClassName, c.toClassName.orEmpty(), dayMonth(c.effectiveOn)))
    } else {
        changeTitle(c, str)
    }
    val inner = title.replaceFirstChar { it.lowercase() }
    return if (c.cancelledAt != null) {
        str(R.string.change_cancelled, listOf(inner)) to listOfNotNull(c.cancelledByName, formatDay(c.cancelledAt, zone)).joinToString(" · ")
    } else {
        (if (c.id == pendingId) str(R.string.change_scheduled, listOf(inner)) else title) to
            listOfNotNull(c.changedByName, formatDay(c.createdAt, zone).ifEmpty { null }, c.reason).joinToString(" · ")
    }
}

/** Hộp "Hủy lịch": tiêu đề và thân. */
fun cancelText(p: StudentProfileDto, c: StudentChangeDto, str: Str): Pair<String, String> {
    val title = when (c.kind) {
        ChangeKind.PAUSE, ChangeKind.LEAVE -> str(R.string.change_cancel_leave_title, listOf(p.fullName))
        ChangeKind.LEAVE_CLASS -> str(R.string.change_cancel_leave_class_title, listOf(c.fromClassName.orEmpty()))
        ChangeKind.RETURN -> str(R.string.change_cancel_return_title, listOf(p.fullName))
        ChangeKind.TRANSFER -> str(R.string.change_cancel_transfer_title, listOf(c.toClassName.orEmpty()))
        else -> str(R.string.change_cancel_other_title, listOf(p.fullName))
    }
    if (p.status == "paused") return title to str(R.string.change_cancel_still_paused, listOf(p.fullName))
    if (p.status == "left") return title to str(R.string.change_cancel_still_left, listOf(p.fullName))
    val classes = if (c.kind == ChangeKind.TRANSFER) listOfNotNull(c.fromClassName) else currentEnrollments(p).map { it.className }
    val still = str(R.string.change_cancel_still_studying, listOf(p.fullName, classes.joinToString()))
    return title to if (c.kind == ChangeKind.TRANSFER) still + " " + str(R.string.change_cancel_transfer_note, emptyList()) else still
}

/** Vì sao một ngày không chọn được (C8). [message]: câu của server khi app không hiểu loại chặn. */
data class DateBlock(val earliestOn: String? = null, val latestOn: String? = null, val kind: String? = null, val on: String? = null, val message: String? = null)

/** `null` = lỗi này không phải do ngày. */
fun dateBlockOf(e: ApiError): DateBlock? {
    if (e !is ApiError.Http || e.httpStatus != 422 || "effectiveOn" !in e.errors) return null
    val by = e.details["blockedBy"] as? JsonObject
    fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    return DateBlock(e.detailString("earliestOn"), e.detailString("latestOn"), by?.text("kind"), by?.text("on"), e.firstFieldError())
}

fun blockText(b: DateBlock, date: LocalDate?, className: String?, str: Str): String {
    val latest = day(b.latestOn)
    if (latest != null && date != null && date > latest) return str(R.string.change_block_latest, listOf(dayMonth(b.latestOn!!)))
    val on = b.on
    val why = when (b.kind.takeIf { on != null }) {
        "attendance" -> str(R.string.change_block_attendance, listOf(dayMonth(on!!)))
        "issued_invoice" -> str(R.string.change_block_issued, listOf(day(on)?.let { "%02d".format(it.monthValue) } ?: on!!))
        "status_change" -> str(R.string.change_block_status, listOf(dayMonth(on!!)))
        "class_attendance" -> if (className == null) str(R.string.change_block_class_any, listOf(dayMonth(on!!))) else str(R.string.change_block_class, listOf(className, dayMonth(on!!)))
        else -> b.message ?: str(R.string.change_block_other, emptyList())
    }
    val earliest = day(b.earliestOn)
    return when {
        earliest == null || (b.kind == null && b.message != null) -> why
        // Sớm nhất còn sau ngày muộn nhất: hôm nay chưa chọn được ngày nào.
        latest != null && earliest > latest -> why + " " + str(R.string.change_date_none, listOf(dayMonth(b.earliestOn!!), dayMonth(b.latestOn!!)))
        else -> why + " " + str(R.string.change_block_from, listOf(dayMonth(b.earliestOn!!)))
    }
}

/** Dòng gợi ý dưới ô ngày. */
fun dateHelper(kind: String, earliestOn: String?, latestOn: String?, str: Str): String? {
    val first = when (kind) {
        ChangeKind.RETURN -> null
        ChangeKind.TRANSFER -> str(R.string.change_date_first_new, emptyList())
        else -> str(R.string.change_date_first_off, emptyList())
    }
    val range = when {
        latestOn == null -> null
        earliestOn == null -> str(R.string.change_date_until, listOf(dayMonth(latestOn)))
        earliestOn == latestOn -> str(R.string.change_date_only, listOf(dayMonth(latestOn)))
        earliestOn > latestOn -> str(R.string.change_date_none, listOf(dayMonth(earliestOn), dayMonth(latestOn)))
        else -> str(R.string.change_date_range, listOf(dayMonth(earliestOn), dayMonth(latestOn)))
    }
    return listOfNotNull(first, range).joinToString(" ").ifEmpty { null }
}

data class ImpactRow(val title: String, val subtitle: String? = null, val amount: Long? = null)

/** Khối "KHI…" (C5): lớp bị ảnh hưởng, nợ, dư, từng tháng chưa chốt. [className]: lớp rời, hoặc lớp học lại. */
fun impactRows(kind: String, p: StudentProfileDto, enrollmentId: String?, className: String?, i: StudentChangeImpactDto, str: Str): List<ImpactRow> {
    val current = currentEnrollments(p)
    val first = when (kind) {
        ChangeKind.LEAVE -> i.leavingClasses.map { it.className }.takeIf { it.isNotEmpty() }?.let { ImpactRow(str(R.string.change_row_leave_n, listOf(it.size)), it.joinToString()) }
        ChangeKind.PAUSE -> current.takeIf { it.isNotEmpty() }?.let { ImpactRow(str(R.string.change_row_keep_n, listOf(it.size)), it.joinToString { c -> c.className }) }
        ChangeKind.LEAVE_CLASS -> ImpactRow(str(R.string.class_leave_sub, listOf(current.filter { it.enrollmentId != enrollmentId }.joinToString { it.className })))
        ChangeKind.RETURN -> if (className == null && current.isNotEmpty()) ImpactRow(str(R.string.status_return_sub, listOf(current.joinToString { it.className }))) else null
        else -> null
    }
    val transfer = kind == ChangeKind.TRANSFER
    fun kept(res: Int) = str(if (transfer) R.string.change_row_kept else res, emptyList())
    val balance = listOfNotNull(
        i.outstandingAmount.takeIf { it > 0 }?.let { ImpactRow(str(R.string.change_row_debt, emptyList()), kept(R.string.change_row_debt_sub), it) },
        i.creditAmount.takeIf { it > 0 }?.let { ImpactRow(str(R.string.change_row_credit, emptyList()), kept(R.string.change_row_credit_sub), it) },
    )
    val months = i.months.map { m ->
        val sub = when {
            m.state == "draft" -> str(R.string.change_row_month_draft, emptyList())
            kind == ChangeKind.RETURN && className != null -> str(R.string.change_row_month_class, listOf(className, dayMonth(i.effectiveOn)))
            else -> str(R.string.change_row_month_projected, emptyList())
        }
        ImpactRow(str(R.string.change_row_month, listOf(monthNo(m.month))), sub, m.amount)
    }
    return if (transfer) months + balance else listOfNotNull(first) + balance + months
}

/** `2026-12` → "12". */
fun monthNo(month: String): String = runCatching { "%02d".format(YearMonth.parse(month.take(7)).monthValue) }.getOrDefault(month)

/** Mức riêng ở lớp cũ không theo em sang lớp mới (D4): giá, cách tính buổi vắng, và giảm trừ khi [to] không giữ được hoặc giáo viên tắt [keep]. */
private fun notCarried(from: StudentProfileEnrollmentDto, to: ReturnClass?, keep: Boolean, str: Str): List<String> {
    val own = overrideOf(from)
    return listOfNotNull(
        own.feeAmount?.let { str(R.string.change_note_own_price, listOf(formatVnd(it) + "/" + str(feeUnitRes(from.feeType ?: FeeTypes.PER_SESSION), emptyList()), from.className)) },
        if (ruleParts(from, own, str).isEmpty()) null else str(R.string.change_note_own_rules, listOf(from.className)),
        if (own.discounts.isEmpty() || to == null || (keep && to.keepsDiscounts)) null else str(R.string.change_note_discounts, listOf(from.className)),
    )
}

/** Luật thu của tháng chuyển (D3), chỉ nói khi biết kiểu học phí của cả hai lớp; số tiền là của server. */
private fun transferMonthNotes(p: StudentProfileDto, from: StudentProfileEnrollmentDto, target: ReturnClass?, effectiveOn: LocalDate, today: LocalDate?, str: Str): List<String> {
    val to = target?.detail?.feeType
    if (from.feeType == null || to == null) return emptyList()
    val types = setOf(from.feeType, to)
    return listOfNotNull(
        when {
            FeeTypes.MONTHLY !in types -> null
            types.size > 1 -> {
                val monthly = if (to == FeeTypes.MONTHLY) target.name else from.className
                if (today != null && YearMonth.from(today) == YearMonth.from(effectiveOn)) {
                    str(R.string.change_note_by_session_now, listOf(monthly, p.fullName))
                } else {
                    str(R.string.change_note_by_session, listOf(monthly, "%02d/%d".format(effectiveOn.monthValue, effectiveOn.year), p.fullName))
                }
            }
            // Từ ngày 1 thì cả tháng chỉ có lớp mới.
            effectiveOn.dayOfMonth == 1 -> null
            else -> str(R.string.change_note_one_monthly, listOf("%02d".format(effectiveOn.monthValue)))
        },
        if (FeeTypes.COURSE in types) str(R.string.change_note_course_transfer, emptyList()) else null,
    )
}

/** Các câu dưới khối "KHI…". [returning]: lớp học lại hoặc lớp chuyển tới; [missing]: ngày các buổi cũ chưa gửi được. */
fun impactNotes(kind: String, p: StudentProfileDto, enrollmentId: String?, effectiveOn: LocalDate, returning: ReturnClass?, missing: List<LocalDate>, str: Str, today: LocalDate? = null): List<String> {
    val course = currentEnrollments(p).filter { it.feeType == FeeTypes.COURSE && (kind != ChangeKind.LEAVE_CLASS || it.enrollmentId == enrollmentId) }.map { it.className }
    val notSent = missing.takeIf { it.isNotEmpty() }?.let { str(R.string.change_note_missing, listOf(it.joinToString { d -> DAY_MONTH.format(d) })) }
    if (kind == ChangeKind.TRANSFER) {
        val from = p.enrollments.firstOrNull { it.enrollmentId == enrollmentId } ?: return listOfNotNull(notSent)
        return listOfNotNull(notSent) + notCarried(from, returning, keep = true, str) + transferMonthNotes(p, from, returning, effectiveOn, today, str) +
            str(R.string.change_note_parent_told, emptyList())
    }
    return listOfNotNull(
        notSent,
        when (kind) {
            ChangeKind.PAUSE -> str(R.string.change_note_pause, listOf(DAY_MONTH.format(effectiveOn.plusDays(1))))
            ChangeKind.LEAVE -> str(R.string.change_note_leave, emptyList())
            else -> null
        },
        course.takeIf { it.isNotEmpty() }?.joinToString()?.let {
            when (kind) {
                ChangeKind.PAUSE -> str(R.string.change_note_course_pause, listOf(it))
                ChangeKind.LEAVE, ChangeKind.LEAVE_CLASS -> str(R.string.change_note_course_leave, listOf(it))
                else -> null
            }
        },
        if (kind == ChangeKind.RETURN && returning?.past != null && returning.detail?.feeType == FeeTypes.COURSE) str(R.string.change_note_course_return, emptyList()) else null,
        if (kind == ChangeKind.RETURN && returning != null) str(R.string.change_note_return, emptyList()) else null,
    )
}

/** "Anh em cùng học · 20%, Hỗ trợ · 200.000 đ/tháng". */
fun discountNames(discounts: List<FeeDiscountDto>, feeType: String?, str: Str): String = discounts.joinToString { d ->
    listOfNotNull(d.description, d.percent?.let { "$it%" } ?: d.amount?.let { formatVnd(it) + "/" + str(discountUnit(feeType), emptyList()) }).joinToString(" · ")
}

/** Giảm số tiền cố định chỉ trừ một lần cho cả hai lớp trong tháng chuyển (D4); `null` = không có gì phải nói. */
fun discountCap(discounts: List<FeeDiscountDto>, effectiveOn: LocalDate, str: Str): String? =
    discounts.sumOf { it.amount ?: 0 }.takeIf { it > 0 && effectiveOn.dayOfMonth > 1 }?.let { total ->
        listOfNotNull(
            str(R.string.change_keep_discounts_cap, listOf(formatVnd(total))),
            if (discounts.any { it.percent != null }) str(R.string.change_keep_discounts_percent, emptyList()) else null,
        ).joinToString(" ")
    }

/** Thân hộp xác nhận nghỉ hẳn, rời lớp, chuyển lớp: chỉ nêu vế có tiền. [to]: lớp chuyển tới. */
fun confirmBody(kind: String, p: StudentProfileDto, enrollmentId: String?, i: StudentChangeImpactDto, str: Str, to: ReturnClass? = null, keepDiscounts: Boolean = true): String {
    val on = dayMonth(i.effectiveOn)
    if (kind == ChangeKind.TRANSFER) {
        val from = p.enrollments.firstOrNull { it.enrollmentId == enrollmentId }
        return (
            listOf(str(R.string.change_confirm_transfer, listOf(on, p.fullName, from?.className.orEmpty(), to?.name.orEmpty()))) +
                i.months.filter { it.amount > 0 }.map { str(R.string.change_confirm_transfer_month, listOf(monthNo(it.month), formatVnd(it.amount))) } +
                from?.let { notCarried(it, to, keepDiscounts, str) }.orEmpty() +
                str(R.string.change_confirm_transfer_told, emptyList())
        ).joinToString(" ")
    }
    val what = if (kind == ChangeKind.LEAVE_CLASS) {
        str(R.string.change_confirm_leave_class, listOf(on, p.fullName, joinNames(currentEnrollments(p).filter { it.enrollmentId != enrollmentId }.map { it.className }, str)))
    } else {
        val classes = i.leavingClasses.map { it.className }
        if (classes.isEmpty()) str(R.string.change_confirm_leave_no_class, listOf(on, p.fullName)) else str(R.string.change_confirm_leave, listOf(on, p.fullName, joinNames(classes, str)))
    }
    val collect = listOfNotNull(i.outstandingAmount.takeIf { it > 0 }?.let { str(R.string.change_confirm_debt, listOf(formatVnd(it))) }) +
        i.months.filter { it.amount > 0 }.map { str(R.string.change_confirm_month, listOf(formatVnd(it.amount), monthNo(it.month))) }
    return listOfNotNull(
        what,
        collect.takeIf { it.isNotEmpty() }?.let { str(R.string.change_confirm_collect, listOf(joinNames(it, str))) },
        i.creditAmount.takeIf { it > 0 }?.let { str(R.string.change_confirm_credit, listOf(formatVnd(it))) },
    ).joinToString(" ")
}

/** Ngày muộn nhất server cho là ngày mai, nên đúng ngày đó nghĩa là mới đặt lịch, chưa có hiệu lực. */
fun doneSnack(kind: String, name: String, className: String?, i: StudentChangeImpactDto): Snack {
    val planned = i.effectiveOn == i.latestOn
    val res = when (kind) {
        ChangeKind.PAUSE -> if (planned) R.string.change_planned_pause else R.string.change_done_pause
        ChangeKind.RETURN -> if (planned) R.string.change_planned_return else R.string.change_done_return
        ChangeKind.TRANSFER -> if (planned) R.string.change_planned_transfer else R.string.change_done_transfer
        ChangeKind.LEAVE_CLASS -> if (planned) R.string.change_planned_leave_class else R.string.change_done_leave_class
        else -> if (planned) R.string.change_planned_leave else R.string.change_done_leave
    }
    return Snack(res, args = listOfNotNull(name, dayMonth(i.effectiveOn), className.takeIf { kind == ChangeKind.LEAVE_CLASS || kind == ChangeKind.TRANSFER }))
}

/** Lý do nghỉ hẳn; phụ huynh không thấy. */
enum class LeaveReason(val label: Int) {
    Busy(R.string.change_reason_busy), Fee(R.string.change_reason_fee), Result(R.string.change_reason_result), Other(R.string.change_reason_other)
}

const val CHANGE_REASON_MAX = 300

/** Một lớp để học lại sau khi nghỉ hẳn, hoặc để chuyển tới. [past]: đã từng học; [detail] `null` = chưa tải được học phí của lớp. */
data class ReturnClass(
    val classId: String,
    val name: String,
    val readOnly: Boolean,
    val past: PastEnrollmentDto? = null,
    val detail: ClassDetailDto? = null,
    /** Em đang học lớp này. */
    val studying: Boolean = false,
    val schedule: String? = null,
    val enrolled: Int = 0,
    val capacity: Int? = null,
    /** Lớp chưa đặt học phí nên chưa giữ được giảm trừ. */
    val noFee: Boolean = false,
) {
    val open get() = !readOnly && !studying

    /** Lớp từng học dùng lại mức cũ, lớp chưa có học phí chưa giữ được giảm trừ (D4). */
    val keepsDiscounts get() = past == null && !noFee
}

/** Lớp từng học lên trước, còn lại giữ thứ tự của server. [leaving]: lớp đang rời, không có trong danh sách. */
fun returnClasses(classes: List<ClassDto>, past: List<PastEnrollmentDto>, leaving: String? = null, studying: Set<String> = emptySet()): List<ReturnClass> =
    classes.filter { it.id != leaving }.map { c ->
        ReturnClass(
            c.id, c.name, c.readOnly, past.firstOrNull { it.classId == c.id },
            studying = c.id in studying, schedule = scheduleLine(c.scheduleRules), enrolled = c.enrolledCount, capacity = c.capacity,
        )
    }.sortedBy { it.past == null }

/** Lớp em đã học thật, để chuyển tới: vào rồi rời ngay trong ngày thì server coi là lớp mới. Thiếu ghi danh cũ (server cũ) thì tin `pastEnrollments`. */
fun studiedClasses(p: StudentProfileDto): List<PastEnrollmentDto> = p.pastEnrollments.filter { past ->
    val last = p.enrollments.filter { it.classId == past.classId && it.leftOn != null }.maxWithOrNull(compareBy({ it.leftOn }, { it.joinedOn }))
    last == null || last.leftOn!! > last.joinedOn
}

/** Phụ đề của một lớp chuyển tới (W18, D6). [discounted]: em đang có giảm trừ ở lớp cũ. */
fun transferClassText(c: ReturnClass, discounted: Boolean, str: Str): String? = when {
    c.studying -> str(R.string.change_class_studying, emptyList())
    c.readOnly -> returnClassText(c, str)
    else -> listOfNotNull(
        c.schedule,
        when {
            c.past != null || !c.noFee -> returnClassText(c, str)
            discounted -> str(R.string.change_class_no_fee_discount, emptyList())
            else -> str(R.string.change_class_no_fee, emptyList())
        },
        if (c.capacity != null && c.enrolled >= c.capacity) str(R.string.change_class_full, listOf(c.enrolled, c.capacity)) else null,
    ).joinToString(" · ").ifEmpty { null }
}

fun returnClassText(c: ReturnClass, str: Str): String? {
    if (c.readOnly) return str(R.string.change_class_locked, emptyList())
    val own = c.past?.feeOverride?.takeIf { it != FeeOverrideDto() }
    val fee = c.detail?.takeIf { it.feeType != null && it.feeAmount != null }?.let { d ->
        feeText(StudentProfileEnrollmentDto("", d.id, d.name, d.subject, d.mode, "active", "", feeType = d.feeType, classFeeAmount = d.feeAmount, classFeeRules = d.feeRules, feeOverride = own, feeOverrideAmount = own?.feeAmount), str, short = own == null)
    }
    return when {
        c.past == null -> fee
        own != null && fee != null -> str(R.string.change_class_again_own, listOf(fee.replaceFirstChar { it.lowercase() }.replace(" · ", ", ")))
        own != null -> str(R.string.change_class_again_own_plain, emptyList())
        fee != null -> str(R.string.change_class_again, listOf(fee))
        else -> str(R.string.change_class_again_plain, emptyList())
    }
}

/** Câu của banner "Còn điểm danh chưa gửi". */
fun waitingText(kind: String, waiting: List<WaitingSession>, str: Str): String {
    val one = waiting.singleOrNull()?.takeIf { it.className != null && it.date != null }
    val what = if (one != null) str(R.string.change_waiting_one, listOf(one.className!!, DAY_MONTH.format(one.date))) else str(R.string.change_waiting_n, listOf(waiting.size))
    val then = when {
        waiting.any { it.planLimited } -> R.string.change_waiting_plan
        kind == ChangeKind.LEAVE_CLASS -> R.string.change_waiting_leave_class
        kind == ChangeKind.RETURN -> R.string.change_waiting_return
        kind == ChangeKind.TRANSFER -> R.string.change_waiting_transfer
        else -> R.string.change_waiting_leave
    }
    return what + " " + str(then, emptyList())
}

