package vn.dayhoc.app.core.notifications

import java.time.ZoneId
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.dayhoc.app.core.session.Roles

/** #48: loại thông báo của phụ huynh theo payload trong contract (`/v1/notifications`), cùng một bộ ánh xạ. */
class NotificationKindsTest {
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")

    private fun map(type: String, payload: String) =
        toNotificationItem(NotificationDto("n1", type, "normal", Json.parseToJsonElement(payload), null, "2026-11-09T08:05:00+07:00"), zone)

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

    /** L13, L17: tin mang đủ em, lớp, đầu điểm; không có điểm số. */
    @Test
    fun `co diem moi mo dung con, lop, dau diem`() {
        val n = map("grade_posted", """{"studentId":"s","studentName":"Nam","classId":"c","className":"Toán 9A","gradeItemId":"g","gradeItemName":"Kiểm tra 15 phút"}""")!!
        assertEquals(NotificationKind.GradePosted, n.kind)
        assertEquals(listOf("Nam", "Toán 9A"), n.titleArgs)
        assertEquals(listOf("Kiểm tra 15 phút"), n.subtitleArgs)
        assertEquals("Nam", n.avatarName)
        assertEquals(NotificationTarget.Child(listOf("s"), "Nam", grade = GradeRef("c", "Toán 9A", "g")), n.target)
        // Thiếu mã em hoặc lớp: chỉ mở tab Con. Thiếu mã đầu điểm: mở lớp, không tô dòng nào.
        assertEquals(NotificationTarget.Child(emptyList(), "Nam"), map("grade_posted", """{"studentName":"Nam","classId":"c","className":"Toán"}""")!!.target)
        assertEquals(NotificationTarget.Child(listOf("s"), "Nam"), map("grade_posted", """{"studentId":"s","studentName":"Nam","className":"Toán"}""")!!.target)
        assertEquals(GradeRef("c", "Toán", null), (map("grade_posted", """{"studentId":"s","studentName":"Nam","classId":"c","className":"Toán"}""")!!.target as NotificationTarget.Child).grade)
        assertEquals(NotificationKind.Unknown, map("grade_posted", """{"studentId":"s"}""")!!.kind)
        assertEquals(Roles.PARENT, notificationRole("grade_posted"))
    }

    @Test
    fun `loai la hoac payload hong thi van co mot dong, cham khong mo gi`() {
        val broken = listOf(
            "homework_due" to """{"studentName":"Bảo"}""",
            "" to "{}",
            "invoice_issued" to """{"invoiceId":"i","studentName":"Bảo","periodMonth":"2026-11-01","totalAmount":1,"dueDate":"20/11"}""",
            "invoice_issued" to """{"invoiceId":7,"studentName":["Bảo"],"periodMonth":{},"totalAmount":"nhiều","dueDate":null}""",
            "payment_recorded" to """{"invoiceId":"i","studentName":"Bảo","amount":1,"status":"refunded","remainingAmount":0}""",
            "payment_reminder" to """{"invoiceId":"i","studentName":"Bảo","dueDate":"2026-11-20"}""",
            "payment_claim_rejected" to """{"invoiceId":"i","reason":"x"}""",
            "schedule_rules_changed" to """{"className":"Toán"}""",
            "weekly_digest" to """{"studentId":"s"}""",
            "class_transferred" to """{"studentId":"s","studentName":"Bình"}""",
            "session_reminder" to """{"sessionId":"x"}""",
            "invoice_issued" to "null",
            "invoice_issued" to "[1]",
            "invoice_issued" to "\"x\"",
        )
        for ((type, payload) in broken) {
            val n = map(type, payload)!!
            assertEquals("$type $payload", NotificationKind.Unknown, n.kind)
            assertNull(n.target)
            assertEquals(emptyList<String>(), n.titleArgs + n.subtitleArgs)
        }
        val named = map("homework_due", """{"title":"Bài tập mới","body":"Toán 9A có bài mới"}""")!!
        assertEquals(listOf("Bài tập mới") to listOf("Toán 9A có bài mới"), named.titleArgs to named.subtitleArgs)
        assertNull(named.target)
    }

    @Test
    fun `mot tin sai kieu khong lam hong ca trang`() {
        val page = Json { ignoreUnknownKeys = true }.decodeFromString<NotificationPageDto>(
            """{"items":[{"id":"1","type":"weekly_digest","payload":null,"createdAt":"2026-11-09T08:05:00+07:00"},{"id":"2","payload":[1],"createdAt":"2026-11-09T08:05:00+07:00"},{"id":"3"}]}""",
        )
        assertEquals(listOf(NotificationKind.Unknown, NotificationKind.Unknown, null), page.items.map { toNotificationItem(it, zone)?.kind })
    }

