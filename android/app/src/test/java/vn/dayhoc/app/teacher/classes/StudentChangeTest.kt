package vn.dayhoc.app.teacher.classes

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.resourceStr
import vn.dayhoc.app.teacher.attendance.PendingAttendance
import vn.dayhoc.app.teacher.attendance.WaitingSession
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.plan.FakePlanApi
import vn.dayhoc.app.teacher.plan.LimitKind
import vn.dayhoc.app.teacher.plan.limit402
import vn.dayhoc.app.teacher.plan.plan

private val STR: Str = resourceStr
private val VN: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")

private fun enrolled(id: String, name: String, leftOn: String? = null, feeType: String = "per_session") = StudentProfileEnrollmentDto(
    "e$id", "c$id", name, "Toán", "offline", "active", "2026-09-07", leftOn, feeType = feeType, classFeeAmount = 200_000, classFeeRules = FeeRulesDto(),
)

private fun student(
    status: String = "active",
    classes: List<StudentProfileEnrollmentDto> = listOf(enrolled("1", "Toán 9A"), enrolled("2", "Lý 9")),
    pending: StudentChangeDto? = null,
    changes: List<StudentChangeDto>? = emptyList(),
    past: List<PastEnrollmentDto> = emptyList(),
) = StudentProfileDto(
    "s1", "Trần Bình", status = status, statusEffectiveOn = "2026-12-27", leftReason = "Bận lịch".takeIf { status == "left" },
    enrollments = classes, receivables = StudentReceivableHistoryDto("s1", "Trần Bình", 1_200_000, 1_200_000, 0),
    pendingChange = pending, changes = changes, pastEnrollments = past,
)

private fun change(kind: String, on: String = "2026-12-28", reason: String? = null, from: String? = null, to: String? = null) =
    StudentChangeDto("ch1", kind, on, reason, "Cô Thu Mẫu", "2026-12-27T03:00:00Z", fromClassName = from, toClassName = to)

private fun impact(on: String = "2026-12-27", debt: Long = 1_200_000, credit: Long = 0, months: List<ImpactMonthDto> = listOf(ImpactMonthDto("2026-12", 2_120_000))) = StudentChangeImpactDto(
    on, "2026-12-26", "2026-12-28", debt, credit, months, listOf(LeavingClassDto("c1", "Toán 9A"), LeavingClassDto("c2", "Lý 9")),
)

private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

private fun dateError(details: String) = ApiError.Http(ApiError.VALIDATION_FAILED, 422, json(details), errors = json("""{"effectiveOn":["Ngày này chưa chọn được"]}"""))

private fun conflict(reason: String = "invalid_state") = ApiError.Http(ApiError.CONFLICT_STALE, 409, json("""{"reason":"$reason"}"""))

class StudentChangeRulesTest {
    @Test
    fun `lich nghi ngay mai thi lop van la lop dang hoc`() {
        val p = student(classes = listOf(enrolled("1", "Toán 9A", "2026-12-28"), enrolled("3", "Hóa 9", "2026-11-01")), pending = change(ChangeKind.LEAVE))
        assertEquals(listOf("Toán 9A"), currentEnrollments(p).map { it.className })
        assertEquals("Học tới hết 27/12", classRowNote(p, currentEnrollments(p).single(), STR))
        assertEquals(emptyList<Any>(), currentEnrollments(p.copy(pendingChange = null)))
    }

    @Test
    fun `lenh nao hop voi trang thai nao`() {
        val active = student()
        assertTrue(changeAllowed(active, ChangeKind.PAUSE, null))
        assertTrue(changeAllowed(active, ChangeKind.LEAVE, null))
        assertFalse(changeAllowed(active, ChangeKind.RETURN, null))
        assertTrue(changeAllowed(active, ChangeKind.LEAVE_CLASS, "e1"))
        assertFalse(changeAllowed(active, ChangeKind.LEAVE_CLASS, "e9"))
        // Chỉ một lớp: rời lớp là nghỉ hẳn.
        assertFalse(changeAllowed(student(classes = listOf(enrolled("1", "Toán 9A"))), ChangeKind.LEAVE_CLASS, "e1"))
        val paused = student("paused")
        assertFalse(changeAllowed(paused, ChangeKind.PAUSE, null))
        assertTrue(changeAllowed(paused, ChangeKind.RETURN, null))
        assertTrue(changeAllowed(paused, ChangeKind.LEAVE, null))
        assertTrue(changeAllowed(student("left"), ChangeKind.RETURN, null))
        assertFalse(changeAllowed(student("left"), ChangeKind.LEAVE, null))
        // Có lịch chờ, hoặc server cũ.
        assertFalse(changeAllowed(student(pending = change(ChangeKind.LEAVE)), ChangeKind.PAUSE, null))
        assertFalse(changeAllowed(student(changes = null), ChangeKind.PAUSE, null))
    }

    @Test
    fun `banner theo lich cho va trang thai`() {
        val pending = statusBanner(student(pending = change(ChangeKind.LEAVE, reason = "Bận lịch")), STR)!!
        assertEquals("Nghỉ hẳn từ 28/12", pending.title)
        assertEquals("Lý do: Bận lịch. Tới hết 27/12 Trần Bình vẫn học bình thường.", pending.body)
        assertEquals(BannerAction.Cancel, pending.action)
        val paused = statusBanner(student("paused"), STR)!!
        assertEquals("Tạm nghỉ từ 27/12", paused.title)
        assertEquals("Giữ chỗ ở Toán 9A và Lý 9. Chưa điểm danh, chưa thu theo buổi.", paused.body)
        assertEquals(BannerAction.Return, paused.action)
        val left = statusBanner(student("left", emptyList()), STR)!!
        assertEquals("Đã nghỉ từ 27/12/2026", left.title)
        assertEquals("Lý do: Bận lịch. Hóa đơn còn nợ vẫn thu và nhắc như trước.", left.body)
        assertEquals("Tới hết 27/12 vẫn tạm nghỉ.", statusBanner(student("paused", pending = change(ChangeKind.RETURN)), STR)!!.body)
        assertEquals("Tới hết 27/12 em vẫn nghỉ.", statusBanner(student("left", pending = change(ChangeKind.RETURN)), STR)!!.body)
        assertEquals("Rời Toán 9A từ 28/12", statusBanner(student(pending = change(ChangeKind.LEAVE_CLASS, from = "Toán 9A")), STR)!!.title)
        assertEquals("Chuyển sang Toán 9B từ 28/12", statusBanner(student(pending = change(ChangeKind.TRANSFER, from = "Toán 9A", to = "Toán 9B")), STR)!!.title)
        assertNull(statusBanner(student(), STR))
        // Server cũ, và loại lệnh app chưa biết.
        assertNull(statusBanner(student("paused", changes = null), STR))
        // Nghỉ từ trước khi server ghi ngày: vẫn cho học lại được.
        val old = statusBanner(student("left", emptyList()).copy(statusEffectiveOn = null), STR)!!
        assertEquals("Đã nghỉ" to BannerAction.Return, old.title to old.action)
        assertEquals("Đổi trạng thái từ 28/12", statusBanner(student(pending = change("moi_la")), STR)!!.title)
    }

    @Test
    fun `lich su`() {
        val c = change(ChangeKind.LEAVE, reason = "Bận lịch")
        assertEquals("Nghỉ hẳn từ 28/12" to "Cô Thu Mẫu · 27/12/2026 · Bận lịch", historyLine(c, null, VN, STR))
        assertEquals("Đặt lịch nghỉ hẳn từ 28/12", historyLine(c, "ch1", VN, STR).first)
        assertEquals(
            "Đã hủy: nghỉ hẳn từ 28/12" to "Thầy Mẫu · 28/12/2026",
            historyLine(c.copy(cancelledAt = "2026-12-27T18:00:00Z", cancelledByName = "Thầy Mẫu"), null, VN, STR),
        )
        assertEquals("Chuyển từ Toán 9A sang Toán 9B từ 28/12", historyLine(change(ChangeKind.TRANSFER, from = "Toán 9A", to = "Toán 9B"), null, VN, STR).first)
    }

