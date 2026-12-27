package vn.dayhoc.app.shell

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.push.PushTap

/** F4, F5, F6 ở mức app: chạm push hoặc dòng thông báo thì mở đúng vai trò, đúng màn, đúng em. */
class PushTapFlowTest : AppFlowHarness() {
    /** Vai trò server lưu, máy khác đổi được: chỉ dùng khi lời gọi không nói vai trò. */
    @Volatile private var serverRole = "m1"
    @Volatile private var revoked: String? = null
    @Volatile private var invoiceFilter: String? = null
    @Volatile private var kids = listOf("s1" to "Trần Bình", "s2" to "Trần An")
    private val read = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun item(id: String, type: String, payload: String) =
        """{"id":"$id","type":"$type","urgency":"normal","payload":$payload,"readAt":${if (id in read) "\"2026-12-27T01:00:00Z\"" else "null"},"createdAt":"2026-12-27T0${id.last()}:00:00Z"}"""

    private val teacherItems get() = listOf(
        item("t1", "session_reminder", """{"sessionId":"b1","className":"Toán 9A","startsAt":"2026-12-27T10:30:00Z"}"""),
        item("t2", "billing_ready", """{"periodId":"p1","periodMonth":"2099-12-01","draftCount":1,"draftTotalAmount":1000000}"""),
        item("t3", "subscription_expiring", """{"offsetDays":7}"""),
        item("t4", "session_reminder", """{"sessionId":"mat","className":"Lý 9","startsAt":"2026-12-27T10:30:00Z"}"""),
        item("t5", "tax_threshold_alert", """{"fiscalYear":2025,"milestone":"400m"}"""),
    )
    private val parentItems get() = listOf(
        item("p1", "class_transferred", """{"studentId":"s2","studentName":"Trần An","fromClassName":"Toán 9A","toClassName":"Toán 9B","effectiveOn":"2026-12-28","cancelled":false}"""),
        item("p2", "payment_reminder", """{"invoiceId":"mat","studentId":"s1","studentName":"Trần Bình","offsetDays":3,"remainingAmount":1200000,"dueDate":"2026-12-05"}"""),
        item("p3", "weekly_digest", """{"studentId":"s9","studentName":"Lê Khôi","sessionsTotal":3,"sessionsPresent":3}"""),
        item("p4", "homework_v9", """{"a":1}"""),
        item("p5", "schedule_changed", """{"className":"Toán 9A","sessionId":"b1","change":"cancelled","sessionStartsAt":"2026-12-28T10:30:00Z"}"""),
        item("p6", "schedule_changed", """{"className":"Lý 9","sessionId":"b2","change":"rescheduled","sessionStartsAt":"2099-03-04T10:30:00Z","studentId":"s2"}"""),
    )

