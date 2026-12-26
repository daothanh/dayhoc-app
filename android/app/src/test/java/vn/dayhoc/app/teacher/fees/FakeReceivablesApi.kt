package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.CompletableDeferred
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.classes.ReceivableEnrollmentDto
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.ReceivableReminderDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

/** Lọc và phân trang như server; `summary` tính trên toàn bộ [debtors]. Dữ liệu giả rõ ràng (repo public). */
class FakeReceivablesApi : ReceivablesApi {
    var debtors: List<ReceivableRowDto> = listOf(debtor(1, days = 40), debtor(2, days = 2), debtor(3))
    /** (trang, sortField, sortOrder, agingBucket, overdue). */
    val calls = mutableListOf<List<Any?>>()
    var fail: Exception? = null
    /** Khác `null`: chụp dữ liệu lúc gọi rồi chờ (phản hồi về muộn). */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun receivables(page: Int, sortField: String, sortOrder: String, agingBucket: String?, overdue: String?, pageSize: Int): ReceivablesDto {
        calls += listOf(page, sortField, sortOrder, agingBucket, overdue)
        val all = debtors
        gate?.await()
        fail?.let { throw it }
        val rows = all.filter { (agingBucket == null || bucketOf(it) == agingBucket) && (overdue == null || it.overdueDays > 0) }
        val late = all.filter { it.overdueDays > 0 }
        return ReceivablesDto(
            rows.drop((page - 1) * pageSize).take(pageSize),
            rows.size,
            ReceivablesSummaryDto(
                all.sumOf { it.outstandingAmount },
                listOf("0-30", "31-60", "over-60").map { b -> all.filter { bucketOf(it) == b }.let { AgingBucketDto(b, it.size, it.sumOf { r -> r.outstandingAmount }) } },
                OverdueDebtDto(late.size, late.sumOf { it.outstandingAmount }),
            ),
        )
    }

    var debt: StudentReceivableHistoryDto = debt()
    val debtCalls = mutableListOf<String>()

    override suspend fun studentDebt(studentId: String): StudentReceivableHistoryDto {
        debtCalls += studentId
        val snapshot = debt
        gate?.await()
        fail?.let { throw it }
        return snapshot
    }

    /** (id, khóa, lý do) của `voidPayment`; (id hóa đơn, khóa) của `remind`. */
    val voidCalls = mutableListOf<Triple<String, String, String>>()
    val remindCalls = mutableListOf<Pair<String, String>>()
    /** Mỗi lệnh ghi lấy một phần tử đầu để ném trước khi ghi; rỗng = ghi được. */
    val writeErrors = ArrayDeque<Exception>()
    /** Ghi xong rồi mất phản hồi, một lần. */
    var loseReply = false
    var writeGate: CompletableDeferred<Unit>? = null
    private val doneKeys = mutableSetOf<String>()

    override suspend fun voidPayment(id: String, key: String, body: VoidPaymentRequest) {
        voidCalls += Triple(id, key, body.reason)
        write(key) {
            debt = debt.copy(payments = debt.payments.map { if (it.id == id && it.voidedAt == null) it.copy(voidedAt = "2026-12-07T09:00:00+07:00", voidReason = body.reason) else it })
        }
    }

    override suspend fun remind(invoiceId: String, key: String) {
        remindCalls += invoiceId to key
        write(key) {
            val at = "2026-12-07T09:00:0${doneKeys.size}+07:00"
            debt = debt.copy(reminders = listOf(ReceivableReminderDto(invoiceId, "TH-$invoiceId", 2, at, "sent", at, "manual")) + debt.reminders)
        }
    }

    private suspend fun write(key: String, apply: () -> Unit) {
        writeGate?.await()
        writeErrors.removeFirstOrNull()?.let { throw it }
        if (doneKeys.add(key)) apply()
        if (loseReply) {
            loseReply = false
            throw ApiError.Timeout
        }
    }

    val invoices = mutableMapOf<String, InvoiceDto>()
    override suspend fun invoice(id: String): InvoiceDto = invoices[id] ?: throw ApiError.Network
}

private fun bucketOf(r: ReceivableRowDto) = if (r.overdueDays > 60) "over-60" else if (r.overdueDays > 30) "31-60" else "0-30"

fun debtor(n: Int, days: Int = 0) = ReceivableRowDto("s$n", "Học viên $n", listOf("Toán 9A"), 100_000, "2026-12-05", days)

fun debtInvoice(id: String, status: String = "issued", remaining: Long = 1_000_000, total: Long = 1_000_000, due: String = "2026-12-05") =
    ReceivableInvoiceDto(id, "TH-$id", "2026-11-01", status, total, total - remaining, remaining, due)

fun debt(
    net: Long = 1_000_000,
    ledger: Long = 0,
    invoices: List<ReceivableInvoiceDto> = listOf(debtInvoice("i1")),
    oldest: String? = "2026-12-05",
    days: Int = 2,
    classes: List<String> = listOf("Toán 9A"),
) = StudentReceivableHistoryDto(
    studentId = "s1",
    studentName = "Học viên 1",
    outstandingAmount = net,
    invoiceOutstandingAmount = invoices.sumOf { it.remainingAmount },
    ledgerBalanceAmount = ledger,
    oldestDueDate = oldest,
    overdueDays = days,
    tenantDunningEnabled = true,
    dunningEnabled = true,
    enrollments = classes.map { ReceivableEnrollmentDto("e-$it", "c-$it", it) },
    invoices = invoices,
)

fun debtPayment(id: String, amount: Long = 200_000, invoice: String = "i1") =
    ReceivablePaymentDto(id, invoice, amount, "cash", "2026-12-01", recordedAt = "2026-12-01T09:00:00+07:00", invoiceCode = "TH-$invoice")
