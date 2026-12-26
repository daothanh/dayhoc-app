package vn.dayhoc.app.teacher.classes

import java.time.YearMonth
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import vn.dayhoc.app.R
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.teacher.onboarding.FeeTypes

const val MAX_DISCOUNTS = 5
const val DISCOUNT_NAME_MAX = 100
const val DISCOUNT_AMOUNT_MAX = 1_000_000_000L
const val PERCENT = "percent"

/** Form [T07e]. [chargeExcused], [chargeUnexcused] `null` = như lớp; [amount] là chữ số, trống = giá lớp. */
data class FeeEdit(
    val amount: String = "",
    val chargeExcused: Boolean? = null,
    val chargeUnexcused: Boolean? = null,
    val discounts: List<FeeDiscountDto> = emptyList(),
) {
    val custom get() = this != FeeEdit()
}

fun overrideOf(e: StudentProfileEnrollmentDto): FeeOverrideDto = e.feeOverride ?: FeeOverrideDto(feeAmount = e.feeOverrideAmount)

fun feeEditOf(o: FeeOverrideDto) = FeeEdit(o.feeAmount?.toString().orEmpty(), o.chargeExcused, o.chargeUnexcused, o.discounts)

/**
 * Sửa được khi lớp đã có học phí. Server chưa trả `classFeeRules` là bản chưa có `dryRun`: "xem trước" ở đó sẽ ghi thật, và
 * thiếu cả `feeOverride` nên lưu sẽ xóa giảm trừ đang có.
 */
fun canEditFee(e: StudentProfileEnrollmentDto) = e.leftOn == null && e.feeType != null && e.classFeeAmount != null && e.classFeeRules != null

/** Máy khác vừa đổi học phí của lớp hoặc mức riêng của em so với [base]. Thấy đúng bản [lost] của lần lưu mất phản hồi thì không phải. */
fun feeChangedElsewhere(base: StudentProfileEnrollmentDto, fresh: StudentProfileEnrollmentDto, lost: FeeOverrideDto?) =
    base.feeType != fresh.feeType || base.classFeeAmount != fresh.classFeeAmount || base.classFeeRules != fresh.classFeeRules ||
        overrideOf(fresh).let { it != overrideOf(base) && it != lost }

/** Mức riêng sau khi sửa: trường form không có (số đợt, trừ buổi hủy) giữ nguyên từ [base] (D2-38). */
fun overrideAfter(base: FeeOverrideDto, e: FeeEdit) =
    base.copy(feeAmount = e.amount.toLongOrNull(), chargeExcused = e.chargeExcused, chargeUnexcused = e.chargeUnexcused, discounts = e.discounts)

/** Body `PUT`: thay cả bộ, trường `null` thì bỏ (= như lớp). */
fun feeOverrideBody(o: FeeOverrideDto, dryRun: Boolean = false): JsonObject = buildJsonObject {
    o.feeAmount?.let { put("feeAmount", it) }
    o.chargeExcused?.let { put("chargeExcused", it) }
    o.chargeUnexcused?.let { put("chargeUnexcused", it) }
    o.deductCancelled?.let { put("deductCancelled", it) }
    o.installments?.let { put("installments", it) }
    putJsonArray("discounts") {
        o.discounts.forEach { d ->
            addJsonObject {
                put("kind", d.kind)
                put("description", d.description)
                d.percent?.let { put("percent", it) }
                d.amount?.let { put("amount", it) }
            }
        }
    }
    if (dryRun) put("dryRun", true)
}

/** Nhập 0: muốn miễn phí thì phải dùng giảm trừ 100%. */
fun feeAmountWrong(e: FeeEdit) = e.amount.isNotEmpty() && e.amount.toLongOrNull().let { it == null || it <= 0 }

/** Gạt về giống lớp thì là "như lớp". */
fun ruleAfter(on: Boolean, classRule: Boolean): Boolean? = on.takeIf { it != classRule }