    @Test
    fun `hop huy lich`() {
        val leaving = student(classes = listOf(enrolled("1", "Toán 9A", "2026-12-28"), enrolled("2", "Lý 9", "2026-12-28")))
        fun text(p: StudentProfileDto, c: StudentChangeDto) = cancelText(p.copy(pendingChange = c), c, STR)
        assertEquals("Hủy lịch nghỉ của Trần Bình?" to "Trần Bình vẫn học Toán 9A, Lý 9 như cũ.", text(leaving, change(ChangeKind.LEAVE)))
        assertEquals("Hủy lịch rời Toán 9A?", text(student(), change(ChangeKind.LEAVE_CLASS, from = "Toán 9A")).first)
        assertEquals("Hủy lịch học lại của Trần Bình?" to "Trần Bình vẫn tạm nghỉ như hiện tại.", text(student("paused"), change(ChangeKind.RETURN)))
        assertEquals("Trần Bình vẫn đã nghỉ như hiện tại.", text(student("left"), change(ChangeKind.RETURN)).second)
        assertEquals(
            "Hủy chuyển sang Toán 9B?" to "Trần Bình vẫn học Toán 9A như cũ. Phụ huynh nhận tin báo hủy.",
            text(student(), change(ChangeKind.TRANSFER, from = "Toán 9A", to = "Toán 9B")),
        )
    }

    @Test
    fun `cau chan ngay`() {
        val date = LocalDate.parse("2026-12-25")
        fun text(kind: String, on: String, from: String, className: String? = null) = blockText(DateBlock(from, "2026-12-28", kind, on), date, className, STR)
        assertEquals("Đã điểm danh ngày 25/12. Chọn từ 26/12.", text("attendance", "2026-12-25", "2026-12-26"))
        assertEquals("Tháng 11 đã gửi hóa đơn. Chọn từ 01/12.", text("issued_invoice", "2026-11-01", "2026-12-01"))
        assertEquals("Đã đổi trạng thái ngày 20/12. Chọn từ 21/12.", text("status_change", "2026-12-20", "2026-12-21"))
        assertEquals("Toán 9A đã điểm danh ngày 26/12. Chọn từ 27/12.", text("class_attendance", "2026-12-26", "2026-12-27", "Toán 9A"))
        assertEquals("Chọn muộn nhất 28/12.", blockText(DateBlock(null, "2026-12-28"), LocalDate.parse("2026-12-30"), null, STR))
        // Loại chặn app chưa biết: dùng câu của server.
        assertEquals("Câu của server", blockText(DateBlock(null, null, "la", "2026-12-20", "Câu của server"), date, null, STR))
    }

    @Test
    fun `doc loi ngay cua server`() {
        val b = dateBlockOf(dateError("""{"earliestOn":"2026-12-26","latestOn":"2026-12-28","blockedBy":{"kind":"attendance","on":"2026-12-25"}}"""))!!
        assertEquals(DateBlock("2026-12-26", "2026-12-28", "attendance", "2026-12-25", "Ngày này chưa chọn được"), b)
        assertNull(dateBlockOf(ApiError.Http("VALIDATION_FAILED", 422, errors = json("""{"reason":["Thiếu lý do"]}"""))))
        assertNull(dateBlockOf(ApiError.Network))
    }

    @Test
    fun `goi y khoang ngay`() {
        fun text(kind: String, from: String?, to: String?) = dateHelper(kind, from, to, STR)
        assertEquals("Ngày đầu tiên không học. Chọn từ 26/12 đến 28/12.", text(ChangeKind.LEAVE, "2026-12-26", "2026-12-28"))
        assertEquals("Chọn từ 09/01 đến 11/01.", text(ChangeKind.RETURN, "2027-01-09", "2027-01-11"))
        assertEquals("Ngày đầu tiên không học. Chỉ chọn được ngày 28/12.", text(ChangeKind.PAUSE, "2026-12-28", "2026-12-28"))
        assertEquals("Ngày đầu tiên không học. Chọn tới hết 28/12.", text(ChangeKind.PAUSE, null, "2026-12-28"))
        assertNull(text(ChangeKind.RETURN, null, null))
    }

    @Test
    fun `khoi KHI theo tung lenh`() {
        val p = student()
        assertEquals(
            listOf(
                ImpactRow("Rời 2 lớp", "Toán 9A, Lý 9"),
                ImpactRow("Còn nợ", "Vẫn thu và nhắc ở Công nợ", 1_200_000),
                ImpactRow("Tháng 12, dự kiến", "Chưa chốt, gồm mọi lớp", 2_120_000),
            ),
            impactRows(ChangeKind.LEAVE, p, null, null, impact(), STR),
        )
        val pause = impactRows(ChangeKind.PAUSE, p, null, null, impact(debt = 0, credit = 50_000, months = listOf(ImpactMonthDto("2026-12", 800_000, "draft"))), STR)
        assertEquals(listOf("Giữ chỗ ở 2 lớp", "Đang dư", "Tháng 12, dự kiến"), pause.map { it.title })
        assertEquals("Hóa đơn nháp", pause.last().subtitle)
        assertEquals("Vẫn học Lý 9", impactRows(ChangeKind.LEAVE_CLASS, p, "e1", "Toán 9A", impact(), STR).first().title)
        assertEquals(
            listOf(ImpactRow("Tháng 01, dự kiến", "Chưa chốt, Toán 9A từ 10/01", 1_080_000)),
            impactRows(ChangeKind.RETURN, student("left", emptyList()), null, "Toán 9A", impact("2027-01-10", 0, 0, listOf(ImpactMonthDto("2027-01", 1_080_000))), STR),
        )
        assertEquals("Về lại Toán 9A, Lý 9", impactRows(ChangeKind.RETURN, student("paused"), null, null, impact(), STR).first().title)
    }

    @Test
    fun `cau duoi khoi KHI`() {
        val course = student(classes = listOf(enrolled("1", "Toán 9A", feeType = "course"), enrolled("2", "Lý 9")))
        val on = LocalDate.parse("2026-12-27")
        assertEquals(
            listOf("Học lại sớm nhất từ 28/12.", "Toán 9A thu trọn khóa nên các đợt vẫn thu theo lịch."),
            impactNotes(ChangeKind.PAUSE, course, null, on, null, emptyList(), STR),
        )
        assertEquals("Các đợt sau của Toán 9A sẽ dừng. Tiền đã thu không tự hoàn.", impactNotes(ChangeKind.LEAVE, course, null, on, null, emptyList(), STR).last())
        assertEquals(emptyList<String>(), impactNotes(ChangeKind.LEAVE_CLASS, course, "e2", on, null, emptyList(), STR))
        assertEquals("Số dự kiến chưa gồm buổi 25/12.", impactNotes(ChangeKind.LEAVE, student(), null, on, null, listOf(LocalDate.parse("2026-12-25")), STR).first())
    }

    @Test
    fun `cau xac nhan bo ve khong co`() {
        val p = student()
        assertEquals("Từ 27/12, Trần Bình rời Toán 9A và Lý 9. Còn phải thu 1.200.000 đ nợ và khoảng 2.120.000 đ của tháng 12.", confirmBody(ChangeKind.LEAVE, p, null, impact(), STR))
        assertEquals("Từ 27/12, Trần Bình rời Toán 9A và Lý 9.", confirmBody(ChangeKind.LEAVE, p, null, impact(debt = 0, months = emptyList()), STR))
        assertEquals("Từ 27/12, Trần Bình chỉ còn học Lý 9. Bạn tự hoàn 50.000 đ ngoài app.", confirmBody(ChangeKind.LEAVE_CLASS, p, "e1", impact(debt = 0, credit = 50_000, months = emptyList()), STR))
    }

    @Test
    fun `cau bao xong phan biet hieu luc ngay va dat lich`() {
        assertEquals(R.string.change_done_leave, doneSnack(ChangeKind.LEAVE, "Trần Bình", null, impact()).res)
        val planned = doneSnack(ChangeKind.LEAVE_CLASS, "Trần Bình", "Toán 9A", impact("2026-12-28"))
        assertEquals("Đã đặt lịch cho Trần Bình rời Toán 9A từ 28/12", STR(planned.res!!, planned.args))
    }

    @Test
    fun `lop de hoc lai`() {
        fun cls(id: String, name: String, readOnly: Boolean = false) = ClassDto(id, name, "Toán", 9, "offline", readOnly = readOnly)
        val own = FeeOverrideDto(150_000, discounts = listOf(FeeDiscountDto(PERCENT, "Anh em", percent = 20)))
        val list = returnClasses(listOf(cls("c3", "Hóa 9"), cls("c1", "Toán 9A"), cls("c4", "Văn 9", true)), listOf(PastEnrollmentDto("e1", "c1", "Toán 9A", feeOverride = own)))
        assertEquals(listOf("Toán 9A", "Hóa 9", "Văn 9"), list.map { it.name })
        fun detail(id: String) = ClassDetailDto(id, "", "", 9, "offline", startDate = "2026-09-01", feeType = "per_session", feeAmount = 200_000, feeRules = FeeRulesDto())
        assertEquals("Đã từng học. Dùng lại giá riêng 150.000 đ/buổi, giảm 20%", returnClassText(list[0].copy(detail = detail("c1")), STR))
        assertEquals("Đã từng học. Dùng lại học phí riêng cũ", returnClassText(list[0], STR))
        assertEquals("200.000 đ/buổi", returnClassText(list[1].copy(detail = detail("c3")), STR))
        assertNull(returnClassText(list[1], STR))
        assertEquals("Chỉ xem vì vượt gói, chưa nhận thêm em", returnClassText(list[2], STR))
    }

