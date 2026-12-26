package vn.dayhoc.app.teacher.fees

import java.io.IOException
import java.net.ConnectException
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.files.StorageRejected
import vn.dayhoc.app.core.network.ApiError

private val TODAY = LocalDate.of(2026, 12, 7)
private val CLAIMED_ON = LocalDate.of(2026, 12, 6)
private const val CLOSE = "Lý do đóng điền sẵn"

/** T11c: luật. iOS dùng cùng ca. */
class TransferClaimRulesTest {
    private val inv = debtInvoice("i1", "pending_confirmation", remaining = 600_000, total = 600_000)
    private val alone = debt(net = 600_000, invoices = listOf(inv))
    private val withOther = debt(net = 900_000, invoices = listOf(inv, debtInvoice("i2", remaining = 300_000)))

    private fun form(claimed: Long, i: vn.dayhoc.app.teacher.classes.ReceivableInvoiceDto = inv) = claimForm(claim(amount = claimed), i, TODAY, VN)

    @Test
    fun `chon lan dang cho, khong con thi lan moi nhat`() {
        val done = claim("c3", "rejected")
        val waiting = claim("c2")
        val old = claim("c1", "confirmed")
        assertEquals(waiting, pickClaim(listOf(done, waiting, old), null))
        assertEquals(done, pickClaim(listOf(done, old), null))
        assertEquals(old, pickClaim(listOf(done, waiting, old), "c1"))
        assertNull(pickClaim(listOf(done), "la"))
        assertNull(pickClaim(emptyList(), null))
        // Trạng thái lạ của server mới: coi như đang chờ.
        assertEquals("c9", pickClaim(listOf(done, claim("c9", "la")), null)?.id)
    }

    @Test
    fun `che do cua man theo lan bao va hoa don`() {
        assertEquals(ClaimMode.Open, claimMode(claim(), inv))
        assertEquals(ClaimMode.Open, claimMode(claim(status = "la"), inv))
        assertEquals(ClaimMode.Settled, claimMode(claim(), inv.copy(status = "paid", remainingAmount = 0)))
        assertEquals(ClaimMode.InvoiceVoid, claimMode(claim(), inv.copy(status = "void", remainingAmount = 0)))
        assertEquals(ClaimMode.Carried, claimMode(claim(), inv.copy(remainingAmount = 0, carriedAmount = 600_000)))
        // Đã chuyển một phần, phần còn lại vẫn thu ở đây.
        assertEquals(ClaimMode.Open, claimMode(claim(), inv.copy(remainingAmount = 200_000, carriedAmount = 400_000)))
        assertEquals(ClaimMode.Confirmed, claimMode(claim(status = "confirmed"), inv.copy(status = "void")))
        assertEquals(ClaimMode.Rejected, claimMode(claim(status = "rejected"), inv))
    }

    @Test
    fun `D8 dien san so nho hon giua khai va con no`() {
        assertEquals(listOf(400_000L, 600_000L, 600_000L), listOf(400_000L, 600_000L, 1_100_000L).map { form(it).amount })
        assertEquals(CLAIMED_ON, form(1).paidOn)
    }

    @Test
    fun `D8 ngay thu la ngay bao theo mui gio tenant, trong khoang cho phep`() {
        fun at(createdAt: String, issuedAt: String? = null) = claimForm(claim().copy(createdAt = createdAt), inv.copy(issuedAt = issuedAt), TODAY, VN).paidOn
        // 23:30 ngày 5 UTC = 06:30 ngày 6 giờ Việt Nam.
        assertEquals(LocalDate.of(2026, 12, 6), at("2026-12-05T23:30:00Z"))
        assertEquals(LocalDate.of(2026, 12, 6), at("2026-12-05T10:00:00Z", issuedAt = "2026-12-06T01:00:00Z"))
        // Đồng hồ máy chậm hơn server: không vượt hôm nay.
        assertEquals(TODAY, at("2026-12-08T10:00:00Z"))
        assertEquals(TODAY, at("sai"))
    }

