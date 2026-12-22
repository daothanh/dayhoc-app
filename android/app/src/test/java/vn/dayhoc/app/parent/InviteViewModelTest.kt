package vn.dayhoc.app.parent

import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

/** #45: P05a nhập mã/link mời trên ParentViewModel. */
@OptIn(ExperimentalCoroutinesApi::class)
class InviteViewModelTest {
    private val api = FakeParentApi()
    private val selected = MutableStateFlow<String?>(null)
    private var now = Instant.parse("2026-12-16T12:00:00Z")

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = ParentViewModel(api, selected, { now }, VN)

    @Test
    fun `thanh cong tai lai danh sach, chon con moi, bao da them`() = runTest {
        var children = listOf(child("a"))
        api.students = { FamilyStudentListDto(children) }
        api.redeem = {
            children = children + child("new", "Nguyễn Minh")
            InviteAcceptedDto("m1", "new", "Nguyễn Minh")
        }
        val vm = vm()
        advanceUntilIdle()
        assertEquals("a", vm.state.value.selectedId)

        vm.redeem(" 7k3q-z9xm ")
        assertEquals(true, vm.state.value.redeeming)
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.redeeming)
        assertEquals("new", s.selectedId)
        assertEquals("new", selected.value)
        assertEquals("Nguyễn Minh", s.added)
        assertEquals(listOf("students", "attendance:a", "redeem:7K3QZ9XM", "students", "attendance:new"), api.familyCalls)
        vm.addedShown()
        assertNull(vm.state.value.added)
    }

    @Test
    fun `link goi accept bang token`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.redeem("https://dayhoc.app/i#t=tok123")
        advanceUntilIdle()
        assertEquals(listOf("acceptInvite:tok123"), api.calls.filter { it.startsWith("acceptInvite") })
    }

    @Test
    fun `sai dinh dang bao loi khong goi server`() = runTest {
        val vm = vm()
        advanceUntilIdle()
        vm.redeem("abc")
        assertEquals(InviteError.Format, vm.state.value.inviteError)
        assertEquals(emptyList<String>(), api.inviteKeys)
        vm.clearInviteError()
        assertNull(vm.state.value.inviteError)
    }

    @Test
    fun `410 INVITE_INVALID, gui lai y het giu khoa, doi ma thi khoa moi`() = runTest {
        api.redeem = { throw ApiError.Http(ParentApi.INVITE_INVALID, 410) }
        val vm = vm()
        advanceUntilIdle()
        vm.redeem("7K3QZ9XM")
        advanceUntilIdle()
        assertEquals(InviteError.Invalid, vm.state.value.inviteError)
        assertFalse(vm.state.value.redeeming)
        // Cùng khóa: server phát lại 410 đã lưu, không tính thêm một lần sai.
        vm.redeem("7K3QZ9XM")
        advanceUntilIdle()
        assertEquals(api.inviteKeys[0], api.inviteKeys[1])
        vm.redeem("AAAABBBB")
        advanceUntilIdle()
        assertNotEquals(api.inviteKeys[0], api.inviteKeys[2])
    }

    @Test
    fun `429 khoa dem nguoc theo retryAfterSec va chan gui toi het gio`() = runTest {
        api.redeem = {
            throw ApiError.Http(ParentApi.INVITE_CODE_LOCKED, 429, JsonObject(mapOf("retryAfterSec" to JsonPrimitive(840))), retryAfterSec = 840)
        }
        val vm = vm()
        advanceUntilIdle()
        vm.redeem("7K3QZ9XM")
        advanceUntilIdle()
        assertEquals(now.plusSeconds(840), vm.state.value.lockedUntil)
        assertNull(vm.state.value.inviteError)

        vm.redeem("7K3QZ9XM")
        advanceUntilIdle()
        assertEquals(1, api.inviteKeys.size)

        now = now.plusSeconds(841)
        vm.redeem("7K3QZ9XM")
        advanceUntilIdle()
        assertEquals(2, api.inviteKeys.size)
    }

    @Test
    fun `403 CONSENT_REQUIRED chuyen sang P01a`() = runTest {
        api.redeem = { throw consentRequired("2026-12-20") }
        val vm = vm()
        advanceUntilIdle()
        vm.redeem("7K3QZ9XM")
        advanceUntilIdle()
        assertEquals(ParentPhase.Consent, vm.state.value.phase)
        assertEquals("2026-12-20", vm.state.value.termsVersion)
        assertFalse(vm.state.value.redeeming)
    }

    @Test
    fun `mat mang bao ngoai tuyen, thu lai cung ma giu khoa, doi ma thi khoa moi`() = runTest {
        api.redeem = { throw ApiError.Network }
        val vm = vm()
        advanceUntilIdle()
        vm.redeem("7K3QZ9XM")
        advanceUntilIdle()
        assertEquals(InviteError.Network, vm.state.value.inviteError)
        vm.redeem("7k3q z9xm")
        advanceUntilIdle()
        assertEquals(api.inviteKeys[0], api.inviteKeys[1])

        api.redeem = { throw ApiError.Http("INTERNAL", 503) }
        vm.redeem("7K3QZ9XM")
        advanceUntilIdle()
        assertEquals(InviteError.Generic, vm.state.value.inviteError)
        assertEquals(api.inviteKeys[0], api.inviteKeys[2])

        vm.redeem("AAAABBBB")
        advanceUntilIdle()
        assertNotEquals(api.inviteKeys[0], api.inviteKeys[3])
    }
}
