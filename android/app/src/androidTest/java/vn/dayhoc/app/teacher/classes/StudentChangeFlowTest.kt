package vn.dayhoc.app.teacher.classes

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.shell.StudentProfileRoute
import vn.dayhoc.app.shell.studentProfile
import vn.dayhoc.app.teacher.attendance.PendingAttendance
import vn.dayhoc.app.teacher.attendance.WaitingSession
import vn.dayhoc.app.teacher.plan.FakePlanApi
import vn.dayhoc.app.teacher.plan.PlanApi
import vn.dayhoc.app.teacher.plan.limit402
import vn.dayhoc.app.teacher.plan.plan

internal val LEAVE_SOON = StudentChangeDto("ch1", "leave", "2026-12-28", "Bận lịch", "Cô Thu Mẫu", "2026-12-27T03:00:00Z")

/** Em học hai lớp, server có lịch đổi trạng thái (`changes` khác `null`). */
internal fun changeStudentProfile() = feeStudent().let { p -> p.copy(enrollments = p.enrollments.take(2), changes = emptyList()) }

/** API trả lời như server: hôm nay 27/12, muộn nhất 28/12; lưu xong thì hồ sơ có lịch chờ hoặc đổi ngay. */
internal fun changeApi() = fakeApi().apply {
    profile = changeStudentProfile()
    changeResult = { r ->
        StudentChangeImpactDto(
            r.effectiveOn ?: "2026-12-27", "2026-12-26", "2026-12-28", outstandingAmount = 1_200_000,
            months = listOf(ImpactMonthDto("2026-12", if (r.kind == "return") 200_000 else 1_800_000)),
            leavingClasses = if (r.kind == "leave") listOf(LeavingClassDto("c1", "Toán 9A"), LeavingClassDto("c2", "Lý 9")) else emptyList(),
        )
    }
    profileAfter = { p, r ->
        when {
            r == null -> p
            r.effectiveOn == "2026-12-28" -> LEAVE_SOON.copy(kind = r.kind).let { p.copy(pendingChange = it, changes = listOf(it)) }
            else -> p.copy(status = when (r.kind) { "leave" -> "left"; "pause" -> "paused"; else -> "active" })
        }
    }
}

/** Trần Bình học Toán 9A (giá riêng, giảm 20% và 200.000 đ) và Lý 9; chuyển được sang Toán 9B đã đủ sĩ số. Văn 9 chỉ đọc. */
internal fun transferApi() = changeApi().apply {
    profile = feeStudent(OWN_FEE.copy(discounts = OWN_FEE.discounts + FeeDiscountDto("amount", "Hỗ trợ", amount = 200_000))).let { p -> p.copy(enrollments = p.enrollments.take(2), changes = emptyList()) }
    detail = classDetail().copy(id = "c5", name = "Toán 9B")
    val rules = listOf(ClassRuleDto(2, "17:30", 90), ClassRuleDto(4, "17:30", 90))
    page = {
        ClassPageDto(
            listOf("c1" to "Toán 9A", "c5" to "Toán 9B", "c2" to "Lý 9", "c4" to "Văn 9").map { (id, name) -> ClassDto(id, name, "Toán", 9, "offline", 20, 20, rules, readOnly = id == "c4") }, 4,
        )
    }
    changeResult = { r -> StudentChangeImpactDto(r.effectiveOn ?: "2026-12-28", "2026-12-26", "2026-12-28", 1_200_000, months = listOf(ImpactMonthDto("2026-12", if (r.keepDiscounts == false) 2_520_000 else 2_440_000))) }
    profileAfter = { p, r ->
        if (r == null) p else TRANSFER_SOON.let { p.copy(pendingChange = it, changes = listOf(it)) }
    }
}

internal val TRANSFER_SOON = LEAVE_SOON.copy(kind = "transfer", reason = null, fromClassName = "Toán 9A", toClassName = "Toán 9B")

internal class WaitingAttendance(var list: List<WaitingSession>) : PendingAttendance {
    var sends = 0
    override suspend fun of(studentId: String) = list
    override suspend fun send() {
        sends++
        list = emptyList()
    }
    override suspend fun discard(sessionIds: Set<String>) {
        list = list.filter { it.sessionId !in sessionIds }
    }
}

@Composable
internal fun ChangeHost(api: FakeClassesApi, online: MutableStateFlow<Boolean>, pending: PendingAttendance, planApi: PlanApi = FakePlanApi()) = TeachHubTheme {
    val nav = rememberNavController()
    NavHost(nav, startDestination = "home") {
        composable("home") { DhTextButton("Mở hồ sơ", { nav.navigate(StudentProfileRoute("s1")) }) }
        studentProfile(nav, api, online, pending, { plan(planApi) })
    }
}

