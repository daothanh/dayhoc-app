package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import java.lang.reflect.Proxy
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.localdb.PaymentAttempt
import vn.dayhoc.app.core.localdb.PaymentAttemptStore
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.push.PushManager
import vn.dayhoc.app.core.scrollAndClick
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.shell.LogoutDialog
import vn.dayhoc.app.shell.StudentDebtRoute
import vn.dayhoc.app.shell.StudentProfileRoute
import vn.dayhoc.app.shell.TeacherInvoiceRoute
import vn.dayhoc.app.shell.UnsyncedPrompt
import vn.dayhoc.app.shell.studentDebt
import vn.dayhoc.app.shell.studentProfile
import vn.dayhoc.app.shell.teacherInvoice
import vn.dayhoc.app.core.localdb.CachedJson
import vn.dayhoc.app.core.localdb.JsonCache
import vn.dayhoc.app.teacher.attendance.FollowUpStore
import vn.dayhoc.app.teacher.TeacherSpace
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.classes.ClassesApi
import vn.dayhoc.app.teacher.classes.ClassesViewModel
import vn.dayhoc.app.teacher.classes.DunningRequest
import vn.dayhoc.app.teacher.classes.FakeClassesApi
import vn.dayhoc.app.teacher.classes.ReceivableEnrollmentDto
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.ReceivableReminderDto
import vn.dayhoc.app.teacher.classes.StudentProfileDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto
import vn.dayhoc.app.teacher.more.MoreViewModel
import vn.dayhoc.app.teacher.onboarding.FakeOnboardingApi
import vn.dayhoc.app.teacher.onboarding.MemoryDataStore
import vn.dayhoc.app.teacher.onboarding.OnboardingDto
import vn.dayhoc.app.teacher.plan.plan
import vn.dayhoc.app.teacher.schedule.ScheduleViewModel
import vn.dayhoc.app.teacher.today.AttendanceInfo
import vn.dayhoc.app.teacher.today.ClassInfoPage
import vn.dayhoc.app.teacher.today.NotificationInfo
import vn.dayhoc.app.teacher.today.SessionList
import vn.dayhoc.app.teacher.today.TodayApi
import vn.dayhoc.app.teacher.today.TodayViewModel

private const val TIMEOUT_MS = 10_000L
private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")

/** E2E Công nợ chỉ xem: T11 → T11d → T10a và quay về, nối như AppRoot với API giả. Dữ liệu giả rõ ràng. */
class ReceivablesFlowTest {
    @get:Rule
    val compose = createComposeRule()

    /** Như CSDL trên máy: sống qua các lần mở màn. */
    private val attempts = FlowAttempts()

