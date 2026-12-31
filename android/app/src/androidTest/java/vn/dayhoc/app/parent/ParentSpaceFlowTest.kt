package vn.dayhoc.app.parent

import android.content.ClipboardManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.ZoneId
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.Instant
import java.time.temporal.ChronoUnit
import vn.dayhoc.app.core.network.ConnectivityMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.files.FileRecordDto
import vn.dayhoc.app.core.files.FileUploader
import vn.dayhoc.app.core.files.FilesApi
import vn.dayhoc.app.core.files.PickedFile
import vn.dayhoc.app.core.files.UploadUrlDto
import vn.dayhoc.app.core.files.UploadUrlRequest
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.notifications.MarkReadRequest
import vn.dayhoc.app.core.notifications.MarkReadResult
import vn.dayhoc.app.core.notifications.NotificationDto
import vn.dayhoc.app.core.notifications.NotificationPageDto
import vn.dayhoc.app.core.notifications.NotificationsApi
import vn.dayhoc.app.core.notifications.NotificationsViewModel
import vn.dayhoc.app.core.push.PushTap
import vn.dayhoc.app.core.scrollAndClick
import vn.dayhoc.app.core.session.ActiveMembershipRequest
import vn.dayhoc.app.core.session.AddRoleRequest
import vn.dayhoc.app.core.session.AppConfig
import vn.dayhoc.app.core.session.CenterWaitlistRequest
import vn.dayhoc.app.core.session.MembershipDto
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.MembershipsResponse
import vn.dayhoc.app.core.session.Roles
import vn.dayhoc.app.core.session.SessionApi
import vn.dayhoc.app.core.billing.PayoutDto

private const val TIMEOUT_MS = 10_000L

/**
 * E2E vào không gian phụ huynh (NA-11a) như AppRoot: chưa đồng ý → P01a → tick + "Đồng ý & tiếp tục" → tab Con
 * có tên con, lớp, thẻ "Tuần này"; Lịch, Học phí khóa. AppRoot cần AppContainer thật nên dựng ParentSpace trực tiếp.
 */
class ParentSpaceFlowTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun dong_y_dieu_khoan_roi_vao_tab_Con_co_mot_con() {
        val api = FlowParentApi()
        val parent = MembershipDto("m1", Roles.PARENT, "Phụ huynh của Nam")
        val store = MembershipStore(FakeSessionApi(MembershipsResponse(listOf(parent), "m1")), MemoryDataStore(), CoroutineScope(Dispatchers.IO))
        runBlocking { store.load() }
        var deletes = 0
        compose.setContent {
            TeachHubTheme {
                ParentSpace(
                    vm = viewModel { ParentViewModel(api, MutableStateFlow(null), zone = ZoneId.of("Asia/Ho_Chi_Minh")) },
                    store = store,
                    onSwitched = {},
                    onAddRole = {},
                    onLogout = {},
                    onDeleteAccount = { deletes++ },
                    onReportAbsence = {},
                    notifications = viewModel { NotificationsViewModel(FlowNotificationsApi(), ZoneId.of("Asia/Ho_Chi_Minh")) },
                    invoices = viewModel { InvoicesViewModel(api) },
                    grades = viewModel { FamilyGradesViewModel(api) },
                )
            }
        }

        compose.waitForText("Một bước nữa")
        val delete = hasText("Xóa tài khoản") and hasClickAction()
        compose.onNode(delete).performSemanticsAction(SemanticsActions.OnClick)
        val accept = compose.onNode(hasText("Đồng ý & tiếp tục") and hasClickAction())
        accept.assertIsNotEnabled()
        compose.onNode(isToggleable()).performClick()
        accept.assertIsEnabled().performClick()

