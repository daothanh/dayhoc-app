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
