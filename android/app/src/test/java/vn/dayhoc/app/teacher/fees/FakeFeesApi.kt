package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.CompletableDeferred

/** Dữ liệu giả rõ ràng (repo public): tên "Học viên N", số tiền tròn. */
class FakeFeesApi : FeesApi {
    var periods: List<BillingPeriodDto> = listOf(period())
    var invoiceTotal = 3
    var periodsCalls = 0
    val detailCalls = mutableListOf<Pair<Int, String?>>()
    /** Mỗi lần `issue` lấy một phần tử đầu: kết quả hoặc lỗi để ném. */
    val issueQueue = ArrayDeque<Any>()
    val issueKeys = mutableListOf<String>()
    val issueBodies = mutableListOf<IssueRequest>()
    var failPeriods: Exception? = null
    var failDetail: Exception? = null
    /** Khác `null`: lời gọi tương ứng chờ tới khi hoàn tất (giữ request "đang bay"). */
    var periodsGate: CompletableDeferred<Unit>? = null
    var detailGate: CompletableDeferred<Unit>? = null

    override suspend fun periods(page: Int, pageSize: Int): BillingPeriodPage {
        periodsCalls++
        periodsGate?.await()
        failPeriods?.let { throw it }
        return BillingPeriodPage(periods, periods.size)
    }

    override suspend fun period(id: String, page: Int, status: String?, pageSize: Int): BillingPeriodDetailDto {
        detailCalls += page to status
        detailGate?.await()
        failDetail?.let { throw it }
        val from = (page - 1) * pageSize
        val items = (from until minOf(from + pageSize, invoiceTotal)).map { invoice("i$it", "Học viên $it", status ?: "draft") }
        return BillingPeriodDetailDto(InvoicePage(items, invoiceTotal, page))
    }

    var detail: InvoiceDto = detailInvoice()
    var detailCallsById = 0
    var failInvoice: Exception? = null
    /** Khác `null`: `invoice` chụp dữ liệu lúc gọi rồi chờ (GET cũ về muộn). */
    var invoiceGate: CompletableDeferred<Unit>? = null
    /** Mỗi lần `adjust` / `voidInvoice` lấy một phần tử đầu: kết quả hoặc lỗi để ném; rỗng = thành công mặc định. */
    val adjustQueue = ArrayDeque<Any>()
    val adjustKeys = mutableListOf<String>()
    val adjustBodies = mutableListOf<AdjustmentRequest>()
    val voidQueue = ArrayDeque<Any>()
    val voidKeys = mutableListOf<String>()
    val voidBodies = mutableListOf<VoidRequest>()

    override suspend fun invoice(id: String): InvoiceDto {
        detailCallsById++
        val snapshot = detail
        invoiceGate?.await()
        failInvoice?.let { throw it }
        return snapshot
    }

    override suspend fun adjust(id: String, key: String, body: AdjustmentRequest): InvoiceDto {
        adjustKeys += key
        adjustBodies += body
        val next = adjustQueue.removeFirstOrNull()
        if (next is Exception) throw next
        detail = next as? InvoiceDto ?: detail.copy(
            totalAmount = detail.totalAmount + body.amount,
            lines = detail.lines + line("a${adjustBodies.size}", body.kind, body.amount, reason = body.adjustmentReason),
        )
        return detail
    }

    override suspend fun voidInvoice(id: String, key: String, body: VoidRequest): VoidResultDto {
        voidKeys += key
        voidBodies += body
        val next = voidQueue.removeFirstOrNull()
        if (next is Exception) throw next
        detail = detail.copy(status = "void", remainingAmount = 0, voidedAt = "2026-12-02T09:00:00+07:00", voidReason = body.reason)
        return VoidResultDto(detail)
    }

    override suspend fun issue(id: String, key: String, body: IssueRequest): IssueResultDto {
        issueKeys += key
        issueBodies += body
        return when (val next = issueQueue.removeFirstOrNull() ?: IssueResultDto(3, emptyList(), 3_000_000)) {
            is Exception -> throw next
            else -> next as IssueResultDto
        }
    }
}

fun period(status: String = "drafting", draftCount: Int = 3, issuedCount: Int = 0) = BillingPeriodDto(
    id = "p1",
    periodMonth = "2026-11-01",
    closeDate = "2026-11-30",
    dueDate = "2026-12-05",
    status = status,
    draftCount = draftCount,
    issuedCount = issuedCount,
    draftTotalAmount = draftCount * 1_000_000L,
    issuedTotalAmount = issuedCount * 1_000_000L,
)

fun invoice(id: String, name: String, status: String = "draft") = InvoiceSummaryDto(id, null, status, "s-$id", name, 1_000_000)

fun line(id: String, kind: String, amount: Long, charged: Boolean = true, notCharged: String? = null, date: String? = null, cls: String? = null, reason: String? = null) =
    InvoiceLineDto(id, kind, "Dòng $id", amount, charged, notCharged, date, cls, reason)

/** Bản nháp 11/2026: 7 buổi Toán 9A (1 buổi vắng có phép không tính). */
fun detailInvoice(status: String = "draft", paid: Long = 0, lines: List<InvoiceLineDto>? = null) = InvoiceDto(
    id = "i0",
    periodMonth = "2026-11-01",
    code = if (status == "draft") null else "TH-25K7Q9",
    status = status,
    studentName = "Học viên Một",
    totalAmount = 1_200_000,
    paidAmount = paid,
    remainingAmount = if (status == "draft" || status == "void") 0 else 1_200_000 - paid,
    dueDate = "2026-12-05",
    lines = lines ?: (1..7).map { i ->
        if (i == 2) line("s$i", "session", 0, charged = false, notCharged = "excused_not_charged", date = "2026-11-0$i", cls = "Toán 9A")
        else line("s$i", "session", 200_000, date = "2026-11-0$i", cls = "Toán 9A")
    },
)