    private fun show(api: DebtFlowApi) {
        compose.setContent {
            TeachHubTheme {
                CompositionLocalProvider(LocalTenantZone provides ZONE) {
                    val nav = rememberNavController()
                    NavHost(nav, startDestination = "fees") {
                        composable("fees") {
                            val fees = viewModel { FeesViewModel(api) }
                            val debts = viewModel { ReceivablesViewModel(api) }
                            val snackbar = remember { SnackbarHostState() }
                            val section = rememberSaveable { mutableIntStateOf(0) }
                            Scaffold(snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = DhBottomNavHeight)) }) { padding ->
                                Box(Modifier.padding(padding)) {
                                    FeesContent(fees, ZONE, snackbar, section, {
                                        ReceivablesContent(debts, viewModel { PendingClaimsViewModel(NoClaims) }, ZONE, snackbar, { id, name -> nav.navigate(StudentDebtRoute(id, name)) }) { _, _ -> }
                                    }) { nav.navigate(TeacherInvoiceRoute(it)) }
                                }
                            }
                        }
                        teacherInvoice(nav, api, MutableStateFlow(null)) {}
                        studentDebt(nav, api, MutableStateFlow(null), attempts) { OutboxOwner("u1", "t1") }
                    }
                }
            }
        }
        click("Công nợ")
    }

    @Test
    fun xem_cong_no_cua_hoc_sinh_mo_hoa_don_roi_quay_ve_dung_man() {
        val api = DebtFlowApi()
        show(api)
        waitFor(hasText("CÒN NỢ (2)"))
        compose.onNode(hasText("2 học sinh còn nợ")).assertExists()
        scrollTo(hasText("Học viên Một"))
        compose.onNode(hasText("Quá hạn 2 ngày · Toán 9A")).assertExists()
        click("Học viên Một")

        waitFor(hasText("HÓA ĐƠN CÒN NỢ (1)"))
        // Chip ở thẻ nợ ròng; thẻ hóa đơn có thể có cùng chữ.
        waitFor(hasText("Quá hạn 2 ngày"))
        compose.onNode(hasText("TH-i1 · Đã trả 200.000 đ / 1.000.000 đ")).assertExists()
        compose.onNode(hasText("Tiền mặt · 01/12/2026 · TH-i1", substring = true)).assertExists()
        compose.onNode(hasText("Lý do hủy: Ghi nhầm", substring = true)).assertExists()
        compose.onNode(hasText("TH-i1 · quá hạn 1 ngày")).assertExists()

        // T10a rồi mở lại công nợ: về đúng T11d đang có, không chồng màn.
        click("Học phí T11/2026")
        waitFor(hasText("Hóa đơn · Học viên Một"))
        click("Khoản thu và công nợ của học sinh")
        waitFor(hasText("HÓA ĐƠN CÒN NỢ (1)"))
        back()
        waitFor(hasText("Tổng công nợ"))
        compose.runOnIdle { assertEquals(listOf("s1", "s1"), api.debtCalls) }
    }

    @Test
    fun cong_tac_nhac_no_cua_mot_em_neu_lop_loi_roi_thu_lai() {
        val api = DebtFlowApi()
        api.change = { d ->
            val list = listOf("Toán 9A", "Lý 9").map { ReceivableEnrollmentDto("e-$it", "c-$it", it, dunningEnabled = api.dunning["e-$it"] ?: true) }
            d.copy(tenantDunningEnabled = true, dunningEnabled = list.any { it.dunningEnabled }, enrollments = list)
        }
        api.dunningFails = setOf("e-Lý 9")
        show(api)
        waitFor(hasText("CÒN NỢ (2)"))
        scrollTo(hasText("Học viên Một"))
        click("Học viên Một")
        val switch = hasContentDescription("Nhắc nợ tự động cho mọi lớp của Học viên Một") and isToggleable()
        waitFor(switch)
        compose.onNode(switch).assertIsOn().performClick()
        waitFor(hasText("Chưa tắt hết"))
        waitFor(hasText("Lớp Lý 9 chưa lưu được nên phụ huynh của Học viên Một vẫn nhận lời nhắc."))
        compose.onNode(switch).assertIsOn()
        api.dunningFails = emptySet()
        click("Thử lại")
        waitFor(hasText("Đã tắt nhắc nợ cho Học viên Một"))
        compose.onNode(switch).assertIsOff()
        compose.onNode(hasText("Chưa tắt hết")).assertDoesNotExist()
    }

    @Test
    fun loc_qua_han_va_sap_xep() {
        val api = DebtFlowApi()
        show(api)
        waitFor(hasText("CÒN NỢ (2)"))
        click("Quá hạn")
        waitFor(hasText("QUÁ HẠN (1)"))
        waitFor(hasText("Học viên Một"))
        compose.onNode(hasText("Học viên Hai")).assertDoesNotExist()
        click("Sắp xếp: Số nợ")
        click("Tên (A → Z)")
        waitFor(hasText("Sắp xếp: Tên"))
        compose.waitUntil(TIMEOUT_MS) { api.listCalls.last() == listOf("studentName", "asc", null, "true") }
    }

    @Test
    fun khong_ai_no_thi_man_trong_khong_the_khong_chip() {
        show(DebtFlowApi().apply { rows = emptyList() })
        waitFor(hasText("Không còn công nợ"))
        compose.onNode(hasText("Tổng công nợ")).assertDoesNotExist()
        compose.onNode(hasText("Quá hạn")).assertDoesNotExist()
    }

    @Test
    fun loi_mang_thi_thu_lai_duoc() {
        val api = DebtFlowApi().apply { fail = true }
        show(api)
        waitFor(hasText("Không tải được công nợ"))
        api.fail = false
        click("Thử lại")
        waitFor(hasText("CÒN NỢ (2)"))
        scrollTo(hasText("Học viên Một"))
        api.fail = true
        click("Học viên Một")
        waitFor(hasText("Không tải được công nợ của học sinh"))
        compose.onNode(hasText("Học viên Một")).assertExists()
        api.fail = false
        click("Thử lại")
        waitFor(hasText("HÓA ĐƠN CÒN NỢ (1)"))
    }

    @Test
    fun hom_nay_cham_hoc_sinh_qua_han_thi_mo_cong_no_voi_chip_qua_han() {
        val api = DebtFlowApi()
        val scope = CoroutineScope(Dispatchers.IO)
        val prefs = MemoryDataStore()
        val push = PushManager(InstrumentationRegistry.getInstrumentation().targetContext, unused(), { null }, prefs, scope)
        // Hộp xin quyền của hệ thống che màn.
        runBlocking { push.markPermissionAsked() }
        compose.setContent {
            TeachHubTheme {
                TeacherSpace(
                    zone = ZONE,
                    push = push,
                    store = remember { MembershipStore(unused(), prefs, scope) },
                    onboardingApi = remember { FakeOnboardingApi().apply { getError = ApiError.Network } },
                    today = viewModel { TodayViewModel(DebtTodayApi(api), Clock.system(ZONE)) },
                    classes = viewModel { ClassesViewModel(FakeClassesApi()) },
                    schedule = viewModel { ScheduleViewModel(unused(), Clock.system(ZONE)) },
                    fees = viewModel { FeesViewModel(api) },
                    debts = viewModel { ReceivablesViewModel(api) },
                    claims = viewModel { PendingClaimsViewModel(NoClaims) },
                    overview = viewModel { OverviewViewModel(unused()) },
                    onOpenClaim = { _, _ -> },
                    claimDone = remember { MutableStateFlow(null) },
                    more = viewModel { MoreViewModel(plan(), ZONE, unused(), unused(), unused()) { emptyList() } },
                    landing = remember { MutableStateFlow(null) },
                    onOpenPlan = {},
                    onOpenPayout = {},
                    onOpenDunning = {},
                    onOpenQuietHours = {},
                    onOpenCompliance = {},
                    onAddPayout = {},
                    payoutAdded = remember { MutableStateFlow(false) },
                    onDeleteAccount = {},
                    invoiceChanged = remember { MutableStateFlow(emptyList()) },
                    onOpenInvoice = {},
                    onOpenPayments = {},
                    onOpenStudentDebt = { _, _ -> },
                    online = MutableStateFlow(true),
                    attendanceNotice = remember { MutableStateFlow(null) },
                    followUps = remember { FollowUpStore(NoCache, MutableStateFlow(null)) },
                    loadRepeat = { null },
                    onOpenAttendance = { _, _, _ -> },
                    onOpenHistory = {},
                    onOpenNotifications = {},
                    classNotice = remember { MutableStateFlow(null) },
                    onOpenClassForm = {},
                    onOpenClass = {},
                    onOpenArchived = {},
                    onOpenOnboarding = {},
                    onSwitched = {},
                    onAddRole = {},
                    onLogout = {},
                )
            }
        }
        val row = hasContentDescription("Học sinh quá hạn, 1 học sinh, tổng 800.000 đồng") and hasClickAction()
        waitFor(verticalList)
        scrollTo(row)
        api.listCalls.clear()
        compose.onNode(row).performClick()
        waitFor(hasText("QUÁ HẠN (1)"))
        waitFor(hasText("Học viên Một"))
        compose.onNode(hasText("Học viên Hai")).assertDoesNotExist()
        compose.onNode(hasText("Quá hạn") and isSelected()).assertExists()
        compose.runOnIdle { assertEquals(listOf(listOf("amount", "desc", null, "true")), api.listCalls) }
    }

    @Test
    fun ho_so_mo_cong_no_roi_quay_ve_tai_lai_ho_so() {
        val api = DebtFlowApi()
        val classes = FakeClassesApi().apply {
            profile = StudentProfileDto(id = "s1", fullName = "Học viên Một", status = "active", receivables = api.history("s1"))
        }
        showFrom(StudentProfileRoute("s1"), api, classes)
        val row = hasContentDescription("Công nợ hiện tại, 800.000 đồng, xem hóa đơn, khoản thu, lời nhắc") and hasClickAction()
        waitFor(verticalList)
        scrollTo(row)
        compose.onNode(row).performClick()
        waitFor(hasText("HÓA ĐƠN CÒN NỢ (1)"))
        val loads = compose.runOnIdle { classes.profileIds.size }
        back()
        waitFor(row)
        compose.runOnIdle {
            assertEquals(listOf("s1"), api.debtCalls)
            assertEquals(loads + 1, classes.profileIds.size)
        }
    }

    @Test
    fun hoa_don_mo_cong_no_roi_cham_dung_hoa_don_do_thi_quay_ve_khong_chong_man() {
        showFrom(TeacherInvoiceRoute("i1"), DebtFlowApi())
        waitFor(hasText("Hóa đơn · Học viên Một"))
        click("Khoản thu và công nợ của học sinh")
        waitFor(hasText("HÓA ĐƠN CÒN NỢ (1)"))
        click("Học phí T11/2026")
        waitFor(hasText("Hóa đơn · Học viên Một"))
        back()
        waitFor(hasText("Mở màn"))
    }

    private lateinit var opened: NavHostController

    /** Mở [route] từ một màn gốc, để nút quay lại cho biết có màn nào bị chồng không. */
    private fun showFrom(route: Any, api: DebtFlowApi, classes: ClassesApi = FakeClassesApi()) {
        compose.setContent {
            TeachHubTheme {
                CompositionLocalProvider(LocalTenantZone provides ZONE) {
                    val nav = rememberNavController().also { opened = it }
                    NavHost(nav, startDestination = "home") {
                        composable("thong-bao") { Text("Màn che") }
                        composable("home") { DhTextButton("Mở màn", { nav.navigate(route) }) }
                        teacherInvoice(nav, api, MutableStateFlow(null)) {}
                        studentDebt(nav, api, MutableStateFlow(null), attempts) { OutboxOwner("u1", "t1") }
                        studentProfile(nav, classes, MutableStateFlow(true), vn.dayhoc.app.teacher.classes.NoPendingAttendance, { plan() })
                    }
                }
            }
        }
        click("Mở màn")
    }

    private val verticalList = hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    @Test
    fun huy_khoan_thu_thieu_ly_do_mat_phan_hoi_roi_thay_da_huy_va_so_moi_o_T11() {
        val api = DebtFlowApi()
        show(api)
        waitFor(hasText("CÒN NỢ (2)"))
        scrollTo(hasText("Học viên Một"))
        click("Học viên Một")
        waitFor(hasText("HÓA ĐƠN CÒN NỢ (1)"))
        // Chỉ khoản chưa hủy có nút Thao tác khác.
        compose.onNode(hasContentDescription("Thao tác khác") and hasClickAction()).scrollAndClick()
        click("Hủy khoản thu")
        waitFor(hasText("Hủy khoản thu 200.000 đ?"))
        compose.onNode(hasText("Hóa đơn TH-i1 (T11/2026) sẽ nợ trở lại số tiền này.")).assertExists()
        compose.onNode(hasText("có thể nhận lời nhắc nợ tiếp theo", substring = true)).assertExists()
        compose.onNode(hasText("Không hoàn tác được.")).assertExists()
        val confirm = hasText("Hủy khoản thu") and hasClickAction()
        compose.onNode(confirm).performClick()
        waitFor(hasText("Bắt buộc nhập"))
        compose.runOnIdle { assertEquals(0, api.voids.size) }

        api.failWrite = ApiError.Network
        compose.onNode(hasSetTextAction()).performTextInput("Nhầm học sinh")
        compose.onNode(confirm).performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasText("Chưa rõ đã hủy chưa", substring = true))
        compose.onNode(confirm).performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasText("Đã hủy khoản thu 200.000 đ"))
        waitFor(hasText("Lý do hủy: Nhầm học sinh", substring = true))
        compose.onNode(hasContentDescription("Thao tác khác")).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, api.voids.toSet().size) }
        back()
        waitFor(hasText("1.500.000 đ"))
    }

    @Test
    fun hop_huy_khoan_co_phan_thua_khi_nhac_tu_dong_tat() {
        openVoidDialog(DebtFlowApi().apply { change = { it.overpaid() } })
        waitFor(hasText("Hóa đơn TH-i1 (T11/2026) sẽ được tính lại số còn nợ."))
        compose.onNode(hasText("Phần trả thừa 300.000 đ bị rút khỏi số dư của học sinh. Nếu đã trừ vào hóa đơn sau thì thành nợ chưa vào hóa đơn.")).assertExists()
        compose.onNode(hasText("Phụ huynh không nhận báo riêng về việc hủy.")).assertExists()
    }

    @Test
    fun hop_huy_khi_chua_tai_duoc_hoa_don_thi_noi_hau_qua_chung_va_van_huy_duoc() {
        val api = DebtFlowApi().apply {
            change = { it.overpaid().copy(invoices = emptyList()) }
            failInvoice = true
        }
        openVoidDialog(api)
        waitFor(hasText("Hóa đơn TH-i1 sẽ được tính lại số còn nợ. Nếu khoản này có phần trả thừa", substring = true))
        compose.onNode(hasSetTextAction()).performTextInput("Nhầm học sinh")
        compose.onNode(hasText("Hủy khoản thu") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitFor(hasText("Đã hủy khoản thu 1.300.000 đ"))
        compose.runOnIdle { assertEquals(1, api.voids.size) }
    }

    private fun openVoidDialog(api: DebtFlowApi) {
        showFrom(StudentDebtRoute("s1", "Học viên Một"), api)
        waitFor(hasContentDescription("Thao tác khác"))
        compose.onNode(hasContentDescription("Thao tác khác") and hasClickAction()).scrollAndClick()
        click("Hủy khoản thu")
        waitFor(hasText("Hủy khoản thu 1.300.000 đ?"))
    }

    /** Nhận lời mời thay cả màn: form đang gửi bị màn Thông báo che thì nói có thể đã lưu, gửi xong quay lại thì không hỏi nữa. */
    @Test
    fun dang_gui_bi_man_thong_bao_che_thi_noi_co_the_da_luu_gui_xong_thi_het_dau() {
        val api = DebtFlowApi().apply { change = { it.overpaid() } }
        val gate = CompletableDeferred<Unit>()
        api.voidGate = gate
        openVoidDialog(api)
        compose.onNode(hasSetTextAction()).performTextInput("Nhầm học sinh")
        compose.runOnIdle { assertEquals(DiscardPrompt.Form, UnsavedChanges.prompt) }
        compose.onNode(hasText("Hủy khoản thu") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(TIMEOUT_MS) { UnsavedChanges.saving }

        compose.runOnIdle { opened.navigate("thong-bao") }
        waitFor(hasText("Màn che"))
        compose.waitUntil(TIMEOUT_MS) { !UnsavedChanges.saving }
        compose.runOnIdle { assertEquals(DiscardPrompt.Sent, UnsavedChanges.prompt) }

        gate.complete(Unit)
        compose.waitForIdle()
        compose.runOnIdle { opened.popBackStack() }
        waitFor(hasText("Đã hủy khoản thu 1.300.000 đ"))
        compose.runOnIdle { assertNull(UnsavedChanges.prompt) }
    }

    /** Hóa đơn 1.000.000 đ, khoản thu 1.300.000 đ; nhắc tự động tắt. */
    private fun StudentReceivableHistoryDto.overpaid() = copy(
        outstandingAmount = 0, invoiceOutstandingAmount = 0, ledgerBalanceAmount = -300_000, tenantDunningEnabled = false,
        invoices = invoices.map { it.copy(status = "paid", paidAmount = 1_300_000, remainingAmount = 0) },
        payments = payments.map { if (it.id == "p1") it.copy(amount = 1_300_000) else it },
    )

    @Test
    fun gui_loi_nhac_thanh_cong_roi_bi_gioi_han_24_gio() {
        val api = DebtFlowApi()
        showFrom(StudentDebtRoute("s1", "Học viên Một"), api)
        click("Gửi lời nhắc")
        waitFor(hasText("Gửi lời nhắc cho phụ huynh em Học viên Một?"))
        compose.onNode(hasText("Hóa đơn T11/2026 (TH-i1) còn nợ 800.000 đ, quá hạn 2 ngày.")).assertExists()
        click("Gửi nhắc")
        waitFor(hasText("Đã ghi nhận lời nhắc cho phụ huynh em Học viên Một"))
        waitFor(hasText("Nhắc tay", substring = true))

        api.failWrite = ApiError.Http("REMINDER_TOO_SOON", 409, JsonObject(mapOf("retryAfter" to JsonPrimitive("2026-12-08T15:30:00+07:00"))))
        click("Gửi lời nhắc")
        click("Gửi nhắc")
        waitFor(hasText("Hóa đơn này vừa được nhắc tay. Nhắc lại được từ 15:30 08/12/2026."))
        click("Đóng")
        compose.onNode(hasText("Chưa gửi lời nhắc")).assertDoesNotExist()
    }

    @Test
    fun ghi_thu_du_thi_bao_so_tien_va_hoa_don_thanh_da_thu() {
        val api = DebtFlowApi()
        showFrom(StudentDebtRoute("s1", "Học viên Một"), api)
        click("Đánh dấu đã thu")
        waitFor(hasText("Học viên Một · Học phí T11/2026 · TH-i1"))
        compose.onNode(hasText("Chọn \"Một phần\" để nhập số khác.", substring = true)).assertExists()
        click("Ghi đã thu 800.000 đ")
        waitFor(hasText("Đã ghi thu 800.000 đ"))
        waitFor(hasText("Đã hết nợ"))
        compose.onNode(hasText("Đánh dấu đã thu")).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(800_000L), api.recorded.values.toList())
            assertEquals(0, attempts.rows.size)
        }
    }

    @Test
    fun ghi_thu_mot_phan_bo_trong_thi_bao_loi_roi_ghi_duoc() {
        val api = DebtFlowApi()
        showFrom(StudentDebtRoute("s1", "Học viên Một"), api)
        click("Đánh dấu đã thu")
        click("Một phần", description = true)
        click("Ghi đã thu")
        waitFor(hasText("Nhập số tiền lớn hơn 0", substring = true))
        compose.onNode(hasSetTextAction() and isFocused()).performTextInput("300000")
        waitFor(hasText("Còn thiếu 500.000 đ", substring = true))
        click("Tiền mặt", description = true)
        click("Ghi đã thu 300.000 đ")
        waitFor(hasText("Đã ghi thu 300.000 đ"))
        waitFor(hasText("TH-i1 · Đã trả 500.000 đ / 1.000.000 đ"))
        compose.runOnIdle { assertEquals(listOf(300_000L), api.recorded.values.toList()) }
    }

    /** Ghi 300.000 đ, server đã ghi mà mất phản hồi; đóng sheet, rời màn rồi mở lại. */
    private fun reopenAfterLostReply(api: DebtFlowApi) {
        showFrom(StudentDebtRoute("s1", "Học viên Một"), api)
        click("Đánh dấu đã thu")
        click("Một phần", description = true)
        compose.onNode(hasSetTextAction() and isFocused()).performTextInput("300000")
        api.loseReply = true
        click("Ghi đã thu 300.000 đ")
        waitFor(hasText("Chưa rõ lần ghi này đã vào chưa"))
        compose.onNode(hasText("Lần ghi trước: 300.000 đ · Chuyển khoản", substring = true)).assertExists()
        compose.onNode(hasContentDescription("Đóng") and hasClickAction()).performClick()
        waitFor(hasText("Chưa rõ lần ghi 300.000 đ đã vào chưa"))
        back()
        click("Mở màn")
        waitFor(hasText("Chưa rõ lần ghi 300.000 đ đã vào chưa"))
        compose.onNode(hasText("Đánh dấu đã thu")).assertDoesNotExist()
        compose.onNode(hasText("Gửi lời nhắc")).assertDoesNotExist()
    }

    @Test
    fun mat_phan_hoi_mo_lai_man_gui_lai_thi_van_mot_khoan() {
        val api = DebtFlowApi()
        reopenAfterLostReply(api)
        click("Gửi lại lần ghi trước")
        waitFor(hasText("Đã ghi thu 300.000 đ"))
        waitFor(hasText("Đánh dấu đã thu"))
        compose.runOnIdle {
            assertEquals(2, api.recordCalls.size)
            assertEquals(1, api.recordCalls.toSet().size)
            assertEquals(listOf(300_000L), api.recorded.values.toList())
        }
    }

    @Test
    fun mo_lai_khi_con_dau_bo_lan_ghi_phai_xac_nhan() {
        val api = DebtFlowApi()
        reopenAfterLostReply(api)
        waitFor(hasText("Có khoản 300.000 đ của TH-i1 trong danh sách dưới đây không?"))
        waitFor(hasText("Không có, bỏ lần ghi này") and isEnabled())
        click("Không có, bỏ lần ghi này")
        waitFor(hasText("Bỏ lần ghi 300.000 đ?"))
        compose.runOnIdle { assertEquals(1, attempts.rows.size) }
        click("Bỏ lần ghi")
        waitFor(hasText("Đã bỏ lần ghi 300.000 đ."))
        waitFor(hasText("Đánh dấu đã thu"))
        compose.runOnIdle {
            assertEquals(0, attempts.rows.size)
            assertEquals(1, api.recordCalls.size)
        }
    }

    @Test
    fun dang_xuat_khi_con_dau_thi_canh_bao() {
        var prompt by mutableStateOf(UnsyncedPrompt(0, attempts = 1))
        compose.setContent { TeachHubTheme { LogoutDialog(prompt, {}, {}) } }
        waitFor(hasText("Còn 1 lần ghi thu chưa rõ kết quả"))
        compose.onNode(hasText("Đăng xuất sẽ xóa thông tin lần ghi này trên máy, nên không gửi lại được nữa.")).assertExists()
        prompt = UnsyncedPrompt(2, attempts = 1)
        waitFor(hasText("Còn dữ liệu chưa xử lý xong"))
        compose.onNode(hasText("Còn 2 buổi chưa đồng bộ.", substring = true)).assertExists()
        prompt = UnsyncedPrompt(2)
        waitFor(hasText("Còn 2 buổi chưa đồng bộ"))
        compose.onNode(hasText("ghi thu", substring = true)).assertDoesNotExist()
    }

    @Test
    fun hoa_don_cho_xac_nhan_co_banner_khong_co_nut_nhac() {
        showFrom(StudentDebtRoute("s1", "Học viên Một"), DebtFlowApi().apply { status = "pending_confirmation" })
        waitFor(hasText("Chưa ghi thu hoặc nhắc được cho tới khi bạn xử lý lần báo này."))
        compose.onNode(hasText("Gửi lời nhắc")).assertDoesNotExist()
        compose.onNode(hasText("Đánh dấu đã thu")).assertDoesNotExist()
    }

    /** [description]: ô của DhSegmented, chỉ có mô tả cho TalkBack. */
    private fun click(text: String, description: Boolean = false) {
        val node = (if (description) hasContentDescription(text) else hasText(text)) and hasClickAction()
        waitFor(node)
        val target = compose.onNode(node)
        // Nút ngoài vùng cuộn (tab, menu) không có gì để cuộn tới.
        runCatching { target.performScrollTo() }
        target.performClick()
    }

    private fun back() = compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()

    private fun scrollTo(matcher: SemanticsMatcher) {
        compose.onNode(verticalList).performScrollToNode(matcher)
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
}

