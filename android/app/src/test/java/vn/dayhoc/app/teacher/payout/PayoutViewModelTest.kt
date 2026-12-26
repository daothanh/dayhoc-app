package vn.dayhoc.app.teacher.payout

import java.io.IOException
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import vn.dayhoc.app.core.auth.InMemoryTokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.otp.OtpError

private fun httpError(status: Int, code: String, details: String = "{}") = HttpException(
    Response.error<Unit>(status, """{"code":"$code","message":"x","requestId":"r","details":$details}""".toResponseBody("application/json".toMediaType())),
)

/** Ghi lại mọi lệnh; [replies] lần lượt là lỗi để ném, `null` = thành công. Hết kịch bản thì hỏng test. */
private class FakePayoutApi : PayoutApi, PayoutWriteApi {
    data class Call(val method: String, val bearer: String, val key: String, val id: String?, val body: Any)

    var items: suspend () -> List<PayoutAccountDto> = { listOf(PRIMARY, SECOND) }
    var lists = 0
    val calls = mutableListOf<Call>()
    val replies = mutableListOf<Exception?>()
    var gate: CompletableDeferred<Unit>? = null

    /** Danh sách sau lệnh thành công. */
    var after: List<PayoutAccountDto>? = null

    override suspend fun list(): PayoutAccountListDto {
        lists++
        return PayoutAccountListDto(items())
    }

    private suspend fun handle(call: Call, status: Int): Response<Unit> {
        calls += call
        gate?.await()
        check(replies.isNotEmpty()) { "gửi thừa một lệnh" }
        replies.removeAt(0)?.let { throw it }
        after?.let { a -> items = { a } }
        return Response.success(status, Unit)
    }

    override suspend fun create(bearer: String, key: String, body: CreatePayoutRequest) = handle(Call("POST", bearer, key, null, body), 201)
    override suspend fun update(bearer: String, key: String, id: String, body: UpdatePayoutRequest) = handle(Call("PATCH", bearer, key, id, body), 200)
    override suspend fun delete(bearer: String, key: String, id: String, body: DeletePayoutRequest) = handle(Call("DELETE", bearer, key, id, body), 204)
}

@OptIn(ExperimentalCoroutinesApi::class)
class PayoutViewModelTest {
    private val api = FakePayoutApi()
    private val tokens = InMemoryTokenStore(Tokens("at", "rt"))
    private var refreshed: suspend () -> Tokens? = { error("không được làm mới phiên") }
    private var banks: suspend () -> List<BankDto> = { listOf(VCB, TCB, OLD) }
    private var otpSent = 0
    private var ids = 0
    private val lost = IOException("đứt giữa chừng")

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.launchVm(adding: Boolean = false): PayoutViewModel {
        val vm = PayoutViewModel(
            api, api, PayoutSender(tokens) { refreshed() }, { banks() }, { "lan@example.com" }, { otpSent++ },
            now = { currentTime }, newId = { "id-${++ids}" }, adding = adding,
        )
        runCurrent()
        return vm
    }

    private val PayoutViewModel.s get() = state.value

    private fun TestScope.fillAdd(vm: PayoutViewModel, no: String = "0123456789") {
        if (vm.s.step == PayoutStep.List) vm.openAdd()
        vm.onBank("970436")
        vm.onNumber(no)
        vm.onName("Nguyễn Thị Lan")
        assertNull(vm.submitForm())
        assertEquals(PayoutStep.Review, vm.s.step)
        vm.confirmReview()
        runCurrent()
    }

    private fun TestScope.code(vm: PayoutViewModel, code: String = "123456") {
        vm.onCodeChange(code)
        vm.submitCode()
        runCurrent()
    }

    private fun newAccount(id: String) = PayoutAccountDto(id, "970436", "******6789", "NGUYEN THI LAN")

    // --- Nội dung chưa lưu, để nhận lời mời hỏi trước khi thay màn ---

    @Test
    fun `chi co noi dung chua luu khi da nhap, het khi luu xong`() = runTest {
        val vm = launchVm()
        assertFalse(vm.hasUnsavedChanges())
        vm.openAdd()
        assertFalse("mở form chưa nhập gì", vm.hasUnsavedChanges())
        vm.onNumber("012")
        assertTrue(vm.hasUnsavedChanges())
        vm.back()
        vm.confirmDiscard()
        assertFalse(vm.hasUnsavedChanges())
        fillAdd(vm)
        assertTrue("đang nhập mã", vm.hasUnsavedChanges())
        assertFalse(vm.resultUnknown())
        api.replies += null
        code(vm)
        assertEquals(PayoutStep.List, vm.s.step)
        assertFalse(vm.hasUnsavedChanges())
    }

