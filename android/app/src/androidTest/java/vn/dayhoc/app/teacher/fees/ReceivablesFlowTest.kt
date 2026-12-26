package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.shell.StudentDebtRoute
import vn.dayhoc.app.shell.TeacherInvoiceRoute
import vn.dayhoc.app.shell.studentDebt
import vn.dayhoc.app.shell.teacherInvoice
import vn.dayhoc.app.teacher.classes.ReceivableEnrollmentDto
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.ReceivableReminderDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

private const val TIMEOUT_MS = 10_000L
private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")

/** E2E Công nợ chỉ xem: T11 → T11d → T10a và quay về, nối như AppRoot với API giả. Dữ liệu giả rõ ràng. */
class ReceivablesFlowTest {
    @get:Rule
    val compose = createComposeRule()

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
                                        ReceivablesContent(debts, ZONE, snackbar) { id, name -> nav.navigate(StudentDebtRoute(id, name)) }
                                    }) { nav.navigate(TeacherInvoiceRoute(it)) }
                                }
                            }
                        }
                        teacherInvoice(nav, api) {}
                        studentDebt(nav, api)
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

    private fun click(text: String) {
        val node = hasText(text) and hasClickAction()
        waitFor(node)
        val target = compose.onNode(node)
        // Nút ngoài vùng cuộn (tab, menu) không có gì để cuộn tới.
        runCatching { target.performScrollTo() }
        target.performClick()
    }

    private fun back() = compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()

    private fun scrollTo(matcher: SemanticsMatcher) {
        compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).performScrollToNode(matcher)
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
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
        val payment = ReceivablePaymentDto("p1", "i1", 200_000, "cash", paidOn = "2026-12-01", recordedAt = "2026-12-01T09:00:00+07:00", invoiceCode = "TH-i1")
        return StudentReceivableHistoryDto(
            studentId, "Học viên Một", 800_000, 800_000, 0, due, 2, tenantDunningEnabled = true, dunningEnabled = true,
            enrollments = listOf(ReceivableEnrollmentDto("e1", "c1", "Toán 9A")),
            invoices = listOf(ReceivableInvoiceDto("i1", "TH-i1", "2026-11-01", "partially_paid", 1_000_000, 200_000, 800_000, due)),
            payments = listOf(payment, payment.copy(id = "p2", amount = 50_000, method = "bank_transfer", voidedAt = "2026-12-02T09:00:00+07:00", voidReason = "Ghi nhầm")),
            reminders = listOf(ReceivableReminderDto("i1", "TH-i1", 1, "2026-12-02T09:00:00+07:00", "sent")),
        )
    }

    override suspend fun invoice(id: String) = InvoiceDto(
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
