package vn.dayhoc.app.teacher.payout

import java.text.Normalizer
import java.util.Locale
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.teacher.classes.fold

const val MAX_PAYOUT_ACCOUNTS = 5
const val MAX_ACCOUNT_NAME = 50

/** Nội dung đang nhập; chỉ trong bộ nhớ, không lưu bền. */
data class PayoutForm(val bankBin: String? = null, val accountNo: String = "", val accountName: String = "") {
    override fun toString() = "PayoutForm"
}

enum class PayoutField { Bank, Number, Name }

/** Chỉ bỏ khoảng trắng. Ký tự khác giữ lại để báo lỗi: tự bỏ đi có thể thành một số sai mà vẫn đúng định dạng. */
fun cleanAccountNo(input: String): String = input.filterNot { it.isWhitespace() || it == '\u00A0' }

/** Viết hoa, bỏ dấu, gộp khoảng trắng như ngân hàng ghi. */
fun cleanAccountName(input: String): String =
    Normalizer.normalize(input, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('đ', 'd').replace('Đ', 'D')
        .replace(Regex("\\s+"), " ").trim().uppercase(Locale.ROOT).take(MAX_ACCOUNT_NAME)

/** Một ký tự khi đang gõ: ô chỉ đổi cách hiện, không đổi chữ trong bộ gõ (đổi giữa chừng làm hỏng Telex). */
fun plainUpper(c: Char): Char = cleanAccountName(c.toString()).singleOrNull() ?: c

fun isAccountNoValid(no: String): Boolean = no.length in 6..19 && no.all { it in '0'..'9' }

/** Đổi sang ngân hàng khác thì xóa số cũ: số của ngân hàng này không dùng cho ngân hàng kia. */
fun pickBank(form: PayoutForm, bin: String): PayoutForm =
    if (form.bankBin != null && form.bankBin != bin) form.copy(bankBin = bin, accountNo = "") else form.copy(bankBin = bin)

private fun bankChanged(form: PayoutForm, editing: PayoutAccountDto) = form.bankBin != editing.bankBin

fun nameChanged(form: PayoutForm, editing: PayoutAccountDto) = cleanAccountName(form.accountName) != editing.accountName

/** Sửa [editing] có đổi nơi nhận tiền không: phải xem lại và nhập mã. */
fun changesTarget(form: PayoutForm, editing: PayoutAccountDto): Boolean = bankChanged(form, editing) || form.accountNo.isNotEmpty()

/** Có nội dung sẽ mất khi thoát. [editing] `null` = đang thêm. */
fun isDirty(form: PayoutForm, editing: PayoutAccountDto?): Boolean =
    if (editing == null) form != PayoutForm() else changesTarget(form, editing) || nameChanged(form, editing)

/** Sửa mà đổi ngân hàng thì phải nhập lại số; không đổi thì để trống là giữ số cũ. */
fun numberRequired(form: PayoutForm, editing: PayoutAccountDto?): Boolean = editing == null || bankChanged(form, editing)

/** Các ô sai theo thứ tự trên màn. */
fun invalidFields(form: PayoutForm, editing: PayoutAccountDto?): List<PayoutField> = buildList {
    if (form.bankBin == null) add(PayoutField.Bank)
    if ((numberRequired(form, editing) || form.accountNo.isNotEmpty()) && !isAccountNoValid(form.accountNo)) add(PayoutField.Number)
    if (cleanAccountName(form.accountName).isEmpty()) add(PayoutField.Name)
}

/**
 * Đổi số hoặc ngân hàng thì gửi đủ bộ như màn xem lại, kể cả trường không đổi: máy khác có thể vừa sửa,
 * gửi thiếu là server ghép số mới với ngân hàng người dùng chưa duyệt. Chỉ đổi tên thì chỉ gửi tên.
 */
fun editBody(form: PayoutForm, editing: PayoutAccountDto, otp: String?): UpdatePayoutRequest {
    val name = cleanAccountName(form.accountName)
    return if (changesTarget(form, editing)) UpdatePayoutRequest(form.bankBin, form.accountNo, name, otpCode = otp)
    else UpdatePayoutRequest(accountName = name)
}

fun last4(masked: String): String = masked.takeLast(4)

/** Tách nhóm 4 chỉ để hiển thị. */
fun groupAccountNo(no: String): String = no.chunked(4).joinToString(" ")

/** TalkBack đọc từng chữ số. */
fun spellDigits(no: String): String = no.toList().joinToString(" ")

/** Chỉ ngân hàng nhận được chuyển khoản VietQR; tìm không phân biệt dấu ở cả hai tên. */
fun searchBanks(banks: List<BankDto>, query: String): List<BankDto> {
    val q = fold(query.trim())
    return banks.filter { it.transferSupported && (fold(it.shortName).contains(q) || fold(it.name).contains(q)) }
}

/** Tài khoản server đưa lên thay khi xóa [id]: cũ nhất còn lại. `null` khi [id] không phải tài khoản chính hoặc là cái cuối. */
fun successorOf(items: List<PayoutAccountDto>, id: String): PayoutAccountDto? =
    if (items.any { it.id == id && it.isPrimary }) items.firstOrNull { it.id != id } else null
