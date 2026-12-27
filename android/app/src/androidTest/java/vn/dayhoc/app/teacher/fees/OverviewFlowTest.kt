package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.espresso.Espresso
import java.lang.reflect.Proxy
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.shell.PaymentsRoute
import vn.dayhoc.app.shell.TeacherInvoiceRoute
import vn.dayhoc.app.shell.payments

private const val TIMEOUT_MS = 10_000L

/** E2E Tổng quan (T12) và khoản thu của tháng (T12b), nối như AppRoot với API giả. Dữ liệu giả rõ ràng. */
class OverviewFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = OverviewFlowApi()

    private fun show() {
        compose.setContent { TeachHubTheme { OverviewHost(api) } }
        press(hasText("Tổng quan"))
    }

    @Test
    fun xem_so_doi_thang_roi_mo_khoan_thu_va_hoa_don() {
        show()
        waitFor(hasText("Tháng 11/2026"))
        waitFor(hasContentDescription("72.400.000 đồng", substring = true))
        compose.onNode(hasContentDescription("Tháng sau")).assertIsNotEnabled()
        waitFor(hasContentDescription("Phải thu tháng 11 năm 2026, 72.400.000 đồng, còn bản nháp"))
        compose.onNode(hasContentDescription("Học sinh đang học, 46, hiện tại")).assertExists()
        press(hasContentDescription("Tháng trước"))
        waitFor(hasText("Tháng 10/2026"))
        waitFor(hasContentDescription("Đã thu tháng 10 năm 2026, 61.000.000 đồng"))
        compose.onNode(hasContentDescription("Tháng sau")).assertIsEnabled()

        press(hasContentDescription("Đã thu tháng 10 năm 2026, 61.000.000 đồng"))
        waitFor(hasText("Khoản thu 10/2026"))
        waitFor(hasText("23 dòng, mới nhất trước"))
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Khoản thu tháng 10/2026")).assertExists()
        val reversal = hasContentDescription("Hủy khoản thu, Học viên 2, trừ 600.000 đồng, 28/11 · Chuyển khoản · TH-MAU002")
        compose.onNode(reversal).assertExists()
        compose.onNode(hasText("− 600.000 đ")).assertExists()
        // Không có mã thì không thừa dấu chấm; hình thức lạ vẫn có chữ.
        compose.onNode(hasText("28/11 · Hình thức khác")).assertExists()
        scrollTo(hasText("Xem thêm"))
        press(hasText("Xem thêm"))
        waitFor(hasText("Học viên 23"))
        compose.onNode(hasText("Xem thêm")).assertDoesNotExist()
        press(hasText("Học viên 23"))
        waitFor(hasText("Hóa đơn i23"))
        Espresso.pressBack()
        waitFor(hasText("Học viên 23"))
        press(hasContentDescription("Quay lại"))
        waitFor(hasText("Tháng 10/2026"))
    }

    @Test
    fun cham_cot_xem_so_khong_doi_thang() {
        show()
        val bar = hasContentDescription("Tháng 9 năm 2026", substring = true)
        waitFor(hasText("Tháng 11/2026"))
        waitFor(hasText("Lớp Mẫu 1"))
        scrollTo(bar)
        compose.onNode(hasContentDescription("Tháng 11 năm 2026, 65.600.000 đồng, đang xem")).assertExists()
        press(bar)
        waitFor(hasText("Tháng 9/2026: 59.000.000 đ"))
        compose.onNode(bar).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        compose.runOnIdle { assertEquals(emptyList<String>(), api.months.filter { it != "2026-11" }) }
    }

    @Test
    fun lop_chua_co_tien_van_hien_voi_0_dong_va_chuyen_can() {
        api.classes = listOf(ClassRevenueDto("c1", "Lớp Mẫu 1", collectedAmount = 0, attendancePercent = 90.5))
        show()
        waitFor(hasText("Lớp Mẫu 1") and hasText("0 đ") and hasText("Chuyên cần 90,5%"))
    }

    @Test
    fun cham_lop_mo_lop_dong_khac_khong_cham_duoc() {
        show()
        waitFor(hasText("Lớp Mẫu 2"))
        scrollTo(hasText("Khác"))
        compose.onNode(hasText("Đã lưu trữ · Chưa có buổi")).assertExists()
        compose.onNode(hasText("Khác") and hasClickAction()).assertDoesNotExist()
        press(hasText("Lớp Mẫu 2"))
        waitFor(hasText("Màn lớp c2"))
    }

    @Test
    fun phai_thu_thang_cu_mo_dung_ky_co_duong_ve_ky_moi_nhat() {
        show()
        waitFor(hasText("Tháng 11/2026"))
        repeat(13) { press(hasContentDescription("Tháng trước")) }
        waitFor(hasContentDescription("Phải thu tháng 10 năm 2025", substring = true) and hasClickAction())
        press(hasContentDescription("Phải thu tháng 10 năm 2025", substring = true))
        waitFor(hasText("Về kỳ mới nhất"))
        waitFor(hasText("Kỳ tháng 10/2025"))
        Espresso.pressBack()
        waitFor(hasText("Tháng 10/2025"))
        press(hasContentDescription("Phải thu tháng 10 năm 2025", substring = true))
        press(hasText("Về kỳ mới nhất"))
        waitFor(hasText("Kỳ tháng 11/2026"))
        compose.onNode(hasText("Về kỳ mới nhất")).assertDoesNotExist()
        Espresso.pressBack()
        press(hasContentDescription("Công nợ, 9.150.000 đồng, hiện tại"))
        waitFor(hasText("Mục Công nợ"))
        Espresso.pressBack()
        waitFor(hasText("Tháng 10/2025"))
    }

    @Test
    fun loi_tung_khoi_va_mat_mang() {
        api.fail = ApiError.Network
        show()
        waitFor(hasText("Không có mạng"))
        api.fail = null
        press(hasText("Thử lại"))
        waitFor(hasContentDescription("72.400.000 đồng", substring = true))
        api.fail = ApiError.Http("X", 500)
        press(hasContentDescription("Tháng trước"))
        waitFor(hasText("Chưa tải được số của tháng này."))
        waitFor(hasText("Chưa tải được doanh thu theo lớp."))
        compose.onNode(hasContentDescription("Công nợ, 9.150.000 đồng, hiện tại")).assertExists()
    }

    private val list = hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    private fun scrollTo(m: SemanticsMatcher) {
        compose.onNode(list).performScrollToNode(m)
    }

    private fun press(m: SemanticsMatcher) {
        waitFor(m and hasClickAction())
        compose.onNode(m and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun waitFor(m: SemanticsMatcher) = compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
}

@Composable
internal fun OverviewHost(api: OverviewFlowApi) {
    val nav = rememberNavController()
    NavHost(nav, startDestination = "fees") {
        composable("fees") {
            val fees = viewModel { FeesViewModel(api) }
            val overview = viewModel { OverviewViewModel(api) }
            val snackbar = remember { SnackbarHostState() }
            val section = rememberSaveable { mutableIntStateOf(0) }
            Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                Box(Modifier.padding(padding)) {
                    FeesContent(
                        fees, ZoneId.of("Asia/Ho_Chi_Minh"), snackbar, section, { Text("Mục Công nợ") },
                        overview = { list, onOpenPeriod, onOpenDebts ->
                            OverviewContent(overview, list, snackbar, onOpenPeriod, { nav.navigate(PaymentsRoute(it)) }, onOpenDebts) { nav.navigate("class/$it") }
                        },
                    )
                }
            }
        }
        payments(nav, api)
        composable<TeacherInvoiceRoute> { Text("Hóa đơn ${it.toRoute<TeacherInvoiceRoute>().invoiceId}") }
        composable("class/{id}") { Text("Màn lớp ${it.arguments?.getString("id")}") }
    }
}

