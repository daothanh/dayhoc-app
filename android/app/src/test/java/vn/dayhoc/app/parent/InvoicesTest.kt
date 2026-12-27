package vn.dayhoc.app.parent

import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.notifications.NotificationDto
import vn.dayhoc.app.core.notifications.NotificationTarget
import vn.dayhoc.app.core.notifications.toNotificationItem
import vn.dayhoc.app.core.billing.InvoiceBadge
import vn.dayhoc.app.core.billing.InvoiceStatus
import vn.dayhoc.app.core.billing.invoiceBadge
import vn.dayhoc.app.core.billing.isOverdue
import vn.dayhoc.app.core.billing.periodLabel
import vn.dayhoc.app.core.billing.signedVnd
import vn.dayhoc.app.core.billing.vietQrMatrix

/** #46a: tab Học phí (P03) — luật trạng thái, danh sách, chi tiết, sao chép, mã QR, chạm thông báo về hóa đơn. */
@OptIn(ExperimentalCoroutinesApi::class)
class InvoicesTest {
    private val api = FakeParentApi()
    private val today = LocalDate.of(2026, 12, 10)

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    // Luật

    @Test
    fun `chip trang thai theo status, han va so con no`() {
        assertEquals(InvoiceBadge.Due, invoiceBadge(InvoiceStatus.Issued, "2026-12-10", 100, today))
        assertEquals(InvoiceBadge.Overdue, invoiceBadge(InvoiceStatus.Issued, "2026-12-09", 100, today))
        assertEquals(InvoiceBadge.Partial, invoiceBadge(InvoiceStatus.PartiallyPaid, "2026-12-31", 100, today))
        assertEquals(InvoiceBadge.Overdue, invoiceBadge(InvoiceStatus.PartiallyPaid, "2026-12-01", 100, today))
        // Nợ đã chuyển hết sang kỳ sau: không "Quá hạn".
        assertEquals(InvoiceBadge.Carried, invoiceBadge(InvoiceStatus.PartiallyPaid, "2026-12-01", 0, today))
        assertFalse(isOverdue(InvoiceStatus.Issued, "2026-12-01", 0, today))
        // Chờ xác nhận, đã trả, đã hủy không bao giờ quá hạn.
        assertEquals(InvoiceBadge.Pending, invoiceBadge(InvoiceStatus.PendingConfirmation, "2026-12-01", 100, today))
        assertEquals(InvoiceBadge.Paid, invoiceBadge(InvoiceStatus.Paid, "2026-12-01", 0, today))
        assertEquals(InvoiceBadge.Void, invoiceBadge(InvoiceStatus.Void, "2026-12-01", 0, today))
        assertNull(invoiceBadge(InvoiceStatus.fromWire("draft"), "2026-12-01", 100, today))
        assertFalse(isOverdue(InvoiceStatus.Issued, "sai", 100, today))
    }

    @Test
    fun `QR khi con no va dung so con no, khoi chuyen khoan khi con no`() {
        assertEquals(SAMPLE_QR, qrToShow(invoiceDetail("i", "issued")))
        assertEquals(SAMPLE_QR, qrToShow(invoiceDetail("i", "issued").copy(qrAmount = 2_500_000)))
        // Trả một phần: server mới ghi số còn nợ vào mã.
        val partial = invoiceDetail("i", "partially_paid", paid = 500_000)
        assertEquals(SAMPLE_QR, qrToShow(partial.copy(qrAmount = 2_000_000)))
        // Server cũ (không có qrAmount): mã ghi tổng tiền nên ẩn, vẫn chép được số còn lại.
        assertNull(qrToShow(partial))
        assertTrue(showPaySection(partial))
        // Số trong mã lệch số còn nợ: ẩn.
        assertNull(qrToShow(partial.copy(qrAmount = 2_500_000)))
        assertNull(qrToShow(invoiceDetail("i", "issued").copy(qrAmount = 2_000_000)))
        // Server không dựng được mã: vẫn còn khối chuyển khoản.
        assertNull(qrToShow(partial.copy(qrPayload = null)))
        assertTrue(showPaySection(partial.copy(qrPayload = null)))
        // Chờ xác nhận: ẩn QR dù số khớp, giữ dòng sao chép.
        val pending = invoiceDetail("i", "pending_confirmation").copy(qrAmount = 2_500_000)
        assertNull(qrToShow(pending))
        assertTrue(showPaySection(pending))
        // Nợ đã chuyển sang kỳ sau: không còn gì để trả.
        val carried = invoiceDetail("i", "partially_paid", paid = 500_000).copy(remainingAmount = 0, carriedAmount = 2_000_000)
        assertNull(qrToShow(carried))
        assertFalse(showPaySection(carried))
        assertNull(qrToShow(invoiceDetail("i", "void")))
        assertFalse(showPaySection(invoiceDetail("i", "void")))
        assertNull(qrToShow(invoiceDetail("i", "paid", qrPayload = SAMPLE_QR)))
        assertFalse(showPaySection(invoiceDetail("i", "paid", paid = 2_500_000)))
        assertNull(qrToShow(invoiceDetail("i", "paid", qrPayload = SAMPLE_QR).copy(qrAmount = 0)))
        assertNull(qrToShow(invoiceDetail("i", "issued", qrPayload = "")))
    }