/** Phụ thuộc bắt buộc có nhưng test không gọi tới. */
private inline fun <reified T> unused(): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> error("không dùng: ${m.name}") } as T

private object NoClaims : TransferClaimApi by unused() {
    override suspend fun pendingClaims(page: Int, status: String, pageSize: Int) = PendingClaimPageDto()
}

private class FlowAttempts : PaymentAttemptStore {
    val rows = mutableListOf<PaymentAttempt>()
    override suspend fun paymentAttempts(owner: OutboxOwner, studentId: String) = rows.filter { it.studentId == studentId }
    override suspend fun addPaymentAttempt(owner: OutboxOwner, attempt: PaymentAttempt) {
        check(rows.none { it.invoiceId == attempt.invoiceId })
        rows += attempt
    }

    override suspend fun removePaymentAttempt(idempotencyKey: String) {
        rows.removeAll { it.idempotencyKey == idempotencyKey }
    }
}

/** Hôm nay không có buổi; số quá hạn lấy từ cùng server với Công nợ. */
private class DebtTodayApi(private val debts: DebtFlowApi) : TodayApi {
    override suspend fun onboarding(): OnboardingDto = throw ApiError.Network
    override suspend fun sessions(from: String, to: String) = SessionList(emptyList())
    override suspend fun classes(status: String, pageSize: Int) = ClassInfoPage(emptyList())
    override suspend fun receivables(pageSize: Int) = debts.receivables(1, "amount", "desc", null, null, pageSize)
    override suspend fun notifications(membershipId: String?, limit: Int) = NotificationInfo()
    override suspend fun attendance(sessionId: String): AttendanceInfo = error("không dùng")
}

