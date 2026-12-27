package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.notifications.MarkReadRequest
import vn.dayhoc.app.core.notifications.MarkReadResult
import vn.dayhoc.app.core.notifications.NotificationDto
import vn.dayhoc.app.core.notifications.NotificationPageDto
import vn.dayhoc.app.core.notifications.NotificationsApi
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.shell.NotificationsRoute
import vn.dayhoc.app.shell.FakeSessionApi
import vn.dayhoc.app.shell.MemoryDataStore
import vn.dayhoc.app.shell.PushTapEffect
import vn.dayhoc.app.core.push.PushTap
import vn.dayhoc.app.core.session.MembershipDto
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.MembershipsResponse
import vn.dayhoc.app.core.session.Roles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.getAndUpdate
import vn.dayhoc.app.shell.TeacherInvoiceRoute
import vn.dayhoc.app.shell.TeacherRoute
import vn.dayhoc.app.shell.TransferClaimRoute
import vn.dayhoc.app.shell.teacherInvoice
import vn.dayhoc.app.shell.teacherNotifications
import vn.dayhoc.app.shell.transferClaim

private const val TIMEOUT_MS = 10_000L
private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")

/** E2E lối vào T11c từ mục ở Công nợ, màn Thông báo và push, nối như AppRoot với API giả. */
class TransferClaimEntryFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val server = ClaimServer(claimed = 1_200_000)
    private val notifications = FlowNotifications()
    private val tap = MutableStateFlow<PushTap?>(null)
    private val store = MembershipStore(
        FakeSessionApi(MembershipsResponse(listOf(MembershipDto("m1", Roles.TEACHER, "Giáo viên")), "m1")), MemoryDataStore(), CoroutineScope(Dispatchers.IO),
    )
    private val pushId = MutableStateFlow<String?>(null)
    private lateinit var nav: NavHostController
    private var debtTotal = 1_200_000L
    @Volatile private var debtFail = false

    private fun show() {
        runBlocking { store.load() }
        val claimDone = MutableStateFlow<ClaimDone?>(null)
        val receivables = object : ReceivablesApi by unused() {
            override suspend fun receivables(page: Int, sortField: String, sortOrder: String, agingBucket: String?, overdue: String?, pageSize: Int): ReceivablesDto {
                if (debtFail) throw ApiError.Network
                val rows = if (debtTotal > 0) listOf(ReceivableRowDto("s8", "Học viên Nợ", listOf("Toán 9A"), debtTotal)) else emptyList()
                return ReceivablesDto(rows, rows.size, ReceivablesSummaryDto(debtTotal))
            }
        }
        val fees = object : FeesApi by unused() {
            override suspend fun invoice(id: String) = server.invoice(id)
        }
        compose.setContent {
            TeachHubTheme {
                CompositionLocalProvider(LocalTenantZone provides ZONE) {
                    nav = rememberNavController()
                    PushTapEffect(nav, tap, pushId, store)
                    NavHost(nav, startDestination = TeacherRoute) {
                        composable<TeacherRoute> {
                            val snackbar = remember { SnackbarHostState() }
                            ClaimDoneEffect(claimDone, snackbar)
                            Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                                Box(Modifier.padding(padding)) {
                                    ReceivablesContent(
                                        viewModel { ReceivablesViewModel(receivables) }, viewModel { PendingClaimsViewModel(server) }, ZONE, snackbar, { _, _ -> },
                                    ) { invoiceId, claimId -> nav.navigate(TransferClaimRoute(invoiceId, claimId)) }
                                }
                            }
                        }
                        teacherInvoice(nav, fees, claimDone) {}
                        transferClaim(nav, server, { ImageBitmap(40, 80) }, claimDone) {}
                        teacherNotifications(nav, notifications, pushId, claimDone, MutableStateFlow(null))
                    }
                }
            }
        }
    }

    private fun other(n: Int) = PendingClaimDto("x$n", "ix$n", 100_000L * n, Instant.now().plusSeconds(60L * n).toString(), "2026-10-01", "Học viên Khác $n")

    @Test
    fun muc_o_cong_no_gop_ba_dong_mo_lan_bao_xu_ly_roi_quay_ve() {
        server.others = (4 downTo 1).map(::other)
        show()
        waitFor(hasText("PHỤ HUYNH BÁO ĐÃ CHUYỂN (5)"))
        waitFor(hasText("Tổng công nợ"))
        // Báo lâu nhất lên trước.
        compose.onNode(hasText("Học viên Một")).assertIsDisplayed()
        compose.onNode(hasText("Học viên Khác 2")).assertExists()
        compose.onNode(hasText("Học viên Khác 3")).assertDoesNotExist()
        click(hasText("Xem thêm 2 lần báo"))
        waitFor(hasText("Học viên Khác 4"))
        // Chip lọc của công nợ không động tới mục này.
        click(hasText("Quá hạn"))
        compose.onNode(hasText("PHỤ HUYNH BÁO ĐÃ CHUYỂN (5)")).assertExists()

        click(hasContentDescription("Học viên Một, phụ huynh báo đã chuyển 1.200.000 đồng, học phí tháng 11/2026", substring = true))
        click(hasText("Xác nhận đã nhận 1.200.000 đ"))
        click(hasText("Ghi thu"))
        waitFor(hasText("Đã ghi thu 1.200.000 đ. Phụ huynh có tài khoản sẽ nhận biên nhận."))
        waitFor(hasText("PHỤ HUYNH BÁO ĐÃ CHUYỂN (4)"))
        compose.onNode(hasText("Học viên Một")).assertDoesNotExist()
    }

    @Test
    fun muc_bao_loi_hay_cong_no_loi_khong_che_nhau() {
        server.claimsFail = true
        debtFail = true
        show()
        waitFor(hasText("Chưa tải được báo chuyển khoản"))
        waitFor(hasText("Không tải được công nợ"))
        compose.onNode(hasText("Công nợ bên dưới vẫn dùng được.")).assertDoesNotExist()
        debtFail = false
        // Nút thứ hai là của công nợ.
        compose.onAllNodes(hasText("Thử lại") and hasClickAction())[1].performScrollTo().performClick()
        waitFor(hasText("Học viên Nợ"))
        compose.onNode(hasText("Công nợ bên dưới vẫn dùng được.")).assertExists()
        server.claimsFail = false
        click(hasText("Thử lại"))
        waitFor(hasText("PHỤ HUYNH BÁO ĐÃ CHUYỂN (1)"))
    }

    @Test
    fun tong_no_bang_0_van_thay_lan_bao() {
        debtTotal = 0
        show()
        waitFor(hasText("Không còn công nợ"))
        waitFor(hasText("PHỤ HUYNH BÁO ĐÃ CHUYỂN (1)"))
    }

    @Test
    fun cham_dong_thong_bao_mo_lan_bao_va_danh_dau_da_doc() {
        show()
        compose.runOnIdle { nav.navigate(NotificationsRoute) }
        click(hasText("Phụ huynh báo đã chuyển khoản"))
        click(hasText("Chưa nhận được"))
        click(hasText("Chưa thấy tiền về tài khoản"))
        click(hasText("Báo chưa nhận được"))
        // Về đúng màn Thông báo và báo ở đó.
        waitFor(hasText("Đã báo chưa nhận được. Phụ huynh có thể báo lại bằng ảnh mới."))
        waitFor(hasText("Thông báo"))
        compose.runOnIdle { assertEquals(listOf("n1"), notifications.read) }
    }

    @Test
    fun cham_push_luc_dang_xem_hoa_don_mo_dung_lan_bao() {
        show()
        compose.runOnIdle { nav.navigate(TeacherInvoiceRoute("i1")) }
        waitFor(hasText("Hóa đơn · Học viên Một"))
        push("n1")
        waitFor(hasText("Báo chuyển khoản"))
        waitFor(hasText("Bằng số còn nợ"))
        back()
        waitFor(hasText("Phụ huynh báo đã chuyển khoản"))
        // Quay về không tự mở lại.
        compose.waitForIdle()
        compose.onNode(hasText("Bằng số còn nợ")).assertDoesNotExist()
        back()
        waitFor(hasText("Hóa đơn · Học viên Một"))
    }

    @Test
    fun push_cua_khong_gian_khac_thi_o_lai_man_thong_bao() {
        show()
        // Không gian giáo viên ở trên cùng: nó tự mở sau khi gắn chủ dữ liệu, PushTapEffect không giành.
        push("khac")
        compose.waitForIdle()
        compose.runOnIdle { assertEquals("khac", tap.value?.id) }
        compose.runOnIdle {
            pushId.value = tap.getAndUpdate { null }?.id
            nav.navigate(NotificationsRoute)
        }
        waitFor(hasText("Phụ huynh báo đã chuyển khoản"))
        compose.waitUntil(TIMEOUT_MS) { pushId.value == null }
        compose.waitForIdle()
        compose.onNode(hasText("Báo chuyển khoản")).assertDoesNotExist()
        compose.runOnIdle { assertTrue(notifications.read.isEmpty()) }
    }

    private fun push(id: String) = compose.runOnIdle {
        tap.value = PushTap(id, "payment_claim_created")
    }

    private fun back() = compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()

    private fun click(matcher: SemanticsMatcher) {
        val node = matcher and hasClickAction()
        waitFor(node)
        // Nút ở thanh đáy và hộp thoại không có gì để cuộn tới.
        runCatching { compose.onNode(node).performScrollTo() }
        compose.onNode(node).performClick()
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
}

private inline fun <reified T> unused(): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> error("không dùng: ${m.name}") } as T

/** Một tin báo chuyển khoản chưa đọc `n1`. */
private class FlowNotifications : NotificationsApi {
    val read = mutableListOf<String>()

    override suspend fun list(membershipId: String?, cursor: String?, limit: Int): NotificationPageDto {
        val at = Instant.now().toString()
        val payload = JsonObject(mapOf("claimId" to JsonPrimitive("c1"), "invoiceId" to JsonPrimitive("i1")))
        return NotificationPageDto(listOf(NotificationDto("n1", "payment_claim_created", payload = payload, readAt = at.takeIf { "n1" in read }, createdAt = at)))
    }

    override suspend fun markRead(key: String, body: MarkReadRequest): MarkReadResult {
        read += body.ids
        return MarkReadResult(body.ids.size, 0)
    }
}
