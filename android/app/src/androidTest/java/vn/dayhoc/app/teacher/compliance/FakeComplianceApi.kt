package vn.dayhoc.app.teacher.compliance

import kotlinx.coroutines.CompletableDeferred
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.fees.RevenueEntryPage

private const val T500 = 500_000_000L
private const val T1B = 1_000_000_000L

/** Hai ngưỡng như server hiện trả. */
fun thresholds(total: Long) = listOf(T500, T1B).map { t ->
    val warn = t / 10 * 8
    TaxThresholdDto(t, warn, Math.round(total * 1000.0 / t) / 10.0, if (total >= t) "exceeded" else if (total >= warn) "warning" else "below")
}

fun book(year: Int, total: Long, vararg alerts: TaxAlertDto) = RevenueBookDto(year, total, thresholds(total), alerts.toList(), RevenueEntryPage(emptyList(), 0, 1, total))

val LOW = TaxAlertDto("low", T500)
val HIGH = TaxAlertDto("high", T1B)

fun item(key: String, status: String = "todo", no: String? = null) =
    ChecklistItemDto(key, if (key == REGISTERED) "Đăng ký hộ kinh doanh" else if (key == REGISTRATION_NO) "Lưu số giấy chứng nhận" else key, "Mô tả $key", status, no?.let(::RegistrationDto))

/** Server giả giữ checklist và cảnh báo thật; [lost]: đã làm nhưng mất phản hồi. Số giấy đều giả. */
class FakeComplianceApi : ComplianceApi {
    var now = 2026
    val books = mutableMapOf(2026 to book(2026, 412_350_000, LOW), 2025 to book(2025, 0))
    var list = ChecklistDto(listOf(item(REGISTERED), item(REGISTRATION_NO), item("public_disclosure"), item("school_declaration", "not_applicable")))
    var bookError: ApiError? = null
    var listError: ApiError? = null
    var writeError: ApiError? = null
    var lost = false

    /** Lỗi của lệnh đóng theo id. */
    val dismissErrors = mutableMapOf<String, ApiError>()

    /** Lời gọi đang bay: chờ rồi mới trả bản chụp lúc gọi. */
    var bookGate: CompletableDeferred<Unit>? = null
    var listGate: CompletableDeferred<Unit>? = null
    var writeGate: CompletableDeferred<Unit>? = null

    val years = mutableListOf<Int?>()
    var listCalls = 0
    val dismissed = mutableListOf<String>()
    val writes = mutableListOf<Pair<String, UpdateItemRequest>>()
    val keys = mutableListOf<String>()

    override suspend fun revenueBook(year: Int?, page: Int, pageSize: Int): RevenueBookDto {
        years += year
        val error = bookError
        val value = books[year ?: now] ?: book(year ?: now, 0)
        bookGate?.await()
        error?.let { throw it }
        return value
    }

    override suspend fun dismissAlert(id: String) {
        dismissed += id
        dismissErrors[id]?.let { throw it }
        for ((y, b) in books.toMap()) books[y] = b.copy(alerts = b.alerts.map { if (it.id == id) it.copy(dismissedAt = "2026-12-27T08:00:00+07:00") else it })
    }

    override suspend fun checklist(): ChecklistDto {
        listCalls++
        val value = list
        listGate?.await()
        listError?.let { throw it }
        return value
    }

    override suspend fun updateItem(itemKey: String, key: String, body: UpdateItemRequest): ChecklistDto {
        writes += itemKey to body
        keys += key
        writeGate?.await()
        if (writeError == null || lost) list = list.copy(items = list.items.map { if (it.itemKey == itemKey) it.copy(status = body.status, data = body.data) else it })
        writeError?.let { throw it }
        return list
    }
}