/** Học viên Một quá hạn 2 ngày với hóa đơn `i1` đã trả một phần; học viên Hai chưa tới hạn. */
private class DebtFlowApi : FeesApi, ReceivablesApi {
    private val today = LocalDate.now(ZONE)
    private val due = today.minusDays(2).toString()
    var fail = false
    var rows = listOf(
        ReceivableRowDto("s1", "Học viên Một", listOf("Toán 9A"), 800_000, due, 2),
        ReceivableRowDto("s2", "Học viên Hai", emptyList(), 500_000, today.plusDays(5).toString(), 0),
    )
    val listCalls = mutableListOf<List<String?>>()
    val debtCalls = mutableListOf<String>()

    var status = "partially_paid"
    /** Sửa dữ liệu trả về của `studentDebt`. */
    var change: (StudentReceivableHistoryDto) -> StudentReceivableHistoryDto = { it }
    var failInvoice = false
    /** Ném một lần rồi thôi. */
    var failWrite: ApiError? = null
    /** (khóa, lý do). */
    /** Khác `null`: lệnh hủy khoản thu chờ. */
    var voidGate: CompletableDeferred<Unit>? = null
    val voids = mutableListOf<Pair<String, String>>()
    private var voidReason: String? = null
    private var reminded = false
    /** (khóa, body) của mỗi lần gửi; khóa → số tiền đã ghi. */
    val recordCalls = mutableListOf<Pair<String, JsonObject>>()
    val recorded = linkedMapOf<String, Long>()
    /** Ghi xong rồi mất phản hồi, một lần. */
    var loseReply = false
    private val paid get() = (if (voidReason == null) 200_000L else 0L) + recorded.values.sum()