    @Test
    fun `nhac buoi, ban tin tuan, chuyen lop`() {
        val r = map("session_reminder", """{"sessionId":"x","classId":"c","className":"Toán 9A","startsAt":"2026-11-16T10:30:00Z","minutesBefore":60}""")!!
        assertEquals(listOf("Toán 9A") to listOf("T2 16/11 17:30"), r.titleArgs to r.subtitleArgs)
        assertEquals(NotificationTarget.Attendance("x"), r.target)
        val w = map("weekly_digest", """{"studentId":"s","studentName":"Trần Bình","weekStart":"2026-11-09","weekEnd":"2026-11-15","sessionsTotal":3,"sessionsPresent":2,"debtAmount":0}""")!!
        assertEquals(listOf("Trần Bình") to listOf("2", "3"), w.titleArgs to w.subtitleArgs)
        assertEquals(NotificationTarget.Child(listOf("s"), "Trần Bình"), w.target)
        val transfer = """"studentId":"s","studentName":"Trần Bình","fromClassName":"Toán 9A","toClassName":"Toán 9B","effectiveOn":"2026-12-28""""
        val t = map("class_transferred", """{$transfer,"cancelled":false}""")!!
        assertEquals(NotificationKind.ClassTransferred, t.kind)
        assertEquals(listOf("Trần Bình", "Toán 9B") to listOf("28/12", "Toán 9A"), t.titleArgs to t.subtitleArgs)
        assertEquals(NotificationTarget.Child(listOf("s"), "Trần Bình"), t.target)
        val c = map("class_transferred", """{$transfer,"cancelled":true}""")!!
        assertEquals(NotificationKind.ClassTransferCancelled, c.kind)
        assertEquals(listOf("Trần Bình") to listOf("Toán 9A"), c.titleArgs to c.subtitleArgs)
        assertEquals(c.target, t.target)
    }

    @Test
    fun `man dich theo loai`() {
        fun target(type: String, payload: String) = map(type, payload)!!.target
        val session = """"sessionId":"x","sessionStartsAt":"2026-11-16T17:30:00+07:00","className":"Toán""""
        assertEquals(NotificationTarget.Claim("c", "i"), target("payment_claim_created", """{"claimId":"c","invoiceId":"i"}"""))
        assertEquals(NotificationTarget.Period("p"), target("billing_ready", """{"periodId":"p","periodMonth":"2026-10-01","draftCount":1,"draftTotalAmount":1}"""))
        assertEquals(NotificationTarget.Attendance("x"), target("student_absence_reported", """{$session,"studentName":"An"}"""))
        assertEquals(NotificationTarget.Plan, target("subscription_expiring", """{"offsetDays":1}"""))
        assertEquals(NotificationTarget.Plan, target("subscription_activated", "{}"))
        assertEquals(NotificationTarget.Tax(2026), target("tax_threshold_alert", """{"fiscalYear":2026,"milestone":"400m"}"""))
        assertEquals(NotificationTarget.Invoice("i", "s"), target("payment_reminder", """{"invoiceId":"i","studentId":"s","studentName":"An","remainingAmount":1,"dueDate":"2026-11-20"}"""))
        assertEquals(NotificationTarget.Invoice("i", null), target("payment_claim_rejected", """{"claimId":"c","invoiceId":"i"}"""))
        assertEquals(NotificationTarget.Child(listOf("s"), "An"), target("student_absent", """{$session,"studentId":"s","studentName":"An"}"""))
        assertEquals(NotificationTarget.Child(listOf("s"), "An"), target("student_absent_correction", """{$session,"studentId":"s","studentName":"An"}"""))
        // Đổi, hủy buổi mở đúng tuần có buổi: ngày theo độ lệch server gửi, không theo múi giờ máy; thiếu hoặc hỏng giờ thì tuần này.
        val day = java.time.LocalDate.of(2026, 11, 16)
        assertEquals(NotificationTarget.Child(emptyList(), null, day), target("schedule_changed", """{"className":"Toán","change":"rescheduled","sessionStartsAt":"2026-11-16T23:30:00-05:00"}"""))
        assertEquals(NotificationTarget.Child(emptyList(), null), target("schedule_changed", """{"className":"Toán","change":"cancelled"}"""))
        assertEquals(NotificationTarget.Child(emptyList(), null), target("schedule_changed", """{"className":"Toán","change":"cancelled","sessionStartsAt":"hong"}"""))
        // Server cũ chưa nói em nào; bản sau có studentId hoặc studentIds.
        assertEquals(NotificationTarget.Child(emptyList(), null, day), target("schedule_changed", """{$session,"change":"cancelled"}"""))
        assertEquals(NotificationTarget.Child(listOf("s"), null, day), target("schedule_changed", """{$session,"studentId":"s","studentIds":["a"]}"""))
        assertEquals(NotificationTarget.Child(listOf("a", "b"), null, day), target("schedule_changed", """{$session,"studentIds":["a",3,null,"b",{}]}"""))
        assertEquals(NotificationTarget.Child(emptyList(), null), target("schedule_rules_changed", """{"className":"Toán","firstAffectedOn":"2026-12-01","studentIds":"a"}"""))
    }

    @Test
    fun `vai tro theo loai thong bao`() {
        for (t in listOf("payment_claim_rejected", "weekly_digest", "class_transferred", "schedule_changed")) assertEquals(t, Roles.PARENT, notificationRole(t))
        for (t in listOf("student_absence_reported", "session_reminder", "billing_ready", "tax_threshold_alert")) assertEquals(t, Roles.TEACHER, notificationRole(t))
        assertNull(notificationRole("homework_due"))
        assertNull(notificationRole(null))
    }
}