    @Test
    fun `chua ro ket qua thi van con, ke ca khi da lui ve danh sach`() = runTest {
        val vm = launchVm()
        fillAdd(vm)
        api.replies += lost
        code(vm)
        assertTrue(vm.resultUnknown())
        vm.back()
        runCurrent()
        assertEquals(PayoutStep.List, vm.s.step)
        assertTrue(vm.resultUnknown())
        assertTrue(vm.hasUnsavedChanges())
        vm.openAdd()
        api.replies += null
        vm.submitCode()
        runCurrent()
        assertFalse(vm.resultUnknown())
        assertFalse(vm.hasUnsavedChanges())
    }

    @Test
    fun `mo thang man them, dang nhap va chua ro thi con, them xong cho dong man thi het`() = runTest {
        api.items = { emptyList() }
        val vm = launchVm(adding = true)
        assertFalse(vm.hasUnsavedChanges())
        fillAdd(vm)
        assertTrue(vm.hasUnsavedChanges())
        assertFalse(vm.resultUnknown())
        api.gate = CompletableDeferred()
        api.replies += lost
        code(vm)
        assertTrue(vm.sending())
        api.gate!!.complete(Unit)
        runCurrent()
        assertFalse(vm.sending())
        assertTrue(vm.resultUnknown())
        api.replies += null
        vm.submitCode()
        runCurrent()
        assertEquals(true, vm.s.closed)
        assertFalse(vm.hasUnsavedChanges())
        assertFalse("đã lưu xong, chỉ chờ đóng màn", vm.sending())
    }

    @Test
    fun `doi ten chua ro ket qua thi con toi khi luu lai duoc`() = runTest {
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        vm.onName("Tên Mới")
        assertFalse(vm.resultUnknown())
        api.replies += lost
        vm.submitForm()
        runCurrent()
        assertTrue(vm.resultUnknown())
        api.replies += null
        vm.submitForm()
        runCurrent()
        assertFalse(vm.resultUnknown())
        assertFalse(vm.hasUnsavedChanges())
    }

    // --- Danh sách ---

    @Test
    fun `tai danh sach, trong, loi roi thu lai`() = runTest {
        api.items = { throw ApiError.Network }
        val vm = launchVm()
        assertTrue(vm.s.failed)
        assertNull(vm.s.items)
        api.items = { emptyList() }
        vm.load()
        assertFalse(vm.s.failed)
        runCurrent()
        assertEquals(emptyList<PayoutAccountDto>(), vm.s.items)
        assertEquals("lan@example.com", vm.s.email)
    }

    @Test
    fun `lan tai cu ve muon khong ghi de lan tai moi`() = runTest {
        val slow = CompletableDeferred<List<PayoutAccountDto>>()
        api.items = { slow.await() }
        val vm = launchVm()
        api.items = { listOf(SECOND) }
        vm.load()
        runCurrent()
        slow.complete(listOf(PRIMARY))
        runCurrent()
        assertEquals(listOf(SECOND), vm.s.items)
    }

    @Test
    fun `du 5 tai khoan hoac chua tai xong thi khong mo man them`() = runTest {
        api.items = { List(5) { SECOND.copy(id = "x$it") } }
        val vm = launchVm()
        vm.openAdd()
        assertEquals(PayoutStep.List, vm.s.step)
        api.items = { throw ApiError.Network }
        vm.load()
        runCurrent()
        vm.openAdd()
        assertEquals(PayoutStep.List, vm.s.step)
    }

    @Test
    fun `danh muc ngan hang loi thi thu lai duoc, danh sach van dung`() = runTest {
        banks = { throw ApiError.Timeout }
        val vm = launchVm()
        assertTrue(vm.s.banksFailed)
        assertEquals(2, vm.s.items?.size)
        banks = { listOf(VCB) }
        vm.retryBanks()
        runCurrent()
        assertEquals(listOf(VCB), vm.s.banks)
        assertFalse(vm.s.banksFailed)
    }

    // --- Mở thẳng màn thêm (M18) ---

    @Test
    fun `mo thang man them, them xong thi dong man, khong qua danh sach`() = runTest {
        api.items = { emptyList() }
        api.replies += null
        val vm = launchVm(adding = true)
        assertEquals(PayoutStep.Form, vm.s.step)
        fillAdd(vm)
        val lists = api.lists
        code(vm)
        assertEquals(true, vm.s.closed)
        assertEquals(PayoutStep.Code, vm.s.step)
        assertNull(vm.s.message)
        assertEquals(lists, api.lists)
        // Bấm thêm lần nữa trong lúc màn đang đóng: không gửi gì.
        vm.submitCode()
        assertTrue(vm.back())
        runCurrent()
        assertEquals(1, api.calls.size)
    }