    override suspend fun recordPayment(invoiceId: String, key: String, body: JsonObject): PaymentResultDto {
        recordCalls += key to body
        recorded.getOrPut(key) { body.getValue("amount").jsonPrimitive.long }
        if (loseReply) {
            loseReply = false
            throw ApiError.Timeout
        }
        return PaymentResultDto(RecordedPaymentDto(key))
    }

    override suspend fun voidPayment(id: String, key: String, body: VoidPaymentRequest) {
        voids += key to body.reason
        voidGate?.await()
        failOnce()
        voidReason = body.reason
        rows = rows.map { if (it.studentId == "s1") it.copy(outstandingAmount = 1_000_000) else it }
    }

    /** Ghi danh báo lỗi khi đổi nhắc nợ. */
    var dunningFails = emptySet<String>()
    val dunning = mutableMapOf<String, Boolean>()

    override suspend fun setDunning(enrollmentId: String, body: DunningRequest) {
        if (enrollmentId in dunningFails) throw ApiError.Http("INTERNAL_ERROR", 500)
        dunning[enrollmentId] = body.enabled
    }

    override suspend fun remind(invoiceId: String, key: String) {
        failOnce()
        reminded = true
    }

    private fun failOnce() {
        failWrite?.let {
            failWrite = null
            throw it
        }
    }