        compose.waitForText("Nguyễn Nam ▾")
        compose.onNodeWithText("Toán 9A · Cô Minh Hạnh").assertExists()
        compose.waitForText("Tuần này")
        compose.waitForText("Có mặt 1/1")
        compose.onNode(hasContentDescription("T2 14/12: có mặt")).assertExists()
        compose.onNode(hasText("Lịch") and hasClickAction()).assertIsNotEnabled()
        compose.onNode(delete).scrollAndClick()
        compose.runOnIdle { assertEquals(2, deletes) }
        compose.runOnIdle { assertEquals(listOf("students", "accept", "students", "attendance"), api.calls) }
    }

    private fun showSpace(api: FlowParentApi, online: MutableStateFlow<Boolean>) {
        val store = MembershipStore(
            FakeSessionApi(MembershipsResponse(listOf(MembershipDto("m1", Roles.PARENT, "Phụ huynh của Nam")), "m1")),
            MemoryDataStore(),
            CoroutineScope(Dispatchers.IO),
        )
        runBlocking { store.load() }
        compose.setContent {
            TeachHubTheme {
                ParentSpace(
                    vm = viewModel { ParentViewModel(api, MutableStateFlow(null)) },
                    store = store,
                    onSwitched = {},
                    onAddRole = {},
                    onLogout = {},
                    onDeleteAccount = {},
                    onReportAbsence = {},
                    notifications = viewModel { NotificationsViewModel(FlowNotificationsApi(), ZoneId.of("Asia/Ho_Chi_Minh")) },
                    invoices = viewModel { InvoicesViewModel(api) },
                    grades = viewModel { FamilyGradesViewModel(api) },
                    online = online,
                )
            }
        }
    }

    /** L11: mở app lúc mất mạng và chưa có bản lưu; có mạng lại thì tự tải, không phải bấm Thử lại. */
    @Test
    fun L11_co_mang_lai_thi_tu_vao_tab_Con() {
        val api = FlowParentApi(consented = true).apply { studentsError = ApiError.Network }
        val online = MutableStateFlow(false)
        showSpace(api, online)
        compose.waitForText("Thử lại")
        api.studentsError = null
        compose.runOnIdle { online.value = true }
        compose.waitForText("Nguyễn Nam ▾")
        compose.waitForText("Có mặt 1/1")
    }

    @Test
    fun thu_lai_o_the_tuan_tai_lai_ca_diem() {
        val api = FlowParentApi(consented = true).apply { childError = ApiError.Network }
        showSpace(api, MutableStateFlow(true))
        compose.waitForText("Không tải được điểm.")
        api.childError = null
        compose.onAllNodes(hasText("Thử lại") and hasClickAction())[0].performScrollTo().performClick()
        compose.waitForText("Có mặt 1/1")
        compose.waitForText("Chưa có điểm")
    }

    /** #22: "Báo vắng" → P04 chọn sẵn buổi tới → Lý do cá nhân → Gửi → P04a → về tab Con thấy báo vắng → Hủy → xác nhận → hết. */
    @Test
    fun bao_vang_roi_huy_tren_tab_Con() {
        val api = FlowParentApi(consented = true)
        val store = MembershipStore(
            FakeSessionApi(MembershipsResponse(listOf(MembershipDto("m1", Roles.PARENT, "Phụ huynh của Nam")), "m1")),
            MemoryDataStore(),
            CoroutineScope(Dispatchers.IO),
        )
        runBlocking { store.load() }
        compose.setContent {
            TeachHubTheme {
                val nav = rememberNavController()
                NavHost(nav, startDestination = "space") {
                    composable("space") {
                        ParentSpace(
                            vm = viewModel { ParentViewModel(api, MutableStateFlow(null)) },
                            store = store,
                            onSwitched = {},
                            onAddRole = {},
                            onLogout = {},
                            onDeleteAccount = {},
                            onReportAbsence = { nav.navigate("absence") },
                            notifications = viewModel { NotificationsViewModel(FlowNotificationsApi(), ZoneId.of("Asia/Ho_Chi_Minh")) },
                            invoices = viewModel { InvoicesViewModel(api) },
                            grades = viewModel { FamilyGradesViewModel(api) },
                        )
                    }
                    composable("absence") {
                        val vm = viewModel { AbsenceViewModel(api, "s1", null, AlwaysOnline) }
                        AbsenceScreen(vm, "Nguyễn Nam", onClose = { nav.popBackStack() })
                    }
                }
            }
        }

        compose.waitForText("Tuần này")
        compose.onNode(hasText("Báo vắng") and hasClickAction()).performScrollTo().performClick()
        compose.waitForText("Báo vắng cho Nguyễn Nam")
        compose.waitForText("Lý do cá nhân")
        val send = compose.onNode(hasText("Gửi báo vắng") and hasClickAction())
        send.assertIsNotEnabled()
        compose.onNodeWithText("Lý do cá nhân").performClick()
        send.assertIsEnabled().performClick()

        compose.waitForText("Đã báo vắng buổi", substring = true)
        compose.onNodeWithText("Về trang của con").performClick()

        // Thẻ ở tab Con ("Đã báo vắng CN 13/12 · Lý do cá nhân"), khác "Đã báo vắng buổi …" ở P04a; buổi tới rơi vào thứ nào cũng khớp.
        val reported = hasText("Đã báo vắng", substring = true) and hasText(" · Lý do cá nhân", substring = true)
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(reported).fetchSemanticsNodes().size == 1 }
        compose.onNode(hasText("Hủy") and hasClickAction()).performClick()
        compose.waitForText("Hủy báo vắng?")
        compose.onNode(hasText("Hủy báo vắng") and hasClickAction()).performClick()
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(reported).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Tuần này").assertExists()
        // Tab Con tải tuần, P04 tải tuần này (tuần sau không ghi), rồi gửi và hủy.
        compose.runOnIdle { assertEquals(listOf("attendance", "attendance", "report", "cancel"), api.calls.filter { it != "students" }) }
    }

    /** Mở sheet "Chọn con" có [children] con; trả về đáy vùng dùng được (trên thanh điều hướng) tính bằng px. */
    private fun openChildPicker(children: Int, api: FlowParentApi = FlowParentApi(consented = true, children = children)): Int {
        val store = MembershipStore(
            FakeSessionApi(MembershipsResponse(listOf(MembershipDto("m1", Roles.PARENT, "Phụ huynh của Nam")), "m1")),
            MemoryDataStore(),
            CoroutineScope(Dispatchers.IO),
        )
        runBlocking { store.load() }
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            TeachHubTheme {
                ParentSpace(
                    vm = viewModel { ParentViewModel(api, MutableStateFlow(null)) },
                    store = store,
                    onSwitched = {},
                    onAddRole = {},
                    onLogout = {},
                    onDeleteAccount = {},
                    onReportAbsence = {},
                    notifications = viewModel { NotificationsViewModel(FlowNotificationsApi(), ZoneId.of("Asia/Ho_Chi_Minh")) },
                    invoices = viewModel { InvoicesViewModel(api) },
                    grades = viewModel { FamilyGradesViewModel(api) },
                )
            }
        }
        compose.waitForText("Nguyễn Nam ▾")
        compose.onNodeWithText("Nguyễn Nam ▾").performClick()
        compose.waitForText("Chọn con")
        compose.waitForIdle()
        val navBar = ViewCompat.getRootWindowInsets(view)!!.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        return view.rootView.height - navBar
    }

    /** W15, W16: em đang nghỉ có nhãn, không có tuần học, xem được học phí. */
    @Test
    fun D2_36_con_nghi_van_xem_hoc_phi() {
        val api = FlowParentApi(consented = true, children = 2).apply {
            child = { if (it.id == "s1") it.copy(classes = emptyList(), status = "left", statusEffectiveOn = "2026-12-27", teacherName = "Cô Minh Hạnh") else it.copy(status = "paused", statusEffectiveOn = "2026-12-20") }
        }
        openChildPicker(2, api)
        compose.waitForText("Tạm nghỉ")
        compose.onNode(hasText("Con 2") and hasClickAction()).performClick()
        compose.waitForText("Tạm nghỉ từ 20/12")
        compose.onNodeWithText("Con 2 ▾").performClick()
        compose.onNode(hasText("Nguyễn Nam") and hasClickAction()).performClick()
        compose.waitForText("Đã nghỉ từ 27/12")
        assertTrue(compose.onAllNodes(hasText("Tuần này")).fetchSemanticsNodes().isEmpty())
        compose.onNode(hasText("Xem học phí") and hasClickAction()).performClick()
        compose.waitUntil(TIMEOUT_MS) { "invoices" in api.calls }
        compose.runOnIdle { assertTrue("attendance" !in api.calls) }
    }

    /** Đáy nút "Kết nối thêm con", px trong cửa sổ của sheet (cao bằng màn hình). */
    private fun addChildBottom(): Float {
        val node = compose.onNode(hasText("Kết nối thêm con") and hasClickAction()).assertIsDisplayed().fetchSemanticsNode()
        return node.positionInWindow.y + node.size.height
    }

    @Test
    fun chon_con_co_4_con_thi_nut_ket_noi_hien_ngay_tren_thanh_dieu_huong() {
        val limit = openChildPicker(children = 4)
        assertTrue(addChildBottom() <= limit)
    }

    @Test
    fun chon_con_co_nhieu_con_thi_cuon_toi_nut_ket_noi() {
        val limit = openChildPicker(children = 15)
        compose.onNode(hasText("Kết nối thêm con") and hasClickAction()).performScrollTo()
        assertTrue(addChildBottom() <= limit)
    }

    /** #48: chạm push trong không gian phụ huynh → tab Thông báo; huy hiệu "1" trên tab, chạm dòng thì hết huy hiệu. */
    @Test
    fun cham_push_mo_tab_Thong_bao_cham_dong_het_huy_hieu() {
        val api = FlowParentApi(consented = true)
        val notifications = FlowNotificationsApi()
        val push = MutableStateFlow<PushTap?>(null)
        val store = MembershipStore(
            FakeSessionApi(MembershipsResponse(listOf(MembershipDto("m1", Roles.PARENT, "Phụ huynh của Nam")), "m1")),
            MemoryDataStore(),
            CoroutineScope(Dispatchers.IO),
        )
        runBlocking { store.load() }
        compose.setContent {
            TeachHubTheme {
                ParentSpace(
                    vm = viewModel { ParentViewModel(api, MutableStateFlow(null)) },
                    store = store,
                    onSwitched = {},
                    onAddRole = {},
                    onLogout = {},
                    onDeleteAccount = {},
                    onReportAbsence = {},
                    notifications = viewModel { NotificationsViewModel(notifications, ZoneId.of("Asia/Ho_Chi_Minh")) },
                    pushTap = push,
                    invoices = viewModel { InvoicesViewModel(api) },
                    grades = viewModel { FamilyGradesViewModel(api) },
                )
            }
        }

        compose.waitForText("Tuần này")
        compose.waitForText("1")
        push.value = PushTap("khac", null)
        compose.waitForText("Học phí tháng 11 của Nguyễn Nam")
        compose.runOnIdle { assertNull(push.value) }
        compose.onNodeWithText("Học phí tháng 11 của Nguyễn Nam").performClick()
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText("1")).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(listOf("n1"), notifications.read) }
    }

    /** #45: màn trống P05 → "Dán link hoặc nhập mã mời" → nhập mã → "Tiếp tục" → toast "Đã thêm …", tab Con có con mới. */
    @Test
    fun nhap_ma_moi_tu_man_trong_them_con() {
        val api = FlowParentApi(consented = true, linked = false)
        val notifications = FlowNotificationsApi()
        val push = MutableStateFlow<PushTap?>(null)
        val store = MembershipStore(
            FakeSessionApi(MembershipsResponse(listOf(MembershipDto("m1", Roles.PARENT, "Phụ huynh")), "m1")),
            MemoryDataStore(),
            CoroutineScope(Dispatchers.IO),
        )
        runBlocking { store.load() }
        compose.setContent {
            TeachHubTheme {
                ParentSpace(
                    vm = viewModel { ParentViewModel(api, MutableStateFlow(null)) },
                    store = store,
                    onSwitched = {},
                    onAddRole = {},
                    onLogout = {},
                    onDeleteAccount = {},
                    onReportAbsence = {},
                    notifications = viewModel { NotificationsViewModel(notifications, ZoneId.of("Asia/Ho_Chi_Minh")) },
                    pushTap = push,
                    invoices = viewModel { InvoicesViewModel(api) },
                    grades = viewModel { FamilyGradesViewModel(api) },
                )
            }
        }

        compose.waitForText("Chưa kết nối với lớp nào")
        compose.onNode(hasText("Dán link hoặc nhập mã mời") and hasClickAction()).performClick()
        compose.waitForText("Nhập mã mời hoặc dán link")
        val next = compose.onNode(hasText("Tiếp tục") and hasClickAction())
        next.assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("7k3q-z9xm")
        // Bấm qua semantics: bàn phím có thể đang đẩy sheet.
        next.assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)

        compose.waitForText("Đã thêm Nguyễn Nam")
        compose.waitForText("Tuần này")
        compose.onNodeWithText("Nguyễn Nam ▾").assertExists()
        compose.runOnIdle { assertEquals("redeem:7K3QZ9XM", api.calls.first { it.startsWith("redeem") }) }
    }

    /** #46a: tab Học phí → thẻ hóa đơn → P03 có mã VietQR → "Sao chép" nội dung → clipboard và toast. Chạm thông báo hóa đơn cũng mở P03. */
    @Test
    fun hoc_phi_mo_hoa_don_thay_QR_sao_chep_noi_dung() {
        val api = FlowParentApi(consented = true)
        val store = MembershipStore(
            FakeSessionApi(MembershipsResponse(listOf(MembershipDto("m1", Roles.PARENT, "Phụ huynh của Nam")), "m1")),
            MemoryDataStore(),
            CoroutineScope(Dispatchers.IO),
        )
        runBlocking { store.load() }
        val opened = mutableListOf<String>()
        compose.setContent {
            TeachHubTheme {
                val nav = rememberNavController()
                NavHost(nav, startDestination = "space") {
                    composable("space") {
                        ParentSpace(
                            vm = viewModel { ParentViewModel(api, MutableStateFlow(null)) },
                            store = store,
                            onSwitched = {},
                            onAddRole = {},
                            onLogout = {},
                            onDeleteAccount = {},
                            onReportAbsence = {},
                            notifications = viewModel { NotificationsViewModel(FlowNotificationsApi(), ZoneId.of("Asia/Ho_Chi_Minh")) },
                            invoices = viewModel { InvoicesViewModel(api) },
                            grades = viewModel { FamilyGradesViewModel(api) },
                            onOpenInvoice = { id ->
                                opened += id
                                nav.navigate("invoice/$id")
                            },
                            onOpenNotifiedInvoice = {
                                opened += it.invoiceId
                                nav.navigate("invoice/${it.invoiceId}")
                            },
                        )
                    }
                    composable("invoice/{id}") { entry ->
                        val id = entry.arguments?.getString("id").orEmpty()
                        val vm = viewModel { InvoiceDetailViewModel(api, id) }
                        val claim = viewModel { PaymentClaimViewModel(api, FileUploader(FlowFilesApi(), { _, _, _ -> }), id, AlwaysOnline) }
                        InvoiceDetailScreen(vm, claim, ZoneId.of("Asia/Ho_Chi_Minh"), onBack = { nav.popBackStack() })
                    }
                }
            }
        }

        compose.waitForText("Tuần này")
        compose.onNode(hasText("Học phí") and hasClickAction()).assertIsEnabled().performClick()
        compose.waitForText("Học phí T11/2026")
        compose.onNodeWithText("Học phí T11/2026").performClick()
        compose.waitForText("Hóa đơn T11/2026")
        compose.onNodeWithTag("invoice.qr").assertIsDisplayed()
        compose.onNode(hasContentDescription("Sao chép nội dung")).performScrollTo().performClick()
        compose.waitForText("Đã sao chép nội dung chuyển khoản")
        val clip = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(ClipboardManager::class.java)
        compose.runOnIdle { assertEquals("TH 25K7Q9", clip.primaryClip?.getItemAt(0)?.text?.toString()) }

        // Quay lại tab Học phí rồi mở thông báo "Học phí tháng 11" → cùng hóa đơn.
        compose.onNodeWithContentDescription("Quay lại").performClick()
        compose.waitForText("Học phí T11/2026")
        compose.onNode(hasText("Thông báo") and hasClickAction()).performClick()
        compose.waitForText("Học phí tháng 11 của Nguyễn Nam")
        compose.onNodeWithText("Học phí tháng 11 của Nguyễn Nam").performClick()
        compose.waitForText("Hóa đơn T11/2026")
        compose.runOnIdle { assertEquals(listOf("i1", "i1"), opened) }
    }

    /** #46b: P03 → "Tôi đã chuyển khoản" → chọn ảnh (nguồn ảnh giả) → Gửi → tải ảnh, báo, hóa đơn tải lại thành chờ xác nhận. */
    @Test
    fun bao_da_chuyen_khoan_kem_anh_bien_lai() {
        val api = FlowParentApi(consented = true)
        val files = FlowFilesApi()
        val puts = mutableListOf<Map<String, String>>()
        val receipt = PickedFile(tinyJpeg(), "image/jpeg", "IMG_0612.jpg")
        compose.setContent {
            TeachHubTheme {
                val vm = viewModel { InvoiceDetailViewModel(api, "i1") }
                val claim = viewModel { PaymentClaimViewModel(api, FileUploader(files, { _, headers, _ -> puts += headers }), "i1", AlwaysOnline) }
                InvoiceDetailScreen(vm, claim, ZoneId.of("Asia/Ho_Chi_Minh"), onBack = {}, pickReceipt = { onPicked -> { onPicked(receipt) } })
            }
        }

        compose.waitForText("Hóa đơn T11/2026")
        compose.onNode(hasText("Tôi đã chuyển khoản") and hasClickAction()).performClick()
        compose.waitForText("Báo đã chuyển khoản")
        val send = compose.onNode(hasText("Gửi báo chuyển khoản") and hasClickAction())
        send.assertIsNotEnabled()
        compose.onNodeWithText("2.500.000").assertExists()
        compose.onNode(hasText("Chọn ảnh biên lai") and hasClickAction()).performClick()
        compose.waitForText("Ảnh biên lai đã chọn")
        compose.onNodeWithText("IMG_0612.jpg", substring = true).assertExists()
        send.performScrollTo().assertIsEnabled().performClick()

        compose.waitForText("Đã báo chuyển khoản cho giáo viên")
        compose.waitForText("Chờ giáo viên xác nhận")
        compose.onNodeWithTag("invoice.qr").assertDoesNotExist()
        compose.onNode(hasText("Đã báo chuyển khoản") and hasClickAction()).assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(listOf("upload-url", "complete:f1"), files.calls)
            assertEquals(listOf(mapOf("Content-Type" to "image/jpeg")), puts)
            assertEquals(listOf("invoice:i1", "claim:i1:f1:2500000", "invoice:i1"), api.calls)
        }
    }

    /** backend#239 P8: đã thanh toán đủ mà không thu đồng nào thì không ghi "đã xác nhận 0 đ"; đã hủy thì nhắc báo giáo viên. */
    @Test
    fun hoa_don_khong_thu_dong_nao_va_hoa_don_da_huy() {
        val api = FlowParentApi(consented = true).apply { override = { it.copy(status = "paid", totalAmount = 0, remainingAmount = 0, qrPayload = null) } }
        compose.setContent {
            TeachHubTheme {
                val claim = viewModel { PaymentClaimViewModel(api, FileUploader(FlowFilesApi(), { _, _, _ -> }), "i1", AlwaysOnline) }
                val vm = viewModel { InvoiceDetailViewModel(api, "i1") }
                InvoiceDetailScreen(vm, claim, ZoneId.of("Asia/Ho_Chi_Minh"), onBack = {})
                reload = vm::load
            }
        }
        compose.waitForText("Hóa đơn đã thanh toán đủ")
        compose.onNodeWithText("Bạn không cần chuyển khoản cho hóa đơn này.").assertExists()
        compose.onNode(hasText("đã xác nhận", substring = true)).assertDoesNotExist()

        api.override = { it.copy(status = "void", remainingAmount = 0, qrPayload = null, payout = null) }
        compose.runOnIdle { reload() }
        compose.waitForText("Nếu đã chuyển khoản theo hóa đơn này, hãy báo giáo viên trước khi chuyển tiếp.", substring = true)
    }

    /** backend#249: giáo viên ghi thu một phần, tải lại hóa đơn thì mã VietQR và số tiền theo số còn nợ. */
    @Test
    fun tra_mot_phan_van_thay_ma_va_so_con_no() {
        val api = FlowParentApi(consented = true).apply { override = { it.copy(qrAmount = 2_500_000) } }
        compose.setContent {
            TeachHubTheme {
                val claim = viewModel { PaymentClaimViewModel(api, FileUploader(FlowFilesApi(), { _, _, _ -> }), "i1", AlwaysOnline) }
                val vm = viewModel { InvoiceDetailViewModel(api, "i1") }
                InvoiceDetailScreen(vm, claim, ZoneId.of("Asia/Ho_Chi_Minh"), onBack = {})
                reload = vm::load
            }
        }
        compose.waitForText("Hóa đơn T11/2026")
        compose.onNodeWithContentDescription("Mã VietQR chuyển khoản 2.500.000 đ, nội dung TH 25K7Q9").assertExists()

        api.override = { it.copy(status = "partially_paid", paidAmount = 500_000, remainingAmount = 2_000_000, qrAmount = 2_000_000) }
        compose.runOnIdle { reload() }
        compose.waitForText("Đã trả một phần")
        compose.onNodeWithTag("invoice.qr").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Mã VietQR chuyển khoản 2.000.000 đ, nội dung TH 25K7Q9").assertExists()
        compose.onNode(hasText("2.000.000 đ") and hasAnySibling(hasText("Số tiền"))).assertExists()
    }

    private var reload: () -> Unit = {}
}

