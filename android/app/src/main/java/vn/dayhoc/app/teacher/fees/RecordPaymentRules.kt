package vn.dayhoc.app.teacher.fees

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.format.toInstantOrNull
import vn.dayhoc.app.core.localdb.PaymentAttempt
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

// Luật của sheet Đánh dấu đã thu (T11a) và lần ghi chưa rõ kết quả (L11–L16c).

const val PAYMENT_AMOUNT_MAX = 100_000_000_000L
const val PAYMENT_NOTE_MAX = 300

/** Backend giữ khóa 48 giờ; quá mốc này gửi lại có thể thành khoản thu thứ hai. */
const val RESEND_WINDOW_MS = 47L * 60 * 60 * 1000

/** [note] trống thì bỏ hẳn khỏi JSON. [expectedRemainingAmount]: số còn nợ người dùng đang thấy, lệch thì server từ chối. */
@Serializable
data class RecordPaymentRequest(
    val amount: Long,
    val method: String,
    val paidOn: String,
    val note: String? = null,
    val expectedRemainingAmount: Long,
)

private val bodyJson = Json { ignoreUnknownKeys = true }

fun encodeBody(body: RecordPaymentRequest): String = bodyJson.encodeToString(RecordPaymentRequest.serializer(), body)

/** Body gửi đi luôn lấy từ chuỗi đã lưu, kể cả lần đầu: bản app sau thêm trường vẫn gửi lại y nguyên. */
fun wireBody(attempt: PaymentAttempt): JsonObject = bodyJson.parseToJsonElement(attempt.bodyJson).jsonObject

enum class PayMethod(val wire: String) { Transfer("bank_transfer"), Cash("cash") }

/** L11: cùng điều kiện với gửi lời nhắc (L20). */
fun canRecord(inv: ReceivableInvoiceDto): Boolean = canRemind(inv)

/** Ngày thu sớm nhất = ngày phát hành theo múi giờ tenant; `null` = server cũ không trả, để server kiểm. */
fun firstPayDay(inv: ReceivableInvoiceDto, zone: ZoneId): LocalDate? = inv.issuedAt?.let(::toInstantOrNull)?.atZone(zone)?.toLocalDate()

/** L15: ngày thu từ ngày phát hành tới [today] theo múi giờ tenant. */
fun canPayOn(inv: ReceivableInvoiceDto, day: LocalDate, today: LocalDate, zone: ZoneId): Boolean =
    day <= today && firstPayDay(inv, zone).let { it == null || day >= it }

enum class RecordField { Amount, PaidOn, Note }

/** Lần gửi bị từ chối vì hóa đơn vừa đổi: đang tải số mới, hoặc tải chưa được. */
enum class Reload { Loading, Failed }

/** Lỗi hiện trên nút ghi; không có lần ghi nào đang treo. */
enum class RecordError { NotSaved, RateLimited, Generic }

data class RecordForm(
    val invoice: ReceivableInvoiceDto,
    val paidOn: LocalDate,
    val full: Boolean = true,
    /** Chữ số của "Một phần". */
    val typed: String = "",
    val method: PayMethod = PayMethod.Transfer,
    val note: String = "",
    /** Đã bấm ghi khi ô tiền trống. */
    val missing: Boolean = false,
    /** Ô server báo sai. */
    val rejected: Set<RecordField> = emptySet(),
    val sending: Boolean = false,
    val error: RecordError? = null,
    val reload: Reload? = null,
    /** Hóa đơn vừa đổi nên chưa ghi; [changedFrom] = số còn nợ trước đó, `null` khi số không đổi. */
    val stale: Boolean = false,
    val changedFrom: Long? = null,
    /** Tải lại thấy hóa đơn chuyển sang chờ xác nhận chuyển khoản: giữ bản nháp, khóa nút ghi. */
    val claimPending: Boolean = false,
) {
    val amount: Long get() = if (full) invoice.remainingAmount else typed.toLongOrNull() ?: 0
    val busy: Boolean get() = sending || reload == Reload.Loading
}

/** Câu dưới ô số tiền; [blocks] = lỗi, không cho ghi. */
sealed class AmountNote(val blocks: Boolean) {
    data object Full : AmountNote(false)
    data class Short(val missing: Long) : AmountNote(false)
    data object Exact : AmountNote(false)
    /** Được phép thu thừa: báo ở banner, không báo ở ô. */
    data class Over(val excess: Long) : AmountNote(false)
    data object Required : AmountNote(true)
    data object TooLarge : AmountNote(true)
    /** L14a: phần thừa không trừ vào hóa đơn đã phát hành. */
    data object OtherOpen : AmountNote(true)
    /** L14b. */
    data class CarriedMax(val max: Long) : AmountNote(true)
    data object Invalid : AmountNote(true)
}