    override suspend fun receivables(page: Int, sortField: String, sortOrder: String, agingBucket: String?, overdue: String?, pageSize: Int): ReceivablesDto {
        listCalls += listOf(sortField, sortOrder, agingBucket, overdue)
        if (fail) throw ApiError.Network
        val late = rows.filter { it.overdueDays > 0 }
        val items = if (overdue == "true") late else rows
        return ReceivablesDto(
            items, items.size,
            ReceivablesSummaryDto(
                rows.sumOf { it.outstandingAmount },
                listOf(AgingBucketDto("0-30", rows.size, rows.sumOf { it.outstandingAmount }), AgingBucketDto("31-60", 0, 0), AgingBucketDto("over-60", 0, 0)),
                OverdueDebtDto(late.size, late.sumOf { it.outstandingAmount }),
            ),
        )
    }

    override suspend fun studentDebt(studentId: String): StudentReceivableHistoryDto {
        if (fail) throw ApiError.Network
        debtCalls += studentId
        return change(history(studentId))
    }

    fun history(studentId: String): StudentReceivableHistoryDto {
        val payment = ReceivablePaymentDto("p1", "i1", 200_000, "cash", paidOn = "2026-12-01", recordedAt = "2026-12-01T09:00:00+07:00", invoiceCode = "TH-i1")
        return StudentReceivableHistoryDto(
            studentId, "Học viên Một", 1_000_000 - paid, 1_000_000 - paid, 0, due, 2, tenantDunningEnabled = true, dunningEnabled = true,
            enrollments = listOf(ReceivableEnrollmentDto("e1", "c1", "Toán 9A")),
            invoices = listOf(ReceivableInvoiceDto("i1", "TH-i1", "2026-11-01", if (paid == 0L) "issued" else if (paid >= 1_000_000) "paid" else status, 1_000_000, paid, 1_000_000 - paid, due)),
            payments = recorded.map { (key, amount) -> payment.copy(id = key, amount = amount) } + listOf(payment.copy(voidedAt = voidReason?.let { "2026-12-03T09:00:00+07:00" }, voidReason = voidReason), payment.copy(id = "p2", amount = 50_000, method = "bank_transfer", voidedAt = "2026-12-02T09:00:00+07:00", voidReason = "Ghi nhầm")),
            reminders = listOf(ReceivableReminderDto("i1", "TH-i1", 1, "2026-12-02T09:00:00+07:00", "sent")) +
                if (reminded) listOf(ReceivableReminderDto("i1", "TH-i1", 2, "2026-12-03T09:00:00+07:00", "sent", kind = "manual")) else emptyList(),
        )
    }

