package vn.dayhoc.app.core.notifications

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError

private val zone = ZoneId.of("Asia/Ho_Chi_Minh")

private fun dto(type: String, payload: String = "{}", id: String = "n1", readAt: String? = null, at: String = "2026-11-09T08:05:00+07:00") =
    NotificationDto(id, type, "normal", Json.parseToJsonElement(payload), readAt, at)

class NotificationRulesTest {
    private fun map(d: NotificationDto) = toNotificationItem(d, zone)

    @Test
    fun `bao vang co ly do`() {
        val n = map(dto("student_absence_reported", """{"studentName":"Nguyễn An","className":"Toán 9A","sessionStartsAt":"2026-11-16T17:30:00+07:00","reason":"sick"}"""))!!
        assertEquals(NotificationKind.AbsenceReported, n.kind)
        assertEquals(listOf("Nguyễn An", "T2 16/11"), n.titleArgs)
        assertEquals("sick", n.reason)
        assertEquals("Nguyễn An", n.avatarName)
        assertEquals("08:05", n.time)
        assertTrue(n.unread)
    }

    @Test
    fun `ly do ca nhan khong them tien to, hai ly do con lai co`() {
        assertEquals(AbsenceReasonRes(R.string.attendance_reason_sick, R.string.notif_absence_reason_plain), absenceReasonRes("sick"))
        assertEquals(AbsenceReasonRes(R.string.attendance_reason_family, R.string.notif_absence_reason), absenceReasonRes("family"))
        assertEquals(AbsenceReasonRes(R.string.attendance_reason_other, R.string.notif_absence_reason), absenceReasonRes("other"))
        assertNull(absenceReasonRes("la"))
        assertNull(absenceReasonRes(null))
    }

    @Test
    fun `bao vang reason null va thoi gian theo mui gio may`() {
        val n = map(dto("student_absence_reported", """{"studentName":"An","className":"X","sessionStartsAt":"2026-11-15T20:00:00Z","reason":null}""", at = "2026-11-09T23:30:00Z", readAt = "2026-11-10T00:00:00Z"))!!
        assertNull(n.reason)
        assertEquals(listOf("An", "T2 16/11"), n.titleArgs) // 20:00Z = 03:00 16/11 giờ VN
        assertEquals("06:30", n.time)
        assertEquals(LocalDate.of(2026, 11, 10), n.day)
        assertFalse(n.unread)
    }

    @Test
    fun `cac loai con lai`() {
        val claim = map(dto("payment_claim_created", """{"claimId":"c","invoiceId":"i"}"""))!!
        assertEquals(NotificationKind.PaymentClaim to NotificationTarget.Claim("c", "i"), claim.kind to claim.target)
        val b = map(dto("billing_ready", """{"periodMonth":"2026-10-01","draftCount":12,"draftTotalAmount":2500000}"""))!!
        assertEquals(listOf("10"), b.titleArgs)
        assertEquals(listOf("12", "2.500.000 đ"), b.subtitleArgs)
        assertEquals(listOf("2026", "800"), map(dto("tax_threshold_alert", """{"fiscalYear":2026,"milestone":"800m"}"""))!!.titleArgs)
        assertEquals(listOf("7"), map(dto("subscription_expiring", """{"offsetDays":7}"""))!!.titleArgs)
        assertEquals(NotificationKind.SubscriptionActivated, map(dto("subscription_activated"))!!.kind)
        assertEquals(listOf("An", "Toán"), map(dto("student_absent", """{"studentName":"An","className":"Toán","sessionStartsAt":"2026-11-16T17:30:00+07:00"}"""))!!.titleArgs)
        assertEquals(listOf("An"), map(dto("student_absent_correction", """{"studentName":"An","className":"Toán","sessionStartsAt":"2026-11-16T17:30:00+07:00"}"""))!!.titleArgs)
        assertEquals(listOf("Toán"), map(dto("schedule_changed", """{"className":"Toán","change":"moved"}"""))!!.titleArgs)
    }

    @Test
    fun `type la, thieu truong thi thanh dong chung, gio sai thi bo qua`() {
        for (d in listOf(dto("something_new", """{"a":1}"""), dto("student_absence_reported", """{"className":"X"}"""), dto("billing_ready", """{"periodMonth":"x"}"""), dto("tax_threshold_alert", """{"fiscalYear":2026,"milestone":"1b"}"""))) {
            assertEquals(NotificationKind.Unknown, map(d)!!.kind)
        }
        assertNull(map(dto("subscription_activated", at = "khong-phai-gio")))
    }

