package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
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
import vn.dayhoc.app.core.network.ApiError

/** T10a: luật (cùng ca với `InvoiceDetailRulesTests` bên iOS). */
class InvoiceDetailRulesTest {
    private val inv = detailInvoice()

    @Test
    fun `nhom dong theo khoi, giu thu tu, loai la vao khoi khac`() {
        val lines = listOf(
            line("m", "monthly", 1_000_000),
            line("s1", "session", 200_000),
            line("d", "discount", -50_000),
            line("c", "carry_over", 300_000),
            line("x", "something_new", 10_000),
            line("s2", "session", 200_000),
            line("a", "manual_adjustment", -100_000),
            line("p", "prev_adjustment", 20_000),
            line("u", "surcharge", 40_000),
            line("k", "course_installment", 500_000),
        )
        val g = groupLines(lines)
        assertEquals(listOf("s1", "s2"), g.sessions.map { it.id })
        assertEquals(listOf("m", "c", "x", "k"), g.other.map { it.id })
        assertEquals(listOf("d", "a", "p", "u"), g.adjustments.map { it.id })
    }

    @Test
    fun `xem them buoi`() {
        val sessions = groupLines(inv.lines).sessions
        assertEquals(5, visibleSessions(sessions, expanded = false).size)
        assertEquals(2, hiddenSessions(sessions, expanded = false))
        assertEquals(7, visibleSessions(sessions, expanded = true).size)
        assertEquals(0, hiddenSessions(sessions, expanded = true))
        assertEquals(0, hiddenSessions(sessions.take(3), expanded = false))
    }

    @Test
    fun `ly do buoi khong tinh`() {
        fun nc(reason: String?, charged: Boolean = false, kind: String = "session") = notCharged(line("x", kind, 0, charged, reason))
        assertEquals(NotCharged.Excused, nc("excused_not_charged"))
        assertEquals(NotCharged.Unexcused, nc("unexcused_not_charged"))
        assertEquals(NotCharged.Cancelled, nc("cancelled"))
        assertEquals(NotCharged.Makeup, nc("makeup"))
        assertEquals(NotCharged.NotMarked, nc("not_marked"))
        assertNull(nc(null, charged = true))
        assertNull(nc("excused_not_charged", charged = true))
        assertNull(nc("excused_not_charged", kind = "monthly"))
        assertNull(nc("unknown_reason"))
    }

    @Test
    fun `nhan va phu de dong`() {
        // Nợ (dương) hay trả thừa (âm) kỳ trước: tiêu đề là mô tả của server, không gắn nhãn.
        listOf("Nợ kỳ trước" to 300_000L, "Trả thừa kỳ trước" to -100_000L).forEach { (text, amount) ->
            val carry = line("c", "carry_over", amount).copy(description = text)
            assertNull(lineLabel(carry, inv))
            assertEquals(emptyList<String>(), lineSubtitleParts(carry, inv))
        }
        assertEquals(LineLabel.PrevAdjustment, lineLabel(line("p", "prev_adjustment", 1), inv))
        val installment = line("k", "course_installment", 500_000, cls = "Toán 9A")
        assertNull(lineLabel(installment, inv))
        assertEquals(listOf("Toán 9A"), lineSubtitleParts(installment, inv))
        val course = inv.copy(installmentNo = 2, installmentCount = 6)
        assertEquals(LineLabel.Installment, lineLabel(installment, course))
        assertEquals(listOf("Dòng k", "Toán 9A"), lineSubtitleParts(installment, course))
        val adj = line("a", "manual_adjustment", -100_000, reason = "Học bổng")
        assertNull(lineLabel(adj, inv))
        assertEquals(listOf("Học bổng"), lineSubtitleParts(adj, inv))
        assertEquals(emptyList<String>(), lineSubtitleParts(line("u", "surcharge", 40_000, reason = " "), inv))
    }

    @Test
    fun `dong tien theo trang thai`() {
        assertEquals(listOf(MoneyRow.Total to 1_200_000L), moneyRows(inv))
        assertEquals(listOf(MoneyRow.Total to 1_200_000L), moneyRows(detailInvoice(status = "void")))
        assertEquals(
            listOf(MoneyRow.Total to 1_200_000L, MoneyRow.Paid to 500_000L, MoneyRow.Remaining to 700_000L),
            moneyRows(detailInvoice(status = "partially_paid", paid = 500_000)),
        )
        val carried = detailInvoice(status = "issued").copy(carriedAmount = 1_200_000, remainingAmount = 0)
        assertEquals(
            listOf(MoneyRow.Total to 1_200_000L, MoneyRow.Paid to 0L, MoneyRow.Remaining to 0L, MoneyRow.Carried to 1_200_000L),
            moneyRows(carried),
        )
    }