    @Test
    fun `diem danh cu hon ngay hieu luc khong chan, khong ro ngay thi chan`() {
        val on = LocalDate.parse("2026-12-26")
        assertFalse(WaitingSession("s", "Toán 9A", LocalDate.parse("2026-12-25")).blocks(on))
        assertTrue(WaitingSession("s", "Toán 9A", on).blocks(on))
        assertTrue(WaitingSession("s").blocks(on))
        assertEquals("Toán 9A ngày 26/12 còn lưu trên máy này. Gửi xong mới cho nghỉ được.", waitingText(ChangeKind.LEAVE, listOf(WaitingSession("s", "Toán 9A", on)), STR))
        assertEquals("2 buổi còn lưu trên máy này. Gửi xong mới cho rời lớp được.", waitingText(ChangeKind.LEAVE_CLASS, listOf(WaitingSession("a"), WaitingSession("b")), STR))
    }

    @Test
    fun `server cu thieu truong moi va loai la van doc duoc`() {
        val j = Json { ignoreUnknownKeys = true }
        val old = """{"id":"s1","fullName":"Trần Bình","status":"left","receivables":{"studentId":"s1","studentName":"Trần Bình","outstandingAmount":0,"invoiceOutstandingAmount":0,"ledgerBalanceAmount":0}}"""
        val p = j.decodeFromString(StudentProfileDto.serializer(), old)
        assertNull(p.changes)
        assertFalse(canChangeStatus(p))
        val fresh = old.dropLast(1) + ""","changes":[{"id":"x","kind":"loai_moi","effectiveOn":"2026-12-28","createdAt":"2026-12-27T03:00:00Z"}],"pendingChange":null,"pastEnrollments":[{"enrollmentId":"e1","classId":"c1","className":"Toán 9A"}]}"""
        assertEquals("Đổi trạng thái từ 28/12", historyLine(j.decodeFromString(StudentProfileDto.serializer(), fresh).changes!!.single(), null, VN, STR).first)
    }

    private val own = FeeOverrideDto(150_000, discounts = listOf(FeeDiscountDto(PERCENT, "Anh em cùng học", percent = 20)))
    private val moving = student(classes = listOf(enrolled("1", "Toán 9A").copy(feeOverride = own), enrolled("2", "Lý 9")))

    private fun to(feeType: String? = "per_session", past: PastEnrollmentDto? = null) = ReturnClass(
        "c5", "Toán 9B", false, past, ClassDetailDto("c5", "Toán 9B", "Toán", 9, "offline", startDate = "2026-09-01", feeType = feeType, feeAmount = feeType?.let { 200_000 }, feeRules = FeeRulesDto()),
        noFee = feeType == null,
    )

    @Test
    fun `chuyen lop chi khi dang hoc va lop chua luu tru`() {
        assertTrue(changeAllowed(moving, ChangeKind.TRANSFER, "e1"))
        // Lớp duy nhất vẫn chuyển được.
        assertTrue(changeAllowed(student(classes = listOf(enrolled("1", "Toán 9A"))), ChangeKind.TRANSFER, "e1"))
        assertFalse(changeAllowed(moving, ChangeKind.TRANSFER, "e9"))
        assertFalse(changeAllowed(student("paused"), ChangeKind.TRANSFER, "e1"))
        assertFalse(changeAllowed(student(pending = change(ChangeKind.TRANSFER)), ChangeKind.TRANSFER, "e1"))
        assertFalse(changeAllowed(student(classes = listOf(enrolled("1", "Toán 9A").copy(classStatus = "archived"))), ChangeKind.TRANSFER, "e1"))
    }

    @Test
    fun `lop dich, khoa lop dang hoc va chi doc, du si so van chon duoc`() {
        fun cls(id: String, name: String, readOnly: Boolean = false, n: Int = 5) =
            ClassDto(id, name, "Toán", 9, "offline", 20, n, listOf(ClassRuleDto(2, "17:30", 90), ClassRuleDto(4, "17:30", 90)), readOnly)
        val all = listOf(cls("c1", "Toán 9A"), cls("c5", "Toán 9B", n = 20), cls("c2", "Lý 9"), cls("c4", "Văn 9", true), cls("c6", "Hóa 9"))
        val list = returnClasses(all, listOf(PastEnrollmentDto("e6", "c6", "Hóa 9", feeOverride = own)), leaving = "c1", studying = setOf("c1", "c2"))
        assertEquals(listOf("Hóa 9", "Toán 9B", "Lý 9", "Văn 9"), list.map { it.name })
        assertEquals(listOf(true, true, false, false), list.map { it.open })
        val fee = to().detail
        assertEquals("T3-T5 · 17:30–19:00 · 200.000 đ/buổi · Đã đủ 20/20 học sinh", transferClassText(list[1].copy(detail = fee), true, STR))
        assertEquals("Đang học lớp này", transferClassText(list[2], true, STR))
        assertEquals("Chỉ xem vì vượt gói, chưa nhận thêm em", transferClassText(list[3], true, STR))
        assertEquals("T3-T5 · 17:30–19:00 · Đã từng học. Dùng lại học phí riêng cũ", transferClassText(list[0], true, STR))
        val noFee = list[1].copy(noFee = true, enrolled = 3)
        assertEquals("T3-T5 · 17:30–19:00 · Chưa đặt học phí nên chưa giữ được giảm trừ", transferClassText(noFee, true, STR))
        assertEquals("T3-T5 · 17:30–19:00 · Chưa đặt học phí", transferClassText(noFee, false, STR))
    }

    @Test
    fun `D2_27 chuyen lop hien so cua server, thang truoc no, khong no thi bo`() {
        val i = impact("2026-12-28", credit = 50_000, months = listOf(ImpactMonthDto("2026-11", 500_000, "draft"), ImpactMonthDto("2026-12", 1_100_000)))
        assertEquals(
            listOf(
                ImpactRow("Tháng 11, dự kiến", "Hóa đơn nháp", 500_000),
                ImpactRow("Tháng 12, dự kiến", "Chưa chốt, gồm mọi lớp", 1_100_000),
                ImpactRow("Còn nợ", "Giữ nguyên", 1_200_000),
                ImpactRow("Đang dư", "Giữ nguyên", 50_000),
            ),
            impactRows(ChangeKind.TRANSFER, moving, "e1", "Toán 9B", i, STR),
        )
        assertEquals(1, impactRows(ChangeKind.TRANSFER, moving, "e1", "Toán 9B", impact(debt = 0), STR).size)
    }

    private fun notes(from: String, target: ReturnClass, on: String = "2026-12-28", o: FeeOverrideDto? = null) = impactNotes(
        ChangeKind.TRANSFER, student(classes = listOf(enrolled("1", "Toán 9A", feeType = from).copy(feeOverride = o))), "e1", LocalDate.parse(on), target, emptyList(), STR,
        today = LocalDate.parse("2026-12-27"),
    )

    @Test
    fun `D2_15 D2_27 D2_57 cau giai thich tien thang chuyen`() {
        val told = "Phụ huynh nhận một thông báo đổi lớp."
        assertEquals(listOf("Tháng 12 chỉ thu một lớp theo tháng, lớp kia thu từ tháng sau.", told), notes("monthly", to("monthly")))
        // Ngày 1: chỉ có lớp mới trong tháng.
        assertEquals(listOf(told), notes("monthly", to("monthly"), "2027-01-01"))
        assertEquals(listOf("Toán 9A thu theo tháng, tháng này tính theo số buổi Trần Bình học.", told), notes("monthly", to("per_session")))
        assertEquals(listOf("Toán 9B thu theo tháng, tháng này tính theo số buổi Trần Bình học.", told), notes("per_session", to("monthly")))
        // Ngày chuyển ở tháng khác thì không nói "tháng này".
        assertEquals(listOf("Toán 9A thu theo tháng, tháng 01/2027 tính theo số buổi Trần Bình học.", told), notes("monthly", to("per_session"), "2027-01-02"))
        assertEquals(listOf("Toán 9A thu theo tháng, tháng 11/2026 tính theo số buổi Trần Bình học.", told), notes("monthly", to("per_session"), "2026-11-30"))
        assertEquals(listOf("Toán 9B thu theo tháng, tháng này tính theo số buổi Trần Bình học.", "Tiền trọn khóa đã thu không tự hoàn.", told), notes("course", to("monthly")))
        assertEquals(listOf(told), notes("per_session", to("per_session")))
        // Lớp đích chưa có học phí, hoặc chưa tải được: không đoán.
        assertEquals(listOf(told), notes("monthly", to(null)))
        assertEquals(listOf(told), notes("monthly", to().copy(detail = null)))
    }

