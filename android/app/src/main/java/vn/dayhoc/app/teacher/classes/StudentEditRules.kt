package vn.dayhoc.app.teacher.classes

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import vn.dayhoc.app.core.format.isValidEmail
import vn.dayhoc.app.teacher.onboarding.isValidPhone
import vn.dayhoc.app.teacher.onboarding.normalizePhone

const val MAX_GUARDIANS = 2
const val NAME_MAX = 120
const val SCHOOL_MAX = 120
const val SCHOOL_CLASS_MAX = 40
const val NOTE_MAX = 1000
const val PHONE_MAX = 20
const val EMAIL_MAX = 254

/** Một thẻ phụ huynh của form. [original] `null` = vừa thêm; [removed] = sẽ gỡ khi lưu, giữ nguyên nội dung để hoàn tác. */
data class GuardianEdit(
    val key: Int,
    val original: GuardianDto? = null,
    val fullName: String = "",
    val relation: String = "guardian",
    val phone: String = "",
    val email: String = "",
    val removed: Boolean = false,
)

/** [dob] là ngày ISO của API, rỗng = chưa có. */
data class StudentEdit(
    val fullName: String,
    val dob: String,
    val school: String,
    val schoolClass: String,
    val note: String,
    val guardians: List<GuardianEdit>,
) {
    /** Danh sách sẽ gửi, đúng thứ tự: `guardians.N` trong lỗi 422 là chỉ số ở đây. */
    val kept get() = guardians.filterNot { it.removed }
}

fun studentEditOf(p: StudentProfileDto) = StudentEdit(
    p.fullName,
    p.dob.orEmpty(),
    p.school.orEmpty(),
    p.schoolClass.orEmpty(),
    p.note.orEmpty(),
    p.guardians.mapIndexed { i, g -> GuardianEdit(i, g, g.fullName, g.relation, g.phone.orEmpty(), g.email.orEmpty()) },
)

/** Em chỉ còn lớp đã lưu trữ thì không sửa được (L5); lớp chỉ đọc vì vượt gói vẫn sửa được. */
fun canEditProfile(p: StudentProfileDto) = p.enrollments.isEmpty() || p.enrollments.any { it.classStatus != "archived" }

private fun String.orNull() = trim().ifEmpty { null }

/** Số sẽ gửi. Chỉ khác cách viết thì giữ đúng chuỗi cũ: server so nguyên văn, khác một dấu cách là thu hồi link mời. */
fun phoneOf(g: GuardianEdit): String? {
    val phone = normalizePhone(g.phone)
    val old = g.original?.phone
    return if (old != null && phone == normalizePhone(old)) old else phone
}

fun phoneChanged(g: GuardianEdit) = phoneOf(g) != g.original?.phone

fun emailChanged(g: GuardianEdit) = g.email.orNull() != g.original?.email

/** Lưu thì link đang chờ của người này hết hiệu lực (A3). */
fun losesInvite(g: GuardianEdit) = !g.removed && g.original?.inviteStatus == "invited" && (phoneChanged(g) || emailChanged(g))

/** Người đã kích hoạt sắp bị gỡ: phải hỏi lại (A4). */
fun removedActivated(e: StudentEdit) = e.guardians.filter { it.removed && it.original?.inviteStatus == "activated" }

fun keepsActivated(e: StudentEdit) = e.kept.any { it.original?.inviteStatus == "activated" }

/** Một ô của form; [name] trùng tên trường của API, [guardian] là [GuardianEdit.key]. */
data class EditField(val name: String, val guardian: Int? = null)

/** Ô sai, theo thứ tự trên màn. */
fun editErrors(e: StudentEdit): List<EditField> = buildList {
    if (e.fullName.isBlank()) add(EditField("fullName"))
    e.kept.forEach { g ->
        if (g.fullName.isBlank()) add(EditField("fullName", g.key))
        if (g.phone.isNotBlank() && (phoneOf(g).let { it == null || phoneChanged(g) && !isValidPhone(it) })) add(EditField("phone", g.key))
        if (g.email.isNotBlank() && emailChanged(g) && !isValidEmail(g.email)) add(EditField("email", g.key))
    }
}

/**
 * Body của `PATCH`. Có `guardians` là thay cả danh sách nên luôn gửi đủ mọi người còn giữ, kèm SĐT và email. Phụ huynh không đổi gì
 * và [withGuardians] = `false` thì bỏ hẳn khóa này, để không gỡ nhầm người vừa thêm ở máy khác.
 */
fun studentPatch(base: StudentProfileDto, e: StudentEdit, withGuardians: Boolean): JsonObject = buildJsonObject {
    put("fullName", e.fullName.trim())
    put("dob", e.dob.orNull())
    put("school", e.school.orNull())
    put("schoolClass", e.schoolClass.orNull())
    put("note", e.note.orNull())
    if (withGuardians || e.guardians != studentEditOf(base).guardians) {
        putJsonArray("guardians") {
            e.kept.forEach { g ->
                addJsonObject {
                    g.original?.let { put("id", it.id) }
                    put("fullName", g.fullName.trim())
                    put("relation", g.relation)
                    put("phone", phoneOf(g))
                    put("email", g.email.orNull())
                }
            }
        }
    }
}

private val GUARDIAN_FIELD = Regex("""guardians\.(\d+)\.(\w+)""")

/** Phụ huynh trong form không còn thuộc học sinh: danh sách vừa được sửa ở máy khác. */
fun guardiansStale(errors: JsonObject) = errors.keys.any { GUARDIAN_FIELD.matchEntire(it)?.groupValues?.get(2) == "id" }

/** Lỗi 422 theo trường, đưa về đúng ô; trường form không có thì bỏ. */
fun serverFieldErrors(errors: JsonObject, sent: List<GuardianEdit>): Map<EditField, String> = buildMap {
    errors.forEach { (path, value) ->
        val text = ((value as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull.orEmpty()
        val m = GUARDIAN_FIELD.matchEntire(path)
        if (m == null) {
            if (path in STUDENT_FIELDS) put(EditField(path), text)
        } else {
            val g = m.groupValues[1].toIntOrNull()?.let(sent::getOrNull)
            if (g != null && m.groupValues[2] in GUARDIAN_FIELDS) put(EditField(m.groupValues[2], g.key), text)
        }
    }
}

private val STUDENT_FIELDS = setOf("fullName", "dob", "school", "schoolClass", "note")
private val GUARDIAN_FIELDS = setOf("fullName", "relation", "phone", "email")