    @Test
    fun `dieu chinh chi o ban nhap, toi da 20 dong`() {
        assertTrue(showAdjust(inv))
        assertTrue(canAdjust(inv))
        assertFalse(adjustLimitReached(inv))
        val adjustments = (1..19).map { line("a$it", "manual_adjustment", -1_000) } + line("u", "surcharge", 1_000) + line("d", "discount", -1_000)
        val full = inv.copy(lines = inv.lines + adjustments)
        assertEquals(20, adjustmentCount(full))
        assertTrue(showAdjust(full))
        assertTrue(adjustLimitReached(full))
        assertFalse(canAdjust(full))
        assertEquals(19, adjustmentCount(inv.copy(lines = inv.lines + adjustments.drop(1))))
        assertFalse(showAdjust(detailInvoice(status = "issued")))
        assertFalse(canAdjust(detailInvoice(status = "issued")))
        assertFalse(adjustLimitReached(detailInvoice(status = "issued", lines = full.lines)))
    }

    @Test
    fun `huy hoa don theo trang thai`() {
        assertEquals(VoidAction.Hidden, voidAction(inv))
        assertEquals(VoidAction.Enabled, voidAction(detailInvoice(status = "issued")))
        assertEquals(VoidAction.PaymentsFirst, voidAction(detailInvoice(status = "partially_paid", paid = 500_000)))
        assertEquals(VoidAction.PaymentsFirst, voidAction(detailInvoice(status = "pending_confirmation", paid = 500_000)))
        assertEquals(VoidAction.Hidden, voidAction(detailInvoice(status = "pending_confirmation")))
        assertEquals(VoidAction.Hidden, voidAction(detailInvoice(status = "paid", paid = 1_200_000)))
        assertEquals(VoidAction.Hidden, voidAction(detailInvoice(status = "void")))
        assertEquals(VoidAction.Hidden, voidAction(detailInvoice(status = "issued").copy(carriedAmount = 100_000)))
        assertEquals(VoidAction.Hidden, voidAction(detailInvoice(status = "issued", lines = listOf(line("c", "carry_over", 100_000)))))
    }

    @Test
    fun `kiem tra o nhap dieu chinh`() {
        assertEquals(
            mapOf(AdjustField.Amount to FieldProblem.Required, AdjustField.Description to FieldProblem.Required, AdjustField.Reason to FieldProblem.Required),
            adjustProblems("", " ", ""),
        )
        assertEquals(mapOf(AdjustField.Amount to FieldProblem.Required), adjustProblems("0", "Mô tả", "Lý do"))
        assertEquals(mapOf(AdjustField.Amount to FieldProblem.TooLong), adjustProblems("1000000001", "Mô tả", "Lý do"))
        assertEquals(emptyMap<AdjustField, FieldProblem>(), adjustProblems("1000000000", "Mô tả", "Lý do"))
        assertEquals(mapOf(AdjustField.Description to FieldProblem.TooLong), adjustProblems("100000", "a".repeat(201), "Lý do"))
        assertEquals(mapOf(AdjustField.Reason to FieldProblem.TooLong), adjustProblems("100000", "Mô tả", "a".repeat(301)))
        // Đếm UTF-16 như server: emoji = 2 đơn vị.
        assertEquals(emptyMap<AdjustField, FieldProblem>(), adjustProblems("100000", "😀".repeat(100), "Lý do"))
        assertEquals(mapOf(AdjustField.Description to FieldProblem.TooLong), adjustProblems("100000", "😀".repeat(101), "Lý do"))
        // Khoảng trắng hai đầu không tính.
        assertEquals(emptyMap<AdjustField, FieldProblem>(), adjustProblems("100000", "  " + "a".repeat(200) + "  ", "Lý do"))
        assertEquals(100_000L, parseAmount("100.000"))
        assertNull(parseAmount(""))
    }