    @Test
    fun `no doi thi tinh lai so dien san, so da sua tay thi giu`() {
        val c = claim(amount = 600_000)
        val less = inv.copy(remainingAmount = 200_000)
        assertEquals("200000", rebaseClaim(form(600_000), c, less).typed)
        assertEquals("600000", rebaseClaim(rebaseClaim(form(600_000), c, less), c, inv).typed)
        assertEquals("500000", rebaseClaim(form(600_000).copy(typed = "500000"), c, less).typed)
        // Số server vừa chê đã được thay.
        assertTrue(rebaseClaim(form(600_000).copy(rejected = RecordField.entries.toSet()), c, less).rejected == setOf(RecordField.PaidOn, RecordField.Note))
    }

    @Test
    fun `D9 khai dung hoac thieu thi khong co banner`() {
        listOf(400_000L, 600_000L).forEach { assertNull(claimBanner(form(it), withOther, it)) }
    }

    @Test
    fun `L14 khai thua, het hoa don khac thi bao ngay va cho sua so`() {
        assertEquals(ClaimBanner.Overclaimed(1_100_000, 500_000), claimBanner(form(1_100_000), alone, 1_100_000))
        val typed = form(1_100_000).copy(typed = "1100000")
        assertEquals(ClaimBanner.Record(RecordBanner.Over(500_000)), claimBanner(typed, alone, 1_100_000))
        assertNull(claimBanner(form(1_100_000).copy(typed = "500000"), alone, 1_100_000))
    }

    @Test
    fun `L14a con hoa don khac thi bao ngay phai tach, ke ca khi o con so dien san`() {
        assertEquals(ClaimBanner.SplitOther(600_000), claimBanner(form(1_100_000), withOther, 1_100_000))
        assertEquals(ClaimBanner.SplitOther(600_000), claimBanner(form(600_000).copy(typed = "1100000"), withOther, 600_000))
        assertTrue(recordHasProblem(form(1_100_000).copy(typed = "1100000"), withOther))
        assertFalse(recordHasProblem(form(1_100_000), withOther))
    }

    @Test
    fun `L14b da chuyen mot phan no sang ky sau`() {
        val carried = inv.copy(totalAmount = 1_000_000, carriedAmount = 400_000)
        val debt = debt(net = 1_000_000, invoices = listOf(carried, debtInvoice("i2", remaining = 400_000)))
        assertEquals(ClaimBanner.SplitCarried(600_000), claimBanner(form(1_000_000, carried), debt, 1_000_000))
    }
}

/** T11c: luồng. */
@OptIn(ExperimentalCoroutinesApi::class)
class TransferClaimViewModelTest {
    private val images = FakeImages()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open(api: FakeTransferClaimApi, claimId: String? = null): TransferClaimViewModel =
        TransferClaimViewModel(api, images, "i0", claimId, TestClock(), CLOSE).also {
            it.refresh()
            advanceUntilIdle()
        }

    private fun TestScope.confirm(vm: TransferClaimViewModel) {
        vm.askConfirm()
        assertTrue(vm.state.value.confirming)
        vm.confirm()
        advanceUntilIdle()
    }

    private fun TestScope.reject(vm: TransferClaimViewModel, reason: String = "Chưa thấy tiền") {
        vm.askReject()
        vm.setRejectReason(reason)
        vm.reject()
        advanceUntilIdle()
    }

    private val TransferClaimViewModel.now get() = state.value

