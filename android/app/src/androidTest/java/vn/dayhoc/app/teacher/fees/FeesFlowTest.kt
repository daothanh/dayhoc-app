package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhBottomNav
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhNavItem
import vn.dayhoc.app.core.designsystem.TeachHubTheme

private const val TIMEOUT_MS = 10_000L
private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")

/**
 * E2E tab Học phí (T10, T10b). TeacherSpace cần AppContainer thật (push, outbox), nên test dựng thanh 5 tab
 * y như TeacherSpace: mở tab Học phí thì `refresh()`, snackbar nằm trên Bottom Nav. Dữ liệu giả rõ ràng.
 */
class FeesFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(api: FlowFeesApi) {
        compose.setContent {
            TeachHubTheme {
                var tab by remember { mutableIntStateOf(0) }
                val snackbar = remember { SnackbarHostState() }
                val vm = viewModel { FeesViewModel(api) }
                LaunchedEffect(tab) { if (tab == 3) vm.refresh() }
                val items = listOf(
                    DhNavItem("Hôm nay", R.drawable.ic_nav_home_2, R.drawable.ic_nav_home_2_bold),
                    DhNavItem("Lịch", R.drawable.ic_nav_calendar, R.drawable.ic_nav_calendar_bold),
                    DhNavItem("Lớp", R.drawable.ic_nav_users_group_rounded, R.drawable.ic_nav_users_group_rounded_bold),
                    DhNavItem("Học phí", R.drawable.ic_nav_wallet, R.drawable.ic_nav_wallet_bold),
                    DhNavItem("Thêm", R.drawable.ic_nav_widget, R.drawable.ic_nav_widget_bold),
                )
                Box(Modifier.fillMaxSize()) {
                    if (tab == 3) FeesContent(vm, ZONE, snackbar, remember { mutableIntStateOf(0) }, {}) else Text("Trang khác")
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = DhBottomNavHeight))
                    DhBottomNav(items, tab, { tab = it }, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
        compose.onNode(hasText("Học phí") and hasClickAction()).performClick()
    }

    @Test
    fun mo_tab_hoc_phi_roi_chot_va_gui() {
        val api = FlowFeesApi()
        show(api)

        compose.waitForText("Kỳ tháng 11/2026")
        compose.waitForText("Học viên Một")
        compose.onNode(hasText("Học viên Hai")).assertExists()
        compose.onNode(hasText("Chốt 30/11 · Hạn thanh toán 05/12")).assertExists()
        compose.onNode(hasText("3.000.000 đ")).assertExists()

        compose.onNode(hasText("Chốt & gửi 3 hóa đơn") and hasClickAction()).assertIsEnabled().performClick()
        compose.waitForText("Chốt & gửi 3 hóa đơn?")
        compose.onNode(hasText("Kỳ tháng 11/2026") and hasAnyAncestor(isDialog())).assertExists()
        compose.onNode(hasText("Tổng 3.000.000 đ", substring = true)).assertExists()
        compose.onNode(hasText("Chốt & gửi") and hasClickAction()).performClick()

        compose.waitForText("Đã chốt 3 hóa đơn")
        compose.waitForText("Đã chốt")
        compose.waitFor(hasText("Chưa trả") and !hasClickAction())
        compose.runOnIdle {
            assertEquals(listOf(IssueRequest(null)), api.issueBodies)
            assertTrue(api.issueKeys.single().isNotBlank())
        }
    }

    @Test
    fun chua_co_ky_thi_trong_va_nut_tat() {
        show(FlowFeesApi(periods = emptyList()))
        compose.waitForText("Chưa có hóa đơn kỳ tháng ${LocalDate.now(ZONE).monthValue}")
        compose.onNode(hasText("Chốt & gửi hóa đơn") and hasClickAction()).assertIsNotEnabled()
    }
}

private fun ComposeContentTestRule.waitForText(text: String) = waitFor(hasText(text))

private fun ComposeContentTestRule.waitFor(matcher: SemanticsMatcher) =
    waitUntil(TIMEOUT_MS) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

/** API giả: kỳ 11/2026 đang soạn 3 bản nháp; chốt xong kỳ thành `closed`, hóa đơn thành `issued`. */
private class FlowFeesApi(var periods: List<BillingPeriodDto> = listOf(draftPeriod())) : FeesApi {
    private val names = listOf("Học viên Một", "Học viên Hai", "Học viên Ba")
    private var issued = false
    val issueKeys = mutableListOf<String>()
    val issueBodies = mutableListOf<IssueRequest>()

    override suspend fun periods(page: Int, pageSize: Int) = BillingPeriodPage(periods, periods.size)

    override suspend fun periodTotals(id: String, pageSize: Int) = periods.first { it.id == id }

    override suspend fun period(id: String, page: Int, status: String?, pageSize: Int): BillingPeriodDetailDto {
        val st = if (issued) "issued" else "draft"
        val items = names.mapIndexed { i, n -> InvoiceSummaryDto("i$i", null, st, "s$i", n, 1_000_000) }.filter { status == null || it.status == status }
        return BillingPeriodDetailDto(InvoicePage(items, items.size, page))
    }

    override suspend fun invoice(id: String): InvoiceDto = error("không dùng ở test này")

    override suspend fun adjust(id: String, key: String, body: AdjustmentRequest): InvoiceDto = error("không dùng ở test này")

    override suspend fun voidInvoice(id: String, key: String, body: VoidRequest): VoidResultDto = error("không dùng ở test này")

    override suspend fun issue(id: String, key: String, body: IssueRequest): IssueResultDto {
        issueKeys += key
        issueBodies += body
        issued = true
        periods = periods.map { it.copy(status = "closed", draftCount = 0, issuedCount = 3, draftTotalAmount = 0, issuedTotalAmount = 3_000_000) }
        return IssueResultDto(3, emptyList(), 3_000_000)
    }
}

private fun draftPeriod() = BillingPeriodDto("p1", "2026-11-01", "2026-11-30", "2026-12-05", "drafting", 3, 0, 0, 3_000_000, 0)