    @Test
    fun `body dieu chinh va huy`() {
        assertEquals(
            AdjustmentRequest(-100_000, "Giảm học phí", "Giảm trừ anh chị em", "manual_adjustment"),
            adjustmentRequest(AdjustType.Discount, 100_000, " Giảm học phí ", " Giảm trừ anh chị em "),
        )
        assertEquals(
            AdjustmentRequest(50_000, "Tài liệu", "Phụ thu tài liệu", "surcharge"),
            adjustmentRequest(AdjustType.Surcharge, 50_000, "Tài liệu", "Phụ thu tài liệu"),
        )
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(
            """{"amount":-100000,"description":"Giảm","adjustmentReason":"Học bổng","kind":"manual_adjustment"}""",
            json.encodeToString(AdjustmentRequest.serializer(), adjustmentRequest(AdjustType.Discount, 100_000, "Giảm", "Học bổng")),
        )
        assertEquals("""{"reason":"Sai số buổi"}""", json.encodeToString(VoidRequest.serializer(), VoidRequest("Sai số buổi")))
    }

    @Test
    fun `loi ghi hoa don`() {
        assertEquals(InvoiceWriteError.Network, invoiceWriteError(ApiError.Network))
        assertEquals(InvoiceWriteError.Network, invoiceWriteError(ApiError.Timeout))
        assertEquals(InvoiceWriteError.Network, invoiceWriteError(ApiError.Http("", 502)))
        assertEquals(InvoiceWriteError.Immutable, invoiceWriteError(ApiError.Http("INVOICE_IMMUTABLE", 409)))
        assertEquals(InvoiceWriteError.Stale, invoiceWriteError(ApiError.Http("CONFLICT_STALE", 409)))
        assertEquals(InvoiceWriteError.InProgress, invoiceWriteError(ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409)))
        assertEquals(InvoiceWriteError.Validation, invoiceWriteError(ApiError.Http("VALIDATION_FAILED", 422)))
        assertEquals(InvoiceWriteError.RateLimited, invoiceWriteError(ApiError.Http("RATE_LIMITED", 429)))
        assertEquals(InvoiceWriteError.NotFound, invoiceWriteError(ApiError.Http("NOT_FOUND", 404)))
        assertEquals(InvoiceWriteError.Generic, invoiceWriteError(ApiError.Http("IDEMPOTENCY_KEY_REUSED", 422)))
        assertEquals(InvoiceWriteError.Network, invoiceWriteError(ApiError.InvalidResponse))
    }

    @Test
    fun `loi theo truong cua 422`() {
        val msg = JsonArray(listOf(JsonPrimitive("x")))
        val e = ApiError.Http("VALIDATION_FAILED", 422, errors = JsonObject(mapOf("amount" to msg, "adjustmentReason" to msg, "other" to msg)))
        assertEquals(mapOf(AdjustField.Amount to FieldProblem.Invalid, AdjustField.Reason to FieldProblem.Invalid), adjustFieldErrors(e))
        assertEquals(emptyMap<AdjustField, FieldProblem>(), adjustFieldErrors(ApiError.Network))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class InvoiceDetailViewModelTest {
    private val api = FakeFeesApi()
    private val changed = mutableListOf<String>()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = InvoiceDetailViewModel(api, "i0") { changed += it.id }

    private fun InvoiceDetailViewModel.fill(amount: String = "100000", description: String = "Giảm học phí", reason: String = "Học bổng") {
        setAmount(amount)
        setDescription(description)
        setReason(reason)
    }

    @Test
    fun `tai hoa don, 404 va loi`() = runTest {
        val ok = vm()
        advanceUntilIdle()
        assertEquals("i0", ok.state.value.invoice?.id)
        assertFalse(ok.state.value.loading)
        api.failInvoice = ApiError.Http("NOT_FOUND", 404)
        val missing = vm()
        advanceUntilIdle()
        assertTrue(missing.state.value.notFound)
        api.failInvoice = ApiError.Network
        val failed = vm()
        advanceUntilIdle()
        assertTrue(failed.state.value.failed)
    }

    @Test
    fun `giam tru thanh cong thi cap nhat, bao, bao T10`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.openAdjust(AdjustType.Discount)
        vm.fill()
        vm.saveAdjust()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(listOf(AdjustmentRequest(-100_000, "Giảm học phí", "Học bổng", "manual_adjustment")), api.adjustBodies)
        assertEquals(1_100_000L, s.invoice?.totalAmount)
        assertNull(s.adjusting)
        assertEquals(InvoiceNotice.Adjusted, s.notice)
        assertEquals(listOf("i0"), changed)
    }

    @Test
    fun `phu thu gui surcharge so duong, chip goi y dien ly do va mo ta`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.openAdjust(AdjustType.Surcharge)
        vm.setAmount("50.000")
        vm.pickSuggestion("Phụ thu tài liệu")
        assertEquals("Phụ thu tài liệu", vm.state.value.description)
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(AdjustmentRequest(50_000, "Phụ thu tài liệu", "Phụ thu tài liệu", "surcharge"), api.adjustBodies.single())
    }

    @Test
    fun `dan so tien co phan le hoac qua dai`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.openAdjust(AdjustType.Discount)
        vm.pickSuggestion("Giảm học phí")
        vm.setAmount("10000000000")
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(mapOf(AdjustField.Amount to FieldProblem.TooLong), vm.state.value.problems)
        assertTrue(api.adjustBodies.isEmpty())
        vm.setAmount("500.000,00")
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(-500_000L, api.adjustBodies.single().amount)
    }

    @Test
    fun `o nhap sai thi khong goi API`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.openAdjust(AdjustType.Discount)
        vm.saveAdjust()
        advanceUntilIdle()
        assertTrue(api.adjustBodies.isEmpty())
        assertEquals(setOf(AdjustField.Amount, AdjustField.Description, AdjustField.Reason), vm.state.value.problems.keys)
        vm.setAmount("5")
        assertFalse(AdjustField.Amount in vm.state.value.problems)
    }

    @Test
    fun `hoa don da gui thi dong sheet, bao va tai lai`() = runTest {
        api.adjustQueue += ApiError.Http("INVOICE_IMMUTABLE", 409)
        val vm = vm()
        advanceUntilIdle()
        vm.openAdjust(AdjustType.Discount)
        vm.fill()
        vm.saveAdjust()
        advanceUntilIdle()
        assertNull(vm.state.value.adjusting)
        assertEquals(InvoiceNotice.Failed(InvoiceWriteError.Immutable), vm.state.value.notice)
        assertEquals(2, api.detailCallsById)
        assertTrue(changed.isEmpty())
    }

    @Test
    fun `422 theo truong thi hien duoi o, giu sheet`() = runTest {
        val msg = JsonArray(listOf(JsonPrimitive("x")))
        api.adjustQueue += ApiError.Http("VALIDATION_FAILED", 422, errors = JsonObject(mapOf("description" to msg)))
        val vm = vm()
        advanceUntilIdle()
        vm.openAdjust(AdjustType.Discount)
        vm.fill()
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(AdjustType.Discount, vm.state.value.adjusting)
        assertEquals(mapOf(AdjustField.Description to FieldProblem.Invalid), vm.state.value.problems)
        assertNull(vm.state.value.notice)
        assertEquals(2, api.detailCallsById)
    }

    @Test
    fun `mat mang thi giu sheet, tai lai, giu mot khoa qua moi loi chua ro ket qua`() = runTest {
        api.adjustQueue += ApiError.Network
        api.adjustQueue += ApiError.Http("IDEMPOTENCY_IN_PROGRESS", 409)
        api.adjustQueue += ApiError.Http("RATE_LIMITED", 429)
        api.adjustQueue += ApiError.Http("UNAUTHENTICATED", 401)
        api.adjustQueue += ApiError.InvalidResponse
        val vm = vm()
        advanceUntilIdle()
        vm.openAdjust(AdjustType.Discount)
        vm.fill()
        vm.saveAdjust()
        advanceUntilIdle()
        // Báo trong sheet, không qua snackbar (bị sheet che).
        assertEquals(InvoiceWriteError.Network, vm.state.value.writeError)
        assertNull(vm.state.value.notice)
        assertEquals(AdjustType.Discount, vm.state.value.adjusting)
        assertEquals(2, api.detailCallsById)
        vm.saveAdjust()
        assertNull(vm.state.value.writeError)
        advanceUntilIdle()
        assertEquals(InvoiceWriteError.InProgress, vm.state.value.writeError)
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(InvoiceWriteError.RateLimited, vm.state.value.writeError)
        repeat(3) {
            vm.saveAdjust()
            advanceUntilIdle()
        }
        assertNull(vm.state.value.writeError)
        assertEquals(InvoiceNotice.Adjusted, vm.state.value.notice)
        // Lần đầu có thể đã ghi: khóa mới ở bất kỳ lần nào sau đó là giảm trừ hai lần.
        assertEquals(6, api.adjustKeys.size)
        assertEquals(1, api.adjustKeys.toSet().size)
        assertEquals(listOf("i0"), changed)
    }

    @Test
    fun `mat mang, tai lai cung loi thi giu hoa don cu va loi trong sheet, mo lai sheet thi xoa loi`() = runTest {
        api.adjustQueue += ApiError.Network
        val vm = vm()
        advanceUntilIdle()
        api.failInvoice = ApiError.Network
        vm.openAdjust(AdjustType.Discount)
        vm.fill()
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(2, api.detailCallsById)
        assertEquals("i0", vm.state.value.invoice?.id)
        assertFalse(vm.state.value.failed)
        assertEquals(InvoiceWriteError.Network, vm.state.value.writeError)
        vm.dismissAdjust()
        vm.openAdjust(AdjustType.Discount)
        assertNull(vm.state.value.writeError)
    }

    @Test
    fun `bam dup Luu va Huy chi gui mot lan`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.openAdjust(AdjustType.Discount)
        vm.fill()
        vm.saveAdjust()
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(1, api.adjustBodies.size)

        api.detail = detailInvoice(status = "issued")
        vm.load()
        advanceUntilIdle()
        vm.askVoid()
        vm.chooseVoid(VoidChoice.VoidOnly)
        vm.setVoidReason("Sai số buổi")
        vm.confirmVoid()
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(1, api.voidBodies.size)
    }

    @Test
    fun `hien lai man thi tai lai, dang ghi thi khong`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.reload()
        advanceUntilIdle()
        assertEquals(2, api.detailCallsById)
        vm.openAdjust(AdjustType.Discount)
        vm.fill()
        vm.saveAdjust()
        vm.reload()
        advanceUntilIdle()
        assertEquals(2, api.detailCallsById)
        assertEquals(1_100_000L, vm.state.value.invoice?.totalAmount)
    }

    @Test
    fun `hien lai man ma tai loi thi giu hoa don cu va bao`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        api.failInvoice = ApiError.Network
        vm.reload()
        advanceUntilIdle()
        assertEquals(InvoiceNotice.RefreshFailed, vm.state.value.notice)
        assertEquals("i0", vm.state.value.invoice?.id)
        assertFalse(vm.state.value.failed)
    }

    @Test
    fun `luu dieu chinh nhan 2xx khong doc duoc thi tai lai, luu lai khong sinh hai dieu chinh`() = runTest {
        // Server như thật: ghi rồi mới mất phản hồi, cùng khóa thì trả lại kết quả cũ.
        val done = mutableMapOf<String, InvoiceDto>()
        val server = object : FeesApi by api {
            override suspend fun adjust(id: String, key: String, body: AdjustmentRequest): InvoiceDto {
                done[key]?.let { return it }
                done[key] = api.adjust(id, key, body)
                throw ApiError.InvalidResponse
            }
        }
        val vm = InvoiceDetailViewModel(server, "i0")
        advanceUntilIdle()
        val lines = vm.state.value.invoice!!.lines.size
        vm.openAdjust(AdjustType.Discount)
        vm.fill()
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(InvoiceWriteError.Network, vm.state.value.writeError)
        assertEquals(AdjustType.Discount, vm.state.value.adjusting)
        assertEquals(lines + 1, vm.state.value.invoice?.lines?.size)
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(InvoiceNotice.Adjusted, vm.state.value.notice)
        assertEquals(1, api.adjustBodies.size)
        assertEquals(lines + 1, api.detail.lines.size)
        assertEquals(lines + 1, vm.state.value.invoice?.lines?.size)
    }

    @Test
    fun `dong Cong no cua hoc sinh an khi nhap hoac thieu studentId`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        val inv = vm.state.value.invoice!!.copy(studentId = "s1")
        assertNull(debtStudentId(inv.copy(status = "draft")))
        assertEquals(listOf("s1", "s1"), listOf("issued", "void").map { debtStudentId(inv.copy(status = it)) })
        assertNull(debtStudentId(inv.copy(status = "issued", studentId = null)))
    }

    @Test
    fun `GET cu ve muon khong de ket qua ghi moi`() = runTest {
        api.adjustQueue += ApiError.Network
        val vm = vm()
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        api.invoiceGate = gate
        vm.openAdjust(AdjustType.Discount)
        vm.fill()
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(2, api.detailCallsById)
        vm.saveAdjust()
        advanceUntilIdle()
        assertEquals(1_100_000L, vm.state.value.invoice?.totalAmount)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1_100_000L, vm.state.value.invoice?.totalAmount)
    }

    @Test
    fun `huy mat mang thi giu hop thoai, bao trong hop thoai, thu lai cung khoa`() = runTest {
        api.detail = detailInvoice(status = "issued")
        api.voidQueue += ApiError.Network
        val vm = vm()
        advanceUntilIdle()
        vm.askVoid()
        vm.chooseVoid(VoidChoice.VoidOnly)
        vm.setVoidReason("Sai số buổi")
        vm.confirmVoid()
        advanceUntilIdle()
        assertTrue(vm.state.value.confirmingVoid)
        assertEquals(InvoiceWriteError.Network, vm.state.value.writeError)
        assertNull(vm.state.value.notice)
        assertEquals(2, api.detailCallsById)
        vm.confirmVoid()
        advanceUntilIdle()
        assertEquals(api.voidKeys[0], api.voidKeys[1])
        assertNull(vm.state.value.writeError)
        assertEquals(InvoiceNotice.Voided, vm.state.value.notice)
    }

    @Test
    fun `huy hoa don thanh cong`() = runTest {
        api.detail = detailInvoice(status = "issued")
        val vm = vm()
        advanceUntilIdle()
        vm.askVoid()
        assertTrue(vm.state.value.confirmingVoid)
        vm.confirmVoid()
        assertEquals(FieldProblem.Required, vm.state.value.voidProblem)
        assertTrue(api.voidBodies.isEmpty())
        vm.chooseVoid(VoidChoice.VoidOnly)
        vm.setVoidReason(" Sai số buổi ")
        vm.confirmVoid()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(listOf(VoidRequest("Sai số buổi")), api.voidBodies)
        assertEquals("void", s.invoice?.status)
        assertFalse(s.confirmingVoid)
        assertEquals(InvoiceNotice.Voided, s.notice)
        assertEquals(listOf("i0"), changed)
    }

    @Test
    fun `huy bi CONFLICT_STALE thi dong hop thoai, tai lai, lan sau khoa moi`() = runTest {
        api.detail = detailInvoice(status = "issued")
        api.voidQueue += ApiError.Http("CONFLICT_STALE", 409)
        val vm = vm()
        advanceUntilIdle()
        vm.askVoid()
        vm.chooseVoid(VoidChoice.VoidOnly)
        vm.setVoidReason("Sai số buổi")
        vm.confirmVoid()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirmingVoid)
        assertEquals(InvoiceNotice.Failed(InvoiceWriteError.Stale), vm.state.value.notice)
        assertEquals(2, api.detailCallsById)
        vm.askVoid()
        vm.chooseVoid(VoidChoice.VoidOnly)
        vm.setVoidReason("Sai số buổi")
        vm.confirmVoid()
        advanceUntilIdle()
        assertNotEquals(api.voidKeys[0], api.voidKeys[1])
        assertEquals(InvoiceNotice.Voided, vm.state.value.notice)
    }

    @Test
    fun `ban nhap khong mo huy, hoa don da gui khong mo dieu chinh`() = runTest {
        val draft = vm()
        advanceUntilIdle()
        draft.askVoid()
        assertFalse(draft.state.value.confirmingVoid)
        api.detail = detailInvoice(status = "issued")
        val issued = vm()
        advanceUntilIdle()
        issued.openAdjust(AdjustType.Discount)
        assertNull(issued.state.value.adjusting)
    }

    @Test
    fun `T10 to dong vua sua va tai lai, doi chip thi bo to`() = runTest {
        val fees = FeesViewModel(api).also { it.refresh() }
        advanceUntilIdle()
        val before = api.periodsCalls
        fees.markChanged(listOf(detailInvoice().copy(id = "i1")))
        advanceUntilIdle()
        assertEquals("i1", fees.state.value.highlightId)
        assertEquals(before + 1, api.periodsCalls)
        fees.select(FeeChip.Draft)
        assertNull(fees.state.value.highlightId)
    }
}
