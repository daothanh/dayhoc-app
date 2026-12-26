package vn.dayhoc.app.teacher.compliance

import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.core.network.ApiError

// Luật của T13 (overview.md T1–T11), cùng ca kiểm thử với bên iOS. Ngưỡng, mốc cảnh báo, phần trăm và mức đều do server trả.

/** Giá trị lạ coi như [Below] (contract). */
enum class TaxLevel { Below, Warning, Exceeded }

val TaxThresholdDto.level: TaxLevel
    get() = when (status) {
        "warning" -> TaxLevel.Warning
        "exceeded" -> TaxLevel.Exceeded
        else -> TaxLevel.Below
    }

/** Ngưỡng cao nhất đang ở mức cảnh báo hoặc đã đạt: phụ đề ở tab Thêm. */
fun highestAlerting(thresholds: List<TaxThresholdDto>): TaxThresholdDto? = thresholds.filter { it.level != TaxLevel.Below }.maxByOrNull { it.thresholdAmount }

/** Ngưỡng của thanh tiến độ: thấp nhất chưa đạt, đạt hết thì ngưỡng cao nhất. */
fun barThreshold(thresholds: List<TaxThresholdDto>): TaxThresholdDto? =
    thresholds.filter { it.level != TaxLevel.Exceeded }.minByOrNull { it.thresholdAmount } ?: thresholds.maxByOrNull { it.thresholdAmount }

/** Cảnh báo chưa đóng mà ngưỡng của nó vẫn ở mức cảnh báo hoặc đã đạt, mốc thấp trước (thứ tự gửi lệnh đóng). [dismissed] = vừa đóng trên máy này. */
fun openAlerts(book: RevenueBookDto, dismissed: Set<String>): List<Pair<TaxAlertDto, TaxThresholdDto>> = book.alerts
    .filter { it.dismissedAt == null && it.id !in dismissed }
    .mapNotNull { a -> book.thresholds.firstOrNull { it.thresholdAmount == a.thresholdAmount && it.level != TaxLevel.Below }?.let { a to it } }
    .sortedBy { it.second.thresholdAmount }

private const val MILLION = 1_000_000L
private const val BILLION = 1_000_000_000L

/** "500 triệu", "1 tỷ"; số lẻ thì ghi đủ. */
fun shortVnd(amount: Long): String = when {
    amount > 0 && amount % BILLION == 0L -> "${formatVnd(amount / BILLION).removeSuffix(" đ")} tỷ"
    amount > 0 && amount % MILLION == 0L -> "${formatVnd(amount / MILLION).removeSuffix(" đ")} triệu"
    else -> formatVnd(amount)
}

/** 82.4 → "82,4", 90.0 → "90". */
fun percentText(p: Double): String = p.toString().removeSuffix(".0").replace('.', ',')

/** Năm chọn được, mới trước. [now] = năm nay theo server, `null` khi chưa biết; [notified] = năm của thông báo đã mở màn. */
fun yearOptions(now: Int?, notified: Int?, viewing: Int?): List<Int> =
    listOfNotNull(now, now?.minus(1), notified, viewing).distinct().sortedDescending()

/** Chỉ hai mục này làm được trong app; mục khác, kể cả khóa lạ, không hiện và không đếm. */
fun visibleItems(c: ChecklistDto): List<ChecklistItemDto> = c.items.filter { it.itemKey == REGISTERED || it.itemKey == REGISTRATION_NO }.distinctBy { it.itemKey }

fun savedNumber(c: ChecklistDto?): String? = c?.items?.firstOrNull { it.itemKey == REGISTRATION_NO && it.done }?.data?.registrationNo

const val REGISTRATION_MAX = 50

sealed interface WriteError {
    /** Chưa gửi vì không có mạng. */
    data object Offline : WriteError

    /** [message] câu của server, `null` thì dùng câu của app. */
    data class Invalid(val message: String?) : WriteError
    data object InProgress : WriteError

    /** Đã gửi mà không có trả lời rõ ràng: server có thể đã lưu. */
    data object Unsure : WriteError
    data object Failed : WriteError
}

fun writeError(e: ApiError): WriteError = when {
    e !is ApiError.Http || e.httpStatus >= 500 -> WriteError.Unsure
    e.code == ApiError.IDEMPOTENCY_IN_PROGRESS -> WriteError.InProgress
    e.code == ApiError.VALIDATION_FAILED -> WriteError.Invalid(e.firstFieldError()?.takeIf { it.isNotBlank() })
    else -> WriteError.Failed
}