    @Test
    fun `mo thang man them, lui thi dong man, dang nhap do thi hoi truoc`() = runTest {
        api.items = { emptyList() }
        val clean = launchVm(adding = true)
        assertTrue(clean.back())
        assertEquals(false, clean.s.closed)

        val vm = launchVm(adding = true)
        vm.onNumber("0123")
        assertTrue(vm.back())
        assertNull(vm.s.closed)
        assertEquals(PayoutDialog.Discard(AfterDiscard.Close), vm.s.dialog)
        vm.confirmDiscard()
        assertEquals(false, vm.s.closed)
        assertEquals(PayoutForm(), vm.s.form)
    }

    @Test
    fun `mo thang man them khi mat mang van nhap duoc`() = runTest {
        api.items = { throw ApiError.Network }
        val vm = launchVm(adding = true)
        fillAdd(vm)
        assertEquals(PayoutStep.Code, vm.s.step)
        assertNull(vm.s.closed)
    }

    @Test
    fun `mo thang man them, mat phan hoi roi lui, danh sach thay da luu thi dong man`() = runTest {
        api.items = { emptyList() }
        api.replies += lost
        val vm = launchVm(adding = true)
        fillAdd(vm)
        code(vm)
        assertTrue(vm.s.unknown)
        assertNull(vm.s.closed)
        api.items = { listOf(newAccount("id-1")) }
        vm.back()
        runCurrent()
        assertEquals(true, vm.s.closed)
    }

    @Test
    fun `mo thang man them ma da du 5 tai khoan thi bao o danh sach`() = runTest {
        val slow = CompletableDeferred<List<PayoutAccountDto>>()
        api.items = { slow.await() }
        api.replies += httpError(422, "VALIDATION_FAILED")
        val vm = launchVm(adding = true)
        fillAdd(vm)
        slow.complete(List(5) { SECOND.copy(id = "x$it") })
        runCurrent()
        code(vm)
        assertNull(vm.s.closed)
        assertEquals(PayoutStep.List, vm.s.step)
        assertEquals(PayoutMessage.LimitReached, vm.s.message)
        assertFalse(vm.back())
    }

    @Test
    fun `mo thang man them, da co tai khoan ma chua nhap gi thi ve danh sach`() = runTest {
        // Tiến trình bị tắt sau khi server đã lưu: form trắng mở lại không được mời nhập trùng.
        val vm = launchVm(adding = true)
        assertEquals(PayoutStep.List, vm.s.step)
        assertEquals(2, vm.s.items?.size)
        assertNull(vm.s.closed)
        assertFalse(vm.back())
    }

    @Test
    fun `mo thang man them, dang nhap do thi danh sach ve muon khong keo khoi form`() = runTest {
        val slow = CompletableDeferred<List<PayoutAccountDto>>()
        api.items = { slow.await() }
        val vm = launchVm(adding = true)
        vm.onNumber("0123")
        slow.complete(listOf(PRIMARY))
        runCurrent()
        assertEquals(PayoutStep.Form, vm.s.step)
        assertEquals("0123", vm.s.form.accountNo)
    }

    @Test
    fun `mo thang man them, bi tu choi nhung danh sach da co dung tai khoan thi ve man chot`() = runTest {
        listOf(httpError(409, "CONFLICT_STALE"), httpError(401, "OTP_INVALID")).forEach { refusal ->
            api.calls.clear()
            api.items = { emptyList() }
            api.replies += listOf(lost, refusal)
            val vm = launchVm(adding = true)
            fillAdd(vm)
            code(vm)
            val id = (api.calls.single().body as CreatePayoutRequest).id
            api.items = { listOf(newAccount(id)) }
            vm.submitCode()
            runCurrent()
            assertEquals(true, vm.s.closed)
            assertNull(vm.s.savedBefore)
        }
    }

    @Test
    fun `mo thang man them, tai khoan da luu khac noi dung vua nhap thi dung o danh sach cho xem`() = runTest {
        api.items = { emptyList() }
        api.replies += listOf(lost, httpError(409, "CONFLICT_STALE"))
        val vm = launchVm(adding = true)
        fillAdd(vm)
        code(vm)
        val id = (api.calls.single().body as CreatePayoutRequest).id
        api.items = { listOf(newAccount(id).copy(accountNoMasked = "******1111")) }
        vm.submitCode()
        runCurrent()
        assertNull(vm.s.closed)
        assertEquals(id, vm.s.savedBefore)
    }

    // --- Thêm ---

    @Test
    fun `thieu o thi bao o sai dau tien, chua gui gi`() = runTest {
        val vm = launchVm()
        vm.openAdd()
        assertEquals(PayoutField.Bank, vm.submitForm())
        assertTrue(vm.s.showErrors)
        vm.onBank("970436")
        assertEquals(PayoutField.Number, vm.submitForm())
        vm.onNumber("123456")
        assertEquals(PayoutField.Name, vm.submitForm())
        assertEquals(PayoutStep.Form, vm.s.step)
        assertEquals(0, otpSent)
    }