data class DiscountDraft(val name: String = "", val percent: Boolean = true, val value: String = "", val showErrors: Boolean = false) {
    val nameWrong get() = name.isBlank()
    val valueWrong get() = (value.toLongOrNull() ?: 0) !in 1..(if (percent) 100 else DISCOUNT_AMOUNT_MAX)
}

fun discountOf(d: DiscountDraft): FeeDiscountDto? = when {
    d.nameWrong || d.valueWrong -> null
    d.percent -> FeeDiscountDto(PERCENT, d.name.trim(), percent = d.value.toInt())
    else -> FeeDiscountDto("amount", d.name.trim(), amount = d.value.toLong())
}

/**
 * Khối "SAU GIẢM": tiền mỗi buổi, mỗi tháng hoặc mỗi đợt. [monthlyOff]: lớp theo buổi có giảm số tiền thì trừ thêm mỗi tháng.
 * [free]: lớp này không thu.
 */
data class FeeAfter(val base: Long, val amount: Long, val monthlyOff: Long, val free: Boolean) {
    val odd get() = amount % 1_000 != 0L
}

private fun round1000(x: Long) = (x + 500) / 1_000 * 1_000

/** Như `calculateInvoice` của server: mỗi dòng % tính trên học phí gốc, trừ lần lượt, không quá phần còn lại. */
fun feeAfter(e: StudentProfileEnrollmentDto, o: FeeOverrideDto): FeeAfter {
    val fee = o.feeAmount ?: e.classFeeAmount ?: 0
    val perSession = e.feeType != FeeTypes.MONTHLY && e.feeType != FeeTypes.COURSE
    val parts = if (e.feeType == FeeTypes.COURSE) (o.installments ?: e.classFeeRules?.installments ?: 1).coerceAtLeast(1) else 1
    val base = if (parts == 1) fee else minOf(round1000(fee / parts), fee)
    var room = base
    for (d in o.discounts) {
        val percent = d.percent
        val off = when {
            percent == 100 -> base
            percent != null && perSession -> (base * percent + 50) / 100
            // Chia một lần để không làm tròn hai lượt.
            percent != null -> (base * percent + 50_000) / 100_000 * 1_000
            perSession -> 0
            else -> d.amount ?: 0
        }
        room -= minOf(off, room)
    }
    return FeeAfter(
        base,
        room,
        monthlyOff = if (perSession) o.discounts.sumOf { it.amount ?: 0 } else 0,
        // Các đợt lệch nhau vì làm tròn: giảm bằng số tiền chưa chắc phủ hết đợt cuối.
        free = room == 0L && (e.feeType != FeeTypes.COURSE || o.discounts.sumOf { it.percent ?: 0 } >= 100),
    )
}

/** Kỳ giảm số tiền: tháng, hoặc đợt với lớp trọn khóa. */
private fun discountUnit(feeType: String?) = if (feeType == FeeTypes.COURSE) R.string.fee_override_unit_installment else R.string.student_fee_unit_monthly

private fun ruleText(on: Boolean, excused: Boolean) = when {
    excused -> if (on) R.string.fee_override_excused_on else R.string.fee_override_excused_off
    else -> if (on) R.string.fee_override_unexcused_on else R.string.fee_override_unexcused_off
}

private fun ruleParts(e: StudentProfileEnrollmentDto, o: FeeOverrideDto, str: Str): List<String> {
    val c = e.classFeeRules ?: return emptyList()
    if (e.feeType != FeeTypes.PER_SESSION) return emptyList()
    return listOfNotNull(
        o.chargeExcused?.takeIf { it != c.chargeExcused }?.let { str(ruleText(it, true), emptyList()) },
        o.chargeUnexcused?.takeIf { it != c.chargeUnexcused }?.let { str(ruleText(it, false), emptyList()) },
    )
}