    @Test
    fun `gom theo ngay giu thu tu`() {
        val a = map(dto("subscription_activated", id = "a", at = "2026-11-09T10:00:00+07:00"))!!
        val b = map(dto("subscription_activated", id = "b", at = "2026-11-09T09:00:00+07:00"))!!
        val c = map(dto("subscription_activated", id = "c", at = "2026-11-08T22:00:00+07:00"))!!
        val g = groupByDay(listOf(a, b, c))
        assertEquals(listOf(LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 8)), g.map { it.day })
        assertEquals(listOf("a", "b"), g[0].items.map { it.id })
        assertTrue(groupByDay(emptyList()).isEmpty())
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val api = FakeApi()
    private fun vm() = NotificationsViewModel(api, zone)

    @Test
    fun `tai trang dau giu type la, phan trang theo cursor`() = runTest {
        api.pages["first"] = NotificationPageDto(listOf(dto("subscription_activated", id = "1"), dto("zzz", id = "x")), "c2", 2)
        api.pages["c2"] = NotificationPageDto(listOf(dto("subscription_activated", id = "1"), dto("subscription_activated", id = "2")), null, 2)
        val vm = vm()
        vm.refresh(); advanceUntilIdle()
        assertEquals(listOf("1", "x"), vm.state.value.items.map { it.id })
        assertEquals(2, vm.state.value.unreadCount)
        vm.loadMore(); advanceUntilIdle()
        assertEquals(listOf("1", "x", "2"), vm.state.value.items.map { it.id }) // trùng id bị bỏ
        assertNull(vm.state.value.nextCursor)
        vm.loadMore(); advanceUntilIdle()
        assertEquals(listOf<String?>(null, "c2"), api.cursors)
    }

    @Test
    fun `loi lan dau thi failed, thu lai duoc`() = runTest {
        api.error = ApiError.Network
        val vm = vm()
        vm.refresh(); advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        api.error = null
        api.pages["first"] = NotificationPageDto(emptyList(), null, 0)
        vm.refresh(); advanceUntilIdle()
        assertFalse(vm.state.value.failed)
        assertTrue(vm.state.value.loaded)
    }

    @Test
    fun `cham dong, da doc ngay, giam so, loi thi tra ve chua doc`() = runTest {
        api.pages["first"] = NotificationPageDto(listOf(dto("subscription_activated", id = "1"), dto("subscription_activated", id = "2")), null, 2)
        val vm = vm()
        vm.refresh(); advanceUntilIdle()
        vm.markRead("1")
        assertFalse(vm.state.value.items[0].unread)
        assertEquals(1, vm.state.value.unreadCount)
        advanceUntilIdle()
        assertEquals(listOf(listOf("1")), api.read)

        api.readError = ApiError.Network
        vm.markRead("2"); advanceUntilIdle()
        assertTrue(vm.state.value.items[1].unread)
        assertEquals(1, vm.state.value.unreadCount)
    }

    private val claim = """{"claimId":"c","invoiceId":"i"}"""

    @Test
    fun `cham push bao chuyen khoan thi mo tin o trang dau va danh dau da doc`() = runTest {
        api.pages["first"] = NotificationPageDto(listOf(dto("subscription_activated", id = "1"), dto("payment_claim_created", claim, id = "2")), null, 2)
        val vm = vm()
        vm.refresh()
        // Lượt tải của màn chạy trước không được nuốt lần chạm push.
        vm.openPushed("2")
        advanceUntilIdle()
        assertEquals("c", vm.state.value.open?.target.let { (it as? NotificationTarget.Claim)?.claimId })
        assertEquals(listOf(listOf("2")), api.read)
        // Lượt tải khác xong trước khi màn kịp mở: không được làm mất.
        vm.refresh(); advanceUntilIdle()
        assertEquals("c", vm.state.value.open?.target.let { (it as? NotificationTarget.Claim)?.claimId })
        vm.opened()
        vm.refresh(); advanceUntilIdle()
        assertNull(vm.state.value.open)
    }

