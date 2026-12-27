package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.scrollAndClick

private const val TIMEOUT_MS = 10_000L
private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")

/**
 * E2E Chi tiết hóa đơn (T10a) từ tab Học phí: giảm trừ bản nháp rồi quay lại thấy dòng tô nổi, hủy hóa đơn đã gửi.
 * Dựng như AppRoot: T10 mở T10a, T10a lưu xong báo T10 `markChanged`. Dữ liệu giả rõ ràng.
 */
class InvoiceDetailFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(api: DetailFlowApi) {
        compose.setContent {
            TeachHubTheme {
                val snackbar = remember { SnackbarHostState() }
                val fees = viewModel { FeesViewModel(api) }
                var open by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(Unit) { fees.refresh() }
                Box(Modifier.fillMaxSize()) {
                    val id = open
                    if (id == null) {
                        FeesContent(fees, ZONE, snackbar, remember { mutableIntStateOf(0) }, {}) { open = it }
                        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding())
                    } else {
                        val vm = viewModel(key = id) { InvoiceDetailViewModel(api, id, onChanged = { fees.markChanged(listOf(it)) }) }
                        InvoiceDetailScreen(vm, ZONE, onBack = { open = null }, onReplaced = { open = it }, onOpenInvoice = { open = it }, onOpenDebt = { _, _ -> }, onAddPayout = {}, payoutAdded = MutableStateFlow(false), onOpenClaim = {}, claimDone = MutableStateFlow(null))
                    }
                }
            }
        }
    }

    @Test
    fun mo_hoa_don_nhap_them_giam_tru_roi_quay_lai_thay_dong_to_noi() {
        val api = DetailFlowApi()
        show(api)

        compose.waitFor(hasText("Học viên Một") and hasClickAction())
        compose.onNode(hasText("Học viên Một") and hasClickAction()).performClick()

        compose.waitForText("Hóa đơn · Học viên Một")
        compose.onNode(hasText("T11/2026 · Toán 9A")).assertExists()
        compose.onNode(hasText("TỪNG BUỔI")).assertExists()
        compose.onNode(hasText("Vắng có phép · Không tính")).assertExists()
        compose.onNode(hasText("Xem 2 buổi khác") and hasClickAction()).performScrollTo().performClick()
        compose.waitForText("07/11 · Toán 9A")

        compose.onNode(hasText("Giảm trừ") and hasClickAction()).performScrollTo().performClick()
        compose.waitForText("Thêm giảm trừ")
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("100000")
        compose.onNode(hasText("Giảm trừ anh chị em") and hasClickAction()).scrollAndClick()
        compose.onNode(hasText("Lưu điều chỉnh") and hasClickAction()).scrollAndClick()

        compose.waitForText("Đã lưu điều chỉnh")
        compose.waitForText("1.100.000 đ")
        compose.onNode(hasText("− 100.000 đ")).assertExists()
        compose.runOnIdle {
            assertEquals(listOf(AdjustmentRequest(-100_000, "Giảm trừ anh chị em", "Giảm trừ anh chị em", "manual_adjustment")), api.adjustBodies)
        }

        compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()
        compose.waitFor(hasText("Học viên Một") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Vừa cập nhật"))
        compose.waitForText("1.100.000 đ")
    }

    /** D2-46: server không tính được chênh lệch của tháng trước thì nêu lớp và buổi để giáo viên tự thêm. */
    @Test
    fun D2_46_ban_nhap_co_chenh_lech_chua_tinh_duoc() {
        val api = DetailFlowApi()
        api.invoices["i0"] = api.invoices.getValue("i0").copy(unresolvedAdjustments = listOf(UnresolvedAdjustmentDto("2026-10", "Toán 9A", listOf("2026-10-05", "2026-10-07"))))
        show(api)
        compose.waitFor(hasText("Học viên Một") and hasClickAction())
        compose.onNode(hasText("Học viên Một") and hasClickAction()).performClick()
        compose.waitFor(hasText("Hệ thống chưa tự tính được chênh lệch tháng 10", substring = true))
        compose.onNode(hasText("Toán 9A, buổi 05/10, 07/10. Hãy tự thêm giảm trừ hoặc phụ thu.", substring = true)).assertExists()
    }

    @Test
    fun luu_giam_tru_loi_mang_thi_bao_trong_sheet_luu_lai_cung_khoa() {
        val api = DetailFlowApi().apply { failNextAdjust = true }
        show(api)

        compose.waitFor(hasText("Học viên Một") and hasClickAction())
        compose.onNode(hasText("Học viên Một") and hasClickAction()).performClick()
        compose.waitForText("Hóa đơn · Học viên Một")
        compose.onNode(hasText("Giảm trừ") and hasClickAction()).performScrollTo().performClick()
        compose.waitForText("Thêm giảm trừ")
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("100000")
        compose.onNode(hasText("Giảm trừ anh chị em") and hasClickAction()).scrollAndClick()
        compose.onNode(hasText("Lưu điều chỉnh") and hasClickAction()).scrollAndClick()

        compose.waitForText("Chưa rõ đã lưu chưa do lỗi kết nối. Giữ nguyên nội dung rồi lưu lại thì không bị ghi hai lần.")
        compose.onNode(hasText("Chưa rõ đã lưu chưa", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("Thêm giảm trừ")).assertExists()

        compose.onNode(hasText("Lưu điều chỉnh") and hasClickAction()).scrollAndClick()
        compose.waitForText("Đã lưu điều chỉnh")
        compose.runOnIdle {
            assertEquals(2, api.adjustKeys.size)
            assertEquals(1, api.adjustKeys.toSet().size)
        }
    }

    @Test
    fun huy_hoa_don_da_gui_kem_ly_do() {
        val api = DetailFlowApi()
        show(api)

        compose.waitFor(hasText("Học viên Hai") and hasClickAction())
        compose.onNode(hasText("Học viên Hai") and hasClickAction()).performClick()
        compose.waitForText("Hóa đơn · Học viên Hai")
        compose.onNode(hasText("Mã TH-25K7Q9", substring = true)).assertExists()

        compose.onNode(hasContentDescription("Thao tác khác")).performClick()
        compose.waitFor(hasText("Hủy hóa đơn") and hasClickAction())
        compose.onNode(hasText("Hủy hóa đơn") and hasClickAction()).performClick()
        compose.waitForText("Hủy hóa đơn này?")
        compose.onNode(hasText("Học viên Hai · 800.000 đ.", substring = true)).assertExists()
        compose.onNode(hasText("Không tạo lại được hóa đơn kỳ này.") and isSelectable()).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Sai số buổi học")
        compose.onNode(hasText("Chỉ hủy") and hasClickAction() and !isSelectable()).performClick()

        compose.waitForText("Đã hủy hóa đơn")
        compose.waitForText("Hóa đơn đã hủy")
        compose.onNode(hasText("Lý do: Sai số buổi học", substring = true)).assertExists()
        compose.onNode(hasText("Không có hóa đơn thay thế.", substring = true)).assertExists()
        compose.onNode(hasContentDescription("Thao tác khác")).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(VoidRequest("Sai số buổi học")), api.voidBodies) }

        compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()
        compose.waitFor(hasText("Học viên Hai") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Vừa cập nhật"))
        compose.onNode(hasText("Đã hủy")).assertExists()
    }
}

