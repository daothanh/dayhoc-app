package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.CompletableDeferred
import vn.dayhoc.app.core.network.ApiError

/** Dữ liệu giả rõ ràng (repo public): tên "Học viên N", số tiền tròn. */
class FakeFeesApi : FeesApi {
    var periods: List<BillingPeriodDto> = listOf(period())
    /** Kỳ cũ hơn 12 kỳ gần nhất: chỉ lấy được theo id. */
    var olderPeriods: List<BillingPeriodDto> = emptyList()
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

    /** Bản nháp của kỳ khi tìm hóa đơn thay thế (`pageSize` 100), theo id kỳ; lần gọi ghi ở [draftCalls]. */
    val drafts = mutableMapOf<String, List<InvoiceSummaryDto>>()
    val draftCalls = mutableListOf<Pair<String, String?>>()
    var failDrafts: Exception? = null
    var draftsGate: CompletableDeferred<Unit>? = null

    /** Số tính lại của kỳ; `null` = như danh sách kỳ. */
    var totals: BillingPeriodDto? = null
    val totalsCalls = mutableListOf<String>()
    var failTotals: Exception? = null
    var totalsGate: CompletableDeferred<Unit>? = null

    override suspend fun periodTotals(id: String, pageSize: Int): BillingPeriodDto {
        totalsCalls += id
        val snapshot = totals ?: (periods + olderPeriods).firstOrNull { it.id == id } ?: throw ApiError.Http("NOT_FOUND", 404)
        totalsGate?.await()
        failTotals?.let { throw it }
        return snapshot
    }

    override suspend fun period(id: String, page: Int, status: String?, pageSize: Int): BillingPeriodDetailDto {
        if (pageSize == FeesApi.MAX_PAGE_SIZE) {
            draftCalls += id to status
            val snapshot = drafts[id].orEmpty()
            draftsGate?.await()
            failDrafts?.let { throw it }
            return BillingPeriodDetailDto(InvoicePage(snapshot, snapshot.size, page))
        }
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

    /** Hóa đơn khác [detail] (hóa đơn đã hủy mà nó thay thế), theo id. */
    val others = mutableMapOf<String, InvoiceDto>()
    val otherCalls = mutableListOf<String>()
    var failOther: Exception? = null
    var otherGate: CompletableDeferred<Unit>? = null
    val issuePeriods = mutableListOf<String>()

    override suspend fun invoice(id: String): InvoiceDto {
        others[id]?.let { other ->
            otherCalls += id
            otherGate?.await()
            failOther?.let { throw it }
            return other
        }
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
        if (next is VoidResultDto) return next
        val replacement = if (body.createReplacementDraft) "b1" else null
        detail = detail.copy(
            status = "void", remainingAmount = 0, voidedAt = "2026-12-02T09:00:00+07:00", voidReason = body.reason, replacementInvoiceId = replacement,
        )
        return VoidResultDto(detail, replacement)
    }

    override suspend fun issue(id: String, key: String, body: IssueRequest): IssueResultDto {
        issuePeriods += id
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

/** Hóa đơn cũ 800.000 đ (8 buổi), đã hủy, thay bằng `i0`. */
fun originalInvoice(extra: List<InvoiceLineDto> = emptyList()) = detailInvoice(
    status = "void",
    lines = (1..8).map { line("o$it", "session", 100_000, date = "2026-12-0$it", cls = "Toán 9A") } + extra,
).copy(id = "a0", periodMonth = "2026-12-01", totalAmount = 800_000 + extra.sumOf { it.amount }, dueDate = "2027-01-10", replacementInvoiceId = "i0")

/** Hóa đơn thay thế `i0` còn nháp; tổng = max(0, Σ dòng) như server. */
fun replacementInvoice(vararg lines: InvoiceLineDto = arrayOf(line("s", "session", 700_000))) = detailInvoice(lines = lines.toList()).copy(
    periodMonth = "2026-12-01",
    totalAmount = lines.sumOf { it.amount }.coerceAtLeast(0),
    dueDate = "2027-01-10",
    periodId = "p-old",
    replacesInvoiceId = "a0",
)
