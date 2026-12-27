package vn.dayhoc.app.shell

import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import vn.dayhoc.app.core.auth.AuthApi
import vn.dayhoc.app.core.auth.AuthRepository
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.scrollAndClick
import vn.dayhoc.app.core.session.Roles
import vn.dayhoc.app.teacher.compliance.FakeComplianceApi
import vn.dayhoc.app.teacher.settings.FakeSettingsApi
import vn.dayhoc.app.teacher.more.MoreApi
import vn.dayhoc.app.teacher.more.MoreContent
import vn.dayhoc.app.teacher.more.MoreViewModel
import vn.dayhoc.app.teacher.more.PlanDto
import vn.dayhoc.app.teacher.more.PlanUsageDto
import vn.dayhoc.app.teacher.payout.PayoutAccountListDto
import vn.dayhoc.app.teacher.payout.PayoutApi
import vn.dayhoc.app.teacher.today.OutboxSessions

private const val TIMEOUT_MS = 10_000L

/** T15 → T16 (M01, M04…M09) với API giả, không gọi server nào. AppRoot cần AppContainer thật nên nối tay. */
class DeleteAccountFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = ScriptedAccountApi()
    private val cleaned = CopyOnWriteArrayList<String?>()
    private val expired = MutableStateFlow(false)

    @Volatile
    private var classes = 0

    @Volatile
    private var left = OutboxSessions()

    @Volatile
    private var afterSync = OutboxSessions()

    @Volatile
    private var unsendable = emptySet<String>()

    @Volatile
    private var signInAgain = 0
    private val deletion = AccountDeletion(api, OneToken, { null }, CoroutineScope(Dispatchers.IO), { "u1" }, { cleaned += it })

    private fun launch(vararg roles: String) = compose.setContent {
        TeachHubTheme {
            val nav = rememberNavController()
            val deleted by deletion.completed.collectAsState()
            // Như AppRoot: xóa xong thì gốc điều hướng về Đăng nhập.
            LaunchedEffect(deleted) { if (deleted) nav.navigate("login") { popUpTo(nav.graph.id) { inclusive = true } } }
            NavHost(nav, startDestination = "more") {
                composable("more") {
                    val more = viewModel { MoreViewModel(FreePlan, ZoneId.of("Asia/Ho_Chi_Minh"), NoPayout, FakeSettingsApi(), FakeComplianceApi()) { emptyList() }.also { it.refresh() } }
                    MoreContent(more, onPayout = {}, onDunning = {}, onQuietHours = {}, onCompliance = {}, onLogout = {}, onDeleteAccount = { nav.navigate("delete") })
                }
                composable("login") {
                    LoginScreen(
                        viewModel { LoginViewModel(AuthRepository(NoAuth, OneToken), createSavedStateHandle()) },
                        onLoggedIn = {},
                        accountDeleted = deleted,
                        onAccountDeletedShown = { deletion.completed.value = false },
                    )
                }
                composable("classes") { Text("Danh sách lớp") }
                composable("delete") {
                    val vm = viewModel {
                        DeleteAccountViewModel(
                            loadRoles = { roles.toList() },
                            loadEmail = { "lan@example.com" },
                            sendOtp = {},
                            countActiveClasses = { classes },
                            unsynced = { left },
                            sync = { left = afterSync; unsendable },
                            deletion = deletion,
                            sessionExpired = expired,
                        )
                    }
                    DeleteAccountScreen(
                        vm,
                        inTeacherSpace = true,
                        onClose = { nav.popBackStack() },
                        onOpenClasses = { nav.navigate("classes") },
                        onSignInAgain = { signInAgain++ },
                    )
                }
            }
        }
    }

    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())

    /** Nút ở thanh đáy, ngoài vùng cuộn; bấm qua semantics vì bàn phím có thể đang đẩy bố cục. */
    private fun tapBottom(text: String) {
        button(text).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun waitForText(text: String) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun openWarning() {
        waitForText("Gói Miễn phí")
        button("Xóa tài khoản").scrollAndClick()
        waitForText("Xóa tài khoản này?")
    }

    private fun enterCode(code: String) {
        waitForText("Nhập mã để xóa tài khoản")
        waitForText("Mã 6 số đã gửi tới lan@example.com")
        button("Xóa tài khoản").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Mã 6 số").performTextInput(code)
    }

    @Test
    fun khong_vuong_gi_thi_nhap_ma_roi_xoa() {
        launch(Roles.TEACHER, Roles.PARENT)
        openWarning()
        waitForText("Còn tiền chưa thu?")
        compose.onNodeWithText("lan@example.com bị xóa ngay và không khôi phục được. Đăng nhập lại bằng email này là một tài khoản mới.").assertExists()
        compose.onNodeWithText("VỚI VAI TRÒ GIÁO VIÊN").assertExists()
        compose.onNodeWithText("VỚI VAI TRÒ PHỤ HUYNH").assertExists()
        compose.onNodeWithText("VỚI VAI TRÒ HỌC SINH").assertDoesNotExist()
        tapBottom("Tiếp tục")

        enterCode("123456")
        assertTrue(api.calls.isEmpty())
        tapBottom("Xóa tài khoản")

        waitForText("Đã xóa tài khoản")
        assertEquals(listOf("123456"), api.calls.map { it.second })
        assertEquals(listOf<String?>("u1"), cleaned.toList())
    }

    /** M10: về Đăng nhập, snackbar hiện thật rồi tự tắt, không báo lại. */
    @Test
    fun xoa_xong_ve_dang_nhap_thay_da_xoa_tai_khoan() {
        launch(Roles.TEACHER)
        openWarning()
        tapBottom("Tiếp tục")
        enterCode("123456")
        tapBottom("Xóa tài khoản")

        waitForText("Đã xóa tài khoản")
        compose.onNodeWithText("Đã xóa tài khoản").assertIsDisplayed()
        compose.onNodeWithText("Tiếp tục với Google").assertExists()
        compose.waitUntil(TIMEOUT_MS) { !deletion.completed.value }
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText("Đã xóa tài khoản")).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun con_lop_thi_chan_va_dan_toi_danh_sach_lop() {
        classes = 2
        launch(Roles.TEACHER)
        openWarning()
        tapBottom("Tiếp tục")

        waitForText("Còn 2 lớp đang hoạt động")
        button("Mở danh sách lớp").scrollAndClick()
        waitForText("Danh sách lớp")
        assertTrue(api.calls.isEmpty())
    }

    @Test
    fun con_diem_danh_bi_tu_choi_thi_dong_bo_roi_hoi_bo() {
        left = OutboxSessions(pending = setOf("s1", "s2"), failed = setOf("s2"))
        afterSync = OutboxSessions(pending = setOf("s2"), failed = setOf("s2"))
        launch(Roles.TEACHER)
        openWarning()
        tapBottom("Tiếp tục")

        waitForText("Đồng bộ ngay")
        button("Đồng bộ ngay").scrollAndClick()
        waitForText("Bỏ điểm danh của 1 buổi?")
        tapBottom("Giữ lại")
        compose.waitForIdle()
        compose.onNodeWithText("Bỏ điểm danh của 1 buổi?").assertDoesNotExist()

        button("Đồng bộ ngay").scrollAndClick()
        waitForText("Bỏ 1 buổi")
        tapBottom("Bỏ 1 buổi")
        waitForText("Xác nhận xóa")
        assertTrue(api.calls.isEmpty())
    }

    /** Server lỗi tạm thời làm lô hết lượt thử: không mời bỏ, "Đồng bộ ngay" gửi lại rồi đi tiếp. */
    @Test
    fun lo_het_luot_thu_thi_dong_bo_lai_khong_moi_bo() {
        left = OutboxSessions(pending = setOf("s1"), failed = setOf("s1"), stalled = setOf("s1"))
        afterSync = left
        launch(Roles.TEACHER)
        openWarning()
        tapBottom("Tiếp tục")
        waitForText("Còn 1 buổi điểm danh chưa đồng bộ")
        button("Đồng bộ ngay").scrollAndClick()
        waitForText("Chưa đồng bộ được. Kiểm tra mạng rồi thử lại.")
        compose.onNodeWithText("Bỏ điểm danh của 1 buổi?").assertDoesNotExist()

        afterSync = OutboxSessions()
        button("Đồng bộ ngay").scrollAndClick()
        waitForText("Xác nhận xóa")
        assertTrue(api.calls.isEmpty())
    }

    @Test
    fun buoi_da_huy_thi_bao_ro_roi_moi_cho_di_tiep() {
        left = OutboxSessions(pending = setOf("s1"))
        unsendable = setOf("s1")
        launch(Roles.PARENT)
        openWarning()
        tapBottom("Tiếp tục")
        waitForText("Đồng bộ ngay")
        button("Đồng bộ ngay").scrollAndClick()
        waitForText("Điểm danh của 1 buổi đã hủy hoặc quá hạn sửa nên không gửi được.")
        button("Tiếp tục").scrollAndClick()
        waitForText("Xác nhận xóa")
    }

    @Test
    fun sai_ma_roi_mat_ket_noi_thi_khong_bao_da_xoa_va_kiem_tra_lai_cung_khoa() {
        api.replies += HttpException(
            Response.error<Unit>(401, """{"code":"OTP_INVALID","message":"x","requestId":"r","details":{"attemptsLeft":4}}""".toResponseBody()),
        )
        api.replies += IOException("mất phản hồi")
        api.replies += IOException("mất phản hồi")
        launch(Roles.PARENT)
        openWarning()
        tapBottom("Tiếp tục")
        enterCode("111111")
        tapBottom("Xóa tài khoản")
        waitForText("Mã không đúng. Còn 4 lần thử.")
        button("Xóa tài khoản").assertIsNotEnabled()

        compose.onNodeWithContentDescription("Mã 6 số").performSemanticsAction(SemanticsActions.SetText) { it(AnnotatedString("222222")) }
        tapBottom("Xóa tài khoản")
        waitForText("Chưa xác nhận được")
        assertTrue(cleaned.isEmpty())

        button("Kiểm tra lại").scrollAndClick()
        waitForText("Đã xóa tài khoản")
        assertEquals(4, api.calls.size)
        assertEquals(1, api.calls.drop(1).toSet().size)
    }

    @Test
    fun het_phien_khi_chua_ro_ket_qua_thi_khong_lui_duoc_chi_dang_nhap_lai() {
        repeat(2) { api.replies += IOException("mất phản hồi") }
        launch(Roles.PARENT)
        openWarning()
        tapBottom("Tiếp tục")
        enterCode("123456")
        tapBottom("Xóa tài khoản")
        waitForText("Kiểm tra lại")

        expired.value = true
        waitForText("Đăng nhập lại")
        compose.onNodeWithContentDescription("Quay lại").assertDoesNotExist()
        button("Đăng nhập lại").scrollAndClick()
        compose.waitUntil(TIMEOUT_MS) { signInAgain == 1 }
        assertTrue(cleaned.isEmpty())
    }
}

private object OneToken : TokenStore {
    override val tokens = Tokens("a", "r")
    override suspend fun load() = tokens
    override suspend fun save(tokens: Tokens) = Unit
    override suspend fun clear() = Unit
}

private object NoPayout : PayoutApi {
    override suspend fun list() = PayoutAccountListDto()
}

/** Không gọi API đăng nhập nào trong các ca này. */
private val NoAuth = Proxy.newProxyInstance(AuthApi::class.java.classLoader, arrayOf(AuthApi::class.java)) { _, m, _ -> error(m.name) } as AuthApi

private object FreePlan : MoreApi {
    override suspend fun planUsage() = PlanUsageDto(PlanDto())
}

/** Ném lần lượt [replies]; hết kịch bản thì trả 204. */
private class ScriptedAccountApi : AccountApi {
    val replies = CopyOnWriteArrayList<Exception>()
    val calls = CopyOnWriteArrayList<Pair<String, String>>()

    override suspend fun delete(bearer: String, key: String, body: DeleteAccountRequest): Response<Unit> {
        calls += key to body.otp
        if (replies.isNotEmpty()) throw replies.removeAt(0)
        return Response.success(204, Unit)
    }
}