/** E2E [T07] → [T07a]/[T07g] → [T07h]/[T07i] → [T07] trên route thật (phần C, D2-*). */
class StudentChangeFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private var api = changeApi()
    private val online = MutableStateFlow(true)

    private val planApi = FakePlanApi()

    private fun open(pending: PendingAttendance = NoPendingAttendance) {
        compose.setContent { ChangeHost(api, online, pending, planApi) }
        press(hasText("Mở hồ sơ"))
    }

    private fun press(m: SemanticsMatcher) {
        compose.waitFor(m and hasClickAction())
        compose.onNode(m and hasClickAction()).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun pickReason() {
        compose.waitForText("Còn nợ")
        press(hasContentDescription("Lý do,", substring = true))
        press(hasText("Bận lịch"))
    }

    private fun confirmLeave() = press(hasText("Nghỉ hẳn") and hasAnyAncestor(isDialog()))

    @Test
    fun D2_46_nghi_han_xem_so_lieu_xac_nhan_roi_ho_so_la_da_nghi() {
        open()
        press(hasText("Đang học"))
        press(hasText("Rời mọi lớp. Hóa đơn còn nợ vẫn thu được."))
        compose.waitForText("Tháng 12, dự kiến", substring = true)
        compose.waitForText("1.800.000 đ", substring = true)
        // Thiếu lý do: nói rõ, chưa gửi.
        press(hasText("Nghỉ hẳn từ 27/12"))
        compose.waitForText("Chọn lý do")
        pickReason()
        press(hasText("Nghỉ hẳn từ 27/12"))
        compose.waitForText("Cho Trần Bình nghỉ hẳn?")
        compose.runOnIdle { assertTrue(api.changeBodies.all { it.dryRun }) }
        confirmLeave()
        compose.waitForText("Đã cho Trần Bình nghỉ hẳn từ 27/12")
        compose.waitForText("Đã nghỉ")
        compose.runOnIdle {
            val sent = api.changeBodies.last()
            assertEquals(StudentChangeRequest("leave", "2026-12-27", "Bận lịch"), sent)
            assertEquals(1, api.changeKeys.count { it != null })
        }
    }

    @Test
    fun mat_phan_hoi_thi_gui_lai_cung_khoa() {
        open()
        press(hasText("Đang học"))
        press(hasText("Rời mọi lớp. Hóa đơn còn nợ vẫn thu được."))
        pickReason()
        press(hasText("Nghỉ hẳn từ 27/12"))
        compose.waitForText("Cho Trần Bình nghỉ hẳn?")
        api.fail = { if (it == "change") ApiError.Timeout else null }
        confirmLeave()
        compose.waitForText("Chưa rõ đã lưu chưa do lỗi kết nối. Bấm lại để kiểm tra.")
        api.fail = { null }
        press(hasText("Nghỉ hẳn từ 27/12"))
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty() || api.changeKeys.filterNotNull().size == 2 }
        if (compose.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty()) confirmLeave()
        compose.waitForText("Đã cho Trần Bình nghỉ hẳn từ 27/12")
        compose.runOnIdle { assertEquals(1, api.changeKeys.filterNotNull().toSet().size) }
    }

    @Test
    fun may_khac_vua_dat_lich_thi_bao_va_khong_doi_gi() {
        open()
        press(hasText("Đang học"))
        press(hasText("Rời mọi lớp. Hóa đơn còn nợ vẫn thu được."))
        pickReason()
        press(hasText("Nghỉ hẳn từ 27/12"))
        compose.waitForText("Cho Trần Bình nghỉ hẳn?")
        // Lý do lạ (của lần nâng cấp sau) vẫn hiện câu chung.
        api.fail = { if (it == "change") ApiError.Http(ApiError.CONFLICT_STALE, 409, JsonObject(mapOf("reason" to JsonPrimitive("student_paused")))) else null }
        confirmLeave()
        compose.waitForText("Hồ sơ của Trần Bình vừa thay đổi ở máy khác", substring = true)
        compose.runOnIdle { assertEquals("active", api.profile!!.status) }
    }

    @Test
    fun D2_29_co_lich_cho_thi_huy_duoc() {
        api.profile = changeStudentProfile().copy(pendingChange = LEAVE_SOON, changes = listOf(LEAVE_SOON))
        open()
        compose.waitForText("Nghỉ hẳn từ 28/12", substring = true)
        press(hasText("Hủy lịch"))
        compose.waitForText("Hủy lịch nghỉ của Trần Bình?")
        press(hasText("Hủy lịch") and hasAnyAncestor(isDialog()))
        compose.waitForText("Đã hủy lịch")
        compose.waitGone("Hủy lịch")
        compose.runOnIdle { assertEquals(1, api.cancelKeys.size) }
    }

    @Test
    fun D2_43_roi_mot_lop_gui_dung_ghi_danh() {
        open()
        press(hasText("Lý 9"))
        press(hasText("Rời lớp này"))
        compose.waitForText("Cho Trần Bình rời Lý 9")
        compose.waitForText("1.800.000 đ", substring = true)
        press(hasText("Rời lớp từ 27/12"))
        press(hasText("Rời lớp") and hasAnyAncestor(isDialog()))
        compose.waitForText("Đã cho Trần Bình rời Lý 9 từ 27/12")
        compose.runOnIdle { assertEquals("e2", api.changeBodies.last().enrollmentId) }
    }

    @Test
    fun tam_nghi_khong_hoi_lai_roi_hoc_lai() {
        open()
        press(hasText("Đang học"))
        press(hasText("Giữ chỗ ở mọi lớp. Không có trong điểm danh, không thu theo buổi."))
        press(hasText("Tạm nghỉ từ 27/12"))
        compose.waitForText("Đã cho Trần Bình tạm nghỉ từ 27/12")
        // Banner "Tạm nghỉ" đẩy thẻ Trạng thái học xuống dưới.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Cho học lại hoặc nghỉ hẳn"))
        press(hasText("Cho học lại hoặc nghỉ hẳn"))
        press(hasText("Về lại Toán 9A, Lý 9"))
        press(hasText("Học lại từ 27/12"))
        compose.waitForText("Đã cho Trần Bình học lại từ 27/12")
        compose.runOnIdle { assertEquals("active", api.profile!!.status) }
    }

    @Test
    fun da_nghi_thi_chon_lop_de_hoc_lai() {
        api.profile = changeStudentProfile().copy(
            status = "left", statusEffectiveOn = "2026-12-20", leftReason = "Bận lịch", enrollments = emptyList(),
            changes = listOf(LEAVE_SOON.copy(effectiveOn = "2026-12-20")),
            pastEnrollments = listOf(PastEnrollmentDto("e1", CLASS_ID, "Toán 9A", leftOn = "2026-12-20", feeOverride = OWN_FEE)),
        )
        open()
        compose.waitForText("Đã nghỉ từ 20/12", substring = true)
        press(hasText("Học lại"))
        compose.waitForText("Chọn lớp để xem ngày và học phí.")
        press(hasText("Đã từng học", substring = true))
        compose.waitForText("200.000 đ", substring = true)
        press(hasText("Học lại từ 27/12"))
        compose.waitForText("Đã cho Trần Bình học lại từ 27/12")
        compose.runOnIdle { assertEquals(CLASS_ID, api.changeBodies.last().classId) }
    }

    @Test
    fun hoc_lai_vuot_goi_ngay_luc_xem_truoc_bat_thu_xong_hien_ngay_de_xem_roi_moi_gui() {
        api.profile = changeStudentProfile().copy(status = "paused", statusEffectiveOn = "2026-12-20")
        api.fail = { if (it == "change:dry" && planApi.granted == 0) limit402(20, 20) else null }
        open()
        press(hasText("Học lại"))
        compose.waitForText("Vượt giới hạn gói Miễn phí")
        compose.onNode(hasText("Ngày và học phí sẽ hiện khi gói còn chỗ.")).assertIsDisplayed()
        press(hasText("Học lại"))
        compose.waitForText("Bạn đang có 20 em, cho em này học lại thì vượt 1 em.")
        press(hasText("Dùng thử Pro 14 ngày"))
        press(hasText("Học lại từ 27/12"))
        compose.waitForText("Đã cho Trần Bình học lại từ 27/12")
    }

    @Test
    fun hoc_lai_bi_chan_ngay_thi_dua_o_ngay_vao_man_va_focus() {
        api.profile = changeStudentProfile().copy(status = "left", statusEffectiveOn = "2026-12-20", enrollments = emptyList(), changes = listOf(LEAVE_SOON.copy(effectiveOn = "2026-12-20")))
        api.page = { ClassPageDto((1..15).map { ClassDto("c$it", "Lớp $it", "Toán", 9, "offline", 20, 2, emptyList()) }, 15) }
        val blocked = "Lớp đã dạy ngày này."
        api.changeResult = { r ->
            if (r.effectiveOn == null) throw ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = JsonObject(mapOf("effectiveOn" to kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(blocked))))))
            StudentChangeImpactDto(r.effectiveOn, "2026-12-26", "2026-12-28")
        }
        open()
        press(hasText("Học lại"))
        press(hasText("Lớp 1"))
        compose.waitForText(blocked)
        compose.onNode(hasText(blocked)).assertIsDisplayed()
        compose.onNode(hasContentDescription("Học lại từ ngày", substring = true)).assertIsFocused()
    }

    @Test
    fun D2_35_con_diem_danh_chua_gui_thi_gui_truoc() {
        val pending = WaitingAttendance(listOf(WaitingSession("x", "Toán 9A", LocalDate.parse("2026-12-27"))))
        open(pending)
        press(hasText("Đang học"))
        press(hasText("Rời mọi lớp. Hóa đơn còn nợ vẫn thu được."))
        compose.waitForText("Còn điểm danh chưa gửi có Trần Bình", substring = true)
        compose.onNode(hasText("Nghỉ hẳn từ 27/12") and hasClickAction()).assertIsNotEnabled()
        press(hasText("Gửi ngay"))
        compose.waitForText("Còn nợ")
        compose.onNode(hasText("Nghỉ hẳn từ 27/12") and hasClickAction()).assertIsEnabled()
        compose.runOnIdle { assertEquals(1, pending.sends) }
    }

    @Test
    fun server_cu_thi_khong_co_viec_doi_trang_thai() {
        api.profile = feeStudent()
        open()
        compose.waitForText("Toán 9A")
        compose.waitForText("Toán 9A")
        assertTrue(compose.onAllNodes(hasText("Cho tạm nghỉ hoặc nghỉ hẳn", substring = true)).fetchSemanticsNodes().isEmpty())
        assertNull(api.profile!!.changes)
    }

    private fun openTransfer(target: String? = "Toán 9B") {
        open()
        press(hasText("Toán 9A"))
        press(hasText("Chuyển sang lớp khác"))
        compose.waitForText("Chuyển lớp cho Trần Bình")
        if (target != null) press(hasText(target))
    }

    @Test
    fun chuyen_lop_tu_ho_so_toi_lich_cho_roi_huy() {
        api = transferApi()
        openTransfer(target = null)
        compose.waitForText("Chọn lớp để xem ngày và học phí.")
        compose.waitForText("Trần Bình đang học Toán 9A")
        compose.onNode(hasText("Đang học lớp này", substring = true)).assertIsNotEnabled()
        compose.onNode(hasText("Chỉ xem vì vượt gói, chưa nhận thêm em", substring = true)).assertIsNotEnabled()
        // Đủ sĩ số vẫn chọn được (D6).
        compose.waitForText("T3-T5 · 17:30–19:00 · 200.000 đ/buổi · Đã đủ 20/20 học sinh")
        press(hasText("Toán 9B"))
        compose.waitForText("2.440.000 đ")
        compose.waitForText("Giá riêng 150.000 đ/buổi ở Toán 9A không mang sang.")
        compose.waitForText("Phụ huynh nhận một thông báo đổi lớp.")
        compose.waitForText("Khoản giảm theo số tiền chỉ trừ tổng 200.000 đ cho cả hai lớp trong tháng chuyển. Giảm theo % vẫn tính riêng.")
        // Tắt "Giữ giảm trừ": server tính lại.
        press(hasText("Giữ giảm trừ"))
        compose.waitForText("2.520.000 đ")
        press(hasText("Giữ giảm trừ"))
        compose.waitForText("2.440.000 đ")
        press(hasText("Chuyển từ 28/12"))
        compose.waitForText("Chuyển Trần Bình sang Toán 9B?")
        compose.runOnIdle { assertTrue(api.changeBodies.all { it.dryRun }) }
        press(hasText("Chuyển lớp") and hasAnyAncestor(isDialog()))
        compose.waitForText("Đã đặt lịch chuyển Trần Bình sang Toán 9B từ 28/12")
        compose.runOnIdle {
            assertEquals(StudentChangeRequest("transfer", "2026-12-28", enrollmentId = "e1", toClassId = "c5", keepDiscounts = true), api.changeBodies.last())
            assertEquals(1, api.changeKeys.count { it != null })
        }
        compose.waitForText("Chuyển sang Toán 9B từ 28/12", substring = true)
        // Nút vẽ thấp nhưng vùng chạm đủ 48dp.
        val touch = compose.onNode(hasText("Hủy lịch") and hasClickAction()).fetchSemanticsNode()
        assertTrue(touch.touchBoundsInRoot.height >= with(compose.density) { 48.dp.toPx() } - 1)
        press(hasText("Hủy lịch"))
        compose.waitForText("Trần Bình vẫn học Toán 9A như cũ. Phụ huynh nhận tin báo hủy.")
        press(hasText("Hủy lịch") and hasAnyAncestor(isDialog()))
        compose.waitForText("Đã hủy lịch")
    }

    @Test
    fun D2_16_chuyen_lop_mat_phan_hoi_thi_gui_lai_cung_khoa() {
        api = transferApi()
        openTransfer()
        press(hasText("Chuyển từ 28/12"))
        api.fail = { if (it == "change") ApiError.Timeout else null }
        press(hasText("Chuyển lớp") and hasAnyAncestor(isDialog()))
        compose.waitForText("Chưa rõ đã lưu chưa do lỗi kết nối. Bấm lại để kiểm tra.")
        api.fail = { null }
        press(hasText("Chuyển từ 28/12"))
        compose.waitForText("Đã đặt lịch chuyển Trần Bình sang Toán 9B từ 28/12")
        compose.runOnIdle {
            assertEquals(2, api.changeKeys.filterNotNull().size)
            assertEquals(1, api.changeKeys.filterNotNull().toSet().size)
        }
    }

    @Test
    fun lop_dich_vua_thanh_chi_doc_thi_chon_lai() {
        api = transferApi()
        openTransfer()
        press(hasText("Chuyển từ 28/12"))
        api.fail = { if (it == "change") ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402) else null }
        press(hasText("Chuyển lớp") and hasAnyAncestor(isDialog()))
        compose.waitForText("Toán 9B vừa thay đổi. Chọn lại lớp.")
        compose.waitForText("Chọn lớp để xem ngày và học phí.")
        // Chưa chọn lớp thì nút không còn ghi ngày cũ.
        compose.onNode(hasText("Chuyển lớp") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun khong_con_lop_nao_de_chuyen() {
        api = transferApi().apply { page = { ClassPageDto(listOf(ClassDto("c1", "Toán 9A", "Toán", 9, "offline"), ClassDto("c2", "Lý 9", "Lý", 9, "offline")), 2) } }
        openTransfer(target = null)
        compose.waitForText("Chưa có lớp khác để chọn")
        assertTrue(compose.onAllNodes(hasText("Chuyển lớp") and hasClickAction()).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun con_lop_nhung_bi_khoa_thi_van_liet_ke_kem_ly_do() {
        api = transferApi().apply { page = { ClassPageDto(listOf(ClassDto("c1", "Toán 9A", "Toán", 9, "offline"), ClassDto("c4", "Văn 9", "Văn", 9, "offline", readOnly = true)), 2) } }
        openTransfer(target = null)
        compose.waitForText("Chỉ xem vì vượt gói, chưa nhận thêm em", substring = true)
        compose.onNode(hasText("Chuyển lớp") and hasClickAction()).assertIsNotEnabled()
        assertTrue(compose.onAllNodes(hasText("Chưa có lớp khác để chọn")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun hoc_lai_ma_lop_nao_cung_khoa_thi_van_liet_ke_kem_ly_do() {
        api.profile = changeStudentProfile().copy(status = "left", statusEffectiveOn = "2026-12-20", enrollments = emptyList(), changes = listOf(LEAVE_SOON.copy(effectiveOn = "2026-12-20")))
        api.page = { ClassPageDto(listOf(ClassDto("c4", "Văn 9", "Văn", 9, "offline", readOnly = true)), 1) }
        open()
        press(hasText("Học lại"))
        compose.waitForText("Chỉ xem vì vượt gói, chưa nhận thêm em", substring = true)
    }

    @Test
    fun dang_tam_nghi_thi_hoc_lai_truoc_roi_moi_chuyen() {
        api = transferApi().apply { profile = profile!!.copy(status = "paused", statusEffectiveOn = "2026-12-20") }
        open()
        press(hasText("Toán 9A"))
        compose.waitForText("Cho em học lại trước", substring = true)
        assertTrue(compose.onAllNodes(hasText("Chuyển sang lớp khác") and hasClickAction()).fetchSemanticsNodes().isEmpty())
    }
}
