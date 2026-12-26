package vn.dayhoc.app.teacher.fees

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.localdb.PaymentAttempt
import vn.dayhoc.app.core.localdb.PaymentAttemptStore
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.scrollAndClick
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.shell.StudentDebtRoute
import vn.dayhoc.app.shell.TeacherInvoiceRoute
import vn.dayhoc.app.shell.studentDebt
import vn.dayhoc.app.shell.teacherInvoice
import vn.dayhoc.app.shell.transferClaim
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.classes.PaymentActorDto
import vn.dayhoc.app.teacher.classes.ReceivableEnrollmentDto
import vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto
import vn.dayhoc.app.teacher.classes.ReceivablePaymentDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")
private const val OPEN = "Xem báo chuyển khoản"

/** E2E xử lý báo chuyển khoản: T10a, T11d → T11c → T11b và quay về, nối như AppRoot với API giả. */
class TransferClaimFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val changed = mutableListOf<String>()

    private fun show(server: ClaimServer, start: Any = TeacherInvoiceRoute("i1")) {
        val claimDone = MutableStateFlow<ClaimDone?>(null)
        val fees = object : FeesApi by unused() {
            override suspend fun invoice(id: String) = server.invoice(id)
        }
        val receivables = object : ReceivablesApi by unused() {
            override suspend fun studentDebt(studentId: String) = server.studentDebt(studentId)
        }
        val attempts = object : PaymentAttemptStore by unused() {
            override suspend fun paymentAttempts(owner: OutboxOwner, studentId: String) = emptyList<PaymentAttempt>()
        }
        compose.setContent {
            TeachHubTheme {
                CompositionLocalProvider(LocalTenantZone provides ZONE) {
                    val nav = rememberNavController()
                    NavHost(nav, startDestination = start) {
                        teacherInvoice(nav, fees, claimDone) {}
                        studentDebt(nav, receivables, claimDone, attempts) { OutboxOwner("u1", "t1") }
                        transferClaim(nav, server, { ImageBitmap(40, 80) }, claimDone) { changed += it.id }
                    }
                }
            }
        }
        click(OPEN)
        waitFor(hasText("Báo chuyển khoản"))
    }

    @Test
    fun xac_nhan_du_tu_hoa_don_roi_quay_ve_thay_so_moi() {
        val server = ClaimServer(claimed = 1_200_000)
        show(server)
        waitFor(hasText("Bằng số còn nợ"))
        // T11b mở rồi đóng về đúng chỗ.
        click("Xem ảnh lớn")
        waitFor(hasText("Biên lai · Học viên Một"))
        waitFor(hasContentDescription("Ảnh biên lai"))
        compose.onNode(hasContentDescription("Đóng") and hasClickAction()).performClick()

        click("Xác nhận đã nhận 1.200.000 đ")
        waitFor(hasText("Đã nhận 1.200.000 đ của Học viên Một?"))
        compose.onNode(hasText("vào hóa đơn TH-GIA1 (T11/2026). Hóa đơn thành “Đã thu”.", substring = true)).assertExists()
        click("Ghi thu")
        waitFor(hasText("Đã ghi thu 1.200.000 đ. Phụ huynh có tài khoản sẽ nhận biên nhận."))
        waitFor(hasText("Hóa đơn · Học viên Một"))
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText(OPEN)).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle {
            assertEquals(listOf(ResolveClaimRequest("confirm", amount = 1_200_000, paidOn = LocalDate.now(ZONE).toString())), server.sent)
            assertEquals(listOf("i1"), changed)
        }
    }

    @Test
    fun khai_thua_con_hoa_don_khac_thi_bi_chan_va_huong_dan() {
        val server = ClaimServer(claimed = 1_700_000, other = 500_000)
        show(server, StudentDebtRoute("s1", "Học viên Một"))
        waitFor(hasText("Thừa 500.000 đ so với số còn nợ"))
        waitFor(hasText("Ghi 1.200.000 đ ở hóa đơn này"))
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("1700000")
        waitFor(hasText("Còn hóa đơn khác chưa thu. Ghi riêng từng hóa đơn."))
        click("Xác nhận đã nhận 1.700.000 đ")
        compose.waitForIdle()
        compose.onNode(hasText("Ghi thu")).assertDoesNotExist()
        // Sang hóa đơn kia: về đúng T11d đang có.
        click("Khoản thu và công nợ của học sinh")
        waitFor(hasText("HÓA ĐƠN CÒN NỢ (2)"))
        compose.runOnIdle { assertTrue(server.sent.isEmpty()) }
    }

    @Test
    fun khai_thua_het_hoa_don_khac_thi_ghi_thua_duoc() {
        val server = ClaimServer(claimed = 1_700_000)
        show(server)
        waitFor(hasText("Phụ huynh khai thừa 500.000 đ"))
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("1700000")
        click("Xác nhận đã nhận 1.700.000 đ")
        waitFor(hasText("thừa 500.000 đ sẽ trừ vào hóa đơn phát hành sau.", substring = true))
        click("Ghi thu")
        waitFor(hasText("Đã ghi thu 1.700.000 đ. Phụ huynh có tài khoản sẽ nhận biên nhận."))
    }

    @Test
    fun chua_nhan_duoc_bat_ly_do_roi_ve_cong_no() {
        val server = ClaimServer(claimed = 1_200_000)
        show(server, StudentDebtRoute("s1", "Học viên Một"))
        click("Chưa nhận được")
        waitFor(hasText("Chưa nhận được tiền?"))
        click("Báo chưa nhận được")
        waitFor(hasText("Bắt buộc nhập"))
        click("Chưa thấy tiền về tài khoản")
        waitFor(hasText("27/300"))
        compose.onNode(hasText("Báo chưa nhận được") and hasClickAction()).performClick()
        waitFor(hasText("Đã báo chưa nhận được. Phụ huynh có thể báo lại bằng ảnh mới."))
        // Hóa đơn mở lại, ghi thu tay được.
        waitFor(hasText("Đánh dấu đã thu") and hasClickAction())
        compose.runOnIdle { assertEquals(listOf(ResolveClaimRequest("reject", reason = "Chưa thấy tiền về tài khoản")), server.sent) }
    }

    @Test
    fun may_khac_da_xu_ly_thi_hien_ket_qua_that() {
        val server = ClaimServer(claimed = 1_200_000)
        show(server)
        waitFor(hasText("Xác nhận đã nhận 1.200.000 đ"))
        server.apply(ResolveClaimRequest("confirm", amount = 700_000, paidOn = LocalDate.now(ZONE).toString()))
        click("Xác nhận đã nhận 1.200.000 đ")
        click("Ghi thu")
        waitFor(hasText("Đã xác nhận"))
        waitFor(hasText("700.000 đ"))
        waitFor(hasText("Giáo viên Một"))
        compose.onNode(hasText("Chưa nhận được")).assertDoesNotExist()
    }

    @Test
    fun mat_phan_hoi_thi_chi_con_tai_lai_roi_hien_ket_qua() {
        val server = ClaimServer(claimed = 1_200_000)
        show(server)
        click("Xác nhận đã nhận 1.200.000 đ")
        waitFor(hasText("Ghi thu") and hasClickAction())
        server.loseReply = true
        click("Ghi thu")
        waitFor(hasText("Chưa rõ kết quả"))
        compose.onNode(hasText("Chưa nhận được")).assertDoesNotExist()
        // Ô khóa thì không còn hành động nhập chữ.
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        server.offline = false
        click("Tải lại")
        waitFor(hasText("Đã xác nhận"))
        compose.runOnIdle { assertEquals(1, server.sent.size) }
    }

    @Test
    fun hoa_don_da_thu_du_thi_dong_lan_bao() {
        val server = ClaimServer(claimed = 1_200_000).apply { paid = 1_200_000 }
        show(server)
        waitFor(hasText("Kiểm tra phụ huynh có trả hai lần"))
        compose.onNode(hasText("Xác nhận đã nhận", substring = true)).assertDoesNotExist()
        click("Đóng lần báo")
        waitFor(hasText("Đóng lần báo này?"))
        compose.onNode(hasText("Phụ huynh sẽ nhận tin: “Hóa đơn đã được thu đủ, bạn không cần chuyển thêm”. Không mở lại được.")).assertExists()
        // Nút trong hộp thoại, không phải nút ở thanh đáy.
        compose.onAllNodes(hasText("Đóng lần báo") and hasClickAction()).let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        waitFor(hasText("Đã đóng lần báo."))
        compose.runOnIdle { assertEquals("reject", server.sent.single().decision) }
    }

    @Test
    fun ngay_bi_tu_choi_bam_lai_thi_focus_ve_o_ngay() {
        val server = ClaimServer(claimed = 1_200_000)
        show(server)
        click("Xác nhận đã nhận 1.200.000 đ")
        waitFor(hasText("Ghi thu") and hasClickAction())
        server.reject = ApiError.Http("VALIDATION_FAILED", 422, errors = JsonObject(mapOf("paidOn" to JsonArray(listOf(JsonPrimitive("sai"))))))
        click("Ghi thu")
        val error = hasText("Ngày thu phải từ", substring = true)
        waitFor(error)
        compose.onNode(hasText("Kiểm tra tiền đã về tài khoản")).performScrollTo()
        click("Xác nhận đã nhận 1.200.000 đ")
        waitFor(isFocused() and hasAnyDescendant(error))
        compose.waitUntil(TIMEOUT_MS) { runCatching { compose.onNode(error).assertIsDisplayed() }.isSuccess }
        compose.onNode(hasText("Ghi thu") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun no_da_chuyen_sang_ky_sau_thi_ly_do_de_trong() {
        val server = ClaimServer(claimed = 1_200_000).apply { carried = 1_000_000; paid = 200_000 }
        show(server)
        waitFor(hasText("Nợ đã chuyển sang kỳ sau"))
        compose.onNode(hasText("Đã thu") and hasText("200.000 đ")).assertExists()
        compose.onNode(hasText("Hóa đơn đã thu đủ")).assertDoesNotExist()
        click("Đóng lần báo")
        waitFor(hasText("Bắt buộc nhập"))
        compose.runOnIdle { assertTrue(server.sent.isEmpty()) }
    }

    private fun click(text: String) {
        val node = hasText(text) and hasClickAction()
        waitFor(node)
        // Nút ở thanh đáy và hộp thoại không có gì để cuộn tới.
        runCatching { compose.onNode(node).scrollAndClick() }.onFailure { compose.onNode(node).performClick() }
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
}

private const val TIMEOUT_MS = 10_000L

/** Phụ thuộc bắt buộc có nhưng test không gọi tới. */
private inline fun <reified T> unused(): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> error("không dùng: ${m.name}") } as T

/** Một học sinh, hóa đơn `i1` 1.200.000 đ đang chờ xác nhận và có thể thêm `i2` còn nợ [other]. Dữ liệu giả rõ ràng. */
internal class ClaimServer(claimed: Long, private val other: Long = 0) : TransferClaimApi {
    private val total = 1_200_000L
    private val now = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
    private val issuedAt = DateTimeFormatter.ISO_INSTANT.format(Instant.now().minusSeconds(5 * 86_400))
    private val due = LocalDate.now(ZONE).plusDays(5).toString()
    private var claim = ClaimDto("c1", "pending", claimed, "Lời nhắn giả", "f1", PaymentActorDto("p1", "Phụ huynh Một"), now)
    private var payment: ReceivablePaymentDto? = null

    @Volatile var paid = 0L
    @Volatile var carried = 0L
    /** Từ chối một lần, không xử lý. */
    @Volatile var reject: ApiError? = null
    /** Xử lý xong rồi mất phản hồi, sau đó mất mạng tới khi đặt lại [offline]. */
    @Volatile var loseReply = false
    @Volatile var offline = false
    val sent = mutableListOf<ResolveClaimRequest>()

    private val status get() = if (paid >= total) "paid" else if (claim.status == "pending") "pending_confirmation" else if (paid > 0) "partially_paid" else "issued"
    private val left get() = (total - paid - carried).coerceAtLeast(0)

    /** Lần báo của học sinh khác, mới trước [claim]; [claimsFail] chỉ làm lỗi mục báo chuyển khoản. */
    var others = emptyList<PendingClaimDto>()
    @Volatile var claimsFail = false

    override suspend fun pendingClaims(page: Int, status: String, pageSize: Int): PendingClaimPageDto {
        online()
        if (claimsFail) throw ApiError.Network
        val mine = if (claim.status == "pending") listOf(PendingClaimDto("c1", "i1", claim.amount, claim.createdAt, "2026-11-01", "Học viên Một")) else emptyList()
        return (others + mine).let { PendingClaimPageDto(it, it.size) }
    }

    private fun online() {
        if (offline) throw ApiError.Network
    }

    override suspend fun claims(invoiceId: String): ClaimListDto {
        online()
        return ClaimListDto(listOf(claim))
    }

    override suspend fun payments(invoiceId: String): PaymentListDto {
        online()
        return PaymentListDto(listOfNotNull(payment))
    }

    override suspend fun invoice(id: String): InvoiceDto {
        online()
        // Hóa đơn đã thu đủ mà lần báo còn chờ thì T10a vẫn cần lối vào để test đi tiếp.
        val shown = if (paid >= total && claim.status == "pending") "pending_confirmation" else status
        return InvoiceDto(
            id = "i1", periodMonth = "2026-11-01", code = "TH-GIA1", status = shown, studentName = "Học viên Một",
            totalAmount = total, paidAmount = paid, remainingAmount = left, dueDate = due, carriedAmount = carried, lines = emptyList(), studentId = "s1", issuedAt = issuedAt,
        )
    }

    override suspend fun studentDebt(studentId: String): StudentReceivableHistoryDto {
        online()
        val invoices = listOf(ReceivableInvoiceDto("i1", "TH-GIA1", "2026-11-01", status, total, paid, left, due, carried, issuedAt = issuedAt)) +
            if (other > 0) listOf(ReceivableInvoiceDto("i2", "TH-GIA2", "2026-10-01", "issued", other, 0, other, due, issuedAt = issuedAt)) else emptyList()
        val owed = invoices.sumOf { it.remainingAmount }
        return StudentReceivableHistoryDto(
            studentId = "s1", studentName = "Học viên Một", outstandingAmount = owed, invoiceOutstandingAmount = owed, ledgerBalanceAmount = 0,
            oldestDueDate = due, overdueDays = 0, tenantDunningEnabled = true, dunningEnabled = true,
            enrollments = listOf(ReceivableEnrollmentDto("e1", "c1", "Toán 9A")), invoices = invoices,
        )
    }

    override suspend fun resolve(claimId: String, key: String, body: ResolveClaimRequest): ResolveClaimResultDto {
        online()
        reject?.let { reject = null; throw it }
        sent += body
        apply(body)
        if (loseReply) {
            loseReply = false
            offline = true
            throw ApiError.Timeout
        }
        return ResolveClaimResultDto(ResolvedClaimDto(claim.status))
    }

    /** Lần báo được xử lý, từ app này hoặc máy khác. */
    fun apply(body: ResolveClaimRequest) {
        if (claim.status != "pending") throw ApiError.Http("CONFLICT_STALE", 409)
        val confirm = body.decision == "confirm"
        if (confirm) {
            val amount = checkNotNull(body.amount)
            payment = ReceivablePaymentDto("pay1", "i1", amount, "bank_transfer", checkNotNull(body.paidOn), recordedAt = now)
            paid += amount
        }
        claim = claim.copy(
            status = if (confirm) "confirmed" else "rejected", resolvedAt = now, resolvedBy = PaymentActorDto("t1", "Giáo viên Một"),
            rejectReason = body.reason, paymentId = if (confirm) "pay1" else null,
        )
    }
}
