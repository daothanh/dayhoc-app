package vn.dayhoc.app.teacher.payout

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.scrollAndClick
import vn.dayhoc.app.teacher.compliance.FakeComplianceApi
import vn.dayhoc.app.teacher.settings.FakeSettingsApi
import vn.dayhoc.app.teacher.more.MoreApi
import vn.dayhoc.app.teacher.more.MoreContent
import vn.dayhoc.app.teacher.more.MoreViewModel
import vn.dayhoc.app.teacher.more.PlanDto
import vn.dayhoc.app.teacher.more.PlanUsageDto

private const val TIMEOUT_MS = 10_000L

/** T15 → T17 (M01, M11…M17) với API giả, không gọi server nào. */
class PayoutFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = ScriptedPayoutApi()
    private val banks = listOf(
        BankDto("970436", "Vietcombank", "Ngân hàng TMCP Ngoại Thương Việt Nam", true),
        BankDto("970407", "Techcombank", "Ngân hàng TMCP Kỹ Thương Việt Nam", true),
        BankDto("970400", "Saigonbank", "Ngân hàng không nhận VietQR", false),
    )

    private fun launch() = compose.setContent {
        TeachHubTheme {
            val nav = rememberNavController()
            NavHost(nav, startDestination = "more") {
                composable("more") {
                    val more = viewModel { MoreViewModel(FreePlan, ZoneId.of("Asia/Ho_Chi_Minh"), api, FakeSettingsApi(), FakeComplianceApi()) { banks }.also { it.refresh() } }
                    MoreContent(more, onPayout = { nav.navigate("payout") }, onDunning = {}, onQuietHours = {}, onCompliance = {}, onLogout = {}, onDeleteAccount = {})
                }
                composable("payout") {
                    val vm = viewModel {
                        PayoutViewModel(api, api, PayoutSender(OneToken) { null }, { banks }, { "lan@example.com" }, {})
                    }
                    PayoutScreen(vm, onClose = { nav.popBackStack() })
                }
            }
        }
    }

    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())

    /** Nút ở thanh đáy hoặc hộp thoại, ngoài vùng cuộn; bấm qua semantics vì bàn phím có thể đang đẩy bố cục. */
    private fun tap(text: String) {
        button(text).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun waitForText(text: String) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun tapRow(description: String) {
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(description).scrollAndClick()
    }

    private fun enterCode(heading: String) {
        waitForText(heading)
        waitForText("Mã 6 số đã gửi tới lan@example.com")
        compose.onNodeWithContentDescription("Mã 6 số").performTextInput("123456")
    }

    private fun fillFirstAccount() {
        launch()
        tapRow("Tài khoản nhận tiền, Chưa có. Cần có để gửi hóa đơn.")
        waitForText("Chưa có tài khoản nhận tiền")
        button("Thêm tài khoản").scrollAndClick()
        waitForText("Đây sẽ là tài khoản nhận tiền chính.")
        tap("Xem lại")
        waitForText("Số tài khoản gồm 6 đến 19 chữ số.")
        compose.onNodeWithContentDescription("Ngân hàng").scrollAndClick()
        waitForText("Tìm theo tên ngân hàng")
        compose.onNodeWithText("Saigonbank").assertDoesNotExist()
        compose.onNode(hasText("Tìm theo tên ngân hàng") and hasSetTextAction()).performTextInput("ngoai thuong")
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText("Techcombank")).fetchSemanticsNodes().isEmpty() }
        tap("Vietcombank")
        compose.onNodeWithContentDescription("Số tài khoản").performTextInput("0123456789")
        compose.onNodeWithContentDescription("Tên chủ tài khoản").performTextInput("Nguyễn Thị Lan")
        tap("Xem lại")
        waitForText("Kiểm tra từng số trước khi lưu")
        compose.onNodeWithContentDescription("Số tài khoản, 0 1 2 3 4 5 6 7 8 9").assertExists()
        compose.onNodeWithContentDescription("Tên chủ tài khoản, NGUYEN THI LAN").assertExists()
        compose.onNodeWithText("Mã xác nhận sẽ gửi tới lan@example.com.").assertExists()
    }

    @Test
    fun them_tai_khoan_dau_tien_xem_lai_du_so_roi_nhap_ma() {
        fillFirstAccount()
        // Nhận lời mời lúc này phải hỏi trước.
        compose.runOnIdle { assertEquals(DiscardPrompt.Payout, UnsavedChanges.prompt) }
        tap("Sửa lại")
        waitForText("0123456789")
        tap("Xem lại")
        waitForText("Đúng rồi, gửi mã")
        assertTrue(api.calls.isEmpty())
        tap("Đúng rồi, gửi mã")
        enterCode("Nhập mã để thêm tài khoản nhận tiền")
        tap("Thêm tài khoản")
        waitForText("Đã thêm tài khoản nhận tiền")
        waitForText("Đang có 1/5 tài khoản")
        compose.runOnIdle { assertNull(UnsavedChanges.prompt) }
        compose.onNodeWithContentDescription("Vietcombank, tài khoản chính, NGUYEN THI LAN, số cuối 6 7 8 9").assertExists()
    }

    @Test
    fun sai_ma_roi_mat_phan_hoi_thi_gui_lai_yeu_cau_cu() {
        api.replies += HttpException(
            Response.error<Unit>(401, """{"code":"OTP_INVALID","message":"x","requestId":"r","details":{"attemptsLeft":4}}""".toResponseBody()),
        )
        api.replies += IOException("mất phản hồi")
        fillFirstAccount()
        tap("Đúng rồi, gửi mã")
        enterCode("Nhập mã để thêm tài khoản nhận tiền")
        tap("Thêm tài khoản")
        waitForText("Mã không đúng. Còn 4 lần thử.")
        button("Thêm tài khoản").assertIsNotEnabled()

        compose.onNodeWithContentDescription("Mã 6 số").performSemanticsAction(SemanticsActions.SetText) { it(androidx.compose.ui.text.AnnotatedString("222222")) }
        tap("Thêm tài khoản")
        waitForText("Chưa rõ đã lưu chưa do lỗi kết nối. Thử lại sẽ không tạo tài khoản trùng.")
        compose.runOnIdle { assertEquals(DiscardPrompt.Sent, UnsavedChanges.prompt) }
        tap("Thử lại")
        waitForText("Đang có 1/5 tài khoản")
        assertEquals(3, api.calls.size)
        assertEquals(1, api.calls.drop(1).toSet().size)
    }

    @Test
    fun xoa_tai_khoan_chinh_neu_dung_tai_khoan_len_thay() {
        api.items = listOf(
            PayoutAccountDto("a1", "970436", "******6789", "NGUYEN THI LAN", isPrimary = true),
            PayoutAccountDto("a2", "970407", "******1111", "LE LAN"),
        )
        launch()
        tapRow("Tài khoản nhận tiền, Vietcombank, số cuối 6 7 8 9")
        tapRow("Vietcombank, tài khoản chính, NGUYEN THI LAN, số cuối 6 7 8 9")
        waitForText("Sửa tài khoản nhận tiền")
        button("Lưu").assertIsNotEnabled()
        compose.onNodeWithText("Đặt làm tài khoản nhận tiền chính").assertDoesNotExist()
        button("Xóa tài khoản nhận tiền này").scrollAndClick()
        waitForText("Xóa tài khoản nhận tiền chính?")
        compose.onNode(hasText("Techcombank · LE LAN · •••• 1111", substring = true)).assertExists()
        tap("Tiếp tục")
        enterCode("Nhập mã để xóa tài khoản nhận tiền")
        tap("Xóa tài khoản nhận tiền")
        waitForText("Đang có 1/5 tài khoản")
        assertEquals(1, api.calls.size)
    }

    @Test
    fun tai_loi_thi_thu_lai_duoc() {
        api.failing = true
        launch()
        tapRow("Tài khoản nhận tiền")
        waitForText("Chưa tải được tài khoản nhận tiền")
        api.failing = false
        button("Thử lại").scrollAndClick()
        waitForText("Chưa có tài khoản nhận tiền")
    }
}

