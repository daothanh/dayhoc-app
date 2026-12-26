package vn.dayhoc.app.teacher.fees

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import vn.dayhoc.app.core.billing.parseDay

// Luật của mục Công nợ (T11). Số nợ, tuổi nợ và số ngày quá hạn lấy nguyên từ server.

/** Chip lọc, loại trừ nhau. [Overdue] = `overdueDays` > 0, không theo nhóm tuổi nợ. */
enum class DebtChip(val bucket: String? = null) { All, Overdue, UpTo30("0-30"), UpTo60("31-60"), Over60("over-60") }

enum class DebtSort(val field: String, val order: String) {
    Amount("amount", "desc"), Overdue("overdueDays", "desc"), Name("studentName", "asc")
}

/** Tình trạng hạn của học viên còn nợ. */
sealed interface DueState {
    data class Overdue(val days: Int) : DueState
    data object Today : DueState
    data class Due(val date: LocalDate) : DueState
}

/** `null` = chưa rõ hạn: màn không hiện gì, không được báo là chưa quá hạn. [today] theo múi giờ tenant. */
fun dueState(oldestDueDate: String?, overdueDays: Int, today: LocalDate): DueState? {
    if (overdueDays > 0) return DueState.Overdue(overdueDays)
    val due = parseDay(oldestDueDate) ?: return null
    return if (due == today) DueState.Today else DueState.Due(due)
}

/** Hạn của một hóa đơn còn nợ. */
fun invoiceDue(dueDate: String, today: LocalDate): DueState? =
    dueState(dueDate, parseDay(dueDate)?.until(today, ChronoUnit.DAYS)?.toInt() ?: 0, today)

fun bucketAmount(s: ReceivablesSummaryDto, chip: DebtChip): Long = s.buckets.firstOrNull { it.agingBucket == chip.bucket }?.totalAmount ?: 0

/** Số học viên của chip theo `summary`; `null` = server cũ không trả số quá hạn. */
fun debtorCount(s: ReceivablesSummaryDto, chip: DebtChip): Int? = when (chip) {
    DebtChip.All -> s.buckets.sumOf { it.studentCount }
    DebtChip.Overdue -> s.overdue?.studentCount
    else -> s.buckets.firstOrNull { it.agingBucket == chip.bucket }?.studentCount ?: 0
}
