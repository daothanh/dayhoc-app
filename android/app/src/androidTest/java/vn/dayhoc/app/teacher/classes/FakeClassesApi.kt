package vn.dayhoc.app.teacher.classes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import vn.dayhoc.app.teacher.onboarding.RulesRequest

/**
 * Chép từ `src/test/.../FakeClassesApi.kt` (androidTest không dùng chung nguồn với unit test). Khác bản unit test:
 * PATCH thật (không `dryRun`) ghi tên lớp và công tắc thông báo vào [detail], để `GET` sau đó trả như server.
 * Fake ghi lại lệnh gọi; [fail] ném lỗi cho lệnh có tên trùng (vd "create", "rules", "fee").
 */
open class FakeClassesApi : ClassesApi {
    val calls = mutableListOf<String>()
    val bodies = mutableListOf<Any>()
    var fail: (String) -> Exception? = { null }
    var detail: ClassDetailDto? = null
    var page: (String) -> ClassPageDto = { ClassPageDto(emptyList(), 0) }

    private fun hit(name: String, body: Any? = null) {
        calls += name
        body?.let { bodies += it }
        fail(name)?.let { throw it }
    }

    override suspend fun list(status: String, pageSize: Int): ClassPageDto {
        hit("list:$status")
        return page(status)
    }

    override suspend fun get(id: String): ClassDetailDto {
        hit("get")
        return detail!!
    }

    val createKeys = mutableListOf<String>()

    override suspend fun create(key: String, body: JsonObject): ClassDetailDto {
        createKeys += key
        hit("create", body)
        return detail ?: ClassDetailDto("x", "", "", 1, "offline", startDate = "2026-12-01")
    }

    /** Idempotency-Key của mỗi lần ghi (`update`, `putRules`); `null` = không gửi header (chạy thử). */
    val writeKeys = mutableListOf<String?>()

    /** `feeChange` trả về khi body PATCH có trường học phí (cả chạy thử lẫn thật). */
    var feeChange: FeeChangeDto? = null

    /** `impact` của `PUT schedule-rules`. */
    var impact: ScheduleImpactDto? = null

    override suspend fun update(id: String, key: String?, body: JsonObject): ClassDetailDto {
        writeKeys += key
        val name = when {
            "feeType" in body -> "fee"
            "notificationSettings" in body -> "notify"
            "reminderMinutes" in body -> "reminder"
            "weeklyDigest" in body -> "digest"
            else -> "info"
        }
        hit(if ("dryRun" in body) "$name:dry" else name, body)
        if ("dryRun" !in body) {
            detail = detail?.let { d ->
                val notices = body["notificationSettings"]?.jsonObject.orEmpty().entries.fold(d.notificationSettings) { s, (k, v) ->
                    s.with(ParentNotice.entries.first { it.key == k }, v.jsonPrimitive.boolean)
                }
                d.copy(name = body["name"]?.jsonPrimitive?.content ?: d.name, notificationSettings = notices)
            }
        }
        val d = detail ?: ClassDetailDto(id, "", "", 1, "offline", startDate = "2026-12-01")
        return d.copy(feeChange = if ("feeType" in body) feeChange else null)
    }

    override suspend fun putRules(id: String, key: String?, body: RulesRequest): ScheduleRulesResultDto {
        writeKeys += key
        hit(if (body.dryRun) "rules:dry" else "rules", body)
        return ScheduleRulesResultDto(impact)
    }

    override suspend fun archive(id: String, key: String) = hit("archive")

    /** Khóa của mỗi lần gửi xác nhận Thông tư 29. */
    val ackKeys = mutableListOf<String>()

    override suspend fun acknowledgeWarning(id: String, key: String, body: AcknowledgeRequest) {
        ackKeys += key
        hit("ack", body)
        detail = detail?.let { d -> d.copy(warnings = d.warnings.map { it.copy(acknowledged = true) }) }
    }

    var roster = RosterDto(emptyList())

    override suspend fun roster(id: String): RosterDto {
        hit("roster")
        return roster
    }

    var profile: StudentProfileDto? = null
    val profileIds = mutableListOf<String>()

    /** Giữ lần tải hồ sơ đang chờ. */
    var profileGate: suspend () -> Unit = {}

    override suspend fun studentProfile(studentId: String): StudentProfileDto {
        profileIds += studentId
        profileGate()
        hit("profile:$studentId")
        return profile!!
    }

    /** Lệnh đã vào server rồi mới mất phản hồi. */
    var failAfter: (String) -> Exception? = { null }

    val studentKeys = mutableListOf<String>()