    private fun answer(r: RecordedRequest): String? = when (r.url.encodedPath.removePrefix("/v1/")) {
        "me/active-membership" -> {
            // Chậm hơn lượt tải tin: app không được phụ thuộc vào nó.
            Thread.sleep(400)
            serverRole = if ("m2" in r.body!!.utf8()) "m2" else "m1"
            "{}"
        }
        "notifications" -> (r.url.queryParameter("membershipId") ?: serverRole).takeIf { it != revoked }?.let { if (it == "m1") teacherItems else parentItems }?.let { """{"items":[${it.joinToString(",")}],"nextCursor":null,"unreadCount":${it.size}}""" }
        "notifications/read" -> {
            // Tin của vai trò khác vai trò lời gọi nói thì server bỏ qua.
            val prefix = if ("m1" in r.body!!.utf8().substringAfter("membershipId", "")) "t" else "p"
            read += Regex("$prefix[0-9]").findAll(r.body!!.utf8().substringAfter("ids")).map { it.value }
            """{"updated":1,"unreadCount":0}"""
        }
        "sessions/b1/attendance" ->
            """{"sessionId":"b1","classId":"c1","className":"Toán 9A","sessionDate":"2026-12-27","startsAt":"2026-12-27T10:30:00Z","sessionStatus":"planned","canEdit":true,"items":[{"studentId":"s1","fullName":"Trần Bình"}]}"""
        "compliance/revenue-book" -> (r.url.queryParameter("year") ?: "2026").let {
            """{"year":$it,"cumulativeAmount":412350000,"monthly":[],"thresholds":[{"thresholdAmount":500000000,"warnAmount":400000000,"progressPercent":82.4,"status":"warning"},{"thresholdAmount":1000000000,"warnAmount":800000000,"progressPercent":41.2,"status":"below"}],"alerts":[],"entries":{"items":[{"id":"e1","kind":"reversal","invoiceId":"i1","invoiceCode":"HD-1","studentName":"Học viên Một","method":"cash","entryDate":"$it-11-05","amount":-600000}],"total":1,"page":1,"pageSize":1,"totalAmount":412350000}}"""
        }
        "compliance/checklist" -> """{"items":[{"itemKey":"business_registration","title":"Đăng ký hộ kinh doanh","description":"Mô tả","status":"todo","auto":false,"data":null}]}"""
        "family/students/s2/attendance", "family/students/s1/attendance" -> {
            val start = if (r.url.queryParameter("week") == "2099-03-04") "2099-03-02" else "2026-12-21"
            """{"studentId":"s2","weekStart":"$start","weekEnd":"$start","summary":{},"sessions":[]}"""
        }
        "family/students" -> """{"items":[${kids.joinToString(",") { (id, name) -> """{"id":"$id","fullName":"$name","classes":[{"id":"c-$id","name":"${if (id == "s2") "Toán 9B" else "Toán 9A"}","teacherName":"Cô Mẫu"}]}""" }}]}"""
        "family/invoices" -> {
            invoiceFilter = r.url.queryParameter("studentId")
            """{"items":[]}"""
        }
        else -> null
    }

    @Before
    fun answers() {
        api.roles = listOf(AppServer.TEACHER, AppServer.PARENT)
        api.lastMembership = "m1"
        api.extra = ::answer
    }

    private fun push(id: String, type: String?) = compose.runOnIdle { container.push.tap.value = PushTap(id, type) }
    private fun waitRead(vararg ids: String) = compose.waitUntil(TIMEOUT_MS) { read.toSet() == ids.toSet() }

    private fun openDirtyForm() {
        compose.onNode(hasText("Lớp") and hasClickAction()).performClick()
        waitForText("Chưa có lớp nào")
        tap("Tạo lớp")
        waitForText("Tạo lớp mới")
        compose.onNode(hasSetTextAction() and hasText("VD: Toán 9A")).performTextInput("Hóa 10")
    }

    @Test
    fun D2_22_push_giao_vien_mo_dung_man() {
        launch()
        waitTeacher()
        push("t1", "session_reminder")
        waitForText("Trần Bình")
        waitForText("Toán 9A")
        waitRead("t1")
        push("t2", "billing_ready")
        waitForText("Chốt & gửi 1 hóa đơn")
        push("t3", "subscription_expiring")
        waitForText("Điều khoản sử dụng")
        push("t4", "session_reminder")
        waitForText("Buổi học này không còn xem được")
        waitRead("t1", "t2", "t3", "t4")
    }

    @Test
    fun AC_12_thong_bao_nguong_mo_dung_nam_ve_dung_noi_mo() {
        launch()
        waitTeacher()
        push("t5", "tax_threshold_alert")
        waitForText("DOANH THU NĂM 2025")
        waitForText("Về năm nay")
        waitRead("t5")
        // Sổ doanh thu mở đúng năm đang xem, Back về lại năm đó.
        tap("Sổ doanh thu")
        waitForText("Lũy kế năm 2025")
        waitForText("Hủy khoản thu · Học viên Một")
        waitForText("Chỉ gồm khoản thu ghi trong DayHoc.")
        compose.onNodeWithContentDescription("Quay lại").performClick()
        waitForText("DOANH THU NĂM 2025")
        compose.onNodeWithContentDescription("Quay lại").performClick()
        // Từ push về tab Thêm, không về danh sách.
        waitForText("Gần ngưỡng 500 triệu")
        // Mở từ danh sách thì về danh sách.
        push("x9", null)
        waitForText("Doanh thu năm 2025 đã vượt mốc 400 triệu")
        tap("Doanh thu năm 2025 đã vượt mốc 400 triệu")
        waitForText("DOANH THU NĂM 2025")
        compose.onNodeWithContentDescription("Quay lại").performClick()
        waitForText("Doanh thu năm 2025 đã vượt mốc 400 triệu")
    }

