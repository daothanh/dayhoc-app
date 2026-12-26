package vn.dayhoc.app.teacher.fees

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.shell.TeacherInvoiceRoute
import vn.dayhoc.app.shell.teacherInvoice

private const val TIMEOUT_MS = 10_000L
private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")

/** E2E hủy kèm hóa đơn thay thế (backend#239) trên đúng đích điều hướng của AppRoot ([teacherInvoice]). Dữ liệu giả rõ ràng. */
class InvoiceReplacementFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(api: ReplacementFlowApi) {
        compose.setContent {
            TeachHubTheme {
                CompositionLocalProvider(LocalTenantZone provides ZONE) {
                    val nav = rememberNavController()
                    NavHost(nav, startDestination = "fees") {
                        composable("fees") {
                            val fees = viewModel { FeesViewModel(api) }
                            LaunchedEffect(Unit) { fees.refresh() }
                            FeesContent(fees, ZONE, remember { SnackbarHostState() }, remember { mutableIntStateOf(0) }, {}) { nav.navigate(TeacherInvoiceRoute(it)) { launchSingleTop = true } }
                        }
                        teacherInvoice(nav, api, MutableStateFlow(null)) {}
                    }
                }
            }
        }
        waitFor(hasText("Học viên Một") and hasClickAction())
        compose.onNode(hasText("Học viên Một") and hasClickAction()).performClick()
        waitFor(hasText("Hóa đơn · Học viên Một"))
    }

    private fun openVoidDialog() {
        compose.onNode(hasContentDescription("Thao tác khác")).performClick()
        waitFor(hasText("Hủy hóa đơn") and hasClickAction())
        compose.onNode(hasText("Hủy hóa đơn") and hasClickAction()).performClick()
        waitFor(hasText("Hủy hóa đơn này?"))
    }

    private fun back() = compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()

    @Test
    fun huy_va_tao_hoa_don_thay_the_so_tien_roi_chot_rieng() {
        val api = ReplacementFlowApi()
        show(api)
        openVoidDialog()

        // Thiếu lựa chọn và lý do: báo tại chỗ, không gửi.
        compose.onNode(hasText("Hủy hóa đơn") and hasClickAction()).performClick()
        waitFor(hasText("Chọn một cách hủy"))
        compose.onNode(hasText("Hủy và tạo hóa đơn thay thế") and isSelectable()).performClick()
        waitFor(hasText("Sửa điểm danh trước khi hủy"))
        compose.onNode(hasSetTextAction()).performTextInput("Sai số buổi")
        compose.onNode(hasText("Hủy và tạo") and hasClickAction()).performClick()

        // Hóa đơn thay thế thế chỗ hóa đơn cũ, không dùng lại ViewModel cũ.
        waitFor(hasText("Đã hủy hóa đơn cũ. Xem lại hóa đơn thay thế rồi gửi."))
        waitFor(hasText("SO VỚI HÓA ĐƠN ĐÃ HỦY"))
        waitFor(hasText("Còn 1 khoản chưa thêm lại"))
        compose.onNode(hasText("Thay thế")).assertExists()
        compose.onNode(hasText("Ít hơn")).assertExists()
        compose.runOnIdle { assertEquals(listOf(VoidRequest("Sai số buổi", createReplacementDraft = true)), api.voidBodies) }

        // Mở hóa đơn cũ rồi theo link quay về đúng màn hóa đơn thay thế đang có.
        compose.onNode(hasText("Hóa đơn đã hủy") and hasClickAction()).performScrollTo().performClick()
        waitFor(hasText("Tính lại cho kỳ 12/2026"))
        compose.onNode(hasText("Hóa đơn thay thế") and hasClickAction()).performClick()
        waitFor(hasText("Chốt & gửi hóa đơn này") and hasClickAction())

        compose.onNode(hasText("Chốt & gửi hóa đơn này") and hasClickAction()).assertIsEnabled().performClick()
        waitFor(hasText("Chốt & gửi hóa đơn này?"))
        compose.onNode(hasText("Hóa đơn cũ có 1 khoản giảm trừ, phụ thu chưa thêm lại.")).assertExists()
        compose.onNode(hasText("Chốt & gửi") and hasClickAction()).performClick()
        waitFor(hasText("Đã gửi hóa đơn thay thế kèm VietQR"))
        compose.onNode(hasText("Chốt & gửi hóa đơn này")).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("p1" to IssueRequest(listOf("b1"), 700_000)), api.issues) }

        // Lùi một lần là về T10.
        back()
        waitFor(hasText("Kỳ này"))
    }

    @Test
    fun bi_tu_choi_vi_co_ky_moi_thi_giu_hop_thoai_chuyen_sang_chi_huy() {
        val api = ReplacementFlowApi(refuse = "newer_period")
        show(api)
        openVoidDialog()
        compose.onNode(hasText("Hủy và tạo hóa đơn thay thế") and isSelectable()).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Sai số buổi")
        compose.onNode(hasText("Hủy và tạo") and hasClickAction()).performClick()
        waitFor(hasText("Đã có kỳ học phí mới hơn", substring = true))
        compose.onNode(hasText("Sửa điểm danh trước khi hủy")).assertDoesNotExist()
        compose.onNode(hasText("Không tạo lại được hóa đơn kỳ này.") and isSelectable()).performScrollTo().performClick()
        compose.onNode(hasText("Đã có kỳ học phí mới hơn", substring = true)).assertDoesNotExist()
        compose.onNode(hasText("Chỉ hủy") and hasClickAction() and !isSelectable()).performClick()
        waitFor(hasText("Không có hóa đơn thay thế.", substring = true))
    }

    @Test
    fun hoa_don_thay_the_0_dong_khong_co_phat_sinh_thi_khoa_nut() {
        val api = ReplacementFlowApi(replacementLines = listOf(InvoiceLineDto("s", "session", "Buổi 1", 0, charged = false)))
        api.replaceDirectly()
        show(api)
        waitFor(hasText("Các khoản của kỳ này cộng lại bằng 0 đ", substring = true))
        compose.onNode(hasText("Chốt & gửi hóa đơn này") and hasClickAction()).assertIsNotEnabled()
        compose.onNode(hasText("sửa điểm danh không được tính bù", substring = true)).assertExists()
    }

    @Test
    fun hoa_don_thay_the_0_dong_co_phat_sinh_thi_chot_khong_nhac_VietQR() {
        val api = ReplacementFlowApi(
            replacementLines = listOf(
                InvoiceLineDto("s", "session", "Buổi 1", 700_000),
                InvoiceLineDto("c", "carry_over", "Trả thừa kỳ trước", -700_000),
            ),
        )
        api.replaceDirectly()
        show(api)
        waitFor(hasText("Phải thu 700.000 đ, đã trừ hết vào tiền trả thừa kỳ trước.", substring = true))
        waitFor(hasText("Ít hơn"))
        compose.onNode(hasText("Chốt hóa đơn này") and hasClickAction()).performClick()
        waitFor(hasText("Chốt hóa đơn này?"))
        compose.onNode(hasText("Sau khi chốt không sửa, không hủy được nữa.")).assertExists()
        compose.onNode(hasText("Chốt") and hasClickAction()).performClick()
        waitFor(hasText("Đã chốt hóa đơn thay thế. Phụ huynh không phải trả thêm."))
    }

    @Test
    fun hop_chot_rieng_canh_bao_khi_han_dong_da_qua() = checkDueBanner(dueInDays = -1, shown = true)

    @Test
    fun hop_chot_rieng_khong_canh_bao_khi_han_dong_chua_qua() = checkDueBanner(dueInDays = 10, shown = false)

    private fun checkDueBanner(dueInDays: Long, shown: Boolean) {
        val api = ReplacementFlowApi(dueInDays = dueInDays)
        api.replaceDirectly()
        show(api)
        waitFor(hasText("Ít hơn"))
        compose.onNode(hasText("Chốt & gửi hóa đơn này") and hasClickAction()).performClick()
        waitFor(hasText("Chốt & gửi hóa đơn này?"))
        val banner = compose.onNode(hasText("Phụ huynh sẽ thấy hóa đơn quá hạn và không có nhắc tự động."))
        if (shown) banner.assertExists() else banner.assertDoesNotExist()
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
}