/** JPEG thật 8×8 để ô xem trước giải mã được. */
private fun tinyJpeg(): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
    return out.toByteArray()
}

private class FlowFilesApi : FilesApi {
    val calls = mutableListOf<String>()

    override suspend fun uploadUrl(key: String, body: UploadUrlRequest): UploadUrlDto {
        calls += "upload-url"
        return UploadUrlDto("f1", "https://s3.example.invalid/f1", "PUT", mapOf("Content-Type" to body.mimeType), "2027-01-05T09:22:00+07:00")
    }

    override suspend fun complete(id: String): FileRecordDto {
        calls += "complete:$id"
        return FileRecordDto(id, "ready")
    }

    override suspend fun downloadUrl(id: String) = error("không dùng")
}

private fun ComposeContentTestRule.waitForText(text: String, substring: Boolean = false) =
    waitUntil(TIMEOUT_MS) { onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty() }

internal object AlwaysOnline : ConnectivityMonitor {
    override val online = MutableStateFlow(true)
}

internal class FlowParentApi(private var consented: Boolean = false, private var linked: Boolean = true, private val children: Int = 1) : ParentApi {
    val calls = mutableListOf<String>()
    var child: (FamilyStudentDto) -> FamilyStudentDto = { it }
    private var claimed = false

    /** Đổi hóa đơn P03 trả về. */
    var override: (FamilyInvoiceDto) -> FamilyInvoiceDto = { it }