    @Test
    fun `them thanh cong, xem lai du so, chi gui ma khi da xac nhan`() = runTest {
        api.replies += null
        val vm = launchVm()
        vm.openAdd()
        vm.onBank("970436")
        vm.onNumber("0123 456 789")
        vm.onName("Nguyễn Thị Lan")
        vm.submitForm()
        assertEquals("0123456789", vm.s.form.accountNo)
        assertEquals("NGUYEN THI LAN", vm.s.form.accountName)
        assertEquals(0, otpSent)
        vm.confirmReview()
        runCurrent()
        assertEquals(1, otpSent)
        api.after = listOf(PRIMARY, SECOND, newAccount("id-2"))
        code(vm)
        val call = api.calls.single()
        assertEquals("Bearer at", call.bearer)
        assertEquals(CreatePayoutRequest("id-2", "970436", "0123456789", "NGUYEN THI LAN", "123456"), call.body)
        assertEquals(PayoutMessage.Added, vm.s.message)
        assertEquals(PayoutStep.List, vm.s.step)
        assertEquals(3, vm.s.items?.size)
        // Số đầy đủ không ở lại trong bộ nhớ của màn.
        assertEquals(PayoutForm(), vm.s.form)
    }

    @Test
    fun `lui tu man ma va man xem lai giu nguyen noi dung`() = runTest {
        val vm = launchVm()
        fillAdd(vm)
        assertTrue(vm.back())
        assertEquals(PayoutStep.Review, vm.s.step)
        assertTrue(vm.back())
        assertEquals(PayoutStep.Form, vm.s.step)
        assertEquals("0123456789", vm.s.form.accountNo)
        assertTrue(vm.back())
        assertEquals(PayoutDialog.Discard(AfterDiscard.Close), vm.s.dialog)
        vm.confirmDiscard()
        assertEquals(PayoutStep.List, vm.s.step)
        assertEquals(PayoutForm(), vm.s.form)
        assertFalse(vm.back())
    }

    @Test
    fun `bam hai lan chi gui mot lenh, dang gui thi khong lui, khong sua ma`() = runTest {
        val gate = CompletableDeferred<Unit>().also { api.gate = it }
        api.replies += null
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        vm.submitCode()
        vm.onCodeChange("999999")
        assertTrue(vm.back())
        runCurrent()
        assertEquals(1, api.calls.size)
        assertEquals(PayoutStep.Code, vm.s.step)
        assertEquals("123456", vm.otp.state.value.code)
        gate.complete(Unit)
        runCurrent()
        assertEquals(PayoutMessage.Added, vm.s.message)
    }

    @Test
    fun `mat phan hoi thi khoa o ma, thu lai gui dung yeu cau cu voi khoa cu`() = runTest {
        api.replies += listOf(lost, null)
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        assertTrue(vm.s.unknown)
        assertEquals(PayoutNotice.Unknown, vm.s.notice)
        vm.onCodeChange("999999")
        vm.resendCode()
        runCurrent()
        assertEquals("123456", vm.otp.state.value.code)
        assertEquals(1, otpSent)
        vm.submitCode()
        runCurrent()
        assertEquals(2, api.calls.size)
        assertEquals(1, api.calls.toSet().size)
        assertEquals(PayoutMessage.Added, vm.s.message)
    }

    @Test
    fun `mat phan hoi, chua luu, xin ma moi thi van mot id, khoa moi`() = runTest {
        api.replies += listOf(lost, httpError(401, "OTP_INVALID"), null)
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        vm.submitCode()
        runCurrent()
        assertFalse(vm.s.unknown)
        assertEquals(PayoutNotice.CodeUsed, vm.s.notice)
        assertEquals("0123456789", vm.s.form.accountNo)
        testScheduler.advanceTimeBy(61_000)
        runCurrent()
        vm.resendCode()
        runCurrent()
        assertEquals(2, otpSent)
        code(vm, "654321")
        val bodies = api.calls.map { it.body as CreatePayoutRequest }
        assertEquals(1, bodies.map { it.id }.toSet().size)
        assertEquals("654321", bodies.last().otpCode)
        assertEquals("0123456789", bodies.last().accountNo)
        assertEquals(api.calls[0].key, api.calls[1].key)
        assertNotEquals(api.calls[1].key, api.calls[2].key)
        assertEquals(PayoutMessage.Added, vm.s.message)
    }

