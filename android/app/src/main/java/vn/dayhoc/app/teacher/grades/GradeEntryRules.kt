package vn.dayhoc.app.teacher.grades

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import vn.dayhoc.app.R
import vn.dayhoc.app.core.format.formatDecimal
import vn.dayhoc.app.core.format.formatTime
import vn.dayhoc.app.core.format.toInstantOrNull
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.attendance.cleanNote
import vn.dayhoc.app.teacher.classes.Str
import vn.dayhoc.app.teacher.onboarding.Snack

const val GRADE_COMMENT_MAX = 500

/** Giới hạn một lần lưu của máy chủ: số em và số byte của body. */
private const val GRADE_CELLS_MAX = 500
private const val GRADE_BODY_MAX = 1024 * 1024

/** Điểm đang gõ. [base]: giá trị đã thấy trước khi sửa, gửi kèm để máy chủ biết có lệch không. */
@Serializable
data class ScoreEdit(val base: Double?, val text: String)

@Serializable
data class CommentEdit(val base: String?, val text: String)

/** Một em: [row] là bản mới nhất của máy chủ, [score] và [comment] là phần đang sửa. */
@Serializable
data class GradeCell(val row: GradebookRowDto, val score: ScoreEdit? = null, val comment: CommentEdit? = null) {
    val id get() = row.studentId
    val left get() = row.status == "left"
    val scoreText get() = score?.text ?: row.score?.let(::formatDecimal).orEmpty()
    val commentText get() = comment?.text ?: row.comment.orEmpty()

    /** Chữ không đọc được thành số cũng là đã sửa, để không bị bỏ qua khi lưu. */
    val scoreDirty get() = score != null && (score.text.isNotBlank() && decimalOf(score.text) == null || decimalOf(score.text) != score.base)
    val commentDirty get() = comment != null && cleanNote(comment.text) != cleanNote(comment.base)
    val dirty get() = scoreDirty || commentDirty

    fun error(scale: Double): GradeFieldError? = if (scoreDirty) scoreError(scoreText, scale) else null
}

/** `null` = lưu được; ô trống là chưa có điểm. */
fun scoreError(text: String, scale: Double): GradeFieldError? = when {
    text.isBlank() -> null
    text.substringAfter(',', "").length > 2 -> GradeFieldError.Decimals
    decimalOf(text).let { it != null && it <= scale } -> null
    else -> GradeFieldError.Range
}

fun commentInput(text: String): String =
    if (text.length <= GRADE_COMMENT_MAX) text
    else text.take(if (text[GRADE_COMMENT_MAX - 1].isHighSurrogate()) GRADE_COMMENT_MAX - 1 else GRADE_COMMENT_MAX)

/** Body lưu: chỉ phần đã sửa kèm giá trị gốc. `null` = không có gì để lưu. */
fun gradesBody(cells: List<GradeCell>, scale: Double): JsonObject? {
    val dirty = cells.filter { it.dirty }.ifEmpty { return null }
    return buildJsonObject {
        put("expectedScale", scale)
        putJsonArray("cells") {
            dirty.forEach { c ->
                addJsonObject {
                    put("studentId", c.id)
                    if (c.score != null && c.scoreDirty) {
                        putJsonObject("score") {
                            put("base", c.score.base)
                            put("value", decimalOf(c.score.text))
                        }
                    }
                    if (c.comment != null && c.commentDirty) {
                        putJsonObject("comment") {
                            put("base", cleanNote(c.comment.base))
                            put("value", cleanNote(c.comment.text))
                        }
                    }
                }
            }
        }
    }
}

/** Các ô trong body đã gửi, theo mã học sinh. */
fun sentCells(body: JsonObject): Map<String, JsonObject> =
    body.getValue("cells").jsonArray.map { it.jsonObject }.associateBy { it.getValue("studentId").jsonPrimitive.content }

fun tooBig(body: JsonObject): Boolean = sentCells(body).size > GRADE_CELLS_MAX || body.toString().encodeToByteArray().size > GRADE_BODY_MAX

/**
 * Bảng sau khi tải lại: ô chưa lưu giữ chữ và giá trị gốc (L8). [sent]: em nằm trong lần gửi chưa rõ kết quả, giữ cả khi đã gõ lại như cũ.
 * Em vừa rời lớp mà còn ô chưa lưu thì giữ dòng, lần lưu tới máy chủ sẽ báo tên (A17).
 */