    override suspend fun paymentClaim(invoiceId: String, key: String, body: PaymentClaimBody): PaymentClaimDto {
        calls += "claim:$invoiceId:${body.receiptFileId}:${body.amount}"
        claimed = true
        return PaymentClaimDto("pc1", invoiceId, "pending", body.amount ?: 0)
    }
    private val reported = mutableListOf<AbsenceDto>()

    /** Buổi sắp tới (ngày mai) để báo vắng; ngoài lưới tuần cố định cũng không sao. */
    private val tomorrow = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS)
    private val upcoming = FamilySessionDto("up1", "c1", "Toán 9A", tomorrow.toString(), tomorrow.plus(90, ChronoUnit.MINUTES).toString(), "planned", false, null)

    /** Gán thì `students()`, hoặc lời gọi tuần và điểm, lỗi. */
    @Volatile var studentsError: ApiError? = null
    @Volatile var childError: ApiError? = null

    override suspend fun grades(studentId: String): FamilyGradesDto {
        childError?.let { throw it }
        return FamilyGradesDto(listOf(FamilyGradeClassDto("c1", "Lý 9", "current", null, emptyList())))
    }

    override suspend fun absences(studentId: String) = AbsenceListDto(reported.toList())

    override suspend fun reportAbsence(key: String, body: AbsenceRequestBody): AbsenceDto {
        calls += "report"
        return AbsenceDto("ab1", body.sessionId, body.studentId, "c1", "Toán 9A", upcoming.startsAt, body.reason, body.note, Instant.now().toString())
            .also { reported += it }
    }

    override suspend fun cancelAbsence(id: String) {
        calls += "cancel"
        reported.removeAll { it.id == id }
    }

    override suspend fun consentStatus(role: String) = ConsentStatusDto("2026-12-01").also { calls += "status" }

    override suspend fun acceptConsent(key: String, body: ConsentRequest): ConsentDto {
        calls += "accept"
        consented = true
        return ConsentDto("c1", body.termsVersion)
    }

    override suspend fun students(): FamilyStudentListDto {
        calls += "students"
        studentsError?.let { throw it }
        if (!consented) {
            throw ApiError.Http(ParentApi.CONSENT_REQUIRED, 403, JsonObject(mapOf("termsVersion" to JsonPrimitive("2026-12-01"))))
        }
        if (!linked) return FamilyStudentListDto(emptyList())
        val classes = listOf(FamilyClassDto("c1", "Toán 9A", "Cô Minh Hạnh"))
        return FamilyStudentListDto(List(children) { FamilyStudentDto("s${it + 1}", if (it == 0) "Nguyễn Nam" else "Con ${it + 1}", classes) }.map(child))
    }

    override suspend fun redeemCode(key: String, body: RedeemCodeRequest): InviteAcceptedDto {
        calls += "redeem:${body.code}"
        linked = true
        return InviteAcceptedDto("m1", "s1", "Nguyễn Nam")
    }

    override suspend fun previewInvite(body: InviteTokenRequest): InvitePreviewDto = error("không dùng")

    override suspend fun acceptInvite(key: String, body: InviteTokenRequest): InviteAcceptedDto = error("không dùng")

    override suspend fun invoices(studentId: String?, cursor: String?): FamilyInvoiceListDto {
        calls += "invoices"
        return FamilyInvoiceListDto(
            listOf(FamilyInvoiceSummaryDto("i1", "TH-25K7Q9", "issued", "s1", "Nguyễn Nam", "Cô Minh Hạnh", "2026-11-01", 2_500_000, 0, 0, 2_500_000, "2026-12-05")),
            null,
        )
    }

    override suspend fun invoice(id: String): FamilyInvoiceDto {
        calls += "invoice:$id"
        return override(FamilyInvoiceDto(
            id = id, code = "TH-25K7Q9", status = if (claimed) "pending_confirmation" else "issued", studentId = "s1", studentName = "Nguyễn Nam", teacherName = "Cô Minh Hạnh",
            periodMonth = "2026-11-01", totalAmount = 2_500_000, remainingAmount = 2_500_000, dueDate = "2026-12-05",
            lines = listOf(FamilyInvoiceLineDto("session", "Toán 9A", "12 buổi × 200.000 đ", 2_500_000)),
            transferNote = "TH 25K7Q9",
            qrPayload = "00020101021238570010A000000727012700069704360113000000000000102080QRIBFTTA53037045407250000054025802VN62130809TH 25K7Q963047A1B",
            payout = PayoutDto("970436", "Vietcombank", "0000000000001", "TRAN THI B"),
        ))
    }

    override suspend fun attendance(studentId: String, week: String?): FamilyWeekDto {
        childError?.let { throw it }
        if (week != null) return FamilyWeekDto(studentId, week, week, FamilySummaryDto(), emptyList())
        calls += "attendance"
        return FamilyWeekDto(
            studentId, "2026-12-14", "2026-12-20", FamilySummaryDto(present = 1),
            listOf(
                FamilySessionDto("x", "c1", "Toán 9A", "2026-12-14T11:00:00Z", "2026-12-14T12:30:00Z", "taught", false, "present"),
                upcoming,
            ),
        )
    }
}

