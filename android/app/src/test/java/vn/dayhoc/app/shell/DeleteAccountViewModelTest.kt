package vn.dayhoc.app.shell

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.auth.InMemoryTokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.otp.OtpError
import vn.dayhoc.app.core.session.Roles
import vn.dayhoc.app.teacher.today.OutboxSessions

@OptIn(ExperimentalCoroutinesApi::class)
class DeleteAccountViewModelTest {
    private var roles: () -> List<String> = { listOf(Roles.TEACHER, Roles.PARENT) }
    private var classes: () -> Int = { 0 }
    private var left = OutboxSessions()

    /** Điểm danh còn lại sau khi bấm đồng bộ. */
    private var afterSync: OutboxSessions? = null
    private var unsendable = emptySet<String>()
    private var emailError: ApiError? = null
    private var unsyncedError: Exception? = null
    private var syncs = 0
    private var classChecks = 0
    private val sent = mutableListOf<String>()
    private val expired = MutableStateFlow(false)
    private val cleaned = mutableListOf<String?>()
    private val api = FakeAccountApi()
    private val tokens = InMemoryTokenStore(Tokens("at", "rt"))
    private lateinit var deletion: AccountDeletion

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.vm() = DeleteAccountViewModel(
        loadRoles = { roles() },
        loadEmail = { emailError?.let { throw it }; "lan@example.com" },
        sendOtp = { sent += it },
        countActiveClasses = { classChecks++; classes() },
        unsynced = { unsyncedError?.let { throw it }; left },
        sync = { syncs++; afterSync?.let { left = it }; unsendable },
        deletion = deletion,
        sessionExpired = expired,
        now = { currentTime },
    )

    private fun case(block: suspend TestScope.() -> Unit) = runTest {
        deletion = AccountDeletion(api, tokens, { null }, backgroundScope, { "u1" }, { cleaned += it })
        block()
    }

    private fun TestScope.atCode(): DeleteAccountViewModel = vm().also {
        runCurrent()
        it.proceed()
        runCurrent()
        assertEquals(DeleteStep.Code, it.state.value.step)
    }

    private fun waiting(vararg s: String) = OutboxSessions(pending = s.toSet())
    private fun failed(vararg s: String) = OutboxSessions(pending = s.toSet(), failed = s.toSet())

    @Test
    fun `khong vuong gi thi gui ma ngay, xoa xong khoa man`() = case {
        api.replies += null
        val vm = atCode()
        assertEquals(listOf("lan@example.com"), sent)
        vm.onCodeChange("123456")
        assertEquals(0, api.calls.size)
        vm.delete()
        runCurrent()
        assertEquals(1, api.calls.size)
        assertEquals(1, cleaned.size)
        assertTrue(vm.state.value.deleting)
        assertFalse(vm.state.value.canGoBack)
    }