    @Test
    fun D2_22_D2_47_push_phu_huynh_luc_o_vai_tro_giao_vien_doi_vai_tro_va_mo_dung_em() {
        launch()
        waitTeacher()
        push("p1", "class_transferred")
        waitForText("Trần An ▾")
        // Tab Con ghi lớp mới của đúng em.
        waitForText("Toán 9B · Cô Mẫu")
        assertEquals("m2", container.membershipStore.state.value.active?.id)
        waitRead("p1")
        // Tin không nói em nào: giữ em đang chọn.
        push("p5", "schedule_changed")
        waitRead("p1", "p5")
        waitForText("Trần An ▾")
        // Rồi tin của giáo viên đưa về vai trò giáo viên.
        push("t2", "billing_ready")
        waitForText("Chốt & gửi 1 hóa đơn")
        assertEquals("m1", container.membershipStore.state.value.active?.id)
    }

    @Test
    fun F4_hoa_don_va_em_khong_con_xem_duoc() {
        launch()
        waitTeacher()
        push("p2", "payment_reminder")
        waitForText("Hóa đơn này không còn xem được")
        waitForText("Chưa có hóa đơn")
        push("p3", "weekly_digest")
        waitForText("Không còn xem được thông tin của Lê Khôi")
        waitForText("Trần Bình ▾")
    }

    /** Máy khác vừa đổi vai trò: server lọc tin theo vai trò kia tới khi app báo lại. */
    @Test
    fun D2_22_server_dang_giu_vai_tro_kia_van_mo_dung_man() {
        launch()
        waitTeacher()
        serverRole = "m2"
        push("t1", "session_reminder")
        waitForText("Trần Bình")
        waitRead("t1")
    }

    /** Không có push: chỉ mở tab. Server đang giữ vai trò kia vì máy khác vừa đổi. */
    @Test
    fun may_khac_doi_vai_tro_thi_tab_thong_bao_van_dung_vai_tro() {
        launch()
        waitTeacher()
        push("p1", "class_transferred")
        waitForText("Trần An ▾")
        serverRole = "m1"
        compose.onNode(hasText("Thông báo") and hasClickAction()).performClick()
        waitForText("Trần An chuyển sang Toán 9B")
        compose.waitForIdle()
        assertEquals("không giành vai trò của máy kia", "m1", serverRole)
        assertFalse(shown("Gói Pro còn 7 ngày"))
        // Tin đổi buổi mở đúng em, đúng tuần có buổi; về lại tuần này được.
        compose.onAllNodes(hasText("Lý 9", substring = true))[0].performClick()
        waitForText("Tuần 02/03 – 08/03")
        waitForText("Trần An ▾")
        compose.onNodeWithText("Về tuần này").performScrollTo().performClick()
        waitForText("Tuần này")
        waitGone("Về tuần này")
    }