/** `null` = ô còn trống, chưa bấm ghi. */
fun amountNote(f: RecordForm, debt: StudentReceivableHistoryDto): AmountNote? {
    val remaining = f.invoice.remainingAmount
    return when {
        RecordField.Amount in f.rejected -> AmountNote.Invalid
        f.full -> AmountNote.Full
        f.amount == 0L -> if (f.missing) AmountNote.Required else null
        f.amount > PAYMENT_AMOUNT_MAX -> AmountNote.TooLarge
        f.amount < remaining -> AmountNote.Short(remaining - f.amount)
        f.amount == remaining -> AmountNote.Exact
        f.invoice.carriedAmount > 0 -> AmountNote.CarriedMax(remaining)
        // So tổng của server nên đúng cả khi hóa đơn kia nằm ngoài 24 hóa đơn trả về.
        debt.invoiceOutstandingAmount > remaining -> AmountNote.OtherOpen
        else -> AmountNote.Over(f.amount - remaining)
    }
}

/** Nội dung chưa gửi được: số tiền bị chặn hoặc còn ô server báo sai. */
fun recordHasProblem(f: RecordForm, debt: StudentReceivableHistoryDto): Boolean = amountNote(f, debt)?.blocks == true || f.rejected.isNotEmpty()

/** Tối đa một banner ở chân sheet; phản hồi của server thay banner nhập thừa. */
sealed interface RecordBanner {
    data class Over(val excess: Long) : RecordBanner
    data class Changed(val from: Long?, val to: Long, val excess: Long?) : RecordBanner
    data object ReloadFailed : RecordBanner
    data object ClaimPending : RecordBanner
}

fun recordBanner(f: RecordForm, debt: StudentReceivableHistoryDto): RecordBanner? {
    val excess = (amountNote(f, debt) as? AmountNote.Over)?.excess
    return when {
        f.claimPending -> RecordBanner.ClaimPending
        f.reload == Reload.Failed -> RecordBanner.ReloadFailed
        f.stale -> RecordBanner.Changed(f.changedFrom, f.invoice.remainingAmount, excess)
        excess != null -> RecordBanner.Over(excess)
        else -> null
    }
}

fun recordRequest(f: RecordForm) = RecordPaymentRequest(
    f.amount, f.method.wire, f.paidOn.toString(), f.note.trim().ifEmpty { null }, f.invoice.remainingAmount,
)

/** Số mới của hóa đơn về khi sheet đang mở: "Đủ" theo số mới, "Một phần" giữ số đã gõ. */
fun rebase(f: RecordForm, inv: ReceivableInvoiceDto): RecordForm {
    val changed = inv.remainingAmount != f.invoice.remainingAmount
    return f.copy(
        invoice = inv,
        reload = null,
        stale = f.stale || changed || f.reload != null,
        changedFrom = if (changed) f.invoice.remainingAmount else f.changedFrom,
    )
}

/** Vì sao hóa đơn không còn ghi thu được. */
enum class RecordBlock { ClaimPending, Paid, Void, Carried }

fun recordBlock(status: String?): RecordBlock? = when (status?.let(InvoiceStatus::fromWire)) {
    InvoiceStatus.PendingConfirmation -> RecordBlock.ClaimPending
    InvoiceStatus.Paid -> RecordBlock.Paid
    InvoiceStatus.Void -> RecordBlock.Void
    // Chưa trả đủ mà hết còn nợ: phần còn lại đã sang hóa đơn kỳ sau.
    InvoiceStatus.Issued, InvoiceStatus.PartiallyPaid -> RecordBlock.Carried
    InvoiceStatus.Draft, null -> null
}

/**
 * Server đã trả lời dứt khoát là không ghi. 4xx không có mã đọc được (proxy, wifi công cộng), 5xx, mất mạng, 2xx không
 * giải mã được, `IDEMPOTENCY_IN_PROGRESS` → `null`: chưa rõ kết quả, phải giữ dấu. Không dùng [ApiError.retryable]: nó coi 4xx không mã là dứt khoát.
 */
private fun refusal(e: ApiError): ApiError.Http? =
    (e as? ApiError.Http)?.takeIf { it.httpStatus in 400..499 && it.code.isNotEmpty() && it.code != ApiError.IDEMPOTENCY_IN_PROGRESS }