    @Test
    fun `P8 da thanh toan du ma khong thu dong nao`() {
        assertTrue(settledWithoutPayment(invoiceDetail("i", "paid", paid = 0)))
        assertFalse(settledWithoutPayment(invoiceDetail("i", "paid", paid = 2_500_000)))
        assertFalse(settledWithoutPayment(invoiceDetail("i", "issued", paid = 0)))
        assertFalse(settledWithoutPayment(invoiceDetail("i", "void", paid = 0)))
    }

    @Test
    fun `so tien, ky, ngay tra va gia tri sao chep`() {
        assertEquals("− 100.000 đ", signedVnd(-100_000))
        assertEquals("2.400.000 đ", signedVnd(2_400_000))
        assertEquals("11/2026", periodLabel("2026-11-01"))
        val inv = invoiceDetail(
            "i", "paid", paid = 2_500_000,
            payments = listOf(
                FamilyPaymentDto("p1", 2_000_000, "cash", "2026-12-07", "2026-12-07T01:00:00Z"),
                FamilyPaymentDto("p2", 500_000, "bank_transfer", "2026-12-09", "2026-12-09T01:00:00Z", voidedAt = "2026-12-09T02:00:00Z"),
                FamilyPaymentDto("p3", 500_000, "bank_transfer", "2026-12-05", "2026-12-05T01:00:00Z"),
            ),
        )
        // Biên nhận đã hủy không tính.
        assertEquals(LocalDate.of(2026, 12, 7), lastPaidOn(inv))
        val partial = invoiceDetail("i", "partially_paid", paid = 500_000)
        assertEquals("2000000", copyValue(partial, CopyField.Amount))
        assertEquals("TH 25K7Q9", copyValue(partial, CopyField.Note))
        assertEquals("0000000000001", copyValue(partial, CopyField.Account))
        assertNull(copyValue(invoiceDetail("i", "void"), CopyField.Account))
    }

    @Test
    fun `ma QR VietQR ve duoc ma tran co vung trang`() {
        val m = vietQrMatrix(SAMPLE_QR)!!
        assertEquals(m.width, m.height)
        assertTrue(m.width >= 21 + 8)
        // Vùng trắng 4 ô, rồi góc định vị đen.
        assertFalse(m[0, 0])
        assertTrue(m[4, 4])
        assertNull(vietQrMatrix("x".repeat(5000)))
    }

    // Danh sách

    @Test
    fun `danh sach tai trang dau roi trang ke`() = runTest {
        api.invoicePage = { _, cursor ->
            if (cursor == null) FamilyInvoiceListDto(listOf(invoiceSummary("1"), invoiceSummary("2")), "c2")
            else FamilyInvoiceListDto(listOf(invoiceSummary("2"), invoiceSummary("3")), null)
        }
        val vm = InvoicesViewModel(api)
        vm.refresh(); advanceUntilIdle()
        assertEquals(listOf("1", "2"), vm.state.value.items.map { it.id })
        assertFalse(vm.state.value.loading)
        vm.loadMore(); advanceUntilIdle()
        assertEquals(listOf("1", "2", "3"), vm.state.value.items.map { it.id })
        assertNull(vm.state.value.nextCursor)
        vm.loadMore(); advanceUntilIdle()
        assertEquals(listOf("invoices:null:null", "invoices:null:c2"), api.calls)
    }

    @Test
    fun `tai trang ke loi thi bao, thu lai duoc`() = runTest {
        var fail = true
        api.invoicePage = { _, cursor ->
            when {
                cursor == null -> FamilyInvoiceListDto(listOf(invoiceSummary("1")), "c2")
                fail -> throw ApiError.Network
                else -> FamilyInvoiceListDto(listOf(invoiceSummary("2")), null)
            }
        }
        val vm = InvoicesViewModel(api)
        vm.refresh(); advanceUntilIdle()
        vm.loadMore(); advanceUntilIdle()
        assertTrue(vm.state.value.loadMoreFailed)
        assertEquals("c2", vm.state.value.nextCursor)
        fail = false
        vm.loadMore(); advanceUntilIdle()
        assertFalse(vm.state.value.loadMoreFailed)
        assertEquals(listOf("1", "2"), vm.state.value.items.map { it.id })
    }

