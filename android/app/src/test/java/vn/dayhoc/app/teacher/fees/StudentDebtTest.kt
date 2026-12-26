package vn.dayhoc.app.teacher.fees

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
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.classes.ReceivableReminderDto
import vn.dayhoc.app.teacher.classes.StudentReceivableHistoryDto

private val TODAY = LocalDate.of(2026, 12, 7)
private fun date(s: String) = LocalDate.parse(s)

/** T11d: luật và ViewModel với API giả. iOS dùng cùng ca. */
class StudentDebtRulesTest {
    private val paid = debtInvoice("i0", "paid", remaining = 0)

    @Test
    fun `hoa don con no gom cho xac nhan va trang thai la`() {
        assertTrue(listOf("issued", "partially_paid", "pending_confirmation", "something_new").all { isOpenInvoice(debtInvoice("i", it)) })
        assertFalse(listOf("paid", "void", "draft").any { isOpenInvoice(debtInvoice("i", it)) })
        // Đã chuyển hết nợ sang kỳ sau.
        assertFalse(isOpenInvoice(debtInvoice("i", "issued", remaining = 0)))
    }

    @Test
    fun `chip cua the no rong`() {
        assertEquals(NetChip.ByDue(DueState.Overdue(2)), netChip(debt(), TODAY))
        assertEquals(NetChip.ByDue(DueState.Today), netChip(debt(oldest = "2026-12-07", days = 0), TODAY))
        assertEquals(NetChip.StillOpen, netChip(debt(net = 0, ledger = -1_000_000, oldest = null, days = 0), TODAY))
        assertEquals(NetChip.Settled, netChip(debt(net = 0, invoices = listOf(paid), oldest = null, days = 0), TODAY))
        assertNull(netChip(debt(net = 0, invoices = emptyList(), oldest = null, days = 0), TODAY))
    }

    @Test
    fun `hoa don mo nam ngoai 24 hoa don thi khong bao da het no`() {
        val d = debt(net = 0, ledger = -500_000, invoices = listOf(paid), oldest = null, days = 0).copy(invoiceOutstandingAmount = 500_000)
        assertEquals(NetChip.StillOpen, netChip(d, TODAY))
    }

    @Test
    fun `con no ma chua co han goc thi khong chip, khong dong han`() {
        val d = debt(oldest = null, days = 0)
        assertNull(netChip(d, TODAY))
        assertNull(dueNote(d))
    }

    @Test
    fun `chua tung co hoa don`() {
        assertTrue(neverInvoiced(debt(net = 0, invoices = emptyList(), oldest = null, days = 0)))
        assertFalse(neverInvoiced(debt(net = 0, invoices = listOf(paid), oldest = null, days = 0)))
        assertFalse(neverInvoiced(debt(net = 50_000, ledger = 50_000, invoices = emptyList())))
        assertFalse(neverInvoiced(debt(net = 0, ledger = -50_000, invoices = emptyList(), oldest = null, days = 0)))
    }

    @Test
    fun `AC27 han goc va cau giai thich`() {
        assertEquals(DueNote(DueNoteKind.Plain, date("2026-12-05")), dueNote(debt()))
        assertEquals(DueNote(DueNoteKind.Carried, date("2026-10-05")), dueNote(debt(oldest = "2026-10-05", days = 63)))
        assertEquals(DueNote(DueNoteKind.Original, date("2026-10-05")), dueNote(debt(ledger = 50_000, net = 50_000, invoices = listOf(paid), oldest = "2026-10-05")))
        // Còn nợ ở sổ thì hạn gốc có thể là của khoản đó: không nói "đã chuyển vào hóa đơn sau".
        assertEquals(DueNoteKind.Original, dueNote(debt(ledger = 50_000, oldest = "2026-10-05", days = 63))?.kind)
        // Một trong hai hóa đơn trùng hạn gốc.
        assertEquals(DueNoteKind.Plain, dueNote(debt(invoices = listOf(debtInvoice("i2", due = "2027-01-05"), debtInvoice("i1"))))?.kind)
        assertNull(dueNote(debt(net = 0, oldest = "2026-12-05")))
    }

    @Test
    fun `L9 chu thich so du so theo dau, con lop, con hoa don mo`() {
        val none = emptyList<String>()
        assertNull(ledgerNote(debt()))
        assertEquals(LedgerNote.DebtNextInvoice, ledgerNote(debt(ledger = 50_000)))
        assertEquals(LedgerNote.DebtNoClass, ledgerNote(debt(ledger = 50_000, classes = none)))
        // AC-30: nợ ròng 700.000 đ, hóa đơn vẫn 1.000.000 đ.
        assertEquals(LedgerNote.CreditNextInvoice, ledgerNote(debt(net = 700_000, ledger = -300_000)))
        assertEquals(LedgerNote.CreditNoClass, ledgerNote(debt(net = 0, ledger = -300_000, invoices = listOf(paid), classes = none)))
        assertEquals(LedgerNote.CreditNextInvoiceOpen, ledgerNote(debt(net = 0, ledger = -1_000_000)))
        assertEquals(LedgerNote.CreditNoClassOpen, ledgerNote(debt(net = 0, ledger = -1_000_000, classes = none)))
    }