    @Test
    fun `TC-4 xac nhan du gui dung so va ngay dang thay`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        assertEquals("1200000", vm.now.form?.typed)
        confirm(vm)
        assertEquals(ResolveClaimRequest("confirm", amount = 1_200_000, paidOn = "2026-12-06"), api.calls.single().third)
        assertEquals(ClaimDone.Confirmed(1_200_000, studying = true), vm.now.done)
    }

    @Test
    fun `TC-5 sua so va ngay roi xac nhan, ngay ngoai khoang bi bo qua`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        vm.setAmount("1.000.000")
        vm.setPaidOn(LocalDate.of(2026, 11, 30))
        vm.setPaidOn(LocalDate.of(2026, 12, 8))
        assertEquals(CLAIMED_ON, vm.now.form?.paidOn)
        vm.setPaidOn(LocalDate.of(2026, 12, 1))
        confirm(vm)
        assertEquals(ResolveClaimRequest("confirm", amount = 1_000_000, paidOn = "2026-12-01"), api.calls.single().third)
        assertEquals(200_000, api.bill.remainingAmount)
    }

    @Test
    fun `co sua so, ngay hay ly do moi la chua luu, gui xong thi het`() = runTest {
        val vm = open(FakeTransferClaimApi())
        assertFalse(vm.hasUnsavedChanges())
        vm.setPaidOn(LocalDate.of(2026, 12, 1))
        assertTrue(vm.hasUnsavedChanges())
        vm.setPaidOn(CLAIMED_ON)
        assertFalse(vm.hasUnsavedChanges())
        vm.askReject()
        vm.setRejectReason("Chưa thấy tiền")
        assertTrue(vm.hasUnsavedChanges())
        vm.setRejectReason("")
        vm.dismissReject()
        vm.setAmount("1000000")
        assertTrue(vm.hasUnsavedChanges())
        confirm(vm)
        assertFalse(vm.hasUnsavedChanges())
    }

    @Test
    fun `TC-6 so sai thi khong mo hop xac nhan, khong gui`() = runTest {
        val api = FakeTransferClaimApi(claimed = 2_000_000, other = 300_000)
        val vm = open(api)
        vm.setAmount("")
        vm.askConfirm()
        assertTrue(vm.now.form!!.missing)
        vm.setAmount("2000000")
        vm.askConfirm()
        assertFalse(vm.now.confirming)
        vm.confirm()
        advanceUntilIdle()
        assertTrue(api.calls.isEmpty())
    }

    @Test
    fun `TC-6 khai thua, het hoa don khac thi tu nhap so thua duoc`() = runTest {
        val api = FakeTransferClaimApi(claimed = 1_700_000)
        val vm = open(api)
        assertEquals("1200000", vm.now.form?.typed)
        vm.setAmount("1700000")
        confirm(vm)
        assertEquals(1_700_000L, api.calls.single().third.amount)
    }

    @Test
    fun `TC-7 chua nhan duoc bat co ly do, dong sheet giu chu dang go`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        reject(vm, "   ")
        assertEquals(FieldProblem.Required, vm.now.reasonProblem)
        vm.setRejectReason("a".repeat(301))
        vm.reject()
        assertEquals(FieldProblem.TooLong, vm.now.reasonProblem)
        assertTrue(api.calls.isEmpty())
        vm.setRejectReason("đang gõ")
        vm.dismissReject()
        assertEquals("đang gõ", vm.now.rejectReason)
        reject(vm, " Chưa thấy tiền ")
        assertEquals(ResolveClaimRequest("reject", reason = "Chưa thấy tiền"), api.calls.single().third)
        assertEquals(ClaimDone.Rejected(studying = true), vm.now.done)
        assertFalse(vm.now.rejecting)
    }

    @Test
    fun `TC-8 mat phan hoi thi tai lai, hien ket qua that, khong bao thanh cong`() = runTest {
        for (lost in listOf(ApiError.Timeout, ApiError.Network, ApiError.Http("INTERNAL", 500), IOException("đứt"), SerializationException("lạ"), ApiError.Http("", 403))) {
            val api = FakeTransferClaimApi().apply { lostWith = lost }
            val vm = open(api)
            vm.setAmount("1000000")
            confirm(vm)
            assertEquals("$lost", ClaimMode.Confirmed, vm.now.data?.mode)
            assertEquals("$lost", 1_000_000L, vm.now.data?.payment?.amount)
            assertNull("$lost", vm.now.done)
            assertNull("$lost", vm.now.error)
            assertEquals("$lost", 1, api.calls.size)
        }
    }

    @Test
    fun `TC-8 mat phan hoi khi tu choi thi hien da tu choi va dong sheet`() = runTest {
        val api = FakeTransferClaimApi().apply { lostWith = ApiError.Timeout }
        val vm = open(api)
        reject(vm)
        assertEquals(ClaimMode.Rejected, vm.now.data?.mode)
        assertEquals("Chưa thấy tiền", vm.now.data?.claim?.rejectReason)
        assertFalse(vm.now.rejecting)
        assertNull(vm.now.done)
    }

    @Test
    fun `TC-18 tai lai thay con cho thi giu noi dung, gui lai dung khoa, doi so thi khoa moi`() = runTest {
        val api = FakeTransferClaimApi().apply { errors += listOf(ApiError.Timeout, ApiError.Timeout) }
        val vm = open(api)
        vm.setAmount("1000000")
        confirm(vm)
        assertEquals(ClaimError.StillPending, vm.now.error)
        assertEquals("1000000", vm.now.form?.typed)
        confirm(vm)
        vm.setAmount("900000")
        assertNull(vm.now.error)
        confirm(vm)
        val keys = api.calls.map { it.second }
        assertEquals(keys[0], keys[1])
        assertNotEquals(keys[1], keys[2])
        assertEquals(ClaimDone.Confirmed(900_000, studying = true), vm.now.done)
    }

    @Test
    fun `TC-18 con cho thi doi duoc quyet dinh`() = runTest {
        val api = FakeTransferClaimApi().apply { errors += ApiError.Timeout }
        val vm = open(api)
        confirm(vm)
        reject(vm)
        assertEquals(ClaimDone.Rejected(studying = true), vm.now.done)
    }

    @Test
    fun `TC-18 tai lai cung loi thi chi con Tai lai`() = runTest {
        val api = FakeTransferClaimApi().apply { lostWith = ApiError.Timeout }
        val vm = open(api)
        vm.askConfirm()
        api.fail = ApiError.Network
        vm.confirm()
        advanceUntilIdle()
        assertTrue(vm.now.unsure)
        // Khóa mọi thứ, kể cả đổi quyết định.
        vm.setAmount("1")
        vm.askConfirm()
        vm.askReject()
        assertEquals("1200000", vm.now.form?.typed)
        assertFalse(vm.now.confirming || vm.now.rejecting)
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.now.unsure)
        api.fail = null
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.now.unsure)
        assertEquals(ClaimMode.Confirmed, vm.now.data?.mode)
        assertEquals(1, api.calls.size)
    }

    @Test
    fun `sheet dang mo ma chua ro va tai lai loi thi dong sheet`() = runTest {
        val api = FakeTransferClaimApi().apply { errors += ApiError.Timeout }
        val vm = open(api)
        vm.askReject()
        vm.setRejectReason("Lý do")
        api.fail = ApiError.Network
        vm.reject()
        advanceUntilIdle()
        assertTrue(vm.now.unsure)
        assertFalse(vm.now.rejecting)
        api.fail = null
        vm.refresh()
        advanceUntilIdle()
        assertEquals(ClaimError.StillPending, vm.now.error)
        assertEquals("Lý do", vm.now.rejectReason)
    }

    @Test
    fun `2xx ma trang thai khac quyet dinh thi khong bao thanh cong`() = runTest {
        val api = object : TransferClaimApi by FakeTransferClaimApi() {
            override suspend fun resolve(claimId: String, key: String, body: ResolveClaimRequest) = ResolveClaimResultDto(ResolvedClaimDto("la"))
        }
        val vm = TransferClaimViewModel(api, images, "i0", null, TestClock(), CLOSE)
        vm.refresh()
        advanceUntilIdle()
        confirm(vm)
        assertNull(vm.now.done)
        assertEquals(ClaimError.StillPending, vm.now.error)
    }

    @Test
    fun `TC-9 may khac xu ly truoc thi hien so da ghi, khong phai so khai`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        api.apply("c1", ResolveClaimRequest("confirm", amount = 700_000, paidOn = "2026-12-05"))
        confirm(vm)
        assertEquals(ClaimMode.Confirmed, vm.now.data?.mode)
        assertEquals(700_000L, vm.now.data?.payment?.amount)
        assertNull(vm.now.error)
        assertNull(vm.now.done)
        assertEquals(1, api.payments.size)
    }

    @Test
    fun `D16 khoan thu da huy va khoan thu chua tai duoc`() = runTest {
        val api = FakeTransferClaimApi()
        api.apply("c1", ResolveClaimRequest("confirm", amount = 700_000, paidOn = "2026-12-05"))
        api.payments = api.payments.map { it.copy(voidedAt = "2026-12-07T03:00:00Z") }
        assertEquals("2026-12-07T03:00:00Z", open(api).now.data?.payment?.voidedAt)
        api.paymentsFail = ApiError.Network
        val vm = open(api)
        assertEquals(ClaimMode.Confirmed, vm.now.data?.mode)
        assertNull(vm.now.data?.payment)
        api.paymentsFail = null
        vm.refresh()
        advanceUntilIdle()
        assertEquals(700_000L, vm.now.data?.payment?.amount)
    }

    @Test
    fun `TC-10 INVOICE_NOT_PAYABLE thi sang Dong lan bao`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        api.bill = api.bill.copy(status = "paid", paidAmount = 1_200_000, remainingAmount = 0)
        confirm(vm)
        assertEquals(ClaimMode.Settled, vm.now.data?.mode)
        assertEquals(CLOSE, vm.now.closeReason)
        vm.close()
        vm.setCloseReason("")
        vm.askClose()
        assertEquals(FieldProblem.Required, vm.now.reasonProblem)
        vm.setCloseReason("Đã đủ")
        vm.askClose()
        vm.close()
        advanceUntilIdle()
        assertEquals(ResolveClaimRequest("reject", reason = "Đã đủ"), api.calls.last().third)
        assertEquals(2, api.calls.size)
        assertEquals(ClaimDone.Closed, vm.now.done)
        assertTrue(api.payments.isEmpty())
    }

    @Test
    fun `D18 hoa don da huy thi khong xu ly duoc`() = runTest {
        val api = FakeTransferClaimApi().apply { bill = bill.copy(status = "void", remainingAmount = 0) }
        val vm = open(api)
        assertEquals(ClaimMode.InvoiceVoid, vm.now.data?.mode)
        vm.askConfirm()
        vm.askReject()
        vm.askClose()
        assertFalse(vm.now.confirming || vm.now.rejecting || vm.now.closing)
    }

    @Test
    fun `TC-17 chua tai duoc cong no thi khoa Xac nhan, van cho Chua nhan duoc`() = runTest {
        val api = FakeTransferClaimApi().apply { debtFail = ApiError.Network }
        val vm = open(api)
        assertFalse(vm.now.canConfirm)
        vm.askConfirm()
        assertFalse(vm.now.confirming)
        api.debtFail = null
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.now.canConfirm)
        api.debtFail = ApiError.Network
        vm.refresh()
        advanceUntilIdle()
        reject(vm)
        // Không biết còn học không thì không hứa báo lại được.
        assertEquals(ClaimDone.Rejected(studying = false), vm.now.done)
    }

    @Test
    fun `TC-20 hoc sinh da nghi thi khong hua bien nhan`() = runTest {
        val vm = open(FakeTransferClaimApi().apply { classes = emptyList() })
        confirm(vm)
        assertEquals(ClaimDone.Confirmed(1_200_000, studying = false), vm.now.done)
    }

    @Test
    fun `TC-19 bam hai lan chi gui mot, dang gui thi khoa het`() = runTest {
        val api = FakeTransferClaimApi().apply { sendGate = CompletableDeferred() }
        val vm = open(api)
        vm.askConfirm()
        vm.confirm()
        vm.confirm()
        advanceUntilIdle()
        vm.askConfirm()
        vm.askReject()
        vm.setAmount("5")
        vm.refresh()
        advanceUntilIdle()
        assertEquals(ClaimDecision.Confirm, vm.now.sending)
        assertEquals("1200000", vm.now.form?.typed)
        assertFalse(vm.now.confirming || vm.now.rejecting)
        api.sendGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, api.calls.size)
    }

    @Test
    fun `TC-19 mat mang truoc khi gui thi bao ngay, khong tai lai`() = runTest {
        val api = FakeTransferClaimApi().apply { errors += ConnectException() }
        val vm = open(api)
        confirm(vm)
        assertEquals(ClaimError.Offline, vm.now.error)
        assertFalse(vm.now.unsure)
        confirm(vm)
        assertEquals(1, api.calls.map { it.second }.toSet().size)
        assertEquals(ClaimDone.Confirmed(1_200_000, studying = true), vm.now.done)
    }

    @Test
    fun `loi server chac chan chua ghi thi bao tai cho`() = runTest {
        fun invalid(field: String) = ApiError.Http("VALIDATION_FAILED", 422, errors = JsonObject(mapOf(field to JsonArray(listOf(JsonPrimitive("sai"))))))
        val api = FakeTransferClaimApi().apply {
            errors += listOf(ApiError.Http("RATE_LIMITED", 429), ApiError.Http("LA", 400), ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409), invalid("paidOn"))
        }
        val vm = open(api)
        for (expected in listOf(ClaimError.RateLimited, ClaimError.Generic, ClaimError.InProgress)) {
            confirm(vm)
            assertEquals(expected, vm.now.error)
        }
        confirm(vm)
        assertEquals(setOf(RecordField.PaidOn), vm.now.form?.rejected)
        vm.askConfirm()
        assertFalse(vm.now.confirming)
        vm.setPaidOn(TODAY)
        api.errors += invalid("reason")
        reject(vm)
        assertEquals(FieldProblem.Invalid, vm.now.reasonProblem)
        assertTrue(vm.now.rejecting)
    }

    @Test
    fun `tai loi, khong tim thay, tai lai duoc`() = runTest {
        val api = FakeTransferClaimApi().apply { fail = ApiError.Network }
        val vm = open(api)
        assertTrue(vm.now.failed)
        api.fail = null
        vm.refresh()
        advanceUntilIdle()
        assertEquals("c1", vm.now.data?.claim?.id)
        assertTrue(open(api, "la").now.notFound)
        api.claims = emptyList()
        assertTrue(open(api).now.notFound)
        api.fail = ApiError.Http("NOT_FOUND", 404)
        assertTrue(open(api).now.notFound)
    }

    @Test
    fun `lam moi loi thi giu du lieu nhung khoa Xac nhan`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        api.fail = ApiError.Network
        vm.refresh()
        advanceUntilIdle()
        assertEquals("c1", vm.now.data?.claim?.id)
        assertFalse(vm.now.canConfirm)
    }

    @Test
    fun `ghim lan bao dang xem, khong nhay sang lan moi hon`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        api.apply("c1", ResolveClaimRequest("reject", reason = "Ở máy khác"))
        api.claims = listOf(claim("c2")) + api.claims
        vm.refresh()
        advanceUntilIdle()
        assertEquals("c1", vm.now.data?.claim?.id)
        assertEquals("c2", open(api).now.data?.claim?.id)
    }

    @Test
    fun `luot tai cu ve muon khong ghi de ket qua xu ly`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        api.gate = CompletableDeferred()
        api.sendGate = CompletableDeferred()
        vm.refresh()
        advanceUntilIdle()
        reject(vm)
        // Lượt cũ về lúc đang gửi: không được mở khóa nút.
        api.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(ClaimDecision.Reject, vm.now.sending)
        api.sendGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(ClaimDone.Rejected(studying = true), vm.now.done)
        assertFalse(vm.now.loading)
    }

    @Test
    fun `so con no doi khi tai lai thi giu so dang nhap va bao`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        vm.setAmount("1000000")
        api.bill = api.bill.copy(paidAmount = 400_000, remainingAmount = 800_000)
        vm.refresh()
        advanceUntilIdle()
        val s = vm.now
        assertEquals("1000000", s.form?.typed)
        val banner = claimBanner(s.form!!, s.data!!.debt!!, s.data!!.claim.amount)
        assertEquals(ClaimBanner.Record(RecordBanner.Changed(1_200_000, 800_000, 200_000)), banner)
    }

    @Test
    fun `so con no doi ma o tien chua sua thi dien lai`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        api.bill = api.bill.copy(paidAmount = 400_000, remainingAmount = 800_000)
        vm.refresh()
        advanceUntilIdle()
        assertEquals("800000", vm.now.form?.typed)
    }

    @Test
    fun `lan bao tai sau cong no nen luon moi nhat`() = runTest {
        val api = FakeTransferClaimApi().apply { debtGate = CompletableDeferred() }
        val vm = open(api)
        api.apply("c1", ResolveClaimRequest("reject", reason = "Ở máy khác"))
        api.debtGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(ClaimMode.Rejected, vm.now.data?.mode)
    }

    @Test
    fun `tung gui chua ro thi mat mang lan sau van la chua ro`() = runTest {
        val api = FakeTransferClaimApi().apply { errors += listOf(ApiError.Timeout, ConnectException()) }
        val vm = open(api)
        confirm(vm)
        assertEquals(ClaimError.StillPending, vm.now.error)
        vm.askConfirm()
        api.fail = ApiError.Network
        vm.confirm()
        advanceUntilIdle()
        assertTrue(vm.now.unsure)
        assertTrue("chưa rõ kết quả thì rời màn phải hỏi", vm.hasUnsavedChanges())
        assertNull(vm.now.error)
        // Lệnh đầu tới server muộn: tải lại thấy kết quả thật.
        api.apply("c1", api.calls.first().third)
        api.fail = null
        vm.refresh()
        advanceUntilIdle()
        assertEquals(ClaimMode.Confirmed, vm.now.data?.mode)
    }

    @Test
    fun `no da chuyen sang ky sau thi dong lan bao voi ly do tu nhap`() = runTest {
        val api = FakeTransferClaimApi().apply { bill = bill.copy(remainingAmount = 0, carriedAmount = 1_200_000) }
        val vm = open(api)
        assertEquals(ClaimMode.Carried, vm.now.data?.mode)
        assertEquals("", vm.now.closeReason)
        assertFalse(vm.hasUnsavedChanges())
        vm.askClose()
        assertEquals(FieldProblem.Required, vm.now.reasonProblem)
        vm.setCloseReason("Đã chuyển sang kỳ sau")
        assertTrue(vm.hasUnsavedChanges())
        vm.askClose()
        vm.close()
        advanceUntilIdle()
        assertEquals(ResolveClaimRequest("reject", reason = "Đã chuyển sang kỳ sau"), api.calls.single().third)
        assertEquals(ClaimDone.Closed, vm.now.done)
    }

    @Test
    fun `INVOICE_NOT_PAYABLE vi vua chuyen no thi khong noi da thu du`() = runTest {
        val api = FakeTransferClaimApi()
        val vm = open(api)
        api.bill = api.bill.copy(remainingAmount = 0, carriedAmount = 1_200_000)
        confirm(vm)
        assertEquals(ClaimMode.Carried, vm.now.data?.mode)
        assertEquals("", vm.now.closeReason)
    }

    @Test
    fun `TC-3 anh loi van xu ly duoc, tai lai duoc`() = runTest {
        for (e in listOf(StorageRejected(404), ApiError.Network, IOException("HEIC hỏng"), IllegalArgumentException())) {
            images.errors += e
            val vm = open(FakeTransferClaimApi())
            assertEquals(ReceiptPhoto.Failed, vm.now.photo)
            assertTrue(vm.now.canConfirm)
            vm.loadPhoto()
            advanceUntilIdle()
            assertTrue(vm.now.photo is ReceiptPhoto.Ready)
        }
        val calls = images.calls.size
        open(FakeTransferClaimApi()).refresh()
        advanceUntilIdle()
        assertEquals("làm mới không tải lại ảnh", calls + 1, images.calls.size)
    }
}
