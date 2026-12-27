package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.shell.TeacherInvoiceRoute
import vn.dayhoc.app.shell.teacherInvoice

private const val TIMEOUT_MS = 10_000L
private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")
private const val SEND = "Chốt & gửi hóa đơn này"
private const val INVOICE_WINDOW = "invoiceWindow"

/** E2E chốt từng hóa đơn nháp (Đợt 2, mục G), nối T10 và T10a như TeacherSpace. API giả, dữ liệu giả. */
class IssueInvoiceFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = OneIssueApi()
    private val online = MutableStateFlow(true)
    private val windowMaxHeight = mutableStateOf(Dp.Unspecified)

    private fun open(name: String, fontScale: Float = 1f) {
        compose.setContent {
            TeachHubTheme {
                CompositionLocalProvider(
                    LocalTenantZone provides ZONE,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    val nav = rememberNavController()
                    val changes = remember { MutableStateFlow<List<InvoiceDto>>(emptyList()) }
                    NavHost(nav, startDestination = "fees", modifier = Modifier.heightIn(max = windowMaxHeight.value).testTag(INVOICE_WINDOW)) {
                        composable("fees") {
                            val fees = viewModel { FeesViewModel(api) }
                            LaunchedEffect(Unit) { fees.refresh() }
                            val changed by changes.collectAsStateWithLifecycle()
                            LaunchedEffect(changed) { changes.getAndUpdate { emptyList() }.takeIf { it.isNotEmpty() }?.let(fees::markChanged) }
                            val snackbar = remember { SnackbarHostState() }
                            Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                                Box(Modifier.padding(padding)) {
                                    FeesContent(fees, ZONE, snackbar, remember { mutableIntStateOf(0) }, {}) { nav.navigate(TeacherInvoiceRoute(it)) }
                                }
                            }
                        }
                        teacherInvoice(nav, api, MutableStateFlow(null), online = online) { inv -> changes.update { it + inv } }
                    }
                }
            }
        }
        waitFor(hasText("Học viên 00") and hasClickAction())
        if (name == "Học viên 29") {
            // Tới trang 2 của danh sách.
            compose.onNode(list).performScrollToNode(hasText("Học viên 17"))
            compose.waitUntil(TIMEOUT_MS) { api.pages.contains(2) }
            compose.waitForIdle()
        }
        compose.onNode(list).performScrollToNode(hasText(name))
        compose.onNode(hasText(name) and hasClickAction()).performClick()
        waitFor(hasText("Hóa đơn · $name"))
    }

    private val list = SemanticsMatcher("danh sách dọc") {
        it.config.getOrNull(SemanticsActions.ScrollToIndex) != null && it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
    }

    private fun confirm(cta: String = SEND, button: String = "Chốt & gửi", body: String) {
        waitFor(hasText(cta) and hasClickAction())
        compose.onNode(hasText(cta) and hasClickAction()).performClick()
        waitFor(hasText("$cta?"))
        compose.onNode(hasText(body, substring = true)).assertExists()
        compose.onNode(hasText(button) and hasClickAction()).performClick()
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private val inScroll = hasAnyAncestor(hasScrollAction())
    private val viewport = hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
    private val issueButton = hasText(SEND) and hasClickAction()

    private fun revealLastItem(): Dp {
        val item = compose.onNode(hasText("Phụ thu") and hasClickAction() and inScroll)
        item.performScrollTo().assertIsDisplayed()
        val bounds = item.getUnclippedBoundsInRoot()
        val visible = compose.onNode(viewport).getUnclippedBoundsInRoot()
        assertTrue("Mục cuối phải hiện trọn trong vùng cuộn", bounds.top >= visible.top && bounds.bottom <= visible.bottom)
        return bounds.bottom
    }

    private fun assertNoteBeforeTotal(note: SemanticsMatcher) {
        val node = compose.onNode(note and inScroll)
        node.assertIsDisplayed()
        val total = compose.onNode(hasText("Tổng") and inScroll)
        assertTrue(node.getUnclippedBoundsInRoot().bottom <= total.getUnclippedBoundsInRoot().top)
    }

    @Test
    fun chot_dung_mot_nhap_danh_sach_va_tong_cap_nhat_giu_vi_tri() {
        open("Học viên 29")
        confirm(body = "Học viên 29 · 1.000.000 đ, gửi kèm mã VietQR tới phụ huynh. Sau khi gửi không sửa được nữa và không hoàn tác được.")
        waitFor(hasText("Đã gửi hóa đơn của Học viên 29"))
        compose.onNode(hasText(SEND)).assertDoesNotExist()
        assertEquals(listOf(IssueRequest(listOf("i29"), 1_000_000)), api.bodies)
        assertEquals(listOf("i29"), api.invoices.values.filter { it.status != "draft" }.map { it.id })

        compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()
        val row = hasText("Học viên 29") and hasText("Chưa trả") and hasClickAction()
        waitFor(row)
        compose.onNode(row).assertIsDisplayed()
        waitFor(hasText("Chốt & gửi 29 hóa đơn"))
    }

    @Test
    fun so_vua_doi_thi_khong_chot_hien_so_moi_roi_xac_nhan_lai() {
        open("Học viên 00")
        api.beforeIssue = { api.setLines("i0", InvoiceLineDto("s", "session", "Buổi 1", 900_000)) }
        confirm(body = "Học viên 00 · 1.000.000 đ")
        val banner = hasText("Chưa gửi vì số tiền vừa đổi")
        waitFor(banner)
        compose.onNode(banner and !inScroll).assertIsDisplayed()
        compose.onNode(hasText("Trước là 1.000.000 đ, nay là 900.000 đ. Kiểm tra lại rồi chốt.")).assertIsDisplayed()
        assertEquals("draft", api.invoices.getValue("i0").status)
        confirm(body = "Học viên 00 · 900.000 đ")
        waitFor(hasText("Đã gửi hóa đơn của Học viên 00"))
        assertEquals(listOf(1_000_000L, 900_000L), api.bodies.map { it.expectedTotalAmount })
        assertNotEquals(api.keys[0], api.keys[1])
    }

    @Test
    fun chu_200_banner_so_vua_doi_nam_trong_phan_cuon() {
        open("Học viên 00", fontScale = 2f)
        api.beforeIssue = { api.setLines("i0", InvoiceLineDto("s", "session", "Buổi 1", 900_000)) }
        confirm(body = "Học viên 00 · 1.000.000 đ")
        val banner = hasText("Chưa gửi vì số tiền vừa đổi")
        waitFor(banner)
        assertNoteBeforeTotal(banner)
        val fixedButton = compose.onNode(issueButton and !inScroll).assertIsDisplayed()
        assertTrue(revealLastItem() <= fixedButton.getUnclippedBoundsInRoot().top)
    }

    @Test
    fun chu_200_cua_so_thap_cuon_den_muc_cuoi_va_nut_chot() {
        api.setLines("i0", InvoiceLineDto("s", "session", "Buổi 1", 1_000_000, className = "Toán 9 nâng cao và ôn tập cuối kỳ"))
        open("Học viên 00", fontScale = 2f)
        compose.onNode(issueButton and !inScroll).assertIsDisplayed()
        val window = compose.onNodeWithTag(INVOICE_WINDOW).getUnclippedBoundsInRoot()
        val body = compose.onNode(viewport).getUnclippedBoundsInRoot()
        // Thu cửa sổ sao cho nếu ghim nút, vùng cuộn chỉ còn cao 48dp.
        compose.runOnIdle { windowMaxHeight.value = (window.bottom - window.top) - (body.bottom - body.top) + 48.dp }

        compose.onNode(issueButton and !inScroll).assertIsNotDisplayed()
        val lastBottom = revealLastItem()
        val inlineButton = compose.onNode(issueButton and inScroll)
        assertTrue(lastBottom <= inlineButton.getUnclippedBoundsInRoot().top)
        inlineButton.performScrollTo().assertIsDisplayed().performClick()
        waitFor(hasText("$SEND?"))
    }

    @Test
    fun chu_200_cau_giai_thich_nam_trong_phan_cuon() {
        api.setLines("i0", InvoiceLineDto("s", "session", "Buổi 1", 700_000), InvoiceLineDto("c", "carry_over", "Trả thừa kỳ trước", -700_000))
        online.value = false
        open("Học viên 00", fontScale = 2f)
        listOf("Cần có mạng để gửi hóa đơn.", "Phải thu 700.000 đ, đã trừ hết").forEach {
            val note = hasText(it, substring = true)
            waitFor(note)
            assertNoteBeforeTotal(note)
        }
        compose.onNode(hasText("Chốt hóa đơn này") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun so_vua_doi_thanh_0_thi_bo_nut_va_noi_ly_do() {
        open("Học viên 00")
        api.beforeIssue = { api.setLines("i0", InvoiceLineDto("s", "session", "Buổi 1", 0, charged = false)) }
        confirm(body = "Học viên 00 · 1.000.000 đ")
        waitFor(hasText("Hóa đơn vừa đổi thành 0 đ nên không gửi"))
        compose.onNode(hasText(SEND)).assertDoesNotExist()
    }

    @Test
    fun chot_le_mot_em_roi_chot_ca_ky_thi_em_do_khong_bi_gui_lai() {
        open("Học viên 00")
        confirm(body = "Học viên 00 · 1.000.000 đ")
        waitFor(hasText("Đã gửi hóa đơn của Học viên 00"))
        compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()
        confirm("Chốt & gửi 29 hóa đơn", body = "Tổng 29.000.000 đ.")
        waitFor(hasText("Đã chốt 29 hóa đơn"))
        assertEquals(listOf(IssueRequest(listOf("i0"), 1_000_000), IssueRequest(null)), api.bodies)
        // Mỗi em đúng một lần.
        assertEquals(api.invoices.keys.sorted(), api.issued.sorted())
        assertEquals("i0", api.issued.first())
    }

    @Test
    fun khong_dong_do_so_du_mat_mang_thi_hien_ca_ly_do_lan_cau_can_mang() {
        api.setLines("i0", InvoiceLineDto("s", "session", "Buổi 1", 700_000), InvoiceLineDto("c", "carry_over", "Trả thừa kỳ trước", -700_000))
        online.value = false
        open("Học viên 00")
        waitFor(hasText("Cần có mạng để gửi hóa đơn."))
        compose.onNode(hasText("Cần có mạng để gửi hóa đơn.") and !inScroll).assertIsDisplayed()
        compose.onNode(hasText("Phải thu 700.000 đ, đã trừ hết", substring = true) and !inScroll).assertIsDisplayed()
        compose.onNode(hasText("Chốt hóa đơn này") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun khong_dong_do_so_du_thi_chot_khong_gui() {
        api.setLines("i0", InvoiceLineDto("s", "session", "Buổi 1", 700_000), InvoiceLineDto("c", "carry_over", "Trả thừa kỳ trước", -700_000))
        open("Học viên 00")
        waitFor(hasText("Phải thu 700.000 đ, đã trừ hết vào tiền trả thừa kỳ trước. Phụ huynh không phải trả thêm."))
        // Lý do nằm trên nút, không có banner đầu trang (Figma V26).
        compose.onNode(hasText("Hóa đơn 0 đ nên không gửi")).assertDoesNotExist()
        confirm("Chốt hóa đơn này", "Chốt", "Học viên 00 · 0 đ.")
        waitFor(hasText("Đã chốt hóa đơn của Học viên 00. Phụ huynh không phải trả thêm."))
        assertEquals(listOf(IssueRequest(listOf("i0"), 0)), api.bodies)
    }

    @Test
    fun khong_dong_do_dieu_chinh_ky_truoc_server_cho_chot_thi_chot_duoc() {
        api.setLines("i0", InvoiceLineDto("s", "session", "Buổi 1", 400_000), InvoiceLineDto("a", "prev_adjustment", "Điều chỉnh kỳ trước", -400_000))
        api.invoices["i0"] = api.invoices.getValue("i0").copy(issuable = true)
        open("Học viên 00")
        val reason = "Các khoản của kỳ này và điều chỉnh kỳ trước cộng lại bằng 0 đ. Phụ huynh không phải trả gì."
        waitFor(hasText(reason))
        compose.onNode(hasText("Hóa đơn 0 đ nên không gửi")).assertDoesNotExist()
        compose.onNode(hasText("Chốt hóa đơn này") and hasClickAction()).performClick()
        waitFor(hasText("Chốt hóa đơn này?"))
        compose.onNode(hasText("Hóa đơn chuyển thành Đã thanh toán.", substring = true)).assertIsDisplayed()
        // Một ở thanh nút, một trong hộp thoại.
        compose.onAllNodes(hasText(reason)).assertCountEquals(2)
        compose.onNode(hasText("Sau khi chốt không sửa, không hủy được nữa.")).assertIsDisplayed()
        compose.onNode(hasText("Chốt") and hasClickAction()).performClick()
        waitFor(hasText("Đã chốt hóa đơn của Học viên 00. Phụ huynh không phải trả thêm."))
        assertEquals(listOf(IssueRequest(listOf("i0"), 0)), api.bodies)
    }

    @Test
    fun khong_dong_khong_phat_sinh_thi_khong_co_nut() {
        api.setLines("i0", InvoiceLineDto("s", "session", "Buổi 1", 0, charged = false))
        open("Học viên 00")
        waitFor(hasText("Hóa đơn 0 đ nên không gửi"))
        compose.onNode(hasText("Kỳ này không có khoản phải thu. Cần thu thì thêm phụ thu ở mục Điều chỉnh.")).assertIsDisplayed()
        compose.onNode(hasText(SEND)).assertDoesNotExist()
        compose.onNode(hasText("Chốt hóa đơn này")).assertDoesNotExist()
    }

    @Test
    fun mat_phan_hoi_roi_gui_lai_cung_khoa() {
        open("Học viên 00")
        api.beforeIssue = { throw ApiError.Timeout }
        confirm(body = "Học viên 00 · 1.000.000 đ")
        waitFor(hasText("Chưa rõ đã gửi chưa do lỗi kết nối.", substring = true))
        confirm(body = "Học viên 00 · 1.000.000 đ")
        waitFor(hasText("Đã gửi hóa đơn của Học viên 00"))
        assertEquals(2, api.keys.size)
        assertEquals(1, api.keys.toSet().size)
    }

    @Test
    fun mat_mang_thi_khoa_nut() {
        online.value = false
        open("Học viên 00")
        waitFor(hasText("Cần có mạng để gửi hóa đơn."))
        compose.onNode(hasText(SEND) and hasClickAction()).assertIsNotEnabled()
    }
}

/** Kỳ 12/2026 đang soạn, 30 bản nháp 1.000.000 đ. Chốt như server: so `expectedTotalAmount` với tổng hiện tại. */
private class OneIssueApi : FeesApi {
    private val due = LocalDate.now(ZONE).plusDays(10).toString()
    val invoices = ConcurrentHashMap<String, InvoiceDto>()
    val pages = CopyOnWriteArrayList<Int>()
    val keys = CopyOnWriteArrayList<String>()
    val bodies = CopyOnWriteArrayList<IssueRequest>()

    /** Id đã chốt, theo thứ tự. */
    val issued = CopyOnWriteArrayList<String>()

    /** Chạy một lần khi lệnh chốt tới server. */
    @Volatile
    var beforeIssue: (() -> Unit)? = null

    init {
        repeat(30) {
            invoices["i$it"] = InvoiceDto("i$it", "2026-12-01", null, "draft", "Học viên %02d".format(it), 0, dueDate = due, periodId = "p1")
            setLines("i$it", InvoiceLineDto("s", "session", "Buổi 1", 1_000_000))
        }
    }

    fun setLines(id: String, vararg lines: InvoiceLineDto) {
        invoices[id] = invoices.getValue(id).copy(lines = lines.toList(), totalAmount = lines.sumOf { it.amount }.coerceAtLeast(0))
    }

    override suspend fun periodTotals(id: String, pageSize: Int): BillingPeriodDto {
        val (drafts, issued) = invoices.values.partition { it.status == "draft" }
        return BillingPeriodDto(
            "p1", "2026-12-01", "2026-12-31", due, "drafting", drafts.size, issued.size, 0, drafts.sumOf { it.totalAmount }, issued.sumOf { it.totalAmount },
        )
    }

    override suspend fun periods(page: Int, pageSize: Int) = BillingPeriodPage(listOf(periodTotals("p1", 1)), 1)

    override suspend fun period(id: String, page: Int, status: String?, pageSize: Int): BillingPeriodDetailDto {
        pages += page
        val all = (0 until 30).map { invoices.getValue("i$it") }.filter { status == null || it.status == status }
        val items = all.drop((page - 1) * pageSize).take(pageSize).map { InvoiceSummaryDto(it.id, it.code, it.status, "s-${it.id}", it.studentName, it.totalAmount) }
        return BillingPeriodDetailDto(InvoicePage(items, all.size, page))
    }

    override suspend fun issue(id: String, key: String, body: IssueRequest): IssueResultDto {
        keys += key
        bodies += body
        beforeIssue?.let {
            beforeIssue = null
            it()
        }
        val drafts = body.invoiceIds?.map { invoices.getValue(it) } ?: invoices.values.filter { it.status == "draft" }
        val total = drafts.sumOf { it.totalAmount }
        if (body.invoiceIds != null && body.expectedTotalAmount != total) {
            val details = mapOf("reason" to JsonPrimitive("total_changed"), "totalAmount" to JsonPrimitive(total))
            throw ApiError.Http("CONFLICT_STALE", 409, details = JsonObject(details))
        }
        drafts.forEach { inv ->
            invoices[inv.id] = inv.copy(status = if (inv.totalAmount == 0L) "paid" else "issued", code = "TH-25K7Q9", remainingAmount = inv.totalAmount)
            issued += inv.id
        }
        return IssueResultDto(drafts.size, emptyList(), total)
    }

    override suspend fun invoice(id: String): InvoiceDto = invoices.getValue(id)

    override suspend fun adjust(id: String, key: String, body: AdjustmentRequest): InvoiceDto = error("không dùng ở test này")

    override suspend fun voidInvoice(id: String, key: String, body: VoidRequest): VoidResultDto = error("không dùng ở test này")
}