    @Test
    fun `nhac tu dong chi bat khi ca tenant va hoc vien bat, thieu cong tac tenant thi an`() {
        assertEquals(true, autoDunning(debt()))
        assertEquals(false, autoDunning(debt().copy(tenantDunningEnabled = false)))
        assertEquals(false, autoDunning(debt().copy(dunningEnabled = false)))
        assertNull(autoDunning(debt().copy(tenantDunningEnabled = null)))
    }

    @Test
    fun `chi hien loi nhac da gui`() {
        val r = ReceivableReminderDto("i1", "TH-i1", 3, "2026-12-08T09:00:00+07:00", "sent")
        val d = debt().copy(reminders = listOf(r, r.copy(status = "pending"), r.copy(status = "cancelled"), r.copy(status = "la")))
        assertEquals(listOf(r), sentReminders(d))
    }

    @Test
    fun `server cu va enum la van doc duoc`() {
        val json = Json { ignoreUnknownKeys = true }
        val d = json.decodeFromString<StudentReceivableHistoryDto>(
            """{"studentId":"s","studentName":"Học viên","outstandingAmount":5,"invoiceOutstandingAmount":5,"ledgerBalanceAmount":0,"dunningEnabled":true,
            "invoices":[{"id":"i","code":null,"periodMonth":"2026-11-01","status":"la","totalAmount":5,"paidAmount":0,"remainingAmount":5,"dueDate":"2026-12-05"}],
            "reminders":[{"invoiceId":"i","invoiceCode":null,"offsetDays":0,"scheduledFor":"2026-12-05T09:00:00+07:00","status":"sent","sentAt":null}]}""",
        )
        assertNull(d.oldestDueDate)
        assertNull(d.tenantDunningEnabled)
        assertEquals("auto", d.reminders.single().kind)
        assertTrue(isOpenInvoice(d.invoices.single()))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StudentDebtViewModelTest {
    private val api = FakeReceivablesApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.loaded() = StudentDebtViewModel(api, "s1").also {
        it.refresh()
        advanceUntilIdle()
    }

    @Test
    fun `tai thanh cong, hien lai thi tai lai`() = runTest {
        val vm = loaded()
        assertEquals(1_000_000L, vm.state.value.debt?.outstandingAmount)
        api.debt = debt(net = 0, invoices = emptyList())
        vm.refresh()
        assertEquals(1_000_000L, vm.state.value.debt?.outstandingAmount)
        advanceUntilIdle()
        assertEquals(0L, vm.state.value.debt?.outstandingAmount)
        assertEquals(listOf("s1", "s1"), api.debtCalls)
    }

    @Test
    fun `AC18 lan dau loi thi hien loi, thu lai duoc`() = runTest {
        api.fail = ApiError.Network
        val vm = loaded()
        assertTrue(vm.state.value.failed)
        api.fail = null
        vm.refresh()
        assertFalse(vm.state.value.failed)
        advanceUntilIdle()
        assertEquals("Học viên 1", vm.state.value.debt?.studentName)
    }

    @Test
    fun `404 thi khong tim thay, ke ca khi da co so cu`() = runTest {
        val vm = loaded()
        api.fail = ApiError.Http("NOT_FOUND", 404)
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.notFound)
        assertNull(vm.state.value.debt)
        assertFalse(vm.state.value.refreshError)
    }

    @Test
    fun `tai lai loi khi da co du lieu thi giu so cu va bao`() = runTest {
        val vm = loaded()
        api.fail = ApiError.Http("", 503)
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.refreshError)
        assertFalse(vm.state.value.failed)
        assertEquals(1_000_000L, vm.state.value.debt?.outstandingAmount)
        vm.refreshErrorShown()
        assertFalse(vm.state.value.refreshError)
    }

    @Test
    fun `tai lai thi xoa loi cu chua kip bao`() = runTest {
        val vm = loaded()
        api.fail = ApiError.Network
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.refreshError)
        // Rời màn khi snackbar còn hiện nên refreshErrorShown() chưa được gọi.
        api.fail = null
        vm.refresh()
        assertFalse(vm.state.value.refreshError)
        advanceUntilIdle()
        assertFalse(vm.state.value.refreshError)
    }

    @Test
    fun `phan hoi cu ve muon khong de so moi, bam Thu lai hai lan khong hong`() = runTest {
        val vm = StudentDebtViewModel(api, "s1")
        val slow = CompletableDeferred<Unit>()
        api.gate = slow
        vm.refresh()
        advanceUntilIdle()
        api.gate = null
        api.debt = debt(net = 300_000)
        vm.refresh()
        vm.refresh()
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals(300_000L, vm.state.value.debt?.outstandingAmount)
        assertFalse(vm.state.value.failed)
    }
}
