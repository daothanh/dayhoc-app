package vn.dayhoc.app.core.notifications

import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.dayhoc.app.core.session.Roles

/** #48: loại thông báo của phụ huynh theo payload trong contract (`/v1/notifications`), cùng một bộ ánh xạ. */
class NotificationKindsTest {
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")

    private fun map(type: String, payload: String) =
        toNotificationItem(NotificationDto("n1", type, "normal", Json.parseToJsonElement(payload) as JsonObject, null, "2026-11-09T08:05:00+07:00"), zone)

    @Test
    fun `vang hoc va dieu chinh diem danh`() {
        val a = map("student_absent", """{"studentId":"s","studentName":"Bảo","classId":"c","className":"Toán 9A","sessionId":"x","sessionStartsAt":"2026-11-16T17:30:00+07:00"}""")!!
        assertEquals(NotificationKind.StudentAbsent, a.kind)
        assertEquals(listOf("Bảo", "Toán 9A"), a.titleArgs)
        assertEquals("Bảo", a.avatarName)
        assertEquals(NotificationKind.AbsentCorrection, map("student_absent_correction", """{"studentName":"Bảo","className":"Toán"}""")!!.kind)
    }

    @Test
    fun `doi lich buoi theo loai doi`() {
        val p = """"classId":"c","className":"Toán","sessionId":"x","sessionStartsAt":"2026-11-16T17:30:00+07:00","previousStartsAt":null,"reason":null"""
        val r = map("schedule_changed", """{$p,"change":"rescheduled"}""")!!
        assertEquals(NotificationKind.ScheduleChanged, r.kind)
        assertEquals(listOf("Toán"), r.titleArgs)
        assertEquals(listOf("rescheduled", "T2 16/11 17:30"), r.subtitleArgs)
        assertEquals("cancelled", map("schedule_changed", """{$p,"change":"cancelled"}""")!!.subtitleArgs[0])
        assertEquals("makeup", map("schedule_changed", """{$p,"change":"makeup"}""")!!.subtitleArgs[0])
    }

    @Test
    fun `doi lich lap cua lop`() {
        val n = map("schedule_rules_changed", """{"classId":"c","className":"Toán","firstAffectedOn":"2026-12-01","sessionsChanged":3,"sessionsRemoved":0,"sessionsAdded":1}""")!!
        assertEquals(NotificationKind.ScheduleRulesChanged, n.kind)
        assertEquals(listOf("Toán", "01/12"), n.titleArgs)
    }

    @Test
    fun `hoa don, thu tien, nhac no`() {
        val i = map("invoice_issued", """{"invoiceId":"i","studentId":"s","studentName":"Bảo","periodMonth":"2026-11-01","totalAmount":1200000,"dueDate":"2026-11-20"}""")!!
        assertEquals(NotificationKind.InvoiceIssued, i.kind)
        assertEquals(listOf("11", "Bảo"), i.titleArgs)
        assertEquals(listOf("1.200.000 đ", "20/11"), i.subtitleArgs)

        val base = """"invoiceId":"i","paymentId":"p","studentId":"s","studentName":"Bảo","amount":500000,"paidOn":"2026-11-10""""
        val part = map("payment_recorded", """{$base,"status":"partially_paid","remainingAmount":700000}""")!!
        assertEquals(NotificationKind.PaymentRecorded, part.kind)
        assertEquals(listOf("500.000 đ", "Bảo"), part.titleArgs)
        assertEquals(listOf("700.000 đ"), part.subtitleArgs)
        assertEquals(emptyList<String>(), map("payment_recorded", """{$base,"status":"paid","remainingAmount":0}""")!!.subtitleArgs)

        val r = map("payment_reminder", """{"invoiceId":"i","studentId":"s","studentName":"Bảo","offsetDays":3,"remainingAmount":700000,"dueDate":"2026-11-20"}""")!!
        assertEquals(NotificationKind.PaymentReminder, r.kind)
        assertEquals(listOf("Bảo"), r.titleArgs)
        assertEquals(listOf("700.000 đ", "20/11"), r.subtitleArgs)
    }

    @Test
    fun `tu choi bao chuyen khoan hien ly do cua giao vien`() {
        val n = map("payment_claim_rejected", """{"claimId":"c","invoiceId":"i","reason":"Chưa thấy tiền về"}""")!!
        assertEquals(NotificationKind.PaymentClaimRejected, n.kind)
        assertEquals(listOf("Chưa thấy tiền về"), n.subtitleArgs)
        assertEquals(emptyList<String>(), map("payment_claim_rejected", """{"claimId":"c","invoiceId":"i"}""")!!.subtitleArgs)
    }

    @Test
    fun `loai la hoac thieu truong thi bo qua`() {
        assertNull(map("homework_due", """{"studentName":"Bảo"}"""))
        assertNull(map("invoice_issued", """{"invoiceId":"i","studentName":"Bảo","periodMonth":"2026-11-01","totalAmount":1,"dueDate":"20/11"}"""))
        assertNull(map("payment_recorded", """{"invoiceId":"i","studentName":"Bảo","amount":1,"status":"refunded","remainingAmount":0}"""))
        assertNull(map("payment_reminder", """{"invoiceId":"i","studentName":"Bảo","dueDate":"2026-11-20"}"""))
        assertNull(map("payment_claim_rejected", """{"invoiceId":"i","reason":"x"}"""))
        assertNull(map("schedule_rules_changed", """{"className":"Toán"}"""))
    }

    @Test
    fun `vai tro theo loai thong bao`() {
        assertEquals(Roles.PARENT, notificationRole("payment_claim_rejected"))
        assertEquals(Roles.TEACHER, notificationRole("student_absence_reported"))
        assertNull(notificationRole("homework_due"))
        assertNull(notificationRole(null))
    }
}