/** Trả lời lần lượt theo [replies]; hết kịch bản thì thành công và đổi danh sách như server. */
internal class ScriptedPayoutApi : PayoutApi, PayoutWriteApi {
    @Volatile
    var items = emptyList<PayoutAccountDto>()

    @Volatile
    var failing = false
    val replies = CopyOnWriteArrayList<Exception>()
    val calls = CopyOnWriteArrayList<Pair<String, Any>>()

    override suspend fun list(): PayoutAccountListDto {
        if (failing) throw IOException("mất mạng")
        return PayoutAccountListDto(items)
    }

    private fun handle(key: String, body: Any, status: Int, apply: () -> Unit): Response<Unit> {
        calls += key to body
        if (replies.isNotEmpty()) throw replies.removeAt(0)
        apply()
        return Response.success(status, Unit)
    }

    override suspend fun create(bearer: String, key: String, body: CreatePayoutRequest) = handle(key, body, 201) {
        items = items + PayoutAccountDto(body.id, body.bankBin, "******" + body.accountNo.takeLast(4), body.accountName, items.isEmpty())
    }

    override suspend fun update(bearer: String, key: String, id: String, body: UpdatePayoutRequest) = handle(key, body, 200) {}

    override suspend fun delete(bearer: String, key: String, id: String, body: DeletePayoutRequest) = handle(key, body, 204) {
        items = items.filter { it.id != id }.mapIndexed { i, a -> a.copy(isPrimary = i == 0) }
    }
}

internal object OneToken : TokenStore {
    override val tokens = Tokens("a", "r")
    override suspend fun load() = tokens
    override suspend fun save(tokens: Tokens) = Unit
    override suspend fun clear() = Unit
}

private object FreePlan : MoreApi {
    override suspend fun planUsage() = PlanUsageDto(PlanDto())
}
