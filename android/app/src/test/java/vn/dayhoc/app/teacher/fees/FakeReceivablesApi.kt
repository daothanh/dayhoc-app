package vn.dayhoc.app.teacher.fees

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import vn.dayhoc.app.core.localdb.PaymentAttempt
import vn.dayhoc.app.core.localdb.PaymentAttemptStore
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.classes.DunningRequest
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

    /** (id ghi danh, bật) của `setDunning`; [dunningErrors] theo id ghi danh, ném mỗi lần gọi. */
    val dunningCalls = mutableListOf<Pair<String, Boolean>>()
    val dunningErrors = mutableMapOf<String, ApiError>()
    var dunningGate: CompletableDeferred<Unit>? = null

    override suspend fun setDunning(enrollmentId: String, body: DunningRequest) {
        dunningCalls += enrollmentId to body.enabled
        dunningGate?.await()
        dunningErrors[enrollmentId]?.let { throw it }
        val list = debt.enrollments.map { if (it.enrollmentId == enrollmentId) it.copy(dunningEnabled = body.enabled) else it }
        debt = debt.copy(enrollments = list, dunningEnabled = list.any { it.dunningEnabled })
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

    /** (id hóa đơn, khóa, body) của `recordPayment`. */
    val recordCalls = mutableListOf<Triple<String, String, JsonObject>>()

    /** Như server: phát lại khóa cũ trước mọi kiểm tra, rồi so `expectedRemainingAmount`. */
    override suspend fun recordPayment(invoiceId: String, key: String, body: JsonObject): PaymentResultDto {
        recordCalls += Triple(invoiceId, key, body)
        val id = "pay-$key"
        val inv = debt.invoices.first { it.id == invoiceId }
        val expected = body.getValue("expectedRemainingAmount").jsonPrimitive.long
        if (key !in doneKeys && writeErrors.isEmpty() && expected != inv.remainingAmount) {
            throw ApiError.Http("CONFLICT_STALE", 409, JsonObject(mapOf("reason" to JsonPrimitive("remaining_changed"), "remainingAmount" to JsonPrimitive(inv.remainingAmount))))
        }
        write(key) {
            pay(invoiceId, id, body.getValue("amount").jsonPrimitive.long)
        }
        return PaymentResultDto(RecordedPaymentDto(id))
    }

    /** Lần gửi thứ [call] tới server sau khi app đã bị tắt. */
    fun land(call: Int) {
        val (invoiceId, key, body) = recordCalls[call]
        if (doneKeys.add(key)) pay(invoiceId, "pay-$key", body.getValue("amount").jsonPrimitive.long)
    }

    /** Khoản thu vào sổ (từ app này hoặc máy khác). */
    fun pay(invoiceId: String, id: String, amount: Long) {
        val inv = debt.invoices.first { it.id == invoiceId }
        val left = (inv.remainingAmount - amount).coerceAtLeast(0)
        debt = debt.copy(
            outstandingAmount = (debt.outstandingAmount - amount).coerceAtLeast(0),
            invoiceOutstandingAmount = debt.invoiceOutstandingAmount - inv.remainingAmount + left,
            invoices = debt.invoices.map { if (it.id == invoiceId) it.copy(status = if (left == 0L) "paid" else "partially_paid", paidAmount = it.paidAmount + amount, remainingAmount = left) else it },
            payments = listOf(debtPayment(id, amount, invoiceId)) + debt.payments,
        )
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

val VN: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")

/** 07/12/2026 09:00 giờ Việt Nam; chỉnh [now] để tua thời gian. */
class TestClock(var now: Instant = Instant.parse("2026-12-07T02:00:00Z")) : Clock() {
    override fun getZone(): ZoneId = VN
    override fun withZone(zone: ZoneId): Clock = error("không dùng")
    override fun instant(): Instant = now
    fun advance(d: Duration) { now += d }
}

val OWNER = OutboxOwner("u1", "t1")

/** CSDL trên máy: sống lâu hơn ViewModel. */
class MemoryAttempts : PaymentAttemptStore {
    val rows = mutableListOf<Pair<OutboxOwner, PaymentAttempt>>()
    var readError: Exception? = null
    var addError: Exception? = null
    var removeError: Exception? = null

    override suspend fun paymentAttempts(owner: OutboxOwner, studentId: String): List<PaymentAttempt> {
        readError?.let { throw it }
        return rows.filter { it.first == owner && it.second.studentId == studentId }.map { it.second }
    }

    override suspend fun addPaymentAttempt(owner: OutboxOwner, attempt: PaymentAttempt) {
        addError?.let { throw it }
        check(rows.none { it.first == owner && it.second.invoiceId == attempt.invoiceId }) { "đã có dấu" }
        rows += owner to attempt
    }

    override suspend fun removePaymentAttempt(idempotencyKey: String) {
        removeError?.let { throw it }
        rows.removeAll { it.second.idempotencyKey == idempotencyKey }
    }
}

fun debtViewModel(api: ReceivablesApi, store: PaymentAttemptStore = MemoryAttempts(), clock: Clock = TestClock(), owner: suspend () -> OutboxOwner? = { OWNER }) =
    StudentDebtViewModel(api, "s1", store, owner, clock)