    @Test
    fun `D2_17 noi truoc gia rieng va cach tinh vang rieng khong mang sang`() {
        assertEquals("Giá riêng 150.000 đ/buổi ở Toán 9A không mang sang.", notes("per_session", to(), o = own).first())
        assertEquals("Cách tính buổi vắng riêng ở Toán 9A không mang sang.", notes("per_session", to(), o = FeeOverrideDto(chargeExcused = false)).first())
        // Lớp từng học hoặc chưa có học phí: giảm trừ cũng không theo.
        val gone = "Giảm trừ ở Toán 9A không mang sang."
        assertTrue(gone in notes("per_session", to(past = PastEnrollmentDto("e5", "c5", "Toán 9B")), o = own))
        assertTrue(gone in notes("per_session", to(null), o = own))
        assertFalse(gone in notes("per_session", to(), o = own))
        // Trùng với lớp thì không phải mức riêng.
        assertEquals(1, notes("per_session", to(), o = FeeOverrideDto(chargeExcused = true)).size)
    }

    @Test
    fun `D2_39 giu giam tru`() {
        val amount = FeeDiscountDto("amount", "Hỗ trợ", amount = 200_000)
        assertEquals("Anh em cùng học · 20%, Hỗ trợ · 200.000 đ/tháng", discountNames(own.discounts + amount, "per_session", STR))
        val on = LocalDate.parse("2026-12-28")
        val cap = "Khoản giảm theo số tiền chỉ trừ tổng 200.000 đ cho cả hai lớp trong tháng chuyển."
        assertEquals(cap, discountCap(listOf(amount), on, STR))
        assertEquals("$cap Giảm theo % vẫn tính riêng.", discountCap(own.discounts + amount, on, STR))
        assertNull(discountCap(own.discounts, on, STR))
        assertNull(discountCap(listOf(amount), LocalDate.parse("2027-01-01"), STR))
    }

    @Test
    fun `hop xac nhan va cau bao chuyen lop`() {
        val i = impact("2026-12-28", months = listOf(ImpactMonthDto("2026-12", 2_440_000)))
        assertEquals(
            "Từ 28/12, Trần Bình rời Toán 9A và học Toán 9B. Tháng 12 dự kiến 2.440.000 đ cho mọi lớp. Giá riêng 150.000 đ/buổi ở Toán 9A không mang sang. Phụ huynh nhận một thông báo.",
            confirmBody(ChangeKind.TRANSFER, moving, "e1", i, STR, to()),
        )
        assertEquals("Từ 27/12, Trần Bình rời Toán 9A và học Toán 9B. Phụ huynh nhận một thông báo.", confirmBody(ChangeKind.TRANSFER, student(), "e1", impact(months = emptyList()), STR, to()))
        assertTrue("Giảm trừ ở Toán 9A không mang sang." in confirmBody(ChangeKind.TRANSFER, moving, "e1", i, STR, to(), keepDiscounts = false))
        val planned = doneSnack(ChangeKind.TRANSFER, "Trần Bình", "Toán 9B", i)
        assertEquals("Đã đặt lịch chuyển Trần Bình sang Toán 9B từ 28/12", STR(planned.res!!, planned.args))
        val now = doneSnack(ChangeKind.TRANSFER, "Trần Bình", "Toán 9B", impact())
        assertEquals("Đã chuyển Trần Bình sang Toán 9B từ 27/12", STR(now.res!!, now.args))
        assertEquals("Ngày đầu tiên học lớp mới. Chọn từ 26/12 đến 28/12.", dateHelper(ChangeKind.TRANSFER, "2026-12-26", "2026-12-28", STR))
        assertEquals("1 buổi còn lưu trên máy này. Gửi xong mới chuyển lớp được.", waitingText(ChangeKind.TRANSFER, listOf(WaitingSession("a")), STR))
    }
}

private class FakePending(var sessions: List<WaitingSession> = emptyList()) : PendingAttendance {
    var sent = 0
    val discarded = mutableListOf<Set<String>>()
    var onSend: suspend () -> Unit = { sessions = emptyList() }
    override suspend fun of(studentId: String) = sessions
    override suspend fun send() { sent++; onSend() }
    override suspend fun discard(sessionIds: Set<String>) { discarded += sessionIds; sessions = sessions.filter { it.sessionId !in sessionIds } }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StudentChangeViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val api = FakeClassesApi().apply {
        profile = student()
        changeResult = { impact(it.effectiveOn ?: "2026-12-27") }
    }
    private val pending = FakePending()
    private val planApi = FakePlanApi()

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    private fun TestScope.vm(kind: String = ChangeKind.LEAVE, enrollmentId: String? = null) =
        StudentChangeViewModel(api, pending, plan(planApi), "s1", kind, enrollmentId) { STR(it, emptyList()) }.also { advanceUntilIdle() }

    private val sent get() = api.changeBodies.filter { !it.dryRun }
    private val sentKeys get() = api.changeBodies.zip(api.changeKeys).filter { !it.first.dryRun }.map { it.second }

    private fun TestScope.leave(vm: StudentChangeViewModel) {
        vm.setReason(LeaveReason.Busy)
        vm.submit()
        advanceUntilIdle()
        vm.confirm()
        advanceUntilIdle()
    }

    @Test
    fun `nghi han, xem truoc roi hoi lai roi moi gui`() = runTest(dispatcher) {
        val vm = vm()
        assertEquals(StudentChangeRequest("leave", dryRun = true), api.changeBodies.single())
        assertNull(api.changeKeys.single())
        assertEquals(LocalDate.parse("2026-12-27"), vm.state.value.date)
        assertFalse(vm.state.value.unsaved)
        // Thiếu lý do: không hỏi server, không mở hộp.
        vm.submit()
        advanceUntilIdle()
        assertTrue(vm.state.value.showErrors)
        assertEquals(1, api.changeBodies.size)

        vm.setReason(LeaveReason.Busy)
        api.changeResult = { impact(it.effectiveOn!!, debt = 900_000) }
        vm.submit()
        advanceUntilIdle()
        // Hộp mở với số vừa tính lại, chưa gửi thật.
        assertTrue(vm.state.value.confirming)
        assertEquals(900_000, vm.state.value.impact!!.outstandingAmount)
        assertTrue(sent.isEmpty())

        vm.confirm()
        vm.confirm()
        advanceUntilIdle()
        assertEquals(listOf(StudentChangeRequest("leave", "2026-12-27", "Bận lịch")), sent)
        assertEquals(R.string.change_done_leave, (vm.state.value.result as EditResult.Done).snack.res)
    }

