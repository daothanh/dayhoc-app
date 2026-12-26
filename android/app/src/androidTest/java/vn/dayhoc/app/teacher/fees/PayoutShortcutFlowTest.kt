package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.scrollAndClick
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.shell.PayoutRoute
import vn.dayhoc.app.shell.TeacherInvoiceRoute
import vn.dayhoc.app.shell.teacherInvoice
import vn.dayhoc.app.teacher.payout.OneToken
import vn.dayhoc.app.teacher.payout.PayoutScreen
import vn.dayhoc.app.teacher.payout.PayoutSender
import vn.dayhoc.app.teacher.payout.PayoutViewModel
import vn.dayhoc.app.teacher.payout.ScriptedPayoutApi

private const val TIMEOUT_MS = 10_000L
private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")
private const val DIALOG = "Chưa có tài khoản nhận tiền"
private const val ADDED = "Đã thêm tài khoản nhận tiền. Bấm Chốt & gửi để gửi hóa đơn."

/** M18: chốt bị chặn vì chưa có tài khoản nhận tiền → thêm → về đúng màn đã mở → chốt được. API giả, dữ liệu giả. */
class PayoutShortcutFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val payout = ScriptedPayoutApi()
    private val api = ShortcutFeesApi { payout.items.isNotEmpty() }

    private fun show() {
        compose.setContent {
            TeachHubTheme {
                CompositionLocalProvider(LocalTenantZone provides ZONE) {
                    val nav = rememberNavController()
                    val added = remember { MutableStateFlow(false) }
                    NavHost(nav, startDestination = "fees") {
                        composable("fees") {
                            val fees = viewModel { FeesViewModel(api) }
                            val snackbar = remember { SnackbarHostState() }
                            val section = rememberSaveable { mutableIntStateOf(0) }
                            LaunchedEffect(Unit) { fees.refresh() }
                            Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                                Box(Modifier.padding(padding)) {
                                    FeesContent(fees, ZONE, snackbar, section, {}, { nav.navigate(PayoutRoute(adding = true)) }, added) {
                                        nav.navigate(TeacherInvoiceRoute(it))
                                    }
                                }
                            }
                        }
                        teacherInvoice(nav, api, MutableStateFlow(null), added) {}
                        composable<PayoutRoute> { entry ->
                            val vm = viewModel {
                                PayoutViewModel(
                                    payout, payout, PayoutSender(OneToken) { null },
                                    { listOf(BankDto("970436", "Vietcombank", "Ngân hàng TMCP Ngoại Thương Việt Nam", true)) },
                                    { "lan@example.com" }, {}, adding = entry.toRoute<PayoutRoute>().adding,
                                )
                            }
                            PayoutScreen(vm, onClose = {
                                if (it) added.value = true
                                nav.popBackStack()
                            })
                        }
                    }
                }
            }
        }
        waitFor(hasText("Học viên 00") and hasClickAction())
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun waitGone(matcher: SemanticsMatcher) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }

    /** Bấm qua semantics vì bàn phím có thể đang đẩy bố cục. */
    private fun tap(text: String) {
        val button = hasText(text) and hasClickAction()
        waitFor(button)
        compose.onNode(button).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }

    /** Chạm nút chốt [cta] rồi xác nhận; server từ chối vì chưa có tài khoản. */
    private fun issueBlocked(cta: String, confirm: String = "Chốt & gửi") {
        issue(cta, confirm)
        waitFor(hasText(DIALOG))
        compose.onNode(hasText("Chưa gửi hóa đơn nào. Thêm tài khoản để phụ huynh quét mã VietQR, rồi quay lại đây bấm ${if (confirm == "Chốt") cta else confirm}.")).assertExists()
    }

    private fun issue(cta: String, confirm: String = "Chốt & gửi") {
        tap(cta)
        waitFor(hasText("$cta?"))
        tap(confirm)
    }

    /** Mở thẳng form, không qua danh sách. */
    private fun openForm() {
        tap("Thêm tài khoản")
        waitFor(hasText("Thêm tài khoản nhận tiền"))
        waitFor(hasText("Đây sẽ là tài khoản nhận tiền chính."))
    }

    private fun addAccount() {
        compose.onNodeWithContentDescription("Ngân hàng").scrollAndClick()
        tap("Vietcombank")
        waitGone(hasText("Chọn ngân hàng") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithContentDescription("Số tài khoản").performTextInput("0123456789")
        compose.onNodeWithContentDescription("Tên chủ tài khoản").performTextInput("Nguyen Thi Lan")
        tap("Xem lại")
        tap("Đúng rồi, gửi mã")
        waitFor(hasText("Mã 6 số đã gửi tới lan@example.com"))
        compose.onNodeWithContentDescription("Mã 6 số").performTextInput("123456")
        tap("Thêm tài khoản")
    }

    private fun back() = compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()

    @Test
    fun chot_ca_ky_bi_chan_them_tai_khoan_quay_lai_dung_cho_roi_chot_duoc() {
        show()
        val list = SemanticsMatcher("danh sách dọc") {
            it.config.getOrNull(SemanticsActions.ScrollToIndex) != null && it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
        }
        // Tới trang 2 của danh sách.
        compose.onNode(list).performScrollToNode(hasText("Học viên 17"))
        compose.waitUntil(TIMEOUT_MS) { api.pages.contains(2) }
        compose.waitForIdle()
        compose.onNode(list).performScrollToNode(hasText("Học viên 29"))
        val last = hasText("Học viên 29") and hasClickAction()

        issueBlocked("Chốt & gửi 30 hóa đơn")
        tap("Để sau")
        waitGone(hasText(DIALOG))

        issueBlocked("Chốt & gửi 30 hóa đơn")
        openForm()
        back()
        waitFor(last)
        compose.onNode(last).assertIsDisplayed()
        compose.onNode(hasText(ADDED)).assertDoesNotExist()

        issueBlocked("Chốt & gửi 30 hóa đơn")
        openForm()
        addAccount()
        waitFor(hasText(ADDED))
        compose.onNode(last).assertIsDisplayed()
        // Không tự chốt thay giáo viên.
        assertEquals(3, api.issueKeys.size)

        issue("Chốt & gửi 30 hóa đơn")
        waitFor(hasText("Đã chốt 30 hóa đơn"))
        assertEquals(4, api.issueKeys.toSet().size)
    }

    @Test
    fun chot_rieng_hoa_don_thay_the_bi_chan_them_tai_khoan_ve_dung_hoa_don() {
        show()
        compose.onNode(hasText("Học viên 00") and hasClickAction()).performClick()
        issueBlocked("Chốt & gửi hóa đơn này")
        openForm()
        addAccount()
        waitFor(hasText(ADDED))
        compose.onNode(hasText("Hóa đơn · Học viên 00")).assertExists()
        assertEquals(1, api.issueKeys.size)
        issue("Chốt & gửi hóa đơn này")
        waitFor(hasText("Đã gửi hóa đơn thay thế kèm VietQR"))
        assertNotEquals(api.issueKeys[0], api.issueKeys[1])
        // Lùi một lần là về T10, không còn màn thêm tài khoản và không báo lại.
        back()
        waitFor(hasText("Kỳ này"))
        compose.onNode(hasText(ADDED)).assertDoesNotExist()
    }

    @Test
    fun chot_mot_nhap_thuong_bi_chan_them_tai_khoan_ve_dung_hoa_don() {
        api.plain = true
        show()
        compose.onNode(hasText("Học viên 00") and hasClickAction()).performClick()
        issueBlocked("Chốt & gửi hóa đơn này")
        openForm()
        addAccount()
        waitFor(hasText(ADDED))
        compose.onNode(hasText("Hóa đơn · Học viên 00")).assertExists()
        issue("Chốt & gửi hóa đơn này")
        waitFor(hasText("Đã gửi hóa đơn của Học viên 00"))
        assertNotEquals(api.issueKeys[0], api.issueKeys[1])
    }

    @Test
    fun hoa_don_0_dong_bi_chan_thi_nhac_dung_nhan_nut_chot() {
        api.settled = true
        show()
        compose.onNode(hasText("Học viên 00") and hasClickAction()).performClick()
        issueBlocked("Chốt hóa đơn này", "Chốt")
        openForm()
        addAccount()
        waitFor(hasText("Đã thêm tài khoản nhận tiền. Bấm Chốt hóa đơn này để gửi hóa đơn."))
    }

    /** Server đòi tài khoản nhận tiền cả khi hóa đơn 0 đ. */
    @Test
    fun nhap_thuong_0_dong_bi_chan_them_tai_khoan_ve_dung_hoa_don_roi_chot_duoc() {
        api.plain = true
        api.settled = true
        show()
        compose.onNode(hasText("Học viên 00") and hasClickAction()).performClick()
        issueBlocked("Chốt hóa đơn này", "Chốt")
        openForm()
        addAccount()
        waitFor(hasText("Đã thêm tài khoản nhận tiền. Bấm Chốt hóa đơn này để gửi hóa đơn."))
        compose.onNode(hasText("Hóa đơn · Học viên 00")).assertExists()
        assertEquals(1, api.issueKeys.size)
        issue("Chốt hóa đơn này", "Chốt")
        waitFor(hasText("Đã chốt hóa đơn của Học viên 00. Phụ huynh không phải trả thêm."))
        assertNotEquals(api.issueKeys[0], api.issueKeys[1])
    }
}