/** Kỳ 12/2026: `a1` 800.000 đ và phụ thu 30.000 đ đã gửi; hủy có cờ sinh `b1` 700.000 đ. [refuse] = lý do từ chối khi có cờ. */
private class ReplacementFlowApi(
    private val refuse: String? = null,
    private val replacementLines: List<InvoiceLineDto> = listOf(InvoiceLineDto("s", "session", "Buổi 1", 700_000)),
    dueInDays: Long = 10,
) : FeesApi {
    private val due = LocalDate.now(ZONE).plusDays(dueInDays).toString()
    private val invoices = linkedMapOf(
        "a1" to InvoiceDto(
            "a1", "2026-12-01", "TH-25K7Q9", "issued", "Học viên Một", 830_000, remainingAmount = 830_000, dueDate = due, periodId = "p1",
            lines = listOf(InvoiceLineDto("s", "session", "Buổi 1", 800_000), InvoiceLineDto("u", "surcharge", "Tài liệu", 30_000)),
        ),
    )
    val voidBodies = mutableListOf<VoidRequest>()
    val issues = mutableListOf<Pair<String, IssueRequest>>()

    private fun void(reason: String, replace: Boolean): VoidResultDto {
        val a = invoices.getValue("a1").copy(
            status = "void", remainingAmount = 0, voidedAt = "2026-12-26T09:00:00+07:00", voidReason = reason, replacementInvoiceId = if (replace) "b1" else null,
        )
        invoices["a1"] = a
        if (replace) {
            invoices["b1"] = InvoiceDto(
                "b1", "2026-12-01", null, "draft", "Học viên Một", replacementLines.sumOf { it.amount }, dueDate = due, periodId = "p1",
                replacesInvoiceId = "a1", lines = replacementLines,
            )
        }
        return VoidResultDto(a, a.replacementInvoiceId)
    }

    /** Dựng sẵn hóa đơn thay thế; danh sách chỉ còn nó để mở thẳng. */
    fun replaceDirectly() {
        void("Sai số buổi", replace = true)
    }

    override suspend fun periods(page: Int, pageSize: Int) =
        BillingPeriodPage(listOf(BillingPeriodDto("p1", "2026-12-01", "2026-12-31", due, "closed", 0, 1, 0, 0, 830_000)), 1)

    override suspend fun periodTotals(id: String, pageSize: Int) = periods(1, 1).items.first { it.id == id }

    override suspend fun period(id: String, page: Int, status: String?, pageSize: Int): BillingPeriodDetailDto {
        val items = listOf(invoices.values.last()).map { InvoiceSummaryDto(it.id, it.code, it.status, "s1", it.studentName, it.totalAmount) }
        return BillingPeriodDetailDto(InvoicePage(items, items.size, page))
    }

    override suspend fun issue(id: String, key: String, body: IssueRequest): IssueResultDto {
        issues += id to body
        val b = invoices.getValue(body.invoiceIds!!.single())
        val status = if (b.totalAmount == 0L) "paid" else "issued"
        invoices[b.id] = b.copy(status = status, code = "TH-7M2X4K", remainingAmount = b.totalAmount)
        return IssueResultDto(1, emptyList(), b.totalAmount)
    }

    override suspend fun invoice(id: String): InvoiceDto = invoices.getValue(id)

    override suspend fun adjust(id: String, key: String, body: AdjustmentRequest): InvoiceDto = error("không dùng ở test này")

    override suspend fun voidInvoice(id: String, key: String, body: VoidRequest): VoidResultDto {
        voidBodies += body
        if (body.createReplacementDraft && refuse != null) {
            throw ApiError.Http("CONFLICT_STALE", 409, details = JsonObject(mapOf("reason" to JsonPrimitive(refuse))))
        }
        return void(body.reason, body.createReplacementDraft)
    }
}