    /** Như server: thay cả danh sách phụ huynh khi body có `guardians`; đổi SĐT, email thì người đang chờ thành chưa mời. */
    override suspend fun updateStudent(studentId: String, key: String, body: JsonObject) {
        studentKeys += key
        hit("student", body)
        profile = profile?.let { p ->
            fun text(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            val guardians = (body["guardians"] as? JsonArray)?.mapIndexed { i, e ->
                val o = e.jsonObject
                val old = p.guardians.firstOrNull { it.id == text(o, "id") }
                val phone = text(o, "phone")
                val email = text(o, "email")
                val lost = old?.inviteStatus == "invited" && (old.phone != phone || old.email != email)
                GuardianDto(
                    old?.id ?: "new$i", text(o, "fullName")!!, text(o, "relation")!!, phone, email,
                    if (old == null || lost) "not_invited" else old.inviteStatus, old?.latestInvite,
                )
            }
            p.copy(
                fullName = text(body, "fullName")!!, dob = text(body, "dob"), school = text(body, "school"),
                schoolClass = text(body, "schoolClass"), note = text(body, "note"), guardians = guardians ?: p.guardians,
            )
        }
        failAfter("student")?.let { throw it }
    }

    override suspend fun setDunning(enrollmentId: String, body: DunningRequest) {
        val name = "dunning:$enrollmentId:${body.enabled}"
        hit(name)
        profile = profile?.let { it.copy(receivables = it.receivables.withDunning(setOf(enrollmentId), body.enabled)) }
        failAfter(name)?.let { throw it }
    }

    /** Tháng server trả cho học phí riêng; xem trước và lưu thật có thể khác nhau. */
    var feeResult: (dryRun: Boolean) -> FeeOverrideResultDto = { FeeOverrideResultDto(listOf("2026-12"), "2026-12") }
    val feeKeys = mutableListOf<String?>()
    val feeBodies = mutableListOf<JsonObject>()

    /** Như server: thay cả mức riêng, `dryRun` thì không ghi. */
    override suspend fun putFeeOverride(enrollmentId: String, key: String?, body: JsonObject): FeeOverrideResultDto {
        val dry = "dryRun" in body
        val name = if (dry) "override:dry" else "override"
        feeKeys += key
        feeBodies += body
        hit(name)
        if (!dry) {
            val o = Json.decodeFromJsonElement(FeeOverrideDto.serializer(), body)
            profile = profile?.let { p ->
                p.copy(enrollments = p.enrollments.map { if (it.enrollmentId == enrollmentId) it.copy(feeOverride = o.takeIf { v -> v != FeeOverrideDto() }, feeOverrideAmount = o.feeAmount) else it })
            }
        }
        failAfter(name)?.let { throw it }
        return feeResult(dry)
    }

    /** Trả lời của `changeStudent`, kể cả chạy thử. */
    var changeResult: suspend (StudentChangeRequest) -> StudentChangeImpactDto = { StudentChangeImpactDto(it.effectiveOn ?: "2026-12-27", "2026-12-26", "2026-12-28") }

    /** Hồ sơ sau khi đổi thật hoặc hủy lịch. */
    var profileAfter: (StudentProfileDto, StudentChangeRequest?) -> StudentProfileDto = { p, _ -> p }
    val changeKeys = mutableListOf<String?>()
    val changeBodies = mutableListOf<StudentChangeRequest>()

    override suspend fun changeStudent(studentId: String, key: String?, body: StudentChangeRequest): StudentChangeResultDto {
        val name = if (body.dryRun) "change:dry" else "change"
        changeKeys += key
        changeBodies += body
        hit(name)
        val impact = changeResult(body)
        if (!body.dryRun) profile = profile?.let { profileAfter(it, body) }
        failAfter(name)?.let { throw it }
        return StudentChangeResultDto(StudentChangeDto("ch1", body.kind, impact.effectiveOn, body.reason), impact)
    }

    val cancelKeys = mutableListOf<String>()

    override suspend fun cancelStudentChange(changeId: String, key: String): StudentChangeDto {
        cancelKeys += key
        hit("cancel:$changeId")
        val change = profile?.pendingChange ?: StudentChangeDto(changeId, "leave", "2026-12-28")
        profile = profile?.let { profileAfter(it.copy(pendingChange = null), null) }
        failAfter("cancel:$changeId")?.let { throw it }
        return change
    }

    val inviteKeys = mutableListOf<String>()

    override suspend fun createInvite(studentId: String, key: String, body: CreateInviteRequest): InviteCreatedDto {
        inviteKeys += key
        hit("invite:$studentId", body)
        return InviteCreatedDto("https://dayhoc.app/i#t=abc", "7K3QZ9XM")
    }

    override suspend fun resendInvite(inviteId: String, key: String): InviteCreatedDto {
        inviteKeys += key
        hit("resend:$inviteId")
        return InviteCreatedDto("https://dayhoc.app/i#t=def", "8M4RZ2XN")
    }

    /** Trả lời của `importStudents`; mặc định mọi dòng có tên là `new`, dòng thiếu tên là `invalid`. */
    var importResult: (StudentImportRequest) -> StudentImportResultDto = { req ->
        val rows = req.rows.map {
            if (it.fullName.isBlank()) {
                ImportRowResult(it.row, "invalid", listOf(ImportRowError("fullName", "REQUIRED", "Thiếu họ tên")))
            } else {
                ImportRowResult(it.row, "new")
            }
        }
        val valid = rows.count { it.status != "invalid" }
        StudentImportResultDto(
            committed = req.commit,
            total = rows.size,
            valid = valid,
            invalid = rows.size - valid,
            rows = rows,
            plan = ImportPlanDto(null, 0, valid, false),
            created = if (req.commit) valid else 0,
            enrolled = if (req.commit) valid else 0,
        )
    }
    val importKeys = mutableListOf<String>()

    override suspend fun importStudents(classId: String, key: String, body: StudentImportRequest): StudentImportResultDto {
        importKeys += key
        hit(if (body.commit) "import:commit" else "import:preview", body)
        return importResult(body)
    }
}