fun mergeRows(cells: List<GradeCell>, fresh: List<GradebookRowDto>, sent: Set<String> = emptySet()): List<GradeCell> {
    val edited = cells.filter { it.dirty || it.id in sent }.associateBy { it.id }
    val ids = fresh.mapTo(mutableSetOf()) { it.studentId }
    return fresh.map { r ->
        val old = edited[r.studentId] ?: return@map GradeCell(r)
        old.copy(row = if (r.editable) r else r.copy(status = old.row.status, editable = old.row.editable))
    } + edited.values.filter { it.id !in ids }
}

/** Bảng sau khi máy chủ nhận [body]: giá trị vừa gửi thành giá trị gốc, phần sửa thêm từ lúc gửi giữ nguyên (A21). */
fun afterGradesSaved(cells: List<GradeCell>, body: JsonObject, rows: List<GradebookRowDto>): List<GradeCell> {
    val sent = sentCells(body)
    return mergeRows(
        cells.map { c ->
            val s = sent[c.id] ?: return@map c
            c.copy(
                score = s["score"]?.let { part -> c.score?.copy(base = part.jsonObject.getValue("value").jsonPrimitive.doubleOrNull) } ?: c.score,
                comment = s["comment"]?.let { part -> c.comment?.copy(base = part.jsonObject.getValue("value").jsonPrimitive.contentOrNull) } ?: c.comment,
            )
        },
        rows,
    )
}

/** Bảng đã được tải lại sau khi máy chủ nhận [body]: có phần đã gửi không còn ở giá trị gốc. */
fun seesSent(cells: List<GradeCell>, body: JsonObject): Boolean {
    val sent = sentCells(body)
    return cells.any { c ->
        val s = sent[c.id] ?: return@any false
        s["score"]?.let { it.jsonObject.getValue("base").jsonPrimitive.doubleOrNull != c.row.score } == true ||
            s["comment"]?.let { it.jsonObject.getValue("base").jsonPrimitive.contentOrNull != cleanNote(c.row.comment) } == true
    }
}

/** Số đếm của đầu điểm theo bảng vừa lưu, để form sửa biết thang đã khóa. */
fun counted(item: GradeItemDto, rows: List<GradebookRowDto>): GradeItemDto {
    val graded = rows.filter { it.score != null }
    return item.copy(gradedCount = graded.size, gradedLeftCount = graded.count { it.status == "left" }, commentCount = rows.count { it.comment != null }, scaleLocked = graded.isNotEmpty())
}

/** Mọi em còn học đều không sửa được: lớp chỉ xem do gói hoặc đã lưu trữ. */
fun lockedRows(rows: List<GradebookRowDto>): Boolean = rows.filter { it.status != "left" }.let { r -> r.isNotEmpty() && r.none { it.editable } }

@Serializable
enum class GradePart { Score, Comment }

@Serializable
enum class Side { Mine, Theirs }

/** Một em vừa được sửa ở máy khác: [parts] cần chọn, [choices] đã chọn. */
@Serializable
data class GradeConflict(val studentId: String, val parts: List<GradePart>, val choices: Map<GradePart, Side> = emptyMap())

class Conflicted(val cells: List<GradeCell>, val conflicts: List<GradeConflict>, val left: List<String>)

private val LENIENT = Json { ignoreUnknownKeys = true }

/** `details.conflicts`; sai dạng thì rỗng. */
fun conflictsOf(e: ApiError.Http): List<GradeConflictDto> = try {
    e.details["conflicts"]?.let { LENIENT.decodeFromJsonElement<List<GradeConflictDto>>(it) }.orEmpty()
} catch (x: IllegalArgumentException) {
    emptyList()
}

/** Giá trị của máy khác thành giá trị gốc mới của phần lệch; em đã rời lớp thì bỏ ô, còn điểm hoặc nhận xét cũ thì thành dòng chỉ xem. */
fun applyConflicts(cells: List<GradeCell>, found: List<GradeConflictDto>): Conflicted {
    val byId = found.associateBy { it.studentId }
    val conflicts = mutableListOf<GradeConflict>()
    val left = mutableListOf<String>()
    val next = cells.mapNotNull { c ->
        val f = byId[c.id] ?: return@mapNotNull c
        val now = c.row.copy(score = f.current?.score, comment = f.current?.comment)
        if (f.reason == "not_enrolled") {
            left += c.row.fullName
            // Máy chủ không kèm giá trị thì giữ theo lần tải gần nhất.
            val row = if (f.current == null) c.row else now
            return@mapNotNull if (row.score == null && row.comment == null) null else GradeCell(row.copy(status = "left", editable = false))
        }
        val rebased = c.copy(
            row = now,
            score = if ("score" in f.fields) c.score?.copy(base = now.score) else c.score,
            comment = if ("comment" in f.fields) c.comment?.copy(base = now.comment) else c.comment,
        )
        val parts = listOfNotNull(
            GradePart.Score.takeIf { "score" in f.fields && rebased.scoreDirty },
            GradePart.Comment.takeIf { "comment" in f.fields && rebased.commentDirty },
        )
        if (parts.isNotEmpty()) conflicts += GradeConflict(c.id, parts)
        rebased
    }
    return Conflicted(next.sortedBy { it.left }, conflicts, left)
}

