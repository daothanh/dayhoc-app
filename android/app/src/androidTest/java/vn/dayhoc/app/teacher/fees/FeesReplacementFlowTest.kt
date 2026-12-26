package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.shell.TeacherInvoiceRoute
import vn.dayhoc.app.shell.teacherInvoice

private const val TIMEOUT_MS = 10_000L
private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")

/** E2E hóa đơn thay thế trên T10 (backend#239, P5–P7), nối T10 và T10a như TeacherSpace. Dữ liệu giả rõ ràng. */
class FeesReplacementFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(api: ListFlowApi) {
        compose.setContent {
            TeachHubTheme {
                CompositionLocalProvider(LocalTenantZone provides ZONE) {
                    val nav = rememberNavController()
                    val changes = remember { MutableStateFlow<List<InvoiceDto>>(emptyList()) }
                    NavHost(nav, startDestination = "fees") {
                        composable("fees") {
                            val fees = viewModel { FeesViewModel(api) }
                            LaunchedEffect(Unit) { fees.refresh() }
                            val changed by changes.collectAsStateWithLifecycle()
                            LaunchedEffect(changed) { changes.getAndUpdate { emptyList() }.takeIf { it.isNotEmpty() }?.let(fees::markChanged) }
                            val snackbar = remember { SnackbarHostState() }
                            // Scaffold như RoleSpaceScaffold của app: nền theo theme, snackbar nằm trên Bottom Nav.
                            Scaffold(snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = DhBottomNavHeight)) }) { padding ->
                                Box(Modifier.padding(padding)) {
                                    FeesContent(fees, ZONE, snackbar, remember { mutableIntStateOf(0) }, {}) { nav.navigate(TeacherInvoiceRoute(it)) { launchSingleTop = true } }
                                }
                            }
                        }
                        teacherInvoice(nav, api, MutableStateFlow(null)) { inv -> changes.update { it + inv } }
                    }
                }
            }
        }
    }

    @Test
    fun ky_cu_con_hoa_don_thay_the_thi_mo_tu_banner_chot_xong_banner_het() {
        val api = ListFlowApi(newestStatus = "drafting", replacementPeriod = "p0")
        show(api)
        waitFor(hasText("Còn 1 hóa đơn thay thế chưa chốt"))
        waitFor(hasText("Kỳ 11/2026 · Học viên Chi. Mở để xem lại và chốt."))
        openFromBannerAndIssue("Mở hóa đơn thay thế của Học viên Chi, kỳ 11/2026")
        compose.runOnIdle { assertEquals(listOf("p0" to IssueRequest(listOf("b1"), 50_000)), api.issues) }
    }

    @Test
    fun ky_moi_nhat_da_chot_thi_co_banner_nhan_thay_the_va_nut_chot_tat_ca_tat() {
        val api = ListFlowApi(newestStatus = "closed", replacementPeriod = "p1")
        show(api)
        waitFor(hasText("Kỳ 12/2026 · Học viên Chi. Mở để xem lại và chốt."))
        scrollTo(hasText("Đã chốt"))
        scrollTo(hasText("Thay thế · Bản nháp"))
        compose.onNode(hasText("Chốt & gửi hóa đơn") and hasClickAction()).assertIsNotEnabled()
        openFromBannerAndIssue("Mở hóa đơn thay thế của Học viên Chi, kỳ 12/2026")
    }

    @Test
    fun tai_ky_cu_loi_thi_banner_bo_ten_T10_van_hien() {
        val api = ListFlowApi(newestStatus = "drafting", replacementPeriod = "p0", failDrafts = true)
        show(api)
        waitFor(hasText("Kỳ 11/2026. Mở để xem lại và chốt."))
        scrollTo(hasText("Học viên Một"))
        val open = hasContentDescription("Mở hóa đơn thay thế, kỳ 11/2026") and hasClickAction()
        scrollTo(open)
        compose.onNode(open).performClick()
        waitFor(hasText("Chưa mở được hóa đơn thay thế. Thử lại sau."))
    }

    @Test
    fun chot_tat_ca_bao_so_hoa_don_thay_the_va_canh_bao_han_da_qua() = checkIssueAll(dueInDays = -1, warned = true)

    @Test
    fun chot_tat_ca_khong_canh_bao_khi_han_chua_qua() = checkIssueAll(dueInDays = 10, warned = false)

    private fun checkIssueAll(dueInDays: Long, warned: Boolean) {
        val api = ListFlowApi(newestStatus = "drafting", replacementPeriod = "p1", dueInDays = dueInDays)
        show(api)
        waitFor(hasText("Kỳ tháng 12/2026"))
        compose.onNode(hasText("Còn 1 hóa đơn thay thế chưa chốt")).assertDoesNotExist()
        scrollTo(hasText("Thay thế · Bản nháp"))
        compose.onNode(hasText("Chốt & gửi 2 hóa đơn") and hasClickAction()).performClick()
        waitFor(hasText("Chốt & gửi 2 hóa đơn?"))
        compose.onNode(hasText("Gồm 1 hóa đơn thay thế.")).assertExists()
        // Số tính lại của GET /billing-periods/{id}; danh sách kỳ còn ghi 9.000.000 đ.
        compose.onNode(hasText("Tổng 1.050.000 đ.", substring = true)).assertExists()
        val banner = compose.onNode(hasText("Hóa đơn còn phải trả sẽ hiện quá hạn với phụ huynh và không có nhắc tự động."))
        if (warned) banner.assertExists() else banner.assertDoesNotExist()
        compose.onNode(hasText("Chốt & gửi") and hasClickAction()).performClick()
        waitFor(hasText("Đã chốt 2 hóa đơn"))
    }

    private fun openFromBannerAndIssue(action: String) {
        scrollTo(hasContentDescription(action) and hasClickAction())
        compose.onNode(hasContentDescription(action) and hasClickAction()).performClick()
        waitFor(hasText("Hóa đơn · Học viên Chi"))
        waitFor(hasText("SO VỚI HÓA ĐƠN ĐÃ HỦY"))
        compose.onNode(hasText("Chốt & gửi hóa đơn này") and hasClickAction()).performClick()
        waitFor(hasText("Chốt & gửi hóa đơn này?"))
        compose.onNode(hasText("Chốt & gửi") and hasClickAction()).performClick()
        waitFor(hasText("Đã gửi hóa đơn thay thế kèm VietQR"))
        compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()
        waitFor(hasText("Kỳ tháng 12/2026"))
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText("Còn 1 hóa đơn thay thế chưa chốt")).fetchSemanticsNodes().isEmpty() }
    }

    /** Danh sách T10 là LazyColumn: màn nhỏ chưa dựng dòng ở dưới. Không thấy thì test đỏ. */
    private fun scrollTo(matcher: SemanticsMatcher) {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
}

