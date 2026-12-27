package vn.dayhoc.app.teacher.fees

import java.time.YearMonth

// Luật của Tổng quan (T12), cùng ca kiểm thử với `OverviewRulesTests` bên iOS. Mọi số lấy nguyên từ server, app không tự cộng.

/** Ô Phải thu. [periodId] khác `null` thì chạm mở kỳ đó ở mục Kỳ này. */
sealed interface Billed {
    val periodId: String?

    /** Không có kỳ, hoặc kỳ chưa có hóa đơn nào. */
    data object None : Billed {
        override val periodId = null
    }

    /** Mới có bản nháp. */
    data class Unsent(override val periodId: String) : Billed

    data class Amount(val amount: Long, override val periodId: String?, val hasDrafts: Boolean = false) : Billed
}

/** [periods] = kết quả tra kỳ của [month]; `null` = tra lỗi, khi đó chỉ hiện số tiền, không đoán nhãn. */
fun billedOf(month: String, amount: Long, periods: List<BillingPeriodDto>?): Billed {
    if (periods == null) return Billed.Amount(amount, null)
    val p = periods.firstOrNull { it.periodMonth.startsWith(month) } ?: return Billed.None
    val drafting = p.status != "closed"
    return when {
        p.issuedCount == 0 && p.draftCount == 0 && p.voidCount == 0 -> Billed.None
        drafting && p.issuedCount == 0 && p.draftCount > 0 -> Billed.Unsent(p.id)
        else -> Billed.Amount(amount, p.id, hasDrafts = drafting && p.draftCount > 0)
    }
}

/** [month] dạng `YYYY-MM`. */
fun shiftMonth(month: String, by: Long): String = YearMonth.parse(month).plusMonths(by).toString()

/** "2026-09" → "9/2026". */
fun monthLabel(month: String): String = YearMonth.parse(month).run { "$monthValue/$year" }

/** 92.0 → "92", 90.5 → "90,5"; server đã làm tròn một chữ số. */
fun percentText(p: Double): String = p.toString().removeSuffix(".0").replace('.', ',')

/** Chiều cao từng cột so với cột cao nhất, 0 tới 1. */
fun barFractions(amounts: List<Long>): List<Float> {
    val max = amounts.maxOrNull()?.takeIf { it > 0 } ?: return amounts.map { 0f }
    return amounts.map { it.coerceAtLeast(0).toFloat() / max }
}