/** Phần còn phải hỏi của [c]: gõ lại cho giống máy khác thì thôi hỏi. */
fun liveParts(cell: GradeCell, c: GradeConflict): List<GradePart> = c.parts.filter { if (it == GradePart.Score) cell.scoreDirty else cell.commentDirty }

private fun livePairs(cells: List<GradeCell>, conflicts: List<GradeConflict>): List<Pair<GradeConflict, GradePart>> {
    if (conflicts.isEmpty()) return emptyList()
    val byId = cells.associateBy { it.id }
    return conflicts.flatMap { c -> byId[c.studentId]?.let { liveParts(it, c) }.orEmpty().map { c to it } }
}

fun hasQuestions(cells: List<GradeCell>, conflicts: List<GradeConflict>): Boolean = livePairs(cells, conflicts).isNotEmpty()

/** Số chỗ chưa chọn. */
fun openChoices(cells: List<GradeCell>, conflicts: List<GradeConflict>): Int = livePairs(cells, conflicts).count { (c, part) -> part !in c.choices }

/** Bảng sau khi áp lựa chọn: lấy của máy khác thì bỏ phần đang sửa. */
fun resolved(cells: List<GradeCell>, conflicts: List<GradeConflict>): List<GradeCell> {
    if (conflicts.isEmpty()) return cells
    val byId = conflicts.associateBy { it.studentId }
    return cells.map { c ->
        val choices = byId[c.id]?.choices ?: return@map c
        c.copy(
            score = c.score.takeIf { choices[GradePart.Score] != Side.Theirs },
            comment = c.comment.takeIf { choices[GradePart.Comment] != Side.Theirs },
        )
    }
}

/** Lần lưu này có ít nhất một tin "điểm mới" (L12). */
fun willNotify(cells: List<GradeCell>): Boolean = cells.any { it.scoreDirty && it.score?.base == null && it.row.willNotify }

/** Chú thích trên nút Lưu. [noParents]: biết chắc lớp chưa có phụ huynh nào kết nối; [short]: chữ lớn. */
fun unsavedNote(cells: List<GradeCell>, noParents: Boolean, short: Boolean, str: Str): String? {
    val n = cells.count { it.dirty }
    val cleared = cells.count { it.scoreDirty && it.score?.base != null && it.scoreText.isBlank() }
    return when {
        n == 0 -> null
        cleared > 0 -> str(R.string.grade_entry_unsaved_cleared, listOf(n, cleared))
        noParents || short -> str(R.string.grade_entry_unsaved, listOf(n))
        else -> str(R.string.grade_entry_unsaved, listOf(n)) + " · " + str(R.string.grade_entry_parents_see, emptyList())
    }
}

/** Luôn một số lẻ như máy chủ tính: "7,0". */
fun averageText(average: Double?, str: Str): String =
    if (average == null) str(R.string.grade_entry_no_average, emptyList())
    else str(R.string.grade_entry_average, listOf(String.format(Locale.ROOT, "%.1f", average).replace('.', ',')))

/** Kết quả các lần gửi đã được nhận mà chưa báo người dùng. */
@Serializable
data class SavedSoFar(val students: Set<String>, val parents: Int, val notifyAt: String?) {
    operator fun plus(next: SavedSoFar) = SavedSoFar(students + next.students, parents + next.parents, next.notifyAt ?: notifyAt)
}

private val DM = DateTimeFormatter.ofPattern("dd/MM")

fun savedSnack(saved: SavedSoFar, now: Instant, zone: ZoneId): Snack {
    val n = saved.students.size
    if (saved.parents == 0) return Snack(R.string.grade_entry_saved, args = listOf(n))
    val at = saved.notifyAt?.let(::toInstantOrNull)?.takeIf { it > now } ?: return Snack(R.string.grade_entry_saved_notify, args = listOf(n, saved.parents))
    val day = at.atZone(zone).toLocalDate()
    val today = now.atZone(zone).toLocalDate()
    val time = formatTime(at, zone)
    return when (day) {
        today -> Snack(R.string.grade_entry_saved_notify_at, args = listOf(n, saved.parents, time))
        today.plusDays(1) -> Snack(R.string.grade_entry_saved_notify_tomorrow, args = listOf(n, saved.parents, time))
        else -> Snack(R.string.grade_entry_saved_notify_date, args = listOf(n, saved.parents, time, DM.format(day)))
    }
}