private fun ComposeContentTestRule.waitForText(text: String) = waitFor(hasText(text))

private fun ComposeContentTestRule.waitFor(matcher: SemanticsMatcher) =
    waitUntil(TIMEOUT_MS) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

/** Kỳ 11/2026 đang soạn: "Học viên Một" bản nháp 7 buổi, "Học viên Hai" đã gửi chưa thu. Điều chỉnh / hủy đổi luôn danh sách. */
private class DetailFlowApi : FeesApi {
    private val sessions = (1..7).map { i ->
        if (i == 2) {
            InvoiceLineDto("s$i", "session", "Buổi $i", 0, charged = false, notChargedReason = "excused_not_charged", sessionDate = "2026-11-0$i", className = "Toán 9A")
        } else {
            InvoiceLineDto("s$i", "session", "Buổi $i", 200_000, sessionDate = "2026-11-0$i", className = "Toán 9A")
        }
    }
    val invoices = mutableMapOf(
        "i0" to InvoiceDto("i0", "2026-11-01", null, "draft", "Học viên Một", 1_200_000, dueDate = "2026-12-05", lines = sessions),
        "i1" to InvoiceDto(
            "i1", "2026-11-01", "TH-25K7Q9", "issued", "Học viên Hai", 800_000, remainingAmount = 800_000, dueDate = "2026-12-05",
            lines = sessions.take(4).map { it.copy(className = "Lý 8") },
        ),
    )
    val adjustBodies = mutableListOf<AdjustmentRequest>()
    val adjustKeys = mutableListOf<String>()
    var failNextAdjust = false
    val voidBodies = mutableListOf<VoidRequest>()

    override suspend fun periods(page: Int, pageSize: Int): BillingPeriodPage {
        val draft = invoices.values.filter { it.status == "draft" }
        val issued = invoices.values.filter { it.status != "draft" && it.status != "void" }
        return BillingPeriodPage(
            listOf(BillingPeriodDto("p1", "2026-11-01", "2026-11-30", "2026-12-05", "drafting", draft.size, issued.size, 0, draft.sumOf { it.totalAmount }, issued.sumOf { it.totalAmount })),
            1,
        )
    }

    override suspend fun periodTotals(id: String, pageSize: Int) = periods(1, 1).items.first { it.id == id }

    override suspend fun period(id: String, page: Int, status: String?, pageSize: Int): BillingPeriodDetailDto {
        val items = invoices.values.filter { status == null || it.status == status }.map { InvoiceSummaryDto(it.id, it.code, it.status, "s-${it.id}", it.studentName, it.totalAmount) }
        return BillingPeriodDetailDto(InvoicePage(items, items.size, page))
    }

    override suspend fun issue(id: String, key: String, body: IssueRequest): IssueResultDto = error("không dùng ở test này")

    override suspend fun invoice(id: String): InvoiceDto = invoices.getValue(id)

    override suspend fun adjust(id: String, key: String, body: AdjustmentRequest): InvoiceDto {
        adjustKeys += key
        if (failNextAdjust) {
            failNextAdjust = false
            throw ApiError.Network
        }
        adjustBodies += body
        val inv = invoices.getValue(id)
        val line = InvoiceLineDto("a${adjustBodies.size}", body.kind, body.description, body.amount, adjustmentReason = body.adjustmentReason)
        return inv.copy(totalAmount = inv.totalAmount + body.amount, lines = inv.lines + line).also { invoices[id] = it }
    }

    override suspend fun voidInvoice(id: String, key: String, body: VoidRequest): VoidResultDto {
        voidBodies += body
        val inv = invoices.getValue(id).copy(status = "void", remainingAmount = 0, voidedAt = "2026-12-02T09:00:00+07:00", voidReason = body.reason)
        invoices[id] = inv
        return VoidResultDto(inv)
    }
}