private class FakeSessionApi(private val response: MembershipsResponse) : SessionApi {
    override suspend fun memberships() = response
    override suspend fun setActive(body: ActiveMembershipRequest) = Unit
    override suspend fun createWorkspace(key: String, body: JsonObject) = Unit
    override suspend fun addRole(key: String, body: AddRoleRequest) = Unit
    override suspend fun appConfig() = AppConfig(AppConfig.MinVersion("1.0.0", "1.0.0"))
    override suspend fun joinCenterWaitlist(key: String, body: CenterWaitlistRequest) = Unit
}

private class MemoryDataStore : DataStore<Preferences> {
    override val data = MutableStateFlow(emptyPreferences())

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        transform(data.value).also { data.value = it }
}

private class FlowNotificationsApi : NotificationsApi {
    val read = mutableListOf<String>()

    override suspend fun list(membershipId: String?, cursor: String?, limit: Int): NotificationPageDto {
        val payload = """{"invoiceId":"i1","studentId":"s1","studentName":"Nguyễn Nam","periodMonth":"2026-11-01","totalAmount":1200000,"dueDate":"2026-11-20"}"""
        val items = listOf(
            NotificationDto("n1", "invoice_issued", "normal", Json.parseToJsonElement(payload) as JsonObject, if ("n1" in read) "2026-11-09T09:00:00+07:00" else null, "2026-11-09T08:05:00+07:00"),
        )
        return NotificationPageDto(items, null, if ("n1" in read) 0 else 1)
    }

    override suspend fun markRead(key: String, body: MarkReadRequest): MarkReadResult {
        read += body.ids
        return MarkReadResult(body.ids.size, 0)
    }
}