    @Test
    fun `bam xoa hai lan chi gui mot lenh, dang xoa thi khoa lui`() = case {
        api.replies += null
        val gate = CompletableDeferred<Unit>().also { api.gate = it }
        val vm = atCode()
        vm.onCodeChange("123456")
        vm.delete()
        vm.delete()
        runCurrent()
        assertTrue(vm.back())
        assertEquals(DeleteStep.Code, vm.state.value.step)
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, api.calls.size)
    }

    @Test
    fun `tai vai tro loi thi khong cho tiep tuc, thu lai duoc`() = case {
        roles = { throw ApiError.Network }
        val vm = vm()
        runCurrent()
        assertTrue(vm.state.value.failed)
        vm.proceed()
        runCurrent()
        assertTrue(sent.isEmpty())
        roles = { listOf(Roles.PARENT) }
        vm.retry()
        runCurrent()
        assertFalse(vm.state.value.failed)
        assertEquals(listOf(Roles.PARENT), vm.state.value.roles)
    }

    @Test
    fun `chua biet email thi khong hien canh bao thieu ten tai khoan, thu lai duoc`() = case {
        emailError = ApiError.Network
        val vm = vm()
        runCurrent()
        assertEquals(DeleteFailure.Network, vm.state.value.failure)
        assertNull(vm.state.value.roles)
        emailError = null
        vm.retry()
        runCurrent()
        assertEquals("lan@example.com", vm.state.value.email)
        assertEquals(2, vm.state.value.roles?.size)
    }

    @Test
    fun `con lop hoat dong thi chan, chua gui ma`() = case {
        classes = { 2 }
        val vm = vm()
        runCurrent()
        vm.proceed()
        runCurrent()
        assertEquals(DeleteStep.ActiveClasses(2), vm.state.value.step)
        assertTrue(sent.isEmpty())
        assertTrue(vm.back())
        assertEquals(DeleteStep.Warning, vm.state.value.step)
        assertFalse(vm.back())
    }

    @Test
    fun `phu huynh va nguoi chua co vai tro khong kiem lop`() = case {
        listOf(listOf(Roles.PARENT), emptyList()).forEach { r ->
            roles = { r }
            atCode()
        }
        assertEquals(0, classChecks)
    }

    @Test
    fun `dem lop loi mang thi ve canh bao, khong gui ma`() = case {
        classes = { throw ApiError.Timeout }
        val vm = vm()
        runCurrent()
        vm.proceed()
        runCurrent()
        assertEquals(DeleteStep.Warning, vm.state.value.step)
        assertTrue(vm.state.value.failed)
        assertTrue(sent.isEmpty())
        classes = { 0 }
        vm.retry()
        runCurrent()
        assertEquals(DeleteStep.Code, vm.state.value.step)
    }

    @Test
    fun `con diem danh cho gui thi chan truoc khi kiem lop, dong bo xong tu di tiep`() = case {
        left = waiting("s1", "s2")
        val vm = vm()
        runCurrent()
        vm.proceed()
        runCurrent()
        assertEquals(DeleteStep.Unsynced(2), vm.state.value.step)
        assertFalse(vm.state.value.syncFailed)
        assertEquals(0, syncs)
        assertEquals(0, classChecks)

        afterSync = waiting("s2")
        vm.syncNow()
        runCurrent()
        assertEquals(DeleteStep.Unsynced(1), vm.state.value.step)
        assertTrue(vm.state.value.syncFailed)

        afterSync = OutboxSessions()
        vm.syncNow()
        runCurrent()
        assertEquals(DeleteStep.Code, vm.state.value.step)
    }

    @Test
    fun `lo bi tu choi chi hoi bo khi khong con lo gui duoc`() = case {
        left = OutboxSessions(pending = setOf("s1", "s2"), failed = setOf("s2"))
        val vm = vm()
        runCurrent()
        vm.proceed()
        runCurrent()
        assertNull(vm.state.value.drop)

        afterSync = failed("s2")
        vm.syncNow()
        runCurrent()
        assertEquals(DropRequest(setOf("s2"), awaitingUpgrade = false), vm.state.value.drop)

        vm.keepAttendance()
        assertNull(vm.state.value.drop)
        assertEquals(DeleteStep.Unsynced(1), vm.state.value.step)
        assertTrue(sent.isEmpty())

        vm.syncNow()
        runCurrent()
        vm.dropAttendance()
        runCurrent()
        assertEquals(DeleteStep.Code, vm.state.value.step)
        // Chưa xóa tài khoản thì điểm danh vẫn còn trên máy.
        assertEquals(setOf("s2"), left.pending)
    }

    @Test
    fun `lo het luot thu vi loi server thi dong bo lai, khong moi bo`() = case {
        left = OutboxSessions(pending = setOf("s1"), failed = setOf("s1"), stalled = setOf("s1"))
        val vm = vm()
        runCurrent()
        vm.proceed()
        runCurrent()
        assertEquals(DeleteStep.Unsynced(1), vm.state.value.step)
        assertNull(vm.state.value.drop)

        // Server vẫn lỗi: ở lại M06 với câu lỗi.
        vm.syncNow()
        runCurrent()
        assertEquals(1, syncs)
        assertEquals(DeleteStep.Unsynced(1), vm.state.value.step)
        assertTrue(vm.state.value.syncFailed)
        assertNull(vm.state.value.drop)

        afterSync = OutboxSessions()
        vm.syncNow()
        runCurrent()
        assertEquals(DeleteStep.Code, vm.state.value.step)
    }

    @Test
    fun `lo cho nang cap cung hoi bo, cau rieng`() = case {
        left = OutboxSessions(pending = setOf("s1"), awaitingUpgrade = setOf("s1"))
        val vm = vm()
        runCurrent()
        vm.proceed()
        runCurrent()
        assertEquals(DropRequest(setOf("s1"), awaitingUpgrade = true), vm.state.value.drop)
    }

    @Test
    fun `loi khong phai mang thi dung cau loi chung`() = case {
        roles = { throw ApiError.Http("INTERNAL", 500) }
        val vm = vm()
        runCurrent()
        assertEquals(DeleteFailure.Other, vm.state.value.failure)
        roles = { listOf(Roles.TEACHER) }
        vm.retry()
        runCurrent()

        unsyncedError = IllegalStateException("Keystore")
        vm.proceed()
        runCurrent()
        assertEquals(DeleteFailure.Other, vm.state.value.failure)
        unsyncedError = null

        classes = { throw ApiError.Timeout }
        vm.proceed()
        runCurrent()
        assertEquals(DeleteFailure.Network, vm.state.value.failure)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `dong bo gap buoi da huy hoac qua han thi o lai M06, bam tiep moi gui ma`() = case {
        left = waiting("s1", "s2")
        afterSync = OutboxSessions()
        unsendable = setOf("s1")
        val vm = vm()
        runCurrent()
        vm.proceed()
        runCurrent()
        vm.syncNow()
        runCurrent()
        assertEquals(DeleteStep.Unsynced(1), vm.state.value.step)
        assertEquals(1, vm.state.value.unsendable)
        assertFalse(vm.state.value.syncFailed)
        assertTrue(sent.isEmpty())

        // Lùi rồi vào lại mà chưa bấm "Tiếp tục" thì vẫn phải báo.
        vm.back()
        vm.proceed()
        runCurrent()
        assertEquals(1, vm.state.value.unsendable)

        vm.continueWithoutUnsendable()
        runCurrent()
        assertEquals(DeleteStep.Code, vm.state.value.step)
        assertEquals(1, syncs)
    }

    @Test
    fun `vua co buoi khong gui duoc vua co lo bi tu choi thi bao xong moi hoi bo`() = case {
        left = waiting("s1", "s2")
        afterSync = failed("s2")
        unsendable = setOf("s1")
        val vm = vm()
        runCurrent()
        vm.proceed()
        runCurrent()
        vm.syncNow()
        runCurrent()
        assertEquals(DeleteStep.Unsynced(2), vm.state.value.step)
        assertNull(vm.state.value.drop)
        vm.continueWithoutUnsendable()
        runCurrent()
        assertEquals(setOf("s2"), vm.state.value.drop?.sessions)
        assertEquals(0, vm.state.value.unsendable)
    }

    @Test
    fun `kiem tra lai gap buoi khong gui duoc thi bao truoc, bam lan nua moi gui lenh xoa`() = case {
        repeat(2) { api.replies += IOException("mất") }
        api.replies += null
        val vm = atCode()
        vm.onCodeChange("123456")
        vm.delete()
        advanceTimeBy(1_100)
        left = waiting("s1")
        afterSync = OutboxSessions()
        unsendable = setOf("s1")
        vm.recheck()
        runCurrent()
        assertEquals(2, api.calls.size)
        assertEquals(1, vm.state.value.unsendable)
        vm.recheck()
        runCurrent()
        assertEquals(3, api.calls.size)
        assertEquals(1, cleaned.size)
    }

    @Test
    fun `sai ma, het han, khoa`() = case {
        api.replies += httpError(401, "OTP_INVALID", """{"attemptsLeft":4}""")
        api.replies += httpError(429, "OTP_LOCKED", """{"retryAfterSec":600}""")
        val vm = atCode()
        vm.onCodeChange("111111")
        vm.delete()
        runCurrent()
        assertEquals(OtpError.Wrong(4), vm.otp.state.value.error)
        assertFalse(vm.state.value.deleting)
        vm.delete()
        runCurrent()
        assertEquals(1, api.calls.size)

        vm.onCodeChange("222222")
        vm.delete()
        runCurrent()
        assertEquals(600, vm.otp.state.value.lockedFor)
        assertEquals("222222", vm.otp.state.value.code)
        assertEquals(DeleteStep.Code, vm.state.value.step)
    }

    @Test
    fun `server bao con lop khi nhap ma, khong dem duoc thi bo con so`() = case {
        repeat(2) { api.replies += httpError(409, "CONFLICT_STALE", """{"reason":"TENANT_HAS_ACTIVE_CLASSES"}""") }
        val first = atCode()
        classes = { 3 }
        first.onCodeChange("111111")
        first.delete()
        runCurrent()
        assertEquals(DeleteStep.ActiveClasses(3), first.state.value.step)

        classes = { 0 }
        val second = atCode()
        classes = { throw ApiError.Network }
        second.onCodeChange("111111")
        second.delete()
        runCurrent()
        assertEquals(DeleteStep.ActiveClasses(null), second.state.value.step)
    }

    @Test
    fun `con nhan su thi bao rieng, lui ve canh bao`() = case {
        api.replies += httpError(409, "CONFLICT_STALE", """{"reason":"OWNER_HAS_STAFF"}""")
        val vm = atCode()
        vm.onCodeChange("111111")
        vm.delete()
        runCurrent()
        assertEquals(DeleteStep.HasStaff, vm.state.value.step)
        assertTrue(vm.back())
        assertEquals(DeleteStep.Warning, vm.state.value.step)
    }

    /** Mất mạng lúc xóa, rời màn, mở lại vẫn là M09 và gửi lại đúng lệnh cũ. */
    @Test
    fun `chua ro ket qua thi mo lai man van ve M09, kiem tra lai cung khoa`() = case {
        repeat(2) { api.replies += IOException("mất") }
        api.replies += httpError(401, "UNAUTHENTICATED")
        val vm = atCode()
        vm.onCodeChange("123456")
        vm.delete()
        advanceTimeBy(1_100)
        assertEquals(DeleteStep.Unconfirmed(signedIn = true), vm.state.value.step)
        assertTrue(cleaned.isEmpty())
        assertFalse(vm.back())

        val again = vm()
        runCurrent()
        assertEquals(DeleteStep.Unconfirmed(signedIn = true), again.state.value.step)
        again.recheck()
        again.recheck()
        runCurrent()
        assertEquals(3, api.calls.size)
        assertEquals(1, api.calls.toSet().size)
        assertEquals(1, cleaned.size)
    }

    @Test
    fun `kiem tra lai bi bao sai ma thi ve man nhap ma, xin ma moi duoc`() = case {
        repeat(2) { api.replies += IOException("mất") }
        api.replies += httpError(401, "OTP_INVALID")
        val vm = atCode()
        vm.onCodeChange("123456")
        vm.delete()
        advanceTimeBy(1_100)
        val again = vm()
        runCurrent()
        again.recheck()
        runCurrent()
        assertEquals(DeleteStep.Code, again.state.value.step)
        assertEquals(OtpError.Expired, again.otp.state.value.error)
        again.resendCode()
        runCurrent()
        assertEquals(2, sent.size)
        assertFalse(deletion.pending.value)
    }

    /** Rời M09 rồi điểm danh tiếp: phải gửi hoặc hỏi bỏ trước khi gửi lại lệnh xóa. */
    @Test
    fun `kiem tra lai khi co diem danh moi thi khong gui lenh xoa cho toi khi giai quyet`() = case {
        repeat(2) { api.replies += IOException("mất") }
        api.replies += null
        val vm = atCode()
        vm.onCodeChange("123456")
        vm.delete()
        advanceTimeBy(1_100)
        left = waiting("s1")
        vm.recheck()
        runCurrent()
        assertEquals(1, syncs)
        assertEquals(2, api.calls.size)
        assertTrue(vm.state.value.syncFailed)
        assertTrue(vm.state.value.step is DeleteStep.Unconfirmed)

        afterSync = failed("s1")
        vm.recheck()
        runCurrent()
        assertEquals(2, api.calls.size)
        assertEquals(1, vm.state.value.drop?.count)
        vm.dropAttendance()
        runCurrent()
        assertEquals(3, api.calls.size)
        assertEquals(1, cleaned.size)
    }

    @Test
    fun `phien het trong luc chua ro thi doi sang dang nhap lai, khong lui duoc`() = case {
        repeat(2) { api.replies += IOException("mất") }
        val vm = atCode()
        vm.onCodeChange("123456")
        vm.delete()
        advanceTimeBy(1_100)
        expired.value = true
        runCurrent()
        assertEquals(DeleteStep.Unconfirmed(signedIn = false), vm.state.value.step)
        assertFalse(vm.state.value.canGoBack)
    }

    @Test
    fun `hau qua theo tung vai tro`() {
        assertEquals(4, consequences(Roles.TEACHER).second.size)
        assertEquals(R.string.delete_as_parent to listOf(R.string.delete_parent_links, R.string.delete_parent_kept), consequences(Roles.PARENT))
        assertEquals(R.string.delete_as_student to listOf(R.string.delete_student), consequences(Roles.STUDENT))
    }
}