    @Test
    fun may_khac_go_lien_ket_thi_tab_Con_cap_nhat_khi_hien_lai() {
        launch()
        waitTeacher()
        push("p1", "class_transferred")
        waitForText("Trần An ▾")
        kids = listOf("s1" to "Trần Bình")
        compose.onNode(hasText("Học phí") and hasClickAction()).performClick()
        waitForText("Chưa có hóa đơn")
        compose.onNode(hasText("Con") and hasClickAction()).performClick()
        waitForText("Trần Bình ▾")
        waitForText("Không còn xem được thông tin của Trần An")
        // App trở lại từ nền, tab Học phí đang lọc em vừa bị gỡ.
        kids = listOf("s1" to "Trần Bình", "s2" to "Trần An", "s3" to "Trần Chi")
        compose.onNode(hasText("Học phí") and hasClickAction()).performClick()
        compose.onNode(hasText("Con") and hasClickAction()).performClick()
        compose.onNode(hasText("Học phí") and hasClickAction()).performClick()
        waitForText("Trần Bình")
        tap("Trần Bình")
        compose.waitUntil(TIMEOUT_MS) { invoiceFilter == "s1" }
        kids = listOf("s2" to "Trần An", "s3" to "Trần Chi")
        val scenario = ((compose as AndroidComposeTestRule<*, *>).activityRule as ActivityScenarioRule<*>).scenario
        scenario.moveToState(Lifecycle.State.STARTED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitGone("Trần Bình")
        compose.waitUntil(TIMEOUT_MS) { invoiceFilter == null }
        compose.onNode(hasText("Con") and hasClickAction()).performClick()
        waitForText("Trần An ▾")
    }

    @Test
    fun vai_tro_bi_thu_hoi_thi_roi_vai_tro_do() {
        launch()
        waitTeacher()
        push("p1", "class_transferred")
        waitForText("Trần An ▾")
        revoked = "m2"
        api.roles = listOf(AppServer.TEACHER)
        compose.onNode(hasText("Thông báo") and hasClickAction()).performClick()
        waitTeacher()
        assertEquals("m1", container.membershipStore.state.value.active?.id)
    }

    @Test
    fun D2_23_push_vai_tro_khac_luc_dang_nhap_do_thi_hoi() {
        launch()
        waitTeacher()
        openDirtyForm()
        push("p1", "class_transferred")
        waitForText("Chuyển sang vai trò Phụ huynh?")
        compose.onNodeWithText("Thông báo vừa chạm dành cho vai trò Phụ huynh. Nếu chuyển, những gì bạn vừa nhập sẽ không được lưu.").assertIsDisplayed()
        tap("Tiếp tục sửa")
        waitGone("Chuyển sang vai trò")
        compose.onNodeWithText("Hóa 10").assertExists()
        assertTrue("tin vẫn chưa đọc", read.isEmpty())
        assertEquals("m1", container.membershipStore.state.value.active?.id)
        push("p1", "class_transferred")
        waitForText("Chuyển sang vai trò Phụ huynh?")
        tap("Bỏ và chuyển")
        waitForText("Trần An ▾")
        assertFalse(shown("Hóa 10"))
    }

    @Test
    fun F5_cung_vai_tro_ma_form_do_thi_hoi_cau_co_san() {
        launch()
        waitTeacher()
        openDirtyForm()
        push("t2", "billing_ready")
        waitForText("Bỏ thay đổi?")
        tap("Bỏ thay đổi")
        waitForText("Chốt & gửi 1 hóa đơn")
        assertFalse(shown("Hóa 10"))
    }

    @Test
    fun F5_dang_gui_thi_cho_xong() {
        launch()
        waitTeacher()
        formSaving = true
        push("p1", "class_transferred")
        compose.waitForIdle()
        assertFalse(shown("Chuyển sang vai trò"))
        assertTrue(teacherChip())
        formSaving = false
        waitForText("Trần An ▾")
    }

    @Test
    fun F5_tai_khoan_khac_hoac_da_dang_xuat_thi_khong_mo_gi() {
        api.roles = listOf(AppServer.TEACHER)
        launch()
        waitTeacher()
        push("p1", "class_transferred")
        compose.waitUntil(TIMEOUT_MS) { container.push.tap.value == null }
        assertTrue(teacherChip())
        push("t1", null)
        compose.runOnIdle { kotlinx.coroutines.runBlocking { container.forgetSession() } }
        assertNull(container.push.tap.value)
    }

    /** Push chạm lúc app chưa chạy: có trước khi vai trò kịp nạp. */
    @Test
    fun push_mo_app_tu_dau() {
        launch()
        container.push.tap.value = PushTap("p1", "class_transferred")
        waitForText("Trần An ▾")
    }

    @Test
    fun F6_loai_la_co_dong_khong_mui_ten_cham_chi_danh_dau_da_doc() {
        launch()
        waitTeacher()
        push("p4", "homework_v9")
        // Loại lạ: không đoán vai trò, mở danh sách của vai trò đang mở.
        waitForText("Gói Pro còn 7 ngày")
        assertTrue(read.isEmpty())
        push("p1", "class_transferred")
        waitForText("Trần An ▾")
        compose.onNode(hasText("Thông báo") and hasClickAction()).performClick()
        waitForText("Có thông báo mới")
        waitForText("Trần An chuyển sang Toán 9B")
        waitForText("Từ 28/12, thay cho Toán 9A")
        tap("Có thông báo mới")
        waitRead("p1", "p4")
        compose.onNodeWithText("Cập nhật app để xem đầy đủ").assertIsDisplayed()
    }
}