    @Test
    fun `push khong thay tin thi o lai danh sach, loai la chi danh dau da doc`() = runTest {
        api.pages["first"] = NotificationPageDto(listOf(dto("zzz", id = "1")), null, 1)
        val vm = vm()
        vm.openPushed("cua-khong-gian-khac"); advanceUntilIdle()
        assertNull(vm.state.value.open)
        assertTrue(api.read.isEmpty())
        vm.openPushed("1"); advanceUntilIdle()
        assertNull(vm.state.value.open)
        assertEquals(listOf(listOf("1")), api.read)
        api.read.clear()
        // Tin tới trang đầu sau đó cũng không tự mở.
        api.pages["first"] = NotificationPageDto(listOf(dto("payment_claim_created", claim, id = "cua-khong-gian-khac")), null, 1)
        vm.refresh(); advanceUntilIdle()
        assertNull(vm.state.value.open)
        assertTrue(api.read.isEmpty())
    }

    @Test
    fun `push cu nam o trang sau thi tim tiep toi khi thay`() = runTest {
        api.pages["first"] = NotificationPageDto(listOf(dto("subscription_activated", id = "1")), "c2", 9)
        api.pages["c2"] = NotificationPageDto(listOf(dto("subscription_activated", id = "1"), dto("payment_claim_created", claim, id = "cu")), "c3", 7)
        val vm = vm()
        vm.openPushed("cu"); advanceUntilIdle()
        assertEquals("cu", vm.state.value.open?.id)
        assertEquals(listOf("1", "cu"), vm.state.value.items.map { it.id })
        assertEquals("c3", vm.state.value.nextCursor)
        assertEquals(listOf<String?>(null, "c2"), api.cursors)
        // Không có thì dừng ở giới hạn, không tải mãi.
        api.cursors.clear()
        api.pages["c2"] = NotificationPageDto(listOf(dto("subscription_activated", id = "2")), "c2", 7)
        vm.openPushed("khong-co"); advanceUntilIdle()
        assertEquals(5, api.cursors.size)
    }

    @Test
    fun `da di cho khac thi tin tai xong muon khong tu mo`() = runTest {
        api.error = ApiError.Network
        val vm = vm()
        vm.openPushed("2"); advanceUntilIdle()
        vm.forgetPushed()
        api.error = null
        api.pages["first"] = NotificationPageDto(listOf(dto("payment_claim_created", claim, id = "2")), null, 1)
        vm.refresh(); advanceUntilIdle()
        assertNull(vm.state.value.open)
    }

    @Test
    fun `dang tai push ma cham dong khac thi khong tu mo tin cua push`() = runTest {
        api.pages["first"] = NotificationPageDto(listOf(dto("subscription_activated", id = "1", readAt = "2026-11-10T00:00:00Z"), dto("payment_claim_created", claim, id = "2")), null, 1)
        val vm = vm()
        vm.refresh(); advanceUntilIdle()
        vm.openPushed("2")
        vm.markRead("1")
        advanceUntilIdle()
        assertNull(vm.state.value.open)
    }

    @Test
    fun `cham push luc dang tai them thi van tai them duoc sau do`() = runTest {
        api.pages["first"] = NotificationPageDto(listOf(dto("subscription_activated", id = "1")), "c2", 2)
        api.pages["c2"] = NotificationPageDto(listOf(dto("subscription_activated", id = "2")), null, 2)
        val vm = vm()
        vm.refresh(); advanceUntilIdle()
        vm.loadMore()
        api.error = ApiError.Network
        vm.openPushed("1"); advanceUntilIdle()
        assertFalse(vm.state.value.loadingMore)
        api.error = null
        vm.loadMore(); advanceUntilIdle()
        assertEquals(listOf("1", "2"), vm.state.value.items.map { it.id })
    }

    @Test
    fun `hai may hai vai tro, moi may chi thay tin va so cua vai tro minh`() = runTest {
        val server = TwoRoles()
        val teacher = NotificationsViewModel(server, zone, membershipId = "gv")
        val parent = NotificationsViewModel(server, zone, membershipId = "ph")
        teacher.refresh(); parent.refresh(); advanceUntilIdle()
        assertEquals(listOf("gv1"), teacher.state.value.items.map { it.id })
        assertEquals(listOf("ph1"), parent.state.value.items.map { it.id })
        teacher.loadMore(); parent.loadMore(); advanceUntilIdle()
        assertEquals(listOf("gv1", "gv2"), teacher.state.value.items.map { it.id })
        assertEquals(listOf("ph1", "ph2"), parent.state.value.items.map { it.id })
        teacher.markRead("gv1"); parent.markAllRead(); advanceUntilIdle()
        assertEquals(1, teacher.state.value.unreadCount)
        assertEquals(0, parent.state.value.unreadCount)
        assertEquals(setOf("gv1", "ph1", "ph2"), server.read)
        // Chạm push cũng tìm trong đúng vai trò.
        teacher.openPushed("gv2"); advanceUntilIdle()
        assertEquals(0, teacher.state.value.unreadCount)
        assertEquals(setOf("gv", "ph"), server.asked)
    }

