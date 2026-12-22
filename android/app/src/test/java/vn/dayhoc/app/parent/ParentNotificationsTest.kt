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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.notifications.MarkReadRequest
import vn.dayhoc.app.core.notifications.MarkReadResult
import vn.dayhoc.app.core.notifications.NotificationDto
import vn.dayhoc.app.core.notifications.NotificationPageDto
import vn.dayhoc.app.core.notifications.NotificationsApi
import vn.dayhoc.app.core.notifications.NotificationsViewModel

/** #48: tab Thông báo của phụ huynh (danh sách, trống, lỗi, đánh dấu đã đọc cập nhật huy hiệu, 403 → P01a, chạm push). */
@OptIn(ExperimentalCoroutinesApi::class)
class ParentNotificationsTest {
    private val parentApi = FakeParentApi()
    private val api = FakeNotificationsApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun invoice(id: String) = NotificationDto(
        id, "invoice_issued", "normal",
        Json.parseToJsonElement("""{"invoiceId":"i","studentId":"s","studentName":"Bảo","periodMonth":"2026-11-01","totalAmount":1200000,"dueDate":"2026-11-20"}""") as JsonObject,
        null, "2026-11-09T08:05:00+07:00",
    )

    @Test
    fun `tai danh sach va so chua doc cho huy hieu`() = runTest {
        api.page = NotificationPageDto(listOf(invoice("1"), invoice("2")), null, 2)
        val vm = NotificationsViewModel(api, VN)
        vm.refresh(); advanceUntilIdle()
        assertEquals(listOf("1", "2"), vm.state.value.items.map { it.id })
        assertEquals(2, vm.state.value.unreadCount)
    }

    @Test
    fun `danh sach trong`() = runTest {
        api.page = NotificationPageDto(emptyList(), null, 0)
        val vm = NotificationsViewModel(api, VN)
        vm.refresh(); advanceUntilIdle()
        assertTrue(vm.state.value.loaded)
        assertTrue(vm.state.value.items.isEmpty())
        assertEquals(0, vm.state.value.unreadCount)
    }

    @Test
    fun `loi mang lan dau thi failed va ngoai tuyen`() = runTest {
        api.error = ApiError.Network
        val vm = NotificationsViewModel(api, VN)
        vm.refresh(); advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        assertTrue(vm.state.value.offline)
        api.error = null
        api.page = NotificationPageDto(emptyList(), null, 0)
        vm.refresh(); advanceUntilIdle()
        assertFalse(vm.state.value.failed)
        assertFalse(vm.state.value.offline)
    }

    @Test
    fun `cham dong danh dau da doc va huy hieu lay so cua server`() = runTest {
        api.page = NotificationPageDto(listOf(invoice("1"), invoice("2")), null, 5)
        val vm = NotificationsViewModel(api, VN)
        vm.refresh(); advanceUntilIdle()
        vm.markRead("1")
        assertEquals(4, vm.state.value.unreadCount)
        api.unreadAfterRead = 3
        advanceUntilIdle()
        assertEquals(listOf("1"), api.read)
        assertEquals(3, vm.state.value.unreadCount)
        assertFalse(vm.state.value.items[0].unread)
    }

    @Test
    fun `403 CONSENT_REQUIRED o tab Thong bao thi ve P01a`() = runTest {
        parentApi.students = { FamilyStudentListDto(emptyList()) }
        val parent = ParentViewModel(parentApi, MutableStateFlow(null), { Instant.parse("2026-12-16T12:00:00Z") }, VN)
        advanceUntilIdle()
        assertEquals(ParentPhase.Ready, parent.state.value.phase)

        api.error = consentRequired("2026-12-01")
        val vm = NotificationsViewModel(api, VN, parent::onApiError)
        vm.refresh(); advanceUntilIdle()
        assertEquals(ParentPhase.Consent, parent.state.value.phase)
        assertEquals("2026-12-01", parent.state.value.termsVersion)
    }

    @Test
    fun `loi khac o tab Thong bao khong doi trang thai phu huynh`() = runTest {
        parentApi.students = { FamilyStudentListDto(emptyList()) }
        val parent = ParentViewModel(parentApi, MutableStateFlow(null), { Instant.parse("2026-12-16T12:00:00Z") }, VN)
        advanceUntilIdle()
        api.error = ApiError.Network
        val vm = NotificationsViewModel(api, VN, parent::onApiError)
        vm.refresh(); advanceUntilIdle()
        assertEquals(ParentPhase.Ready, parent.state.value.phase)
    }

    @Test
    fun `cham push chuyen sang tab Thong bao mot lan`() {
        val open = MutableStateFlow(false)
        assertEquals(TAB_CHILD, tabAfterPush(open, null, TAB_CHILD))
        open.value = true
        assertEquals(TAB_NOTIFICATIONS, tabAfterPush(open, "invoice_issued", TAB_CHILD))
        assertFalse(open.value)
        assertEquals(TAB_CHILD, tabAfterPush(open, null, TAB_CHILD))
        // Không rõ loại thì vẫn mở tab Thông báo.
        open.value = true
        assertEquals(TAB_NOTIFICATIONS, tabAfterPush(open, null, TAB_CHILD))
    }

    @Test
    fun `push cua vai tro giao vien khong chuyen tab, khong tieu thu`() {
        val open = MutableStateFlow(true)
        assertEquals(TAB_CHILD, tabAfterPush(open, "billing_ready", TAB_CHILD))
        assertTrue(open.value)
    }

    private class FakeNotificationsApi : NotificationsApi {
        var page = NotificationPageDto(emptyList(), null, 0)
        var error: ApiError? = null
        var unreadAfterRead = 0
        val read = mutableListOf<String>()

        override suspend fun list(cursor: String?, limit: Int): NotificationPageDto {
            error?.let { throw it }
            return page
        }

        override suspend fun markRead(key: String, body: MarkReadRequest): MarkReadResult {
            read += body.ids
            return MarkReadResult(body.ids.size, unreadAfterRead)
        }
    }
}
