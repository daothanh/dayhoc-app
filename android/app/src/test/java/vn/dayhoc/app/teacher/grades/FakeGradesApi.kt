package vn.dayhoc.app.teacher.grades

import java.io.IOException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response

internal fun gradeItem(
    id: String = "g1",
    name: String = "Kiểm tra 15 phút",
    kind: String = "test",
    date: String = "2026-11-05",
    scale: Double = 10.0,
    weight: Double = 1.0,
    graded: Int = 0,
    left: Int = 0,
    comments: Int = 0,
) = GradeItemDto(id, name, kind, date, scale, weight, graded, left, comments, scaleLocked = graded > 0)

internal fun gradeRow(
    id: String,
    score: Double? = null,
    comment: String? = null,
    status: String = "active",
    editable: Boolean = status != "left",
    willNotify: Boolean = false,
    average: Double? = null,
    name: String = "Em $id",
) = GradebookRowDto(id, name, status, editable, score, comment, willNotify, average)

internal fun <T> refusal(status: Int, code: String, details: String = "{}"): Response<T> =
    Response.error(status, """{"code":"$code","details":$details}""".toResponseBody("application/json".toMediaType()))

/** Máy chủ giả: cùng khóa thì phát lại câu trả lời cũ, như thật. */
internal class FakeGradesApi(var items: List<GradeItemDto> = emptyList()) : GradesApi {
    data class Write(val op: String, val key: String, val body: Any?)

    val writes = mutableListOf<Write>()
    var listCalls = 0
    var onList: suspend () -> Unit = {}

    /** Trả lời thay cho lần ghi kế tiếp, theo thứ tự; `null` = làm thật. */
    val answers = ArrayDeque<(() -> Response<*>)?>()

    /** Lần ghi kế tiếp được làm nhưng mất phản hồi. */
    var loseNext = false
    var onWrite: suspend () -> Unit = {}
    private val done = mutableMapOf<String, Response<*>>()

    /** Bảng điểm của mọi đầu điểm. */
    var rows: List<GradebookRowDto> = emptyList()
    var bookCalls = 0
    var onBook: suspend () -> Unit = {}
    var parents = 0
    var notifyAt: String? = null

    override suspend fun gradebook(id: String): GradebookDto {
        bookCalls++
        onBook()
        return GradebookDto(items.firstOrNull { it.id == id } ?: throw httpError(404, "NOT_FOUND"), rows)
    }

    /** So gốc từng phần rồi ghi cả lô hoặc không ghi gì, như máy chủ thật. */
    override suspend fun putGrades(id: String, key: String, body: JsonObject): Response<PutGradesResultDto> = write("put", key, body) {
        val item = items.firstOrNull { it.id == id } ?: return@write refusal(404, "NOT_FOUND")
        if (body.getValue("expectedScale").jsonPrimitive.double != item.scale) {
            return@write refusal(409, "CONFLICT_STALE", """{"reason":"scale_changed","scale":${item.scale}}""")
        }
        val conflicts = mutableListOf<String>()
        var next = rows
        body.getValue("cells").jsonArray.map { it.jsonObject }.forEach { cell ->
            val sid = cell.getValue("studentId").jsonPrimitive.content
            val row = rows.firstOrNull { it.studentId == sid && it.status != "left" }
            if (row == null) {
                conflicts += """{"studentId":"$sid","reason":"not_enrolled","fields":[],"current":null}"""
                return@forEach
            }
            val fields = mutableListOf<String>()
            var new: GradebookRowDto = row
            cell["score"]?.jsonObject?.let {
                val value = it.getValue("value").jsonPrimitive.doubleOrNull
                if (row.score != value && row.score != it.getValue("base").jsonPrimitive.doubleOrNull) fields += "score" else new = new.copy(score = value)
            }
            cell["comment"]?.jsonObject?.let {
                val value = it.getValue("value").jsonPrimitive.contentOrNull
                if (row.comment != value && row.comment != it.getValue("base").jsonPrimitive.contentOrNull) fields += "comment" else new = new.copy(comment = value)
            }
            if (fields.isEmpty()) {
                next = next.map { if (it.studentId == sid) new else it }
            } else {
                val comment = row.comment?.let { "\"$it\"" }
                conflicts += """{"studentId":"$sid","reason":"stale","fields":[${fields.joinToString { "\"$it\"" }}],"current":{"score":${row.score},"comment":$comment}}"""
            }
        }
        if (conflicts.isNotEmpty()) return@write refusal(409, "CONFLICT_STALE", """{"reason":"cells_stale","conflicts":[${conflicts.joinToString()}]}""")
        rows = next
        Response.success(PutGradesResultDto(rows, parents, notifyAt))
    }

    override suspend fun list(classId: String): GradeItemListDto {
        listCalls++
        onList()
        return GradeItemListDto(items)
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> write(op: String, key: String, body: Any?, work: () -> Response<T>): Response<T> {
        writes += Write(op, key, body)
        onWrite()
        (if (answers.isEmpty()) null else answers.removeFirst())?.let { return it() as Response<T> }
        val answer = done.getOrPut(key, work) as Response<T>
        if (loseNext) {
            loseNext = false
            throw IOException("mất phản hồi")
        }
        return answer
    }

    override suspend fun create(classId: String, key: String, body: JsonObject) = write("create", key, body) {
        Response.success(201, patched(gradeItem(id = "g${items.size + 1}"), body).also { items = items + it })
    }

    override suspend fun update(id: String, key: String, body: JsonObject) = write("update", key, body) {
        val old = items.first { it.id == id }
        if (old.scaleLocked && "scale" in body) {
            refusal(409, "GRADE_ITEM_HAS_GRADES", """{"gradedCount":${old.gradedCount},"gradedLeftCount":${old.gradedLeftCount},"commentCount":${old.commentCount}}""")
        } else {
            Response.success(patched(old, body).also { new -> items = items.map { if (it.id == id) new else it } })
        }
    }

    override suspend fun delete(id: String, key: String, force: Boolean?) = write("delete", key, force) {
        val old = items.first { it.id == id }
        if (old.gradedCount > 0 && force != true) {
            refusal(409, "GRADE_ITEM_HAS_GRADES", """{"gradedCount":${old.gradedCount},"gradedLeftCount":${old.gradedLeftCount},"commentCount":${old.commentCount}}""")
        } else {
            items = items - old
            Response.success<Unit>(204, null)
        }
    }

    private fun patched(d: GradeItemDto, b: JsonObject) = d.copy(
        name = b["name"]?.jsonPrimitive?.content ?: d.name,
        kind = b["kind"]?.jsonPrimitive?.content ?: d.kind,
        date = b["date"]?.jsonPrimitive?.content ?: d.date,
        scale = b["scale"]?.jsonPrimitive?.double ?: d.scale,
        weight = b["weight"]?.jsonPrimitive?.double ?: d.weight,
    )
}

internal fun httpError(status: Int, code: String) = HttpException(refusal<Any>(status, code))