    @Test
    fun `vai tro bi thu hoi thi bao loi 404 len tren`() = runTest {
        val errors = mutableListOf<ApiError>()
        api.error = ApiError.Http("NOT_FOUND", 404)
        NotificationsViewModel(api, zone, { errors += it }, "ph").refresh()
        advanceUntilIdle()
        assertEquals(listOf<ApiError?>(api.error), errors)
    }

    @Test
    fun `push luc mat mang thi Thu lai mo dung tin`() = runTest {
        api.error = ApiError.Network
        val vm = vm()
        vm.openPushed("2"); advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        api.error = null
        api.pages["first"] = NotificationPageDto(listOf(dto("payment_claim_created", claim, id = "2")), null, 1)
        vm.refresh(); advanceUntilIdle()
        assertEquals("2", vm.state.value.open?.id)
    }

    @Test
    fun `doc het gui theo lo 100`() = runTest {
        val items = (1..230).map { dto("subscription_activated", id = "id$it") }
        api.pages["first"] = NotificationPageDto(items, null, 230)
        val vm = vm()
        vm.refresh(); advanceUntilIdle()
        vm.markAllRead(); advanceUntilIdle()
        assertEquals(listOf(100, 100, 30), api.read.map { it.size })
        assertTrue(vm.state.value.items.none { it.unread })
        assertEquals(0, vm.state.value.unreadCount)
    }

    @Test
    fun `doc het gui ca ma tin gio hong chua doc`() = runTest {
        api.pages["first"] = NotificationPageDto(listOf(dto("subscription_activated", id = "1"), dto("zzz", id = "hidden", at = "?")), null, 2)
        val vm = vm()
        vm.refresh(); advanceUntilIdle()
        assertEquals(setOf("hidden"), vm.state.value.hiddenUnreadIds)
        vm.markAllRead(); advanceUntilIdle()
        assertEquals(listOf(listOf("1", "hidden")), api.read)
        assertEquals(0, vm.state.value.unreadCount)
        assertTrue(vm.state.value.hiddenUnreadIds.isEmpty())
    }

    /** Mỗi vai trò hai tin ở hai trang. Không gửi vai trò thì trả của `gv` (vai trò server lưu). */
    private class TwoRoles : NotificationsApi {
        val read = mutableSetOf<String>()
        val asked = mutableSetOf<String?>()

        private fun unread(m: String) = listOf("${m}1", "${m}2").count { it !in read }

        override suspend fun list(membershipId: String?, cursor: String?, limit: Int): NotificationPageDto {
            asked += membershipId
            val m = membershipId ?: "gv"
            val id = if (cursor == null) "${m}1" else "${m}2"
            val item = dto(if (m == "gv") "subscription_activated" else "schedule_changed", id = id, readAt = "2026-11-09T09:00:00+07:00".takeIf { id in read })
            return NotificationPageDto(listOf(item), if (cursor == null) "c2" else null, unread(m))
        }

        override suspend fun markRead(key: String, body: MarkReadRequest): MarkReadResult {
            asked += body.membershipId
            val m = body.membershipId ?: "gv"
            val mine = body.ids.filter { it.startsWith(m) }
            read += mine
            return MarkReadResult(mine.size, unread(m))
        }
    }

    private class FakeApi : NotificationsApi {
        val pages = mutableMapOf<String, NotificationPageDto>()
        val cursors = mutableListOf<String?>()
        val read = mutableListOf<List<String>>()
        var error: ApiError? = null
        var readError: ApiError? = null
        var unread = 0

        override suspend fun list(membershipId: String?, cursor: String?, limit: Int): NotificationPageDto {
            error?.let { throw it }
            cursors += cursor
            return pages[cursor ?: "first"]!!.also { unread = it.unreadCount }
        }

        override suspend fun markRead(key: String, body: MarkReadRequest): MarkReadResult {
            readError?.let { throw it }
            read += body.ids
            unread = (unread - body.ids.size).coerceAtLeast(0)
            return MarkReadResult(body.ids.size, unread)
        }
    }
}