    override suspend fun invoice(id: String) = if (failInvoice) throw ApiError.Network else InvoiceDto(
        id, "2026-11-01", "TH-i1", "partially_paid", "Học viên Một", 1_000_000, dueDate = due, periodId = "p1",
        lines = listOf(InvoiceLineDto("s", "session", "Buổi 1", 1_000_000)), paidAmount = 200_000, remainingAmount = 800_000, studentId = "s1",
    )

    override suspend fun periods(page: Int, pageSize: Int) = BillingPeriodPage(emptyList(), 0)
    override suspend fun periodTotals(id: String, pageSize: Int): BillingPeriodDto = error("không dùng")
    override suspend fun period(id: String, page: Int, status: String?, pageSize: Int): BillingPeriodDetailDto = error("không dùng")
    override suspend fun issue(id: String, key: String, body: IssueRequest): IssueResultDto = error("không dùng")
    override suspend fun adjust(id: String, key: String, body: AdjustmentRequest): InvoiceDto = error("không dùng")
    override suspend fun voidInvoice(id: String, key: String, body: VoidRequest): VoidResultDto = error("không dùng")
}

private object NoCache : JsonCache {
    override fun userId(): String? = null
    override suspend fun cached(kind: String, userId: String, tenantId: String): CachedJson? = null
    override suspend fun cache(kind: String, userId: String, tenantId: String, json: String) = Unit
    override suspend fun keepTenants(userId: String, tenantIds: Set<String>) = Unit
}