    @Test
    fun `mat phan hoi, bi tu choi nhung danh sach da co thi noi ro da luu tu lan truoc`() = runTest {
        listOf(httpError(409, "CONFLICT_STALE"), httpError(401, "OTP_INVALID")).forEach { refusal ->
            api.calls.clear()
            api.items = { listOf(PRIMARY) }
            api.replies += listOf(lost, refusal)
            val vm = launchVm()
            fillAdd(vm)
            code(vm)
            val id = (api.calls.single().body as CreatePayoutRequest).id
            api.items = { listOf(PRIMARY, newAccount(id)) }
            vm.submitCode()
            runCurrent()
            assertEquals(PayoutStep.List, vm.s.step)
            assertEquals(id, vm.s.savedBefore)
            assertNull(vm.s.message)
            assertEquals(PayoutForm(), vm.s.form)
        }
    }

    @Test
    fun `mat phan hoi, bi tu choi ma chua tai duoc danh sach thi van chua ro, thu lai chi tai danh sach`() = runTest {
        api.replies += listOf(lost, httpError(401, "OTP_INVALID"))
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        api.items = { throw ApiError.Network }
        vm.submitCode()
        runCurrent()
        assertTrue(vm.s.unknown)
        val id = (api.calls.first().body as CreatePayoutRequest).id
        api.items = { listOf(newAccount(id)) }
        vm.submitCode()
        runCurrent()
        assertEquals(2, api.calls.size)
        assertEquals(id, vm.s.savedBefore)
    }

    @Test
    fun `id da co o noi khac thi lan sau dung id moi`() = runTest {
        api.replies += listOf(httpError(409, "CONFLICT_STALE"), null)
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        assertEquals(PayoutNotice.Failed, vm.s.notice)
        assertEquals("0123456789", vm.s.form.accountNo)
        vm.submitCode()
        runCurrent()
        assertEquals(2, api.calls.map { (it.body as CreatePayoutRequest).id }.toSet().size)
    }

    @Test
    fun `thoat khi chua ro, danh sach cho thay da luu thi bao da them`() = runTest {
        api.replies += lost
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        val id = (api.calls.single().body as CreatePayoutRequest).id
        api.items = { listOf(PRIMARY, newAccount(id)) }
        assertTrue(vm.back())
        runCurrent()
        assertEquals(PayoutMessage.Added, vm.s.message)
        assertEquals(PayoutForm(), vm.s.form)
        vm.openAdd()
        assertEquals(PayoutStep.Form, vm.s.step)
    }

    @Test
    fun `thoat khi chua ro va danh sach chua co thi mo lai la gui tiep yeu cau cu, noi dung con du`() = runTest {
        api.replies += listOf(lost, httpError(401, "OTP_INVALID"), null)
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        vm.back()
        runCurrent()
        assertEquals(PayoutStep.List, vm.s.step)
        vm.openAccount(SECOND)
        assertEquals(PayoutStep.Code, vm.s.step)
        assertTrue(vm.s.unknown)
        vm.submitCode()
        runCurrent()
        assertEquals(1, api.calls.toSet().size)
        testScheduler.advanceTimeBy(61_000)
        runCurrent()
        vm.resendCode()
        runCurrent()
        code(vm, "654321")
        assertEquals("0123456789", (api.calls.last().body as CreatePayoutRequest).accountNo)
        assertEquals(PayoutMessage.Added, vm.s.message)
    }

    @Test
    fun `sai ma tru mot lan, giu noi dung, sua ma roi gui lai khoa moi`() = runTest {
        api.replies += listOf(httpError(401, "OTP_INVALID", """{"attemptsLeft":3}"""), null)
        val vm = launchVm()
        fillAdd(vm)
        code(vm, "111111")
        assertEquals(1, api.calls.size)
        assertEquals(OtpError.Wrong(3), vm.otp.state.value.error)
        assertNull(vm.s.notice)
        vm.submitCode()
        runCurrent()
        assertEquals(1, api.calls.size)
        code(vm, "222222")
        assertNotEquals(api.calls[0].key, api.calls[1].key)
        assertEquals(PayoutMessage.Added, vm.s.message)
    }

    @Test
    fun `khoa ma thi dem nguoc, noi dung con nguyen`() = runTest {
        api.replies += httpError(429, "OTP_LOCKED", """{"retryAfterSec":900}""")
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        assertEquals(900, vm.otp.state.value.lockedFor)
        assertEquals("0123456789", vm.s.form.accountNo)
        vm.submitCode()
        runCurrent()
        assertEquals(1, api.calls.size)
        vm.back()
    }

    @Test
    fun `chua roi may, bi gioi han, bi tu choi thi noi dung giu nguyen va noi dung ly do`() = runTest {
        api.replies += listOf(UnknownHostException("api"), httpError(429, "RATE_LIMITED"), httpError(422, "VALIDATION_FAILED"))
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        assertEquals(PayoutNotice.NotSent, vm.s.notice)
        assertFalse(vm.s.unknown)
        vm.submitCode()
        runCurrent()
        assertEquals(PayoutNotice.Rate, vm.s.notice)
        vm.submitCode()
        runCurrent()
        assertEquals(PayoutNotice.Failed, vm.s.notice)
        assertEquals("0123456789", vm.s.form.accountNo)
    }