/** Kỳ 12/2026 có 30 bản nháp, `i0` thay cho `a0` đã hủy. Chốt bị từ chối khi [hasPayout] sai, như server. */
private class ShortcutFeesApi(private val hasPayout: () -> Boolean) : FeesApi {
    private val due = LocalDate.now(ZONE).plusDays(10).toString()

    @Volatile
    private var issued = false

    /** Hóa đơn thay thế 0 đ: số dư kỳ trước trả đủ. */
    @Volatile
    var settled = false

    /** `i0` là nháp thường, không thay hóa đơn nào. */
    @Volatile
    var plain = false
    val pages = CopyOnWriteArrayList<Int>()
    val issueKeys = CopyOnWriteArrayList<String>()

    private val status get() = if (issued) "issued" else "draft"
    private val current
        get() = if (issued) BillingPeriodDto("p1", "2026-12-01", "2026-12-31", due, "closed", 0, 30, 0, 0, 30_000_000)
        else BillingPeriodDto("p1", "2026-12-01", "2026-12-31", due, "drafting", 30, 0, 0, 30_000_000, 0)

    override suspend fun periods(page: Int, pageSize: Int) = BillingPeriodPage(listOf(current), 1)

    override suspend fun periodTotals(id: String, pageSize: Int) = current

    override suspend fun period(id: String, page: Int, status: String?, pageSize: Int): BillingPeriodDetailDto {
        pages += page
        val from = (page - 1) * pageSize
        val items = (from until minOf(from + pageSize, 30)).map {
            InvoiceSummaryDto("i$it", null, this.status, "s$it", "Học viên %02d".format(it), 1_000_000)
        }
        return BillingPeriodDetailDto(InvoicePage(items, 30, page))
    }