    @Test
    fun `ly do Khac phai ghi ro`() = runTest(dispatcher) {
        val vm = vm()
        vm.setReason(LeaveReason.Other)
        vm.submit()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirming)
        vm.setReasonText("  Chuyển nhà ")
        vm.submit()
        advanceUntilIdle()
        vm.confirm()
        advanceUntilIdle()
        assertEquals("Chuyển nhà", sent.single().reason)
    }

    @Test
    fun `tam nghi khong can ly do va khong hop xac nhan`() = runTest(dispatcher) {
        val vm = vm(ChangeKind.PAUSE)
        vm.submit()
        vm.submit()
        advanceUntilIdle()
        assertEquals(StudentChangeRequest("pause", "2026-12-27"), sent.single())
    }

    @Test
    fun `doi ngay thi ket qua cu den muon khong ghi de`() = runTest(dispatcher) {
        val vm = vm()
        val slow = CompletableDeferred<Unit>()
        api.changeResult = { r -> if (r.effectiveOn == "2026-12-26") slow.await(); impact(r.effectiveOn!!, debt = if (r.effectiveOn == "2026-12-26") 1 else 2) }
        vm.setDate(LocalDate.parse("2026-12-26"))
        advanceUntilIdle()
        assertNull(vm.state.value.impact)
        assertFalse(vm.state.value.canSubmit)
        vm.setDate(LocalDate.parse("2026-12-28"))
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals("2026-12-28", vm.state.value.impact!!.effectiveOn)
        assertEquals(2, vm.state.value.impact!!.outstandingAmount)
    }

    @Test
    fun `ngay bi chan thi bao ly do, tat nut, chon lai duoc`() = runTest(dispatcher) {
        val vm = vm()
        api.fail = { if (it == "change:dry") dateError("""{"earliestOn":"2026-12-27","latestOn":"2026-12-28","blockedBy":{"kind":"attendance","on":"2026-12-26"}}""") else null }
        vm.setDate(LocalDate.parse("2026-12-26"))
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("attendance", s.dateBlock!!.kind)
        assertEquals("2026-12-27", s.earliestOn)
        assertNull(s.impact)
        assertFalse(s.canSubmit)
        api.fail = { null }
        vm.setDate(LocalDate.parse("2026-12-27"))
        advanceUntilIdle()
        assertNull(vm.state.value.dateBlock)
        assertTrue(vm.state.value.canSubmit)
    }

    @Test
    fun `server tu choi ngay luc dang o hop thi dong hop va bao o o ngay`() = runTest(dispatcher) {
        val vm = vm()
        api.fail = { if (it == "change") dateError("""{"earliestOn":"2026-12-28","latestOn":"2026-12-28","blockedBy":{"kind":"attendance","on":"2026-12-27"}}""") else null }
        leave(vm)
        assertFalse(vm.state.value.confirming)
        assertEquals("2026-12-27", vm.state.value.dateBlock!!.on)
        assertNull(vm.state.value.problem)
    }

    @Test
    fun `chua chon duoc ngay nao`() = runTest(dispatcher) {
        api.changeResult = { impact("2026-12-28").copy(earliestOn = "2026-12-29") }
        assertFalse(vm().state.value.canSubmit)
    }

    @Test
    fun `mat phan hoi, bam lai gui dung khoa cu khong xem truoc lai`() = runTest(dispatcher) {
        val vm = vm()
        api.failAfter = { if (it == "change") ApiError.Timeout else null }
        leave(vm)
        assertEquals(ChangeProblem.Unsure, vm.state.value.problem)
        assertTrue(vm.state.value.unsure)
        val previews = api.calls.count { it == "change:dry" }
        api.failAfter = { null }
        vm.submit()
        advanceUntilIdle()
        assertEquals(previews, api.calls.count { it == "change:dry" })
        assertEquals(1, sentKeys.toSet().size)
        assertTrue(vm.state.value.result is EditResult.Done)
    }

    @Test
    fun `loi chac chan thi lan sau la khoa moi`() = runTest(dispatcher) {
        val vm = vm()
        api.fail = { if (it == "change") ApiError.Http("X", 400) else null }
        leave(vm)
        assertEquals(ChangeProblem.SaveFailed, vm.state.value.problem)
        assertFalse(vm.state.value.unsure)
        api.fail = { null }
        vm.submit()
        advanceUntilIdle()
        vm.confirm()
        advanceUntilIdle()
        assertEquals(2, sentKeys.size)
        assertNotEquals(sentKeys[0], sentKeys[1])
    }

    @Test
    fun `may khac vua doi, con hop thi tai lai form va giu noi dung`() = runTest(dispatcher) {
        val vm = vm()
        api.fail = { if (it == "change") conflict() else null }
        leave(vm)
        val s = vm.state.value
        assertEquals(ChangeProblem.Conflict, s.problem)
        assertEquals(LeaveReason.Busy, s.reason)
        assertFalse(s.saving)
        assertNull(s.result)
        assertTrue(s.canSubmit)
    }

    @Test
    fun `may khac vua dat lich thi ve ho so kem cau bao`() = runTest(dispatcher) {
        val vm = vm()
        api.fail = { if (it == "change:dry") conflict("pending_change") else null }
        api.profile = student(pending = change(ChangeKind.PAUSE))
        vm.setDate(LocalDate.parse("2026-12-28"))
        advanceUntilIdle()
        assertEquals(R.string.change_conflict, (vm.state.value.result as EditResult.Done).snack.res)
    }

    @Test
    fun `xem truoc 409 mai thi dung lai cho thu lai`() = runTest(dispatcher) {
        val vm = vm()
        val before = api.changeBodies.size
        // Chặn ở 20 lần để ca này không treo khi vòng lặp quay lại.
        api.fail = { if (it == "change:dry" && api.changeBodies.size - before < 20) conflict("ly_do_moi") else null }
        vm.setDate(LocalDate.parse("2026-12-28"))
        advanceUntilIdle()
        assertEquals(2, api.changeBodies.size - before)
        assertTrue(vm.state.value.previewFailed)
        assertFalse(vm.state.value.previewing)
        assertFalse(vm.state.value.canSubmit)
        api.fail = { null }
        vm.retryPreview()
        advanceUntilIdle()
        assertTrue(vm.state.value.canSubmit)
    }

    @Test
    fun `loi tai, loi tinh, khong thay ho so`() = runTest(dispatcher) {
        api.fail = { if (it.startsWith("profile")) ApiError.Network else null }
        val vm = vm()
        assertTrue(vm.state.value.loadFailed)
        api.fail = { if (it == "change:dry") ApiError.Http("X", 500) else null }
        vm.load()
        advanceUntilIdle()
        assertTrue(vm.state.value.previewFailed)
        assertFalse(vm.state.value.canSubmit)
        api.fail = { null }
        vm.retryPreview()
        advanceUntilIdle()
        assertTrue(vm.state.value.canSubmit)
        api.fail = { ApiError.Http("NOT_FOUND", 404) }
        vm.setDate(LocalDate.parse("2026-12-28"))
        advanceUntilIdle()
        assertEquals(EditResult.Unknown, vm.state.value.result)
    }

    @Test
    fun `diem danh cho gui tu ngay hieu luc thi chan toi khi gui xong`() = runTest(dispatcher) {
        pending.sessions = listOf(WaitingSession("b1", "Toán 9A", LocalDate.parse("2026-12-27")))
        val vm = vm()
        assertEquals(1, vm.state.value.waiting.size)
        assertEquals(0, pending.sent)
        assertFalse(vm.state.value.canSubmit)
        pending.onSend = {}
        vm.sendWaiting()
        advanceUntilIdle()
        assertTrue(vm.state.value.sendFailed)
        pending.onSend = { pending.sessions = emptyList() }
        vm.sendWaiting()
        advanceUntilIdle()
        assertTrue(vm.state.value.canSubmit)
        assertEquals(2, api.changeBodies.size)
    }

    @Test
    fun `doi sang ngay sau buoi cho thi khong chan nua`() = runTest(dispatcher) {
        pending.sessions = listOf(WaitingSession("b1", "Toán 9A", LocalDate.parse("2026-12-27")))
        pending.onSend = {}
        val vm = vm()
        vm.setDate(LocalDate.parse("2026-12-28"))
        advanceUntilIdle()
        assertTrue(vm.state.value.waiting.isEmpty())
        assertEquals(listOf(LocalDate.parse("2026-12-27")), vm.state.value.missing)
        assertTrue(vm.state.value.canSubmit)
    }

    @Test
    fun `buoi cu tu gui truoc roi tinh lai`() = runTest(dispatcher) {
        pending.sessions = listOf(WaitingSession("b1", "Toán 9A", LocalDate.parse("2026-12-20")))
        val vm = vm()
        assertEquals(1, pending.sent)
        assertEquals(2, api.changeBodies.size)
        assertTrue(vm.state.value.missing.isEmpty())
    }

    @Test
    fun `lo vuot goi chi bo duoc`() = runTest(dispatcher) {
        pending.sessions = listOf(WaitingSession("b1", "Toán 9A", LocalDate.parse("2026-12-27"), planLimited = true))
        val vm = vm()
        vm.discardWaiting()
        advanceUntilIdle()
        assertEquals(listOf(setOf("b1")), pending.discarded)
        assertTrue(vm.state.value.canSubmit)
    }

    @Test
    fun `vua diem danh tren may sau khi xem truoc thi chua gui lenh`() = runTest(dispatcher) {
        val vm = vm(ChangeKind.PAUSE)
        pending.sessions = listOf(WaitingSession("b1", "Toán 9A", LocalDate.parse("2026-12-27")))
        vm.submit()
        advanceUntilIdle()
        assertTrue(sent.isEmpty())
        assertEquals(1, vm.state.value.waiting.size)
    }

    private fun left() {
        api.profile = student("left", emptyList(), past = listOf(PastEnrollmentDto("e1", "c1", "Toán 9A")))
        api.detail = ClassDetailDto("c1", "Toán 9A", "Toán", 9, "offline", startDate = "2026-09-01")
        api.page = {
            ClassPageDto(listOf(ClassDto("c1", "Toán 9A", "Toán", 9, "offline"), ClassDto("c2", "Lý 9", "Lý", 9, "offline"), ClassDto("c4", "Văn 9", "Văn", 9, "offline", readOnly = true)), 3)
        }
    }

    @Test
    fun `hoc lai sau khi nghi han phai chon lop`() = runTest(dispatcher) {
        left()
        val vm = vm(ChangeKind.RETURN)
        assertTrue(api.changeBodies.isEmpty())
        assertFalse(vm.state.value.canSubmit)
        vm.pickClass("c4")
        advanceUntilIdle()
        assertNull(vm.state.value.classId)
        vm.pickClass("c1")
        advanceUntilIdle()
        assertEquals(StudentChangeRequest("return", classId = "c1", dryRun = true), api.changeBodies.single())
        vm.submit()
        advanceUntilIdle()
        assertEquals(StudentChangeRequest("return", "2026-12-27", classId = "c1"), sent.single())
    }

    @Test
    fun `doi lop ma ngay het hop le thi ve mac dinh va bao`() = runTest(dispatcher) {
        left()
        val vm = vm(ChangeKind.RETURN)
        vm.pickClass("c1")
        advanceUntilIdle()
        api.changeResult = { r ->
            if (r.effectiveOn == "2026-12-27") throw dateError("""{"earliestOn":"2026-12-28","latestOn":"2026-12-28","blockedBy":{"kind":"class_attendance","on":"2026-12-27"}}""")
            impact("2026-12-28")
        }
        vm.pickClass("c2")
        advanceUntilIdle()
        assertTrue(vm.state.value.dateMoved)
        assertEquals(LocalDate.parse("2026-12-28"), vm.state.value.date)
        assertTrue(vm.state.value.canSubmit)
    }

    @Test
    fun `hoc lai tu tam nghi khi lop dang giu chi doc thi khoa`() = runTest(dispatcher) {
        api.profile = student("paused")
        api.page = { ClassPageDto(listOf(ClassDto("c2", "Lý 9", "Lý", 9, "offline", readOnly = true)), 1) }
        val vm = vm(ChangeKind.RETURN)
        assertEquals("Lý 9", vm.state.value.lockedClass)
        assertFalse(vm.state.value.canSubmit)
    }

    @Test
    fun `hoc lai vuot goi`() = runTest(dispatcher) {
        api.profile = student("paused")
        val vm = vm(ChangeKind.RETURN)
        api.fail = { if (it == "change" && planApi.granted == 0) limit402(20, 20) else null }
        vm.submit()
        advanceUntilIdle()
        assertEquals(LimitKind.Return, vm.gate.state.value.dialog?.limit?.kind)
        vm.gate.dismiss()
        assertTrue(vm.state.value.canSubmit)
        vm.submit()
        advanceUntilIdle()
        // Bật thử xong tự gửi lại đúng ngày đã chọn.
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(3, sent.size)
        assertEquals(1, sent.distinct().size)
        assertEquals(EditResult.Done(Snack(R.string.plan_saved_return)), vm.state.value.result)
    }

    @Test
    fun `hoc lai vuot goi ngay luc xem truoc thi khong tu mo hop thoai va khong tu luu`() = runTest(dispatcher) {
        api.profile = student("paused")
        api.fail = { if (it == "change:dry" && planApi.granted == 0) limit402(20, 20) else null }
        val vm = vm(ChangeKind.RETURN)
        assertTrue(vm.state.value.overLimit)
        assertNull(vm.state.value.date)
        assertNull(vm.gate.state.value.dialog)
        assertTrue(vm.state.value.canSubmit)
        vm.submit()
        advanceUntilIdle()
        assertEquals(LimitKind.ReturnPreview, vm.gate.state.value.dialog?.limit?.kind)
        vm.gate.primary()
        advanceUntilIdle()
        assertFalse(vm.state.value.overLimit)
        assertNull(vm.state.value.problem)
        assertEquals(LocalDate.parse("2026-12-27"), vm.state.value.date)
        assertTrue(sent.isEmpty())
        vm.submit()
        advanceUntilIdle()
        assertEquals(1, sent.size)
    }

    @Test
    fun `hoc lai vuot goi luc xem truoc, da co cho thi bam lai hien ngay`() = runTest(dispatcher) {
        api.profile = student("paused")
        api.fail = { if (it == "change:dry") limit402(20, 20) else null }
        val vm = vm(ChangeKind.RETURN)
        api.fail = { null }
        vm.submit()
        advanceUntilIdle()
        assertNull(vm.gate.state.value.dialog)
        assertNotNull(vm.state.value.impact)
        assertNull(vm.state.value.problem)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `roi mot lop`() = runTest(dispatcher) {
        val vm = vm(ChangeKind.LEAVE_CLASS, "e1")
        vm.submit()
        advanceUntilIdle()
        vm.confirm()
        advanceUntilIdle()
        assertEquals(StudentChangeRequest("leave_class", "2026-12-27", enrollmentId = "e1"), sent.single())
        assertEquals(listOf("Trần Bình", "27/12", "Toán 9A"), (vm.state.value.result as EditResult.Done).snack.args)
    }

    /** Trần Bình học Toán 9A (giảm 20%) và Lý 9; còn Toán 9B, Hóa 9 (từng học), Văn 9 chỉ đọc. */
    private fun transferring(discounts: List<FeeDiscountDto> = listOf(FeeDiscountDto(PERCENT, "Anh em", percent = 20))) {
        api.profile = student(
            classes = listOf(enrolled("1", "Toán 9A").copy(feeOverride = FeeOverrideDto(150_000, discounts = discounts)), enrolled("2", "Lý 9")),
            past = listOf(PastEnrollmentDto("e6", "c6", "Hóa 9")),
        )
        api.detail = ClassDetailDto("c5", "Toán 9B", "Toán", 9, "offline", startDate = "2026-09-01", feeType = "per_session", feeAmount = 200_000)
        api.page = {
            ClassPageDto(listOf("c1" to "Toán 9A", "c5" to "Toán 9B", "c2" to "Lý 9", "c4" to "Văn 9", "c6" to "Hóa 9").map { (id, n) -> ClassDto(id, n, "Toán", 9, "offline", readOnly = id == "c4") }, 5)
        }
    }

    private fun TestScope.transferVm(pick: String? = "c5") = vm(ChangeKind.TRANSFER, "e1").also {
        if (pick != null) it.pickClass(pick)
        advanceUntilIdle()
    }

    private fun TestScope.transfer(vm: StudentChangeViewModel) {
        vm.submit()
        advanceUntilIdle()
        vm.confirm()
        vm.confirm()
        advanceUntilIdle()
    }

    @Test
    fun `chuyen lop, chon lop roi xem truoc, xac nhan roi moi gui`() = runTest(dispatcher) {
        transferring()
        val vm = transferVm(pick = null)
        // Chưa chọn lớp: chưa hỏi server. Lớp đang học và chỉ đọc không chọn được.
        vm.pickClass("c2")
        vm.pickClass("c4")
        vm.pickClass("c1")
        advanceUntilIdle()
        assertTrue(api.changeBodies.isEmpty())
        assertFalse(vm.state.value.canSubmit)
        vm.pickClass("c5")
        advanceUntilIdle()
        assertEquals(StudentChangeRequest("transfer", enrollmentId = "e1", toClassId = "c5", keepDiscounts = true, dryRun = true), api.changeBodies.single())
        assertTrue(vm.state.value.asksDiscounts)
        vm.submit()
        advanceUntilIdle()
        assertTrue(vm.state.value.confirming)
        assertTrue(sent.isEmpty())
        vm.confirm()
        vm.confirm()
        advanceUntilIdle()
        assertEquals(StudentChangeRequest("transfer", "2026-12-27", enrollmentId = "e1", toClassId = "c5", keepDiscounts = true), sent.single())
        assertEquals(listOf("Trần Bình", "27/12", "Toán 9B"), (vm.state.value.result as EditResult.Done).snack.args)
    }

    @Test
    fun `chuyen lop vuot goi cung qua hop thoai goi, bat thu xong tu gui lai`() = runTest(dispatcher) {
        transferring()
        val vm = transferVm()
        api.fail = { if (it == "change" && planApi.granted == 0) limit402(20, 20) else null }
        transfer(vm)
        assertEquals(LimitKind.Return, vm.gate.state.value.dialog?.limit?.kind)
        assertFalse(vm.state.value.confirming)
        vm.gate.primary()
        advanceUntilIdle()
        assertEquals(2, sent.size)
        assertEquals(1, sent.distinct().size)
        // Câu "đã lưu lịch học lại" không hợp chuyển lớp: báo như chuyển lớp thường.
        assertEquals(listOf("Trần Bình", "27/12", "Toán 9B"), (vm.state.value.result as EditResult.Done).snack.args)
    }

    @Test
    fun `D2_17 cong tac giu giam tru theo lop dich`() = runTest(dispatcher) {
        transferring()
        val vm = transferVm()
        vm.setKeepDiscounts(false)
        advanceUntilIdle()
        // Đổi công tắc là tính lại.
        assertEquals(listOf(true, false), api.changeBodies.map { it.keepDiscounts })
        // Lớp từng học dùng lại mức cũ: không hỏi.
        vm.pickClass("c6")
        advanceUntilIdle()
        assertFalse(vm.state.value.asksDiscounts)
        assertEquals(false, api.changeBodies.last().keepDiscounts)
        // Không có giảm trừ thì không hỏi.
        transferring(emptyList())
        val none = transferVm()
        assertFalse(none.state.value.asksDiscounts)
        assertNull(api.changeBodies.last().keepDiscounts)
    }

    @Test
    fun `lop dich chua co hoc phi thi khong giu giam tru`() = runTest(dispatcher) {
        transferring()
        api.detail = api.detail!!.copy(feeType = null, feeAmount = null)
        val vm = transferVm()
        assertFalse(vm.state.value.asksDiscounts)
        assertEquals(false, api.changeBodies.last().keepDiscounts)
    }

    @Test
    fun `lop them nham roi roi ngay khong phai lop tung hoc, van hoi giu giam tru`() = runTest(dispatcher) {
        fun past(leftOn: String) = api.profile!!.let { p -> p.copy(enrollments = p.enrollments + enrolled("6", "Hóa 9", leftOn = leftOn)) }
        transferring()
        // Vào 07/09 rời 07/09: chưa học ngày nào.
        api.profile = past("2026-09-07")
        val vm = transferVm("c6")
        assertTrue(vm.state.value.asksDiscounts)
        assertEquals(true, api.changeBodies.last().keepDiscounts)
        // Có học thì dùng lại mức cũ.
        transferring()
        api.profile = past("2026-10-01")
        val studied = transferVm("c6")
        assertFalse(studied.state.value.asksDiscounts)
        assertEquals(false, api.changeBodies.last().keepDiscounts)
    }

    @Test
    fun `hoc phi lop dich ve truoc loi 422 van tu tinh lai`() = runTest(dispatcher) {
        transferring()
        api.detail = api.detail!!.copy(feeType = null, feeAmount = null)
        val fee = CompletableDeferred<Unit>()
        val preview = CompletableDeferred<Unit>()
        api.onGet = { fee.await() }
        api.changeResult = { r -> if (r.keepDiscounts == true) { preview.await(); throw noFeeError() } else impact(r.effectiveOn ?: "2026-12-27") }
        val vm = transferVm()
        fee.complete(Unit)
        advanceUntilIdle()
        preview.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(true, false), api.changeBodies.map { it.keepDiscounts })
        assertTrue(vm.state.value.canSubmit)
    }

    @Test
    fun `hoc phi cu ve sau 422 khong bat lai giu giam tru`() = runTest(dispatcher) {
        transferring()
        val fee = CompletableDeferred<Unit>()
        api.onGet = { fee.await() }
        api.changeResult = { body ->
            if (body.keepDiscounts == true) throw noFeeError()
            impact(body.effectiveOn ?: "2026-12-27")
        }
        val vm = transferVm()
        assertEquals(true, vm.state.value.picked?.noFee)
        vm.submit()
        advanceUntilIdle()
        assertTrue(vm.state.value.confirming)

        fee.complete(Unit)
        advanceUntilIdle()
        assertEquals(true, vm.state.value.picked?.noFee)
        assertFalse(vm.state.value.asksDiscounts)
        vm.confirm()
        advanceUntilIdle()
        assertEquals(false, sent.single().keepDiscounts)
    }

    @Test
    fun `doi giu giam tru khong the xac nhan ban cu ke ca khi ket qua cu ve muon`() = runTest(dispatcher) {
        transferring()
        val vm = transferVm()
        val old = CompletableDeferred<Unit>()
        api.changeResult = { body ->
            if (body.keepDiscounts == true) withContext(NonCancellable) { old.await() }
            impact(body.effectiveOn ?: "2026-12-27", debt = if (body.keepDiscounts == true) 1 else 2)
        }
        vm.submit()
        advanceUntilIdle()
        vm.setKeepDiscounts(false)
        vm.submit()
        vm.confirm()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirming)
        assertTrue(sent.isEmpty())

        old.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, vm.state.value.impact!!.outstandingAmount)
        assertFalse(vm.state.value.confirming)
        transfer(vm)
        assertEquals(false, sent.single().keepDiscounts)
    }

    @Test
    fun `tai hoc phi doi noi dung thi dong hop cu va doi xem truoc moi`() = runTest(dispatcher) {
        transferring()
        val fee = CompletableDeferred<Unit>()
        api.onGet = { fee.await() }
        api.detail = api.detail!!.copy(feeType = null, feeAmount = null)
        val vm = transferVm()
        vm.submit()
        advanceUntilIdle()
        assertTrue(vm.state.value.confirming)

        fee.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.confirming)
        assertEquals(false, api.changeBodies.last().keepDiscounts)
        vm.confirm()
        advanceUntilIdle()
        assertTrue(sent.isEmpty())
        transfer(vm)
        assertEquals(false, sent.single().keepDiscounts)
    }

    @Test
    fun `hoc phi ve luc dang gui diem danh thi cho gui xong moi tinh lai`() = runTest(dispatcher) {
        transferring()
        val fee = CompletableDeferred<Unit>()
        val sending = CompletableDeferred<Unit>()
        api.onGet = { fee.await() }
        api.detail = api.detail!!.copy(feeType = null, feeAmount = null)
        pending.sessions = listOf(WaitingSession("b1", "Toán 9A", LocalDate.parse("2026-12-27")))
        pending.onSend = { sending.await(); pending.sessions = emptyList() }
        val vm = transferVm()
        vm.sendWaiting()
        advanceUntilIdle()
        assertEquals(1, pending.sent)

        fee.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.asksDiscounts)
        assertTrue(vm.state.value.sending)
        assertEquals(listOf(true), api.changeBodies.map { it.keepDiscounts })

        sending.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.sending)
        assertTrue(vm.state.value.waiting.isEmpty())
        assertTrue(vm.state.value.canSubmit)
        assertEquals(listOf(true, false), api.changeBodies.map { it.keepDiscounts })
    }

    @Test
    fun `huy gui diem danh thi mo lai nut gui`() = runTest(dispatcher) {
        pending.sessions = listOf(WaitingSession("b1", "Toán 9A", LocalDate.parse("2026-12-27")))
        val vm = vm()
        pending.onSend = { throw CancellationException() }
        vm.sendWaiting()
        advanceUntilIdle()
        assertFalse(vm.state.value.sending)
        assertEquals(1, vm.state.value.waiting.size)

        pending.onSend = { pending.sessions = emptyList() }
        vm.sendWaiting()
        advanceUntilIdle()
        assertTrue(vm.state.value.canSubmit)
    }

    @Test
    fun `hoc phi ve sau khi mat phan hoi chuyen lop thi gui lai dung noi dung va khoa cu`() = runTest(dispatcher) {
        transferring()
        val fee = CompletableDeferred<Unit>()
        api.onGet = { fee.await() }
        api.detail = api.detail!!.copy(feeType = null, feeAmount = null)
        val vm = transferVm()
        api.failAfter = { if (it == "change") ApiError.Timeout else null }
        transfer(vm)
        val original = sent.single()
        val key = sentKeys.single()
        assertEquals(true, original.keepDiscounts)
        assertNotNull(key)
        assertEquals(ChangeProblem.Unsure, vm.state.value.problem)
        val previews = api.calls.count { it == "change:dry" }

        fee.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.asksDiscounts)
        assertTrue(vm.state.value.canSubmit)
        vm.submit()
        advanceUntilIdle()
        assertTrue(vm.state.value.unsure)
        api.failAfter = { null }
        vm.submit()
        advanceUntilIdle()

        assertEquals(previews, api.calls.count { it == "change:dry" })
        assertEquals(List(3) { original }, sent)
        assertEquals(List(3) { key }, sentKeys)
        assertTrue(vm.state.value.result is EditResult.Done)
    }

    @Test
    fun `may chu tu choi ro vi lop dich doi thi khong con la chua ro da luu`() = runTest(dispatcher) {
        for (e in listOf(conflict("already_in_class"), ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402))) {
            transferring()
            val vm = transferVm()
            api.fail = { if (it == "change") ApiError.Timeout else null }
            transfer(vm)
            assertTrue(vm.state.value.unsure)
            api.fail = { if (it == "change") e else null }
            vm.submit()
            advanceUntilIdle()
            assertEquals(ChangeProblem.ClassChanged("Toán 9B"), vm.state.value.problem)
            assertFalse(vm.state.value.unsure)
            api.fail = { null }
        }
    }

    private fun noFeeError() = ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = json("""{"keepDiscounts":["Lớp mới chưa có học phí nên chưa giữ được giảm trừ."]}"""))

    @Test
    fun `chua tai duoc hoc phi lop dich, server bao 422 thi tu bo giu giam tru`() = runTest(dispatcher) {
        transferring()
        api.fail = { if (it == "get") ApiError.Network else null }
        api.changeResult = { r -> if (r.keepDiscounts == true) throw noFeeError() else impact(r.effectiveOn ?: "2026-12-27") }
        val vm = transferVm()
        assertEquals(listOf(true, false), api.changeBodies.map { it.keepDiscounts })
        assertFalse(vm.state.value.asksDiscounts)
        assertTrue(vm.state.value.canSubmit)
    }

    @Test
    fun `luc luu moi bi 422 giam tru thi noi ro, tinh lai, chua gui lai`() = runTest(dispatcher) {
        transferring()
        val vm = transferVm()
        api.changeResult = { r -> if (r.keepDiscounts == true && !r.dryRun) throw noFeeError() else impact(r.effectiveOn ?: "2026-12-27") }
        transfer(vm)
        assertEquals(ChangeProblem.Rejected("Lớp mới chưa có học phí nên chưa giữ được giảm trừ."), vm.state.value.problem)
        assertEquals(1, sent.size)
        assertEquals(false, api.changeBodies.last().keepDiscounts)
        assertTrue(vm.state.value.canSubmit)
        transfer(vm)
        assertEquals(2, sentKeys.toSet().size)
        assertTrue(vm.state.value.result is EditResult.Done)
    }

    @Test
    fun `lop dich vua doi thi tai lai, bo chon, noi ten lop`() = runTest(dispatcher) {
        val errors = listOf(conflict("already_in_class"), conflict("class_archived"), ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402))
        for (step in listOf("change:dry", "change")) for (e in errors) {
            api.fail = { null }
            transferring()
            val vm = transferVm()
            api.fail = { if (it == step) e else null }
            if (step == "change") transfer(vm) else vm.setDate(LocalDate.parse("2026-12-28"))
            advanceUntilIdle()
            val s = vm.state.value
            assertEquals(ChangeProblem.ClassChanged("Toán 9B"), s.problem)
            assertNull(s.classId)
            assertFalse(s.confirming || s.saving || s.canSubmit)
            api.fail = { null }
            vm.pickClass("c5")
            advanceUntilIdle()
            assertNull(vm.state.value.problem)
            assertTrue(vm.state.value.canSubmit)
        }
    }

    @Test
    fun `chuyen lop gap 409 khac thi nhu cac lenh khac`() = runTest(dispatcher) {
        transferring()
        val vm = transferVm()
        // Lý do lạ của server mới hơn: tải lại, giữ lớp đang chọn.
        api.fail = { if (it == "change") conflict("ly_do_moi") else null }
        transfer(vm)
        assertEquals(ChangeProblem.Conflict, vm.state.value.problem)
        assertEquals("c5", vm.state.value.classId)
        // Vừa bị cho tạm nghỉ, hoặc vừa có lịch chờ ở máy khác: về hồ sơ kèm câu báo.
        for ((reason, p) in listOf("student_paused" to student("paused"), "pending_change" to student(pending = change(ChangeKind.LEAVE)))) {
            transferring()
            val other = transferVm()
            api.fail = { if (it == "change:dry") conflict(reason) else null }
            api.profile = p
            other.setDate(LocalDate.parse("2026-12-28"))
            advanceUntilIdle()
            assertEquals(R.string.change_conflict, (other.state.value.result as EditResult.Done).snack.res)
            api.fail = { null }
        }
    }

    @Test
    fun `D2_16 chuyen lop mat phan hoi thi gui lai cung khoa, doi noi dung thi khoa moi`() = runTest(dispatcher) {
        transferring()
        val vm = transferVm()
        api.fail = { if (it == "change") ApiError.Timeout else null }
        transfer(vm)
        assertEquals(ChangeProblem.Unsure, vm.state.value.problem)
        vm.submit()
        advanceUntilIdle()
        assertEquals(1, sentKeys.toSet().size)
        // Mỗi lần đổi công tắc, lớp hay ngày là một lệnh mới.
        vm.setKeepDiscounts(false)
        advanceUntilIdle()
        transfer(vm)
        vm.pickClass("c6")
        advanceUntilIdle()
        transfer(vm)
        vm.setDate(LocalDate.parse("2026-12-28"))
        advanceUntilIdle()
        transfer(vm)
        assertEquals(5, sentKeys.size)
        assertEquals(4, sentKeys.toSet().size)
    }

    @Test
    fun `chuyen lop da vao server ma mat phan hoi, doi lop roi bam tiep thi ve ho so`() = runTest(dispatcher) {
        transferring()
        val vm = transferVm()
        api.failAfter = { if (it == "change") ApiError.Timeout else null }
        transfer(vm)
        api.failAfter = { null }
        api.profile = student(pending = change(ChangeKind.TRANSFER, from = "Toán 9A", to = "Toán 9B"))
        api.fail = { if (it == "change:dry") conflict("pending_change") else null }
        vm.pickClass("c6")
        advanceUntilIdle()
        assertEquals(EditResult.Unknown, vm.state.value.result)
    }

    @Test
    fun `bam nhanh hai lop thi ket qua lop truoc khong ghi de`() = runTest(dispatcher) {
        transferring()
        val vm = transferVm(pick = null)
        val slow = CompletableDeferred<Unit>()
        api.changeResult = { r -> if (r.toClassId == "c5") slow.await(); impact(debt = if (r.toClassId == "c5") 1 else 2) }
        vm.pickClass("c5")
        advanceUntilIdle()
        vm.pickClass("c6")
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, vm.state.value.impact!!.outstandingAmount)
    }

    @Test
    fun `chuyen lop cung cho gui diem danh truoc`() = runTest(dispatcher) {
        transferring()
        pending.sessions = listOf(WaitingSession("b1", "Toán 9A", LocalDate.parse("2026-12-27")))
        val vm = transferVm()
        assertEquals(1, vm.state.value.waiting.size)
        assertFalse(vm.state.value.canSubmit)
        vm.sendWaiting()
        advanceUntilIdle()
        assertTrue(vm.state.value.canSubmit)
    }

    private fun TestScope.profileVm() = StudentProfileViewModel(api, "s1").also { advanceUntilIdle() }

    @Test
    fun `huy lich o ho so`() = runTest(dispatcher) {
        api.profile = student(pending = change(ChangeKind.LEAVE))
        val vm = profileVm()
        vm.cancelChange()
        vm.cancelChange()
        advanceUntilIdle()
        assertEquals(1, api.cancelKeys.size)
        assertNull(vm.state.value.profile!!.pendingChange)
        assertEquals(R.string.change_cancel_done, vm.state.value.snack!!.res)
    }

    @Test
    fun `huy lich da co hieu luc hoac mat phan hoi`() = runTest(dispatcher) {
        api.profile = student(pending = change(ChangeKind.LEAVE))
        val vm = profileVm()
        api.fail = { if (it.startsWith("cancel")) ApiError.Timeout else null }
        vm.cancelChange()
        advanceUntilIdle()
        assertEquals(R.string.change_cancel_unsure, vm.state.value.snack!!.res)
        api.fail = { if (it.startsWith("cancel")) conflict("already_applied") else null }
        vm.cancelChange()
        advanceUntilIdle()
        // Cùng lịch thì cùng khóa.
        assertEquals(1, api.cancelKeys.toSet().size)
        assertEquals(R.string.change_cancel_applied, vm.state.value.snack!!.res)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun `dang cho chuyen lop thi khoa nhac no va hoc phi rieng`() = runTest(dispatcher) {
        api.profile = student(pending = change(ChangeKind.TRANSFER, from = "Toán 9A", to = "Toán 9B")).let {
            it.copy(receivables = it.receivables.copy(enrollments = listOf(ReceivableEnrollmentDto("e1", "c1", "Toán 9A"))))
        }
        val vm = profileVm()
        vm.setDunning(true)
        advanceUntilIdle()
        assertTrue(api.calls.none { it.startsWith("dunning") })
        val fee = FeeOverrideViewModel(api, "s1", "e1")
        advanceUntilIdle()
        assertEquals(EditResult.Unknown, fee.state.value.result)
    }
}