    @Test
    fun `may khac vua them du 5 thi ve danh sach va noi ro`() = runTest {
        api.replies += httpError(422, "VALIDATION_FAILED")
        val vm = launchVm()
        fillAdd(vm)
        api.items = { List(5) { SECOND.copy(id = "x$it") } }
        code(vm)
        assertEquals(PayoutStep.List, vm.s.step)
        assertEquals(PayoutMessage.LimitReached, vm.s.message)
    }

    @Test
    fun `token het han thi lam moi mot lan, gui lai cung khoa`() = runTest {
        refreshed = { Tokens("at2", "rt2").also { tokens.save(it) } }
        api.replies += listOf(httpError(401, "TOKEN_EXPIRED"), null)
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        assertEquals(listOf("Bearer at", "Bearer at2"), api.calls.map { it.bearer })
        assertEquals(1, api.calls.map { it.key }.toSet().size)
        assertEquals(PayoutMessage.Added, vm.s.message)
    }

    @Test
    fun `khong lam moi duoc phien thi khong bao da luu`() = runTest {
        refreshed = { null }
        api.replies += listOf(httpError(401, "TOKEN_EXPIRED"), lost, httpError(403, "FORBIDDEN"))
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        assertEquals(PayoutNotice.NotSent, vm.s.notice)
        vm.submitCode()
        runCurrent()
        assertTrue(vm.s.unknown)
        // Mất phản hồi rồi bị chặn quyền: vẫn chưa rõ.
        vm.submitCode()
        runCurrent()
        assertTrue(vm.s.unknown)
        assertEquals(api.calls[1].key, api.calls[2].key)
    }

    @Test
    fun `mat phan hoi roi bi gioi han 429 thi van chua ro, giu khoa cu`() = runTest {
        api.replies += listOf(lost, httpError(429, "RATE_LIMITED"), null)
        val vm = launchVm()
        fillAdd(vm)
        code(vm)
        vm.submitCode()
        runCurrent()
        assertTrue(vm.s.unknown)
        vm.submitCode()
        runCurrent()
        assertEquals(1, api.calls.toSet().size)
        assertEquals(PayoutMessage.Added, vm.s.message)
    }

    // --- Sửa ---

    @Test
    fun `chi doi ten thi khong can ma, chi gui ten`() = runTest {
        api.replies += null
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        assertNull(vm.submitForm())
        runCurrent()
        assertTrue(api.calls.isEmpty())
        vm.onName("Lê Lan")
        vm.submitForm()
        vm.submitForm()
        runCurrent()
        val call = api.calls.single()
        assertEquals("a1", call.id)
        assertEquals(UpdatePayoutRequest(accountName = "LE LAN"), call.body)
        assertEquals(0, otpSent)
        assertEquals(PayoutMessage.Saved, vm.s.message)
    }

    @Test
    fun `doi ten mat phan hoi thi luu lai dung khoa cu, doi noi dung thi khoa moi`() = runTest {
        api.replies += listOf(lost, lost, null)
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        vm.onName("LE LAN")
        vm.submitForm()
        runCurrent()
        assertEquals(PayoutStep.Form, vm.s.step)
        assertEquals(PayoutNotice.Unknown, vm.s.notice)
        vm.submitForm()
        runCurrent()
        assertEquals(api.calls[0], api.calls[1])
        vm.onName("LE THI LAN")
        vm.submitForm()
        runCurrent()
        assertNotEquals(api.calls[1].key, api.calls[2].key)
    }

    @Test
    fun `doi ngan hang xoa so cu, phai nhap lai, xem lai, nhap ma`() = runTest {
        api.replies += null
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        vm.onNumber("999999")
        vm.onBank("970407")
        assertEquals("", vm.s.form.accountNo)
        assertEquals(PayoutField.Number, vm.submitForm())
        vm.onNumber("123456")
        assertNull(vm.submitForm())
        assertEquals(PayoutOp.Edit(PRIMARY), vm.s.op)
        vm.confirmReview()
        runCurrent()
        code(vm)
        assertEquals(UpdatePayoutRequest("970407", "123456", "NGUYEN THI LAN", otpCode = "123456"), api.calls.single().body)
        assertEquals(PayoutMessage.Saved, vm.s.message)
    }

    @Test
    fun `may khac vua doi ngan hang thi van gui dung ngan hang, so, ten da xem lai`() = runTest {
        api.replies += null
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        vm.onNumber("123456")
        api.items = { listOf(PRIMARY.copy(bankBin = "970407", accountName = "LE LAN"), SECOND) }
        vm.submitForm()
        vm.confirmReview()
        runCurrent()
        code(vm)
        assertEquals(UpdatePayoutRequest("970436", "123456", "NGUYEN THI LAN", otpCode = "123456"), api.calls.single().body)
    }

