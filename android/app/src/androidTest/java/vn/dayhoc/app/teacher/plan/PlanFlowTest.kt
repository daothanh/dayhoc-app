package vn.dayhoc.app.teacher.plan

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.espresso.Espresso
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.classes.AddStudentScreen
import vn.dayhoc.app.teacher.classes.AddStudentViewModel
import vn.dayhoc.app.teacher.classes.PickedContact
import vn.dayhoc.app.teacher.classes.CLASS_ID
import vn.dayhoc.app.teacher.classes.ClassFormDone
import vn.dayhoc.app.teacher.classes.ClassFormScreen
import vn.dayhoc.app.teacher.classes.ClassFormViewModel
import vn.dayhoc.app.teacher.classes.FakeClassesApi
import vn.dayhoc.app.teacher.classes.ImportPlanDto
import vn.dayhoc.app.teacher.classes.StudentImportRequest
import vn.dayhoc.app.teacher.classes.StudentImportResultDto
import vn.dayhoc.app.teacher.classes.StudentImportScreen
import vn.dayhoc.app.teacher.classes.StudentImportViewModel
import vn.dayhoc.app.teacher.classes.TODAY
import vn.dayhoc.app.teacher.classes.waitFor
import vn.dayhoc.app.teacher.classes.waitForText
import vn.dayhoc.app.teacher.classes.waitGone
import vn.dayhoc.app.teacher.compliance.FakeComplianceApi
import vn.dayhoc.app.teacher.more.MoreContent
import vn.dayhoc.app.teacher.more.MoreViewModel
import vn.dayhoc.app.teacher.onboarding.FakeOnboardingApi
import vn.dayhoc.app.teacher.onboarding.FeeTypes
import vn.dayhoc.app.teacher.onboarding.ScheduleRow
import vn.dayhoc.app.teacher.payout.PayoutAccountListDto
import vn.dayhoc.app.teacher.payout.PayoutApi
import vn.dayhoc.app.teacher.settings.FakeSettingsApi

private val VN = ZoneId.of("Asia/Ho_Chi_Minh")
private const val TRY = "Dùng thử Pro 14 ngày"