/** "Giá riêng 150.000 đ/buổi · giảm 20% · vắng có phép không thu" (T07); [short] cho T07g: không có "Giá riêng" và quy tắc vắng. */
fun feeText(e: StudentProfileEnrollmentDto, str: Str, short: Boolean = false): String {
    val o = overrideOf(e)
    val fee = o.feeAmount ?: e.classFeeAmount ?: return str(R.string.student_fee_none, emptyList())
    val price = formatVnd(fee) + "/" + str(feeUnitRes(e.feeType ?: FeeTypes.PER_SESSION), emptyList())
    val one = o.discounts.singleOrNull()
    val percent = one?.percent
    val amount = one?.amount
    return listOfNotNull(
        if (o.feeAmount != null && !short) str(R.string.fee_override_own_price, listOf(price)) else price,
        when {
            o.discounts.isEmpty() -> null
            percent != null -> str(R.string.fee_override_off_percent, listOf(percent))
            amount != null -> str(R.string.fee_override_off_amount, listOf(formatVnd(amount), str(discountUnit(e.feeType), emptyList())))
            else -> str(R.string.fee_override_off_count, listOf(o.discounts.size))
        },
    ).plus(if (short) emptyList() else ruleParts(e, o, str)).joinToString(" · ")
}

/** Quy tắc vắng riêng vừa bỏ: "vắng có phép không thu → vắng có phép có thu, như lớp". */
private fun droppedRules(e: StudentProfileEnrollmentDto, after: FeeOverrideDto, str: Str): List<String> {
    val c = e.classFeeRules ?: return emptyList()
    if (e.feeType != FeeTypes.PER_SESSION) return emptyList()
    val before = overrideOf(e)
    fun line(old: Boolean?, new: Boolean?, classRule: Boolean, excused: Boolean): String? {
        if (old == null || old == classRule || (new ?: classRule) != classRule) return null
        return str(ruleText(old, excused), emptyList()) + " → " + str(ruleText(classRule, excused), emptyList()) + str(R.string.fee_override_as_class, emptyList())
    }
    return listOfNotNull(
        line(before.chargeExcused, after.chargeExcused, c.chargeExcused, true),
        line(before.chargeUnexcused, after.chargeUnexcused, c.chargeUnexcused, false),
    )
}

/** Các dòng ở sheet xác nhận: giá hiện tại → giá mới sau giảm, tiền trừ thêm mỗi tháng, quy tắc vắng riêng; nêu cả thứ vừa bỏ. */
fun feeChangeText(e: StudentProfileEnrollmentDto, after: FeeOverrideDto, str: Str): List<String> {
    val unit = str(
        when (e.feeType) {
            FeeTypes.MONTHLY -> R.string.student_fee_unit_monthly
            FeeTypes.COURSE -> R.string.fee_override_unit_installment
            else -> R.string.student_fee_unit_per_session
        },
        emptyList(),
    )
    val old = feeAfter(e, overrideOf(e))
    val new = feeAfter(e, after)
    val suffix = when {
        !feeEditOf(after).custom -> str(R.string.fee_override_as_class, emptyList())
        after.discounts.any { it.percent != null || e.feeType != FeeTypes.PER_SESSION } -> str(R.string.fee_override_after_off, emptyList())
        else -> ""
    }
    val price = formatVnd(new.amount) + "/" + unit + suffix
    return listOfNotNull(
        if (old.amount == new.amount) price else formatVnd(old.amount) + "/" + unit + " → " + price,
        if (old.monthlyOff == 0L && new.monthlyOff == 0L) {
            null
        } else {
            val off = formatVnd(new.monthlyOff)
            str(R.string.fee_override_monthly_off, listOf(if (old.monthlyOff == 0L || old.monthlyOff == new.monthlyOff) off else formatVnd(old.monthlyOff) + " → " + off))
        },
    ) + ruleParts(e, after, str) + droppedRules(e, after, str)
}

/** Tháng đầu tính theo mức mới sau các tháng đã nêu ở sheet. */
fun nextPeriod(r: FeeOverrideResultDto): String? =
    runCatching { YearMonth.parse(r.refreshedPeriods.lastOrNull() ?: r.appliesFromMonth).plusMonths(1).toString() }.getOrNull()