    @Test
    fun `lam moi huy trang ke dang tai`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        api.invoicePage = { _, _ -> FamilyInvoiceListDto(listOf(invoiceSummary("1")), "c2") }
        // Trang kế treo tới khi mở cổng.
        val slowApi = object : ParentApi by api {
            override suspend fun invoices(studentId: String?, cursor: String?): FamilyInvoiceListDto {
                if (cursor != null) {
                    gate.await()
                    return FamilyInvoiceListDto(listOf(invoiceSummary("old")), null)
                }
                return api.invoices(studentId, cursor)
            }
        }
        val vm = InvoicesViewModel(slowApi)
        vm.refresh(); advanceUntilIdle()
        vm.loadMore(); advanceUntilIdle()
        assertTrue(vm.state.value.loadingMore)
        // Làm mới không bị bỏ qua: hủy trang kế, tải lại trang đầu.
        vm.refresh(); advanceUntilIdle()
        gate.complete(Unit); advanceUntilIdle()
        assertFalse(vm.state.value.loadingMore)
        assertEquals(listOf("1"), vm.state.value.items.map { it.id })
        assertEquals(2, api.calls.count { it == "invoices:null:null" })
    }

    @Test
    fun `loc theo con goi lai voi studentId`() = runTest {
        api.invoicePage = { sid, _ -> FamilyInvoiceListDto(listOf(invoiceSummary("x-$sid", studentId = sid ?: "a")), null) }
        val vm = InvoicesViewModel(api)
        vm.refresh(); advanceUntilIdle()
        vm.select("b"); advanceUntilIdle()
        assertEquals("b", vm.state.value.studentId)
        assertEquals(listOf("x-b"), vm.state.value.items.map { it.id })
        vm.select("b"); advanceUntilIdle()
        vm.select(null); advanceUntilIdle()
        assertEquals(listOf("invoices:null:null", "invoices:b:null", "invoices:null:null"), api.calls)
    }

    @Test
    fun `danh sach trong`() = runTest {
        val vm = InvoicesViewModel(api)
        vm.refresh(); advanceUntilIdle()
        assertTrue(vm.state.value.loaded)
        assertTrue(vm.state.value.items.isEmpty())
        assertFalse(vm.state.value.failed)
    }

    @Test
    fun `loi mang lan dau thi failed va ngoai tuyen, thu lai thi het`() = runTest {
        api.invoicePage = { _, _ -> throw ApiError.Network }
        val vm = InvoicesViewModel(api)
        vm.refresh(); advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        assertTrue(vm.state.value.offline)
        api.invoicePage = { _, _ -> FamilyInvoiceListDto(listOf(invoiceSummary("1")), null) }
        vm.refresh(); advanceUntilIdle()
        assertFalse(vm.state.value.failed)
        assertFalse(vm.state.value.offline)
        // Đã có dữ liệu: làm mới lỗi thì giữ danh sách, chỉ bật ngoại tuyến.
        api.invoicePage = { _, _ -> throw ApiError.Timeout }
        vm.refresh(); advanceUntilIdle()
        assertEquals(1, vm.state.value.items.size)
        assertFalse(vm.state.value.failed)
        assertTrue(vm.state.value.offline)
    }

    @Test
    fun `403 CONSENT_REQUIRED chuyen cho khong gian phu huynh mo P01a`() = runTest {
        api.invoicePage = { _, _ -> throw consentRequired() }
        api.students = { throw consentRequired() }
        val parent = ParentViewModel(api, kotlinx.coroutines.flow.MutableStateFlow(null), zone = VN)
        advanceUntilIdle()
        api.students = { FamilyStudentListDto(listOf(child("a"))) }
        api.accept = { ConsentDto("c", it.termsVersion) }
        parent.accept(); advanceUntilIdle()
        assertEquals(ParentPhase.Ready, parent.state.value.phase)
        val vm = InvoicesViewModel(api, parent::onApiError)
        vm.refresh(); advanceUntilIdle()
        assertEquals(ParentPhase.Consent, parent.state.value.phase)
    }

    // Chi tiết

    @Test
    fun `chi tiet tai va cac bien the`() = runTest {
        for (status in listOf("issued", "pending_confirmation", "paid", "void")) {
            api.invoiceFor = { invoiceDetail(it, status) }
            val vm = InvoiceDetailViewModel(api, "i-$status")
            advanceUntilIdle()
            val inv = vm.state.value.invoice!!
            assertEquals(status, inv.status)
            assertFalse(vm.state.value.loading)
            assertEquals(status == "issued", qrToShow(inv) != null)
            assertEquals(status != "void", inv.payout != null)
        }
    }

    @Test
    fun `tra mot phan roi tai lai thi ma doi theo so con no`() = runTest {
        api.invoiceFor = { invoiceDetail(it).copy(qrAmount = 2_500_000) }
        val vm = InvoiceDetailViewModel(api, "i")
        advanceUntilIdle()
        assertEquals(SAMPLE_QR, qrToShow(vm.state.value.invoice!!))
        api.invoiceFor = { invoiceDetail(it, "partially_paid", qrPayload = "moi", paid = 500_000).copy(qrAmount = 2_000_000) }
        vm.load(); advanceUntilIdle()
        assertEquals("moi", qrToShow(vm.state.value.invoice!!))
    }

    @Test
    fun `chi tiet 404, loi mang roi thu lai, 403 dong man`() = runTest {
        api.invoiceFor = { throw ApiError.Http("NOT_FOUND", 404) }
        val missing = InvoiceDetailViewModel(api, "x")
        advanceUntilIdle()
        assertTrue(missing.state.value.notFound)

        api.invoiceFor = { throw ApiError.Network }
        val vm = InvoiceDetailViewModel(api, "i")
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        assertTrue(vm.state.value.offline)
        api.invoiceFor = { invoiceDetail(it) }
        vm.load(); advanceUntilIdle()
        assertNotNull(vm.state.value.invoice)
        assertFalse(vm.state.value.failed)

        api.invoiceFor = { throw consentRequired() }
        val errors = mutableListOf<ApiError>()
        val consent = InvoiceDetailViewModel(api, "i", errors::add)
        advanceUntilIdle()
        assertTrue(consent.state.value.consentRequired)
        // Báo cho không gian phụ huynh để mở P01a.
        assertEquals(ParentApi.CONSENT_REQUIRED, (errors.single() as ApiError.Http).code)
    }

    @Test
    fun `sao chep tra gia tri va bao mot lan`() = runTest {
        val vm = InvoiceDetailViewModel(api, "i")
        assertNull(vm.copy(CopyField.Note)) // chưa tải xong
        advanceUntilIdle()
        assertEquals("TH 25K7Q9", vm.copy(CopyField.Note))
        assertEquals(CopyField.Note, vm.state.value.copied)
        vm.copiedShown()
        assertNull(vm.state.value.copied)
        assertEquals("2500000", vm.copy(CopyField.Amount))
        assertEquals(CopyField.Amount, vm.state.value.copied)
    }

    // Thông báo

    @Test
    fun `thong bao ve hoa don mang invoiceId de mo P03`() {
        fun dto(type: String, payload: String) = NotificationDto("n", type, "normal", Json.parseToJsonElement(payload) as JsonObject, null, "2026-11-09T08:05:00+07:00")
        fun invoiceOf(d: NotificationDto) = (toNotificationItem(d, VN)!!.target as? NotificationTarget.Invoice)?.invoiceId
        val issued = """{"invoiceId":"i1","studentName":"Bảo","periodMonth":"2026-11-01","totalAmount":1200000,"dueDate":"2026-11-20"}"""
        val recorded = """{"invoiceId":"i2","studentName":"Bảo","amount":500000,"status":"paid"}"""
        val reminder = """{"invoiceId":"i3","studentName":"Bảo","remainingAmount":500000,"dueDate":"2026-11-20"}"""
        val rejected = """{"invoiceId":"i4","claimId":"c","reason":"Sai số tiền"}"""
        assertEquals("i1", invoiceOf(dto("invoice_issued", issued)))
        assertEquals("i2", invoiceOf(dto("payment_recorded", recorded)))
        assertEquals("i3", invoiceOf(dto("payment_reminder", reminder)))
        assertEquals("i4", invoiceOf(dto("payment_claim_rejected", rejected)))
        // Loại khác không mở hóa đơn (kể cả payment_claim_created của giáo viên có invoiceId).
        assertNull(invoiceOf(dto("payment_claim_created", """{"invoiceId":"i5","claimId":"c"}""")))
        assertNull(invoiceOf(dto("student_absent_correction", """{"studentName":"Bảo"}""")))
    }
}
