package vn.dayhoc.app.teacher.fees

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import vn.dayhoc.app.core.files.ImageLoader
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.classes.PaymentActorDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

/** 20:14 06/12/2026 giờ Việt Nam. Dữ liệu giả rõ ràng (repo public). */
fun claim(id: String = "c1", status: String = "pending", amount: Long = 1_200_000) = ClaimDto(
    id, status, amount, "Lời nhắn giả", "file-$id", PaymentActorDto("p1", "Phụ huynh Một"), "2026-12-06T13:14:00Z",
)

/** Một hóa đơn `i0`, các lần báo của nó, công nợ của học sinh. Xử lý như server: mỗi lần báo một lần. */
class FakeTransferClaimApi(claimed: Long = 1_200_000, val total: Long = 1_200_000, other: Long = 0) : TransferClaimApi {
    var claims = listOf(claim(amount = claimed))
    var bill = detailInvoice("pending_confirmation").copy(studentId = "s1", totalAmount = total, remainingAmount = total, issuedAt = "2026-12-01T02:00:00Z")
    var classes = listOf("Toán 9A")
    var otherDebt = other
    var payments = emptyList<ReceivablePaymentDto>()

    /** Lỗi của mọi lần tải; [debtFail], [paymentsFail] chỉ của phần đó. */
    var fail: ApiError? = null
    var debtFail: ApiError? = null
    var paymentsFail: ApiError? = null
    /** Khác `null`: `claims` chụp dữ liệu lúc gọi rồi chờ. */
    var gate: CompletableDeferred<Unit>? = null
    /** Như [gate], cho `studentDebt`. */
    var debtGate: CompletableDeferred<Unit>? = null

    /** Lần báo chờ của cả tenant, mới trước. */
    var pending = emptyList<PendingClaimDto>()
    val pendingPages = mutableListOf<Int>()
    /** Chạy sau khi trả mỗi trang: danh sách đổi giữa hai trang. */
    var afterPage: (Int) -> Unit = {}

    override suspend fun pendingClaims(page: Int, status: String, pageSize: Int): PendingClaimPageDto {
        check(status == "pending")
        pendingPages += page
        val reply = PendingClaimPageDto(pending.drop((page - 1) * pageSize).take(pageSize), pending.size)
        gate?.await()
        fail?.let { throw it }
        afterPage(page)
        return reply
    }

    val calls = mutableListOf<Triple<String, String, ResolveClaimRequest>>()
    /** Mỗi lần gửi lấy một phần tử để ném trước khi xử lý. */
    val errors = ArrayDeque<Exception>()
    /** Xử lý xong rồi mất phản hồi, một lần. */
    var lostWith: Exception? = null
    var sendGate: CompletableDeferred<Unit>? = null

    override suspend fun claims(invoiceId: String): ClaimListDto {
        val snapshot = claims
        gate?.await()
        fail?.let { throw it }
        return ClaimListDto(snapshot)
    }

    override suspend fun invoice(id: String): InvoiceDto {
        fail?.let { throw it }
        return bill
    }

    override suspend fun studentDebt(studentId: String): StudentReceivableHistoryDto {
        debtGate?.await()
        (fail ?: debtFail)?.let { throw it }
        val open = listOf(debtInvoice("i0", bill.status, bill.remainingAmount, total).copy(carriedAmount = bill.carriedAmount, issuedAt = bill.issuedAt)) +
            if (otherDebt > 0) listOf(debtInvoice("i9", remaining = otherDebt, total = otherDebt)) else emptyList()
        return debt(net = open.sumOf { it.remainingAmount }, invoices = open.filter { it.remainingAmount > 0 }, classes = classes)
    }

    override suspend fun payments(invoiceId: String): PaymentListDto {
        (fail ?: paymentsFail)?.let { throw it }
        return PaymentListDto(payments)
    }

    override suspend fun resolve(claimId: String, key: String, body: ResolveClaimRequest): ResolveClaimResultDto {
        calls += Triple(claimId, key, body)
        sendGate?.await()
        errors.removeFirstOrNull()?.let { throw it }
        apply(claimId, body)
        lostWith?.let { lostWith = null; throw it }
        return ResolveClaimResultDto(ResolvedClaimDto(claims.first { it.id == claimId }.status))
    }

    /** Lần báo được xử lý, từ app này hoặc máy khác. */
    fun apply(claimId: String, body: ResolveClaimRequest) {
        val c = claims.first { it.id == claimId }
        if (c.status != "pending") throw ApiError.Http("CONFLICT_STALE", 409)
        val by = PaymentActorDto("t1", "Giáo viên Một")
        if (body.decision == "confirm") {
            if (bill.remainingAmount == 0L) {
                throw ApiError.Http("INVOICE_NOT_PAYABLE", 409, JsonObject(mapOf("status" to JsonPrimitive(bill.status), "remainingAmount" to JsonPrimitive(0))))
            }
            val amount = checkNotNull(body.amount)
            val left = (bill.remainingAmount - amount).coerceAtLeast(0)
            payments = listOf(debtPayment("pay-$claimId", amount, "i0").copy(method = "bank_transfer", paidOn = checkNotNull(body.paidOn)))
            bill = bill.copy(status = if (left == 0L) "paid" else "partially_paid", paidAmount = bill.paidAmount + amount, remainingAmount = left)
        } else if (bill.status == "pending_confirmation") {
            bill = bill.copy(status = "issued")
        }
        val done = c.copy(
            status = if (body.decision == "confirm") "confirmed" else "rejected",
            resolvedAt = "2026-12-07T02:00:00Z",
            resolvedBy = by,
            rejectReason = body.reason,
            paymentId = if (body.decision == "confirm") "pay-$claimId" else null,
        )
        claims = claims.map { if (it.id == claimId) done else it }
    }
}

/** Ảnh giả: lấy một lỗi ở đầu [errors] để ném, hết lỗi thì trả ảnh. */
class FakeImages : ImageLoader {
    val calls = mutableListOf<String>()
    val errors = ArrayDeque<Exception>()

    override suspend fun load(fileId: String): ImageBitmap {
        calls += fileId
        errors.removeFirstOrNull()?.let { throw it }
        return BlankImage
    }
}

/** `ImageBitmap()` cần Android thật. */
private object BlankImage : ImageBitmap {
    override val width = 1
    override val height = 1
    override val colorSpace get() = androidx.compose.ui.graphics.colorspace.ColorSpaces.Srgb
    override val hasAlpha = false
    override val config = androidx.compose.ui.graphics.ImageBitmapConfig.Argb8888
    override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) = Unit
    override fun prepareToDraw() = Unit
}