    @Test
    fun `luu ten mat phan hoi roi go lai ten cu kem so moi thi gui ca ten cu`() = runTest {
        api.replies += listOf(lost, null)
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        vm.onName("LE LAN")
        vm.submitForm()
        runCurrent()
        vm.onName("Nguyễn Thị Lan")
        vm.onNumber("123456")
        vm.submitForm()
        assertEquals(PayoutStep.Review, vm.s.step)
        vm.confirmReview()
        runCurrent()
        code(vm)
        assertEquals(UpdatePayoutRequest("970436", "123456", "NGUYEN THI LAN", otpCode = "123456"), api.calls.last().body)
        assertNotEquals(api.calls[0].key, api.calls[1].key)
    }

    @Test
    fun `luu ten mat phan hoi roi go lai ten cu va lui thi tai lai danh sach`() = runTest {
        api.replies += lost
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        vm.onName("LE LAN")
        vm.submitForm()
        runCurrent()
        vm.onName("NGUYEN THI LAN")
        api.items = { listOf(PRIMARY.copy(accountName = "LE LAN"), SECOND) }
        vm.back()
        runCurrent()
        assertEquals(PayoutStep.List, vm.s.step)
        assertEquals("LE LAN", vm.s.items?.first()?.accountName)
    }

    @Test
    fun `sua so mat phan hoi roi bi bao ma da dung thi khong noi da luu`() = runTest {
        api.replies += listOf(lost, httpError(401, "OTP_INVALID"))
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        vm.onNumber("1236789")
        vm.submitForm()
        vm.confirmReview()
        runCurrent()
        code(vm)
        vm.submitCode()
        runCurrent()
        assertEquals(PayoutNotice.CodeUsed, vm.s.notice)
        assertNull(vm.s.message)
        assertEquals("1236789", vm.s.form.accountNo)
    }

    @Test
    fun `tai khoan da bi xoa o may khac thi ve danh sach moi`() = runTest {
        api.replies += httpError(404, "NOT_FOUND")
        val vm = launchVm()
        vm.openAccount(SECOND)
        vm.onName("LE LAN")
        api.items = { listOf(PRIMARY) }
        vm.submitForm()
        runCurrent()
        assertEquals(PayoutMessage.Gone, vm.s.message)
        assertEquals(PayoutStep.List, vm.s.step)
        assertEquals(listOf(PRIMARY), vm.s.items)
    }

    // --- Đặt làm chính ---

    @Test
    fun `dat lam chinh can ma, chi gui isPrimary, dang sua do thi hoi bo truoc`() = runTest {
        api.replies += null
        val vm = launchVm()
        vm.openAccount(SECOND)
        vm.onName("LE LAN")
        vm.makePrimary()
        assertEquals(PayoutDialog.Discard(AfterDiscard.MakePrimary), vm.s.dialog)
        assertEquals(PayoutStep.Form, vm.s.step)
        vm.confirmDiscard()
        runCurrent()
        assertEquals(PayoutStep.Review, vm.s.step)
        assertEquals(PayoutOp.MakePrimary(SECOND, PRIMARY), vm.s.op)
        vm.confirmReview()
        runCurrent()
        code(vm)
        assertEquals("a2", api.calls.single().id)
        assertEquals(UpdatePayoutRequest(isPrimary = true, otpCode = "123456"), api.calls.single().body)
        assertEquals(PayoutMessage.PrimaryChanged, vm.s.message)
    }

    @Test
    fun `dat lam chinh thi xem lai so moi nhat, may khac vua doi so`() = runTest {
        val vm = launchVm()
        vm.openAccount(SECOND)
        val changed = SECOND.copy(bankBin = "970436", accountNoMasked = "******3333")
        api.items = { listOf(THIRD.copy(isPrimary = true), changed) }
        vm.makePrimary()
        vm.makePrimary()
        assertEquals(PayoutStep.Form, vm.s.step)
        runCurrent()
        assertEquals(2, api.lists)
        assertEquals(PayoutStep.Review, vm.s.step)
        assertEquals(PayoutOp.MakePrimary(changed, THIRD.copy(isPrimary = true)), vm.s.op)
        // Lùi về sửa cũng là bản mới, không bị coi là đang sửa dở.
        vm.back()
        assertEquals(changed, vm.s.editing)
        assertFalse(isDirty(vm.s.form, vm.s.editing))
    }