private inline fun <reified T> unusedApi(): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> error("không dùng: ${m.name}") } as T

/** "Bây giờ" ở server là 11/2026; kỳ mới nhất 11/2026, kỳ 10/2025 nằm ngoài 12 kỳ gần nhất. */
internal class OverviewFlowApi : FeesApi by unusedApi(), ReportsApi {
    var fail: ApiError? = null
    val months = mutableListOf<String>()
    var classes = listOf(
        ClassRevenueDto("c1", "Lớp Mẫu 1", collectedAmount = 28_800_000, attendancePercent = 90.5),
        ClassRevenueDto("c2", "Lớp Mẫu 2", archived = true, collectedAmount = 36_000_000),
        ClassRevenueDto(collectedAmount = 800_000),
    )
    var billed = 72_400_000L
    var debt = 9_150_000L

    private fun period(month: String) = BillingPeriodDto("p-$month", "$month-01", "$month-25", "$month-28", "drafting", 2, 3, 0, 1_000_000, billed)
    private fun collected(month: String) = when (month) {
        "2026-11" -> 65_600_000L
        "2026-10" -> 61_000_000L
        else -> 50_000_000L + YearMonth.parse(month).monthValue * 1_000_000L
    }

    private fun answer(month: String?): String {
        fail?.let { throw it }
        return (month ?: "2026-11").also { months += it }
    }

    override suspend fun monthOverview(month: String?) = answer(month).let { MonthOverviewDto(it, billed, collected(it), debt, 46) }
    override suspend fun revenueByClass(month: String?) = RevenueByClassDto(answer(month), classes)
    override suspend fun revenue12m(): Revenue12mDto {
        fail?.let { throw it }
        return Revenue12mDto((11L downTo 0).map { shiftMonth("2026-11", -it) }.map { MonthRevenueDto(it, collected(it)) })
    }

    override suspend fun periodsOf(month: String) = BillingPeriodPage(listOf(period(month)), 1)

    override suspend fun payments(month: String, page: Int, pageSize: Int): RevenueEntryPage {
        fail?.let { throw it }
        val all = (1..23).map {
            RevenueEntryDto(
                "e$it", if (it == 2) "reversal" else "payment", "i$it", if (it == 3) null else "TH-MAU%03d".format(it), "Học viên $it",
                if (it == 3) "momo" else if (it % 2 == 0) "bank_transfer" else "cash", "2026-11-28", if (it == 2) -600_000 else 1_200_000,
            )
        }
        return RevenueEntryPage(all.drop((page - 1) * pageSize).take(pageSize), all.size, page, collected(month))
    }

    override suspend fun periods(page: Int, pageSize: Int) = BillingPeriodPage(listOf(period("2026-11")), 1)
    override suspend fun periodTotals(id: String, pageSize: Int) = period(id.removePrefix("p-"))
    override suspend fun period(id: String, page: Int, status: String?, pageSize: Int) =
        BillingPeriodDetailDto(InvoicePage(listOf(InvoiceSummaryDto("i1", null, "draft", "s1", "Học viên 1", 1_000_000)), 1, 1))
}