    override suspend fun invoice(id: String): InvoiceDto {
        val lines = listOfNotNull(
            InvoiceLineDto("s", "session", "Buổi 1", 1_000_000),
            InvoiceLineDto("c", "carry_over", "Trả thừa kỳ trước", -1_000_000).takeIf { settled },
        )
        val inv = InvoiceDto(id, "2026-12-01", null, status, "Học viên 00", lines.sumOf { it.amount }, dueDate = due, periodId = "p1", lines = lines)
        return if (id == "a0") inv.copy(status = "void", replacementInvoiceId = "i0") else inv.copy(replacesInvoiceId = "a0".takeIf { !plain })
    }

    override suspend fun issue(id: String, key: String, body: IssueRequest): IssueResultDto {
        issueKeys += key
        if (!hasPayout()) throw ApiError.Http("PAYOUT_ACCOUNT_MISSING", 422)
        issued = true
        val count = body.invoiceIds?.size ?: 30
        return IssueResultDto(count, emptyList(), if (settled) 0 else count * 1_000_000L)
    }

    override suspend fun adjust(id: String, key: String, body: AdjustmentRequest): InvoiceDto = error("không dùng ở test này")

    override suspend fun voidInvoice(id: String, key: String, body: VoidRequest): VoidResultDto = error("không dùng ở test này")
}