    @Test
    fun `dat lam chinh ma tai khoan khong con, da la chinh, hoac tai loi`() = runTest {
        val vm = launchVm()
        vm.openAccount(SECOND)
        api.items = { throw ApiError.Network }
        vm.makePrimary()
        runCurrent()
        assertEquals(PayoutMessage.LoadFailed, vm.s.message)
        assertEquals(PayoutStep.Form, vm.s.step)
        assertFalse(vm.s.submitting)
        api.items = { listOf(SECOND.copy(isPrimary = true)) }
        vm.makePrimary()
        runCurrent()
        assertEquals(PayoutMessage.ListChanged, vm.s.message)
        assertEquals(PayoutStep.List, vm.s.step)
        vm.openAccount(SECOND)
        api.items = { listOf(PRIMARY) }
        vm.makePrimary()
        runCurrent()
        assertEquals(PayoutMessage.Gone, vm.s.message)
        assertEquals(0, otpSent)
    }

    // --- Xóa ---

    @Test
    fun `xoa tai khoan chinh neu ten tai khoan len thay lay tu danh sach moi tai`() = runTest {
        api.replies += null
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        // Máy khác vừa xóa a2: tài khoản lên thay phải là a3.
        api.items = { listOf(PRIMARY, THIRD) }
        vm.askDelete()
        assertNull(vm.s.dialog)
        runCurrent()
        assertEquals(PayoutDialog.Delete(PayoutOp.Delete(PRIMARY, THIRD, last = false)), vm.s.dialog)
        vm.confirmDelete()
        runCurrent()
        assertEquals(PayoutStep.Code, vm.s.step)
        assertEquals(1, otpSent)
        assertTrue(api.calls.isEmpty())
        code(vm)
        assertEquals(DeletePayoutRequest("123456"), api.calls.single().body)
        assertEquals(PayoutMessage.Deleted, vm.s.message)
    }

    @Test
    fun `chua tai lai duoc danh sach thi khong hoi xoa`() = runTest {
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        api.items = { throw ApiError.Network }
        vm.askDelete()
        runCurrent()
        assertNull(vm.s.dialog)
        assertEquals(PayoutMessage.LoadFailed, vm.s.message)
        assertFalse(vm.s.submitting)
    }

    @Test
    fun `xoa tai khoan phu hoac cuoi cung khong can ma, bam hai lan mot lenh`() = runTest {
        listOf(SECOND to listOf(PRIMARY, SECOND), PRIMARY to listOf(PRIMARY)).forEach { (account, all) ->
            api.calls.clear()
            api.items = { all }
            api.replies += null
            val vm = launchVm()
            vm.openAccount(account)
            vm.askDelete()
            runCurrent()
            assertEquals(PayoutDialog.Delete(PayoutOp.Delete(account, null, last = all.size == 1)), vm.s.dialog)
            vm.confirmDelete()
            vm.confirmDelete()
            runCurrent()
            assertEquals(DeletePayoutRequest(), api.calls.single().body)
            assertEquals(PayoutMessage.Deleted, vm.s.message)
            assertNull(vm.s.dialog)
        }
        assertEquals(0, otpSent)
    }

    @Test
    fun `xoa mat phan hoi thi danh sach moi cho biet ket qua`() = runTest {
        api.replies += listOf(lost, lost)
        val vm = launchVm()
        vm.openAccount(SECOND)
        vm.askDelete()
        runCurrent()
        vm.confirmDelete()
        runCurrent()
        assertEquals(PayoutMessage.DeleteUnknown, vm.s.message)
        vm.openAccount(SECOND)
        vm.askDelete()
        runCurrent()
        api.items = { listOf(PRIMARY) }
        vm.confirmDelete()
        runCurrent()
        assertEquals(PayoutMessage.Deleted, vm.s.message)
        assertEquals(listOf(PRIMARY), vm.s.items)
    }

    @Test
    fun `tai khoan phu vua thanh chinh o may khac thi khong xoa am tham`() = runTest {
        api.replies += httpError(422, "VALIDATION_FAILED")
        val vm = launchVm()
        vm.openAccount(SECOND)
        vm.askDelete()
        runCurrent()
        vm.confirmDelete()
        runCurrent()
        assertEquals(PayoutMessage.ListChanged, vm.s.message)
        assertNull(vm.s.dialog)
    }

    @Test
    fun `xoa tai khoan chinh mat phan hoi, thu lai bao 404 thi la da xoa`() = runTest {
        api.replies += listOf(lost, httpError(404, "NOT_FOUND"))
        val vm = launchVm()
        vm.openAccount(PRIMARY)
        vm.askDelete()
        runCurrent()
        vm.confirmDelete()
        runCurrent()
        code(vm)
        assertTrue(vm.s.unknown)
        api.items = { listOf(SECOND) }
        vm.submitCode()
        runCurrent()
        assertEquals(PayoutMessage.Deleted, vm.s.message)
        assertEquals(listOf(SECOND), vm.s.items)
    }
}