/** E2E [T14] và hộp thoại chạm giới hạn gói với API giả (pro.md AC1–AC9). */
class PlanFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = FakePlanApi()
    private val classes = FakeClassesApi()

    private fun press(m: SemanticsMatcher) {
        compose.waitFor(m and hasClickAction())
        compose.onNode(m and hasClickAction()).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun seen(text: String) = compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()

    private fun absent(text: String) = compose.onAllNodesWithText(text).assertCountEquals(0)

    // ───────────── Tạo lớp ─────────────

    private var done: ClassFormDone? = null

    private fun newClass() {
        classes.fail = { if (it == "create" && api.usage.plan.code == "free") limit402(3, api.usage.usage.activeClasses) else null }
        val vm = ClassFormViewModel(classes, plan(api), null) { TODAY }
        compose.setContent { TeachHubTheme { ClassFormScreen(vm, onClose = {}, onDone = { done = it }) } }
        compose.runOnIdle {
            vm.update { it.copy(name = "Toán 9 nâng cao", subject = "Toán", grade = 9, online = true, rows = listOf(ScheduleRow(0, 1)), feeType = FeeTypes.MONTHLY, amount = "500000") }
        }
        press(hasText("Tạo lớp"))
    }

    @Test
    fun tao_lop_vuot_goi_bat_thu_roi_tu_luu() {
        newClass()
        compose.waitForText("Gói Miễn phí mở tối đa 3 lớp")
        compose.onNodeWithText("Bạn đang mở 3 lớp, lớp này vượt 1 lớp.").assertIsDisplayed()
        press(hasText(TRY))
        compose.waitUntil(10_000) { done != null }
        assertEquals(ClassFormDone.CreatedWithPro, done)
        assertEquals(listOf("create", "create", "rules", "fee"), classes.calls.filter { it != "list:active" })
    }

    @Test
    fun de_sau_giu_form_va_dong_bao_bam_lai_mo_lai_hop_thoai() {
        newClass()
        press(hasText("Để sau"))
        compose.waitForText("Chưa lưu: vượt giới hạn gói Miễn phí")
        compose.onNodeWithText("Toán 9 nâng cao").performScrollTo().assertIsDisplayed()
        press(hasText("Tạo lớp"))
        compose.waitForText("Gói Miễn phí mở tối đa 3 lớp")
        // Back cũng là Để sau.
        Espresso.pressBack()
        compose.waitGone("Gói Miễn phí mở tối đa 3 lớp")
        compose.waitForText("Chưa lưu: vượt giới hạn gói Miễn phí")
        assertTrue(api.trialKeys.isEmpty())
    }

    @Test
    fun bat_thu_mat_phan_hoi_thi_thu_lai_cung_khoa() {
        api.lost = true
        newClass()
        press(hasText(TRY))
        compose.waitForText("Chưa rõ đã bật chưa")
        press(hasText("Thử lại"))
        compose.waitUntil(10_000) { done != null }
        assertEquals(1, api.trialKeys.distinct().size)
        assertEquals(1, api.granted)
    }

    @Test
    fun het_han_da_dung_thu_thi_chi_huong_dan_luu_tru() {
        api.usage = expiredPlan()
        newClass()
        compose.waitForText("Pro đã hết hạn, chỉ mở được 3 lớp")
        compose.onNodeWithText("Bạn đang có 5 lớp. Muốn tạo lớp mới, cần lưu trữ 3 lớp trước.").assertIsDisplayed()
        absent(TRY)
        absent("Để sau")
        press(hasText("Đã hiểu"))
        compose.waitForText("Chưa lưu: vượt giới hạn gói Miễn phí")
    }

    // ───────────── Học sinh ─────────────

    @Test
    fun them_em_vuot_goi_bat_thu_thi_em_do_vao_lop() {
        val students = FakeOnboardingApi().apply { createStudentError = limit402(20, 20) }
        api.beforeTrial = { students.createStudentError = null }
        val vm = AddStudentViewModel(students, plan(api), CLASS_ID)
        compose.setContent { TeachHubTheme { AddStudentScreen(vm, fromContacts = false, onDone = {}) } }
        compose.runOnIdle { vm.adder.update(name = "Lê Chi") }
        press(hasText("Thêm học sinh", substring = true))
        compose.waitForText("Bạn đang có 20 em, thêm em này thì vượt 1 em.")
        press(hasText(TRY))
        compose.waitForText("Đã bật Pro và đã lưu học sinh")
        compose.onNodeWithText("Lê Chi").assertIsDisplayed()
    }

    @Test
    fun em_cuoi_tu_danh_ba_vuot_goi_thi_nut_day_van_luu_em_do() {
        val students = FakeOnboardingApi().apply { createStudentError = limit402(20, 20) }
        val vm = AddStudentViewModel(students, plan(api), CLASS_ID)
        compose.setContent { TeachHubTheme { AddStudentScreen(vm, fromContacts = false, onDone = {}) } }
        compose.runOnIdle { vm.addDrafts(listOf(PickedContact("Lê Chi", emptyList()))) }
        press(hasText("Lưu 1 học sinh"))
        press(hasText("Để sau"))
        compose.waitForText("Chưa lưu: vượt giới hạn gói Miễn phí")
        absent("Xong")
        compose.runOnIdle { students.createStudentError = null }
        press(hasText("Lưu 1 học sinh"))
        compose.waitForText("Xong", substring = true)
        compose.runOnIdle { assertEquals(1, vm.state.value.form.added.size) }
    }

    @Test
    fun nhap_danh_sach_vuot_goi_nut_nhap_van_bam_duoc() {
        val base = classes.importResult
        classes.importResult = { base(it).copy(plan = ImportPlanDto(20, 19, 2, true)) }
        val vm = StudentImportViewModel(classes, plan(api), CLASS_ID)
        compose.setContent { TeachHubTheme { StudentImportScreen(vm, onDone = {}) } }
        compose.runOnIdle { vm.load("ds.csv") { "Họ tên\nLê Chi\nTrần Bình".toByteArray() } }
        compose.waitForText("Còn chỗ cho 1 học sinh, file có 2 em mới.")
        press(hasText("Nhập 2 học sinh"))
        compose.waitForText("Bạn đang có 19 em, file có 2 em mới, vượt 1 em. Chưa em nào được lưu.")
        press(hasText("Để sau"))
        compose.waitForText("Chưa lưu: vượt giới hạn gói Miễn phí")
        press(hasText("Nhập 2 học sinh"))
        press(hasText(TRY))
        compose.waitForText("Đã nhập 2 học sinh", substring = true)
    }

    @Test
    fun nhap_danh_sach_thu_lai_ban_xem_truoc_va_khoa_dong_khi_dang_nhap() {
        val committing = CompletableDeferred<Unit>()
        val slow = object : FakeClassesApi() {
            override suspend fun importStudents(classId: String, key: String, body: StudentImportRequest): StudentImportResultDto {
                if (body.commit) committing.await()
                return super.importStudents(classId, key, body)
            }
        }
        val vm = StudentImportViewModel(slow, plan(api), CLASS_ID)
        compose.setContent { TeachHubTheme { StudentImportScreen(vm, onDone = {}) } }
        compose.runOnIdle { vm.load("ds.csv") { "Họ tên,Ngày sinh\n,01/01/2014\nLê Chi,".toByteArray() } }
        val invalidRow = hasText("Dòng 2 · (chưa có tên)")
        compose.waitFor(invalidRow and hasClickAction())
        compose.runOnIdle {
            slow.fail = { if (it == "import:preview") ApiError.Network else null }
            vm.edit(vm.state.value.row(2)!!)
        }
        compose.waitForText("Thử lại")
        absent("Nhập 1 học sinh")
        compose.runOnIdle { slow.fail = { null } }
        press(hasText("Thử lại"))
        compose.runOnIdle {
            assertEquals(List(3) { "import:preview" }, slow.calls)
        }

        press(hasText("Nhập 1 học sinh"))
        compose.waitForText("Đang lưu…")
        compose.onNode(invalidRow).assertExists()
        compose.onNode(invalidRow and hasClickAction()).assertDoesNotExist()
        committing.complete(Unit)
        compose.waitForText("Đã nhập 1 học sinh", substring = true)
    }

    // ───────────── Màn Gói ─────────────

    private fun open(usage: PlanUsageDto) {
        api.usage = usage
        val vm = PlanViewModel(plan(api), VN)
        compose.setContent { TeachHubTheme { PlanScreen(vm, onBack = {}) } }
    }

    @Test
    fun goi_mien_phi_con_thu_bat_xong_o_lai_man() {
        open(freePlan(classes = 2, students = 14))
        compose.waitForText("Dùng tối đa 3 lớp và 20 học sinh.")
        compose.onNode(hasContentDescription("Lớp đang mở, 2 lớp, giới hạn 3")).assertExists()
        seen("3 lớp tạo sớm nhất dùng bình thường. Các lớp còn lại chỉ xem.")
        press(hasText(TRY))
        compose.waitForText("Đã bật Pro dùng thử, còn 14 ngày")
        compose.waitForText("Còn 14 ngày, hết lúc 14:15 ngày 05/01/2027.")
        absent(TRY)
        compose.onNode(hasContentDescription("Lớp đang mở, 5 lớp, Không giới hạn")).assertExists()
    }

    @Test
    fun goi_mien_phi_da_dung_thu() {
        open(freePlan(trial = false))
        compose.waitForText("Gói Miễn phí")
        seen("Bạn đã dùng thử Pro. Bản này chưa bán Pro trong app.")
        absent(TRY)
    }

    @Test
    fun sap_het_dung_thu_va_pro() {
        open(trialPlan(3))
        compose.waitForText("Dùng thử còn 3 ngày")
        seen("Bản này chưa bán Pro trong app.")
        absent("KHI HẾT DÙNG THỬ")
    }

    @Test
    fun het_han_co_lop_chi_xem() {
        open(expiredPlan())
        compose.waitForText("Pro đã hết hạn")
        compose.onNodeWithText("Hết lúc 14:15 ngày 30/12/2026.").assertExists()
        compose.onNode(hasContentDescription("Lớp đang mở, 5 lớp, giới hạn 3, 3 lớp tạo sớm nhất dùng bình thường, 2 lớp chỉ xem")).assertExists()
        seen("Lớp chỉ xem là gì?")
    }

    @Test
    fun mat_mang_thu_lai_va_bat_thu_chua_ro() {
        api.usageError = ApiError.Network
        open(freePlan())
        compose.waitForText("Cần có mạng để xem gói của bạn.")
        api.usageError = null
        press(hasText("Thử lại"))
        compose.waitForText("Gói Miễn phí")
        val hold = CompletableDeferred<Unit>()
        api.lost = true
        api.beforeTrial = { hold.await() }
        press(hasText(TRY))
        compose.waitForText("Đang bật…")
        hold.complete(Unit)
        compose.waitForText("Chưa rõ đã bật chưa")
        press(hasText("Thử lại"))
        compose.waitForText("Đang dùng thử Pro")
        assertEquals(1, api.granted)
    }

    @Test
    fun dong_goi_o_tab_them_la_mot_nut_mo_man_goi() {
        api.usage = trialPlan(9)
        compose.setContent {
            TeachHubTheme {
                val nav = rememberNavController()
                NavHost(nav, startDestination = "more") {
                    composable("more") {
                        val more = viewModel { MoreViewModel(plan(api), VN, NoPayout, FakeSettingsApi(), FakeComplianceApi()) { emptyList() } }
                        LaunchedEffect(Unit) { more.refresh() }
                        MoreContent(more, { nav.navigate("plan") }, {}, {}, {}, {}, {}, {})
                    }
                    composable("plan") { PlanScreen(viewModel { PlanViewModel(plan(api), VN) }, onBack = { nav.popBackStack() }) }
                }
            }
        }
        press(hasContentDescription("Gói Pro dùng thử, Hết hạn 05/01/2027, Còn 9 ngày"))
        compose.waitForText("Còn 9 ngày, hết lúc 14:15 ngày 05/01/2027.")
    }

    private object NoPayout : PayoutApi {
        override suspend fun list() = PayoutAccountListDto()
    }
}