private const val INVOICE_NOT_PAYABLE = "INVOICE_NOT_PAYABLE"
private const val CLAIM_PENDING = "claim_pending"

/** Lần gửi đầu bị từ chối hẳn: không ghi gì, xóa dấu. */
sealed interface RecordRejection {
    /** Số còn nợ đã khác: giữ sheet, tải số mới. */
    data object Stale : RecordRejection
    /** [why] `null` khi server không cho biết trạng thái. */
    data class Blocked(val why: RecordBlock?) : RecordRejection
    data object Gone : RecordRejection
    data class Fields(val fields: Set<RecordField>) : RecordRejection
    data class Failed(val error: RecordError) : RecordRejection
}

/** `null` = chưa rõ kết quả. */
fun recordRejection(e: ApiError): RecordRejection? {
    val http = refusal(e) ?: return null
    val fields = http.errors.keys.mapNotNull {
        when (it) {
            "amount" -> RecordField.Amount
            "paidOn" -> RecordField.PaidOn
            "note" -> RecordField.Note
            else -> null
        }
    }.toSet()
    return when {
        http.code == ApiError.CONFLICT_STALE ->
            if (http.detailString("reason") == CLAIM_PENDING) RecordRejection.Blocked(RecordBlock.ClaimPending) else RecordRejection.Stale
        http.code == INVOICE_NOT_PAYABLE -> RecordRejection.Blocked(recordBlock(http.detailString("status")))
        http.httpStatus == 404 -> RecordRejection.Gone
        http.code == ApiError.VALIDATION_FAILED && fields.isNotEmpty() -> RecordRejection.Fields(fields)
        http.httpStatus == 429 -> RecordRejection.Failed(RecordError.RateLimited)
        else -> RecordRejection.Failed(RecordError.Generic)
    }
}

/** Kết quả của lần gửi lại chưa thành công; dấu luôn còn. */
sealed interface ResendProblem {
    /** [to] `null` khi server không cho biết. */
    data class RemainingChanged(val from: Long, val to: Long?) : ResendProblem
    data class Blocked(val why: RecordBlock) : ResendProblem
    data object Gone : ResendProblem
    data object Other : ResendProblem
    data object RateLimited : ResendProblem
    data object InProgress : ResendProblem
}

/** Server không nhận: dẫn sang mục Khoản thu. Hai loại kia chỉ cần đợi rồi gửi lại. */
val ResendProblem.refused: Boolean get() = this != ResendProblem.RateLimited && this != ResendProblem.InProgress

/** `null` = lại mất phản hồi, vẫn như trước. */
fun resendProblem(e: ApiError, body: RecordPaymentRequest): ResendProblem? {
    if ((e as? ApiError.Http)?.code == ApiError.IDEMPOTENCY_IN_PROGRESS) return ResendProblem.InProgress
    return when (val r = recordRejection(e)) {
        null -> null
        RecordRejection.Stale ->
            ResendProblem.RemainingChanged(body.expectedRemainingAmount, ((e as ApiError.Http).details["remainingAmount"] as? JsonPrimitive)?.longOrNull)
        is RecordRejection.Blocked -> r.why?.let(ResendProblem::Blocked) ?: ResendProblem.Other
        RecordRejection.Gone -> ResendProblem.Gone
        RecordRejection.Failed(RecordError.RateLimited) -> ResendProblem.RateLimited
        else -> ResendProblem.Other
    }
}

/** Đồng hồ máy lùi trước lần gửi đầu thì không tính được đã qua bao lâu: không cho gửi lại. */
// shortcut: tin đồng hồ máy, chỉnh lùi sau lần gửi đầu thì có thể gửi lại khi server đã quên khóa (48 giờ); cần chặt hơn thì so giờ server.
fun canResend(createdAt: Long, now: Long): Boolean = now - createdAt in 0 until RESEND_WINDOW_MS

/** Lần ghi chưa rõ kết quả, như màn hiện. [resendable] tính lúc đọc và tính lại khi bấm gửi. */
data class UnsureAttempt(val mark: PaymentAttempt, val body: RecordPaymentRequest, val resendable: Boolean, val problem: ResendProblem? = null)

fun unsureAttempt(mark: PaymentAttempt, now: Long) =
    UnsureAttempt(mark, bodyJson.decodeFromString(RecordPaymentRequest.serializer(), mark.bodyJson), canResend(mark.createdAt, now))
