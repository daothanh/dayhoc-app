package vn.dayhoc.app.teacher.grades

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import vn.dayhoc.app.R
import vn.dayhoc.app.core.format.formatDecimal
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.classes.Str

const val GRADE_NAME_MAX = 120
const val GRADE_SCALE_MAX = 100
const val GRADE_WEIGHT_MAX = 10

/** Theo thứ tự ô chọn ở form (Figma G05). */
val GRADE_KINDS = listOf("homework" to R.string.grade_kind_homework, "test" to R.string.grade_kind_test, "mock_exam" to R.string.grade_kind_mock_exam)

internal val DMY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")
private val SAVED_AT = DateTimeFormatter.ofPattern("HH:mm, dd/MM")

/** "19:40, 12/11" cho câu "Đang xem bản tải lúc …". */
fun savedAtText(at: Instant, zone: ZoneId): String = SAVED_AT.format(at.atZone(zone))

/** Hai dòng phụ của một đầu điểm: "Kiểm tra · 05/11/2026 · hệ số 1" và "Thang 10 · 19 em có điểm, gồm 1 em đã rời lớp". */
fun gradeItemSubtitle(d: GradeItemDto, str: Str): String {
    val kind = GRADE_KINDS.firstOrNull { it.first == d.kind }?.let { str(it.second, emptyList()) }
    val date = runCatching { LocalDate.parse(d.date).format(DMY) }.getOrDefault(d.date)
    val graded = when {
        d.gradedCount == 0 -> str(R.string.grade_item_none, emptyList())
        d.gradedLeftCount == 0 -> str(R.string.grade_item_graded, listOf(d.gradedCount))
        else -> str(R.string.grade_item_graded_left, listOf(d.gradedCount, d.gradedLeftCount))
    }
    return listOfNotNull(kind, date, str(R.string.grade_item_weight, listOf(formatDecimal(d.weight)))).joinToString(" · ") +
        "\n" + str(R.string.grade_item_scale, listOf(formatDecimal(d.scale))) + " · " + graded
}

/** Dòng phụ của "Xóa đầu điểm": số em có điểm, gồm em đã rời lớp. */
fun gradedNow(d: GradeItemDto, str: Str): String = when {
    d.gradedCount == 0 -> str(R.string.grade_delete_none, emptyList())
    d.gradedLeftCount == 0 -> str(R.string.grade_delete_graded, listOf(d.gradedCount))
    else -> str(R.string.grade_delete_graded_left, listOf(d.gradedCount, d.gradedLeftCount))
}

/** Nội dung hộp thoại xóa (Figma G07). */
fun deleteBody(d: GradeItemDto, str: Str): String = listOfNotNull(
    gradedNow(d, str) + ".",
    when {
        d.gradedCount > 0 -> str(R.string.grade_delete_warning, emptyList())
        d.commentCount > 0 -> str(R.string.grade_delete_comments, listOf(d.commentCount))
        else -> null
    },
).joinToString(" ")

/** Nội dung form; số giữ dạng chữ đang gõ. */
data class GradeFields(
    val name: String = "",
    val kind: String = "test",
    val date: LocalDate,
    val scale: String = "10",
    val weight: String = "1",
)

fun gradeFieldsOf(d: GradeItemDto, today: LocalDate) = GradeFields(
    d.name, d.kind, runCatching { LocalDate.parse(d.date) }.getOrDefault(today), formatDecimal(d.scale), formatDecimal(d.weight),
)

/** Theo thứ tự trên form: ô đầu tiên có lỗi được cuộn tới. */
enum class GradeField { Name, Scale, Weight }

enum class GradeFieldError { NameEmpty, NameLong, Range, Decimals }