/** Kỳ 12/2026 (`p1`, có `i1` 1.000.000 đ) và 11/2026 (`p0`); hóa đơn thay thế `b1` 50.000 đ của Chi ở [replacementPeriod], thay `a1`. */
private class ListFlowApi(
    private var newestStatus: String,
    private val replacementPeriod: String,
    private val failDrafts: Boolean = false,
    dueInDays: Long = 10,
) : FeesApi {
    private val due = LocalDate.now(ZONE).plusDays(dueInDays).toString()
    private val months = linkedMapOf("p1" to "2026-12-01", "p0" to "2026-11-01")
    private val invoices = listOf(
        inv("i1", "p1", if (newestStatus == "drafting") "draft" else "issued", "Học viên Một", 1_000_000),
        inv("a1", replacementPeriod, "void", "Học viên Chi", 100_000).copy(replacementInvoiceId = "b1"),
        inv("b1", replacementPeriod, "draft", "Học viên Chi", 50_000).copy(replacesInvoiceId = "a1"),
    ).associateBy { it.id }.toMutableMap()
    val issues = mutableListOf<Pair<String, IssueRequest>>()

    private fun inv(id: String, period: String, status: String, name: String, total: Long) = InvoiceDto(
        id, months.getValue(period), null, status, name, total, dueDate = due, periodId = period, lines = listOf(InvoiceLineDto("s", "session", "Buổi 1", total)),
    )

    override suspend fun periodTotals(id: String, pageSize: Int): BillingPeriodDto {
        val (drafts, rest) = invoices.values.filter { it.periodId == id }.partition { it.status == "draft" }
        val issued = rest.filter { it.status != "void" }
        return BillingPeriodDto(
            id, months.getValue(id), "2026-12-31", due, if (id == "p1") newestStatus else "closed", drafts.size, issued.size, 0,
            drafts.sumOf { it.totalAmount }, issued.sumOf { it.totalAmount }, drafts.count { it.replacesInvoiceId != null },
        )
    }

    override suspend fun periods(page: Int, pageSize: Int) =
        BillingPeriodPage(months.keys.map { periodTotals(it, 1).copy(draftTotalAmount = 9_000_000) }.take(pageSize), months.size)

    override suspend fun period(id: String, page: Int, status: String?, pageSize: Int): BillingPeriodDetailDto {
        if (failDrafts && id == replacementPeriod) throw ApiError.Network
        val items = invoices.values.filter { it.periodId == id && (status == null || it.status == status) }
            .map { InvoiceSummaryDto(it.id, it.code, it.status, "s-${it.id}", it.studentName, it.totalAmount, replacesInvoiceId = it.replacesInvoiceId) }
        return BillingPeriodDetailDto(InvoicePage(items, items.size, page))
    }

    override suspend fun issue(id: String, key: String, body: IssueRequest): IssueResultDto {
        issues += id to body
        val done = invoices.values.filter { it.periodId == id && it.status == "draft" && (body.invoiceIds == null || it.id in body.invoiceIds!!) }
        done.forEach { invoices[it.id] = it.copy(status = "issued", code = "TH-25K7Q9", remainingAmount = it.totalAmount) }
        if (id == "p1") newestStatus = "closed"
        return IssueResultDto(done.size, emptyList(), done.sumOf { it.totalAmount })
    }

    override suspend fun invoice(id: String): InvoiceDto = invoices.getValue(id)

    override suspend fun adjust(id: String, key: String, body: AdjustmentRequest): InvoiceDto = error("không dùng ở test này")

    override suspend fun voidInvoice(id: String, key: String, body: VoidRequest): VoidResultDto = error("không dùng ở test này")
}