fun gradeErrors(f: GradeFields): Map<GradeField, GradeFieldError> = buildMap {
    val name = f.name.trim()
    if (name.isEmpty()) put(GradeField.Name, GradeFieldError.NameEmpty) else if (name.length > GRADE_NAME_MAX) put(GradeField.Name, GradeFieldError.NameLong)
    decimalError(f.scale, GRADE_SCALE_MAX)?.let { put(GradeField.Scale, it) }
    decimalError(f.weight, GRADE_WEIGHT_MAX)?.let { put(GradeField.Weight, it) }
}

private fun decimalError(text: String, max: Int): GradeFieldError? {
    if (text.substringAfter(',', "").length > 2) return GradeFieldError.Decimals
    return if (decimalOf(text).let { it != null && it > 0 && it <= max }) null else GradeFieldError.Range
}

internal fun decimalOf(text: String): Double? = text.replace(',', '.').toDoubleOrNull()

/** Chữ của ô số: nhận cả chấm và phẩy, luôn hiện phẩy; phẩy thứ hai trở đi bị bỏ. */
fun decimalInput(text: String): String {
    val clean = text.replace('.', ',').filter { it in '0'..'9' || it == ',' }
    val comma = clean.indexOf(',')
    val one = if (comma < 0) clean else clean.take(comma + 1) + clean.drop(comma + 1).replace(",", "")
    // Dư chỗ để số quá lớn hoặc quá nhiều số lẻ vẫn thấy lỗi, không bị cắt thành số hợp lệ.
    return one.take(8)
}

/** Body tạo ([base] `null`: đủ trường) hoặc sửa (chỉ trường đổi). `null` = form còn lỗi. */
fun gradeBody(base: GradeItemDto?, f: GradeFields): JsonObject? {
    if (gradeErrors(f).isNotEmpty()) return null
    val name = f.name.trim()
    val date = f.date.toString()
    val scale = decimalOf(f.scale)
    val weight = decimalOf(f.weight)
    return buildJsonObject {
        if (name != base?.name) put("name", name)
        if (f.kind != base?.kind) put("kind", f.kind)
        if (date != base?.date) put("date", date)
        if (scale != base?.scale) put("scale", scale)
        if (weight != base?.weight) put("weight", weight)
    }
}

/**
 * Form sau khi lệnh [sent] (soạn từ bản [base], `null` = tạo) được lưu thành [server]: ô giáo viên sửa thêm từ lúc gửi giữ nguyên, ô khác lấy
 * theo máy chủ để không ghi đè điều máy khác vừa đổi.
 */
fun afterSaved(f: GradeFields, base: GradeItemDto?, sent: JsonObject, server: GradeItemDto): GradeFields {
    val was = (base ?: server).let {
        it.copy(
            name = sent["name"]?.jsonPrimitive?.content ?: it.name,
            kind = sent["kind"]?.jsonPrimitive?.content ?: it.kind,
            date = sent["date"]?.jsonPrimitive?.content ?: it.date,
            scale = sent["scale"]?.jsonPrimitive?.double ?: it.scale,
            weight = sent["weight"]?.jsonPrimitive?.double ?: it.weight,
        )
    }
    val edited = gradeBody(was, f) ?: return f
    val now = gradeFieldsOf(server, f.date)
    return GradeFields(
        if ("name" in edited) f.name else now.name,
        if ("kind" in edited) f.kind else now.kind,
        if ("date" in edited) f.date else now.date,
        if ("scale" in edited) f.scale else now.scale,
        if ("weight" in edited) f.weight else now.weight,
    )
}

/**
 * Câu trả lời chắc chắn cho một lệnh mà lần gửi trước chưa rõ kết quả: máy chủ đã tra khóa rồi mới từ chối. Mất mạng, 401, 402, 403,
 * 429, 5xx, `IDEMPOTENCY_IN_PROGRESS` không nói gì về lần gửi trước.
 */
fun settlesLostWrite(e: ApiError): Boolean =
    e is ApiError.Http && (e.httpStatus == 404 || e.httpStatus == 422 || e.httpStatus == 409 && e.code != ApiError.IDEMPOTENCY_IN_PROGRESS)
