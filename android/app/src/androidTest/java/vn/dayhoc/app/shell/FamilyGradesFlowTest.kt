package vn.dayhoc.app.shell

import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.push.PushTap

/** Điểm của con ở mức app: khối Điểm, P20, tin "có điểm mới" từ mọi trạng thái của app, xem khi mất mạng. */
class FamilyGradesFlowTest : AppFlowHarness() {
    @Volatile private var kids = listOf("s1" to "Trần Bình", "s2" to "Trần An")
    @Volatile private var online = true

    /** Con → các lớp; không có con đó thì 404. */
    @Volatile private var grades = mapOf(
        "s1" to listOf(cls("c1", "Toán 9A", 7.0, grade("g1", "Kiểm tra số 1", 8.0, "Trình bày rõ"), grade("g2", "Thi thử tháng 10", 65.0, null)), cls("c9", "Lý 9", null)),
        "s2" to listOf(cls("c2", "Văn 6", 9.5, *Array(14) { grade("v$it", "Bài văn $it", 9.5, null) })),
    )

    private fun grade(id: String, name: String, score: Double?, comment: String?) =
        """{"id":"$id","name":"$name","kind":"test","date":"2026-11-05","scale":${if (score == 65.0) 100 else 10},"weight":1,"score":$score,"comment":${comment?.let { "\"$it\"" }}}"""

    private fun cls(id: String, name: String, average: Double?, vararg items: String) =
        """{"classId":"$id","className":"$name","status":"current","average":$average,"items":[${items.joinToString(",")}]}"""

    private fun posted(id: String, student: Pair<String, String>, classId: String, className: String, item: String) =
        """{"id":"$id","type":"grade_posted","urgency":"normal","payload":{"studentId":"${student.first}","studentName":"${student.second}","classId":"$classId","className":"$className","gradeItemId":"$item","gradeItemName":"Bài mới"},"readAt":null,"createdAt":"2026-12-27T0${id.last()}:00:00Z"}"""

    private val items = listOf(
        posted("p1", "s2" to "Trần An", "c2", "Văn 6", "v13"),
        posted("p2", "s1" to "Trần Bình", "c1", "Toán 9A", "da-xoa"),
        posted("p3", "s1" to "Trần Bình", "c9", "Lý 9", "da-xoa"),
        posted("p4", "s9" to "Lê Khôi", "c1", "Toán 9A", "g1"),
        posted("p5", "s1" to "Trần Bình", "c1", "Toán 9A", "g1"),
    )

    private fun answer(r: RecordedRequest): String? = when (val path = r.url.encodedPath.removePrefix("/v1/")) {
        "me/active-membership" -> "{}"
        "notifications" -> if (r.url.queryParameter("membershipId") == "m2") """{"items":[${items.joinToString(",")}],"nextCursor":null,"unreadCount":5}""" else """{"items":[],"nextCursor":null,"unreadCount":0}"""
        "notifications/read" -> """{"updated":1,"unreadCount":4}"""
        "family/students" -> """{"items":[${kids.joinToString(",") { (id, name) -> """{"id":"$id","fullName":"$name","classes":[{"id":"c-$id","name":"Lớp $id","teacherName":"Cô Mẫu"}]}""" }}]}"""
        else -> when {
            path.endsWith("/attendance") -> """{"studentId":"s1","weekStart":"2026-12-21","weekEnd":"2026-12-27","summary":{},"sessions":[]}"""
            path.endsWith("/grades") -> grades[path.split("/")[2]]?.let { """{"classes":[${it.joinToString(",")}]}""" }
            else -> null
        }
    }

    @Before
    fun answers() {
        api.roles = listOf(AppServer.TEACHER, AppServer.PARENT)
        api.lastMembership = "m2"
        api.extraResponse = { r ->
            when {
                !online -> MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
                r.url.encodedPath.endsWith("/grades") && answer(r) == null -> MockResponse.Builder().code(404).setHeader("Content-Type", "application/json").body("""{"code":"NOT_FOUND"}""").build()
                else -> null
            }
        }
        api.extra = ::answer
    }

    private fun push(id: String) = compose.runOnIdle { container.push.tap.value = PushTap(id, "grade_posted") }
    private fun back() = compose.onNodeWithContentDescription("Quay lại").performClick()
    private fun openClass(name: String) = compose.onNode(hasText(name) and hasClickAction()).performScrollTo().performClick()
    private fun waitTab(child: String) = waitForText("$child ▾")
    private fun saved(id: String) = runBlocking { container.familyCache.grades(id) }

    @Test
    fun A5_L14_khoi_diem_mo_P20_roi_ve_tab_Con() {
        launch()
        waitForText("Trung bình 7,0 · bài gần nhất 05/11")
        compose.onNode(hasText("Lý 9")).performScrollTo().assertHasNoClickAction()
        openClass("Toán 9A")
        waitForText("Điểm Toán 9A")
        compose.onNodeWithText("7,0").assertIsDisplayed()
        waitForText("8/10")
        waitForText("65/100")
        waitForText("Nhận xét: Trình bày rõ")
        assertFalse("mở bằng tay thì không tô dòng nào", shown("Mới"))
        back()
        waitTab("Trần Bình")
    }

    @Test
    fun L17_push_luc_o_vai_giao_vien_mo_dung_con_dung_lop_to_dung_dong() {
        api.lastMembership = "m1"
        launch()
        waitTeacher()
        push("p1")
        waitForText("Điểm Văn 6")
        waitForText("Mới")
        // Bài cuối trong 14 bài: phải tự cuộn tới.
        compose.onNodeWithText("Bài văn 13", substring = true).assertIsDisplayed()
        back()
        waitTab("Trần An")
        assertEquals("m2", container.membershipStore.state.value.active?.id)
    }

    @Test
    fun L17_push_mo_app_tu_dau_va_luc_dang_xem_diem_con_khac() {
        launch()
        container.push.tap.value = PushTap("p1", "grade_posted")
        waitForText("Điểm Văn 6")
        push("p5")
        waitForText("Điểm Toán 9A")
        waitForText("Mới")
        assertFalse(shown("Bài văn"))
        back()
        waitTab("Trần Bình")
    }

    @Test
    fun L17_cham_dong_tin_mo_P20_Back_ve_tab_Con() {
        launch()
        waitTab("Trần Bình")
        compose.onNode(hasText("Thông báo") and hasClickAction()).performClick()
        waitForText("Trần An có điểm mới · Văn 6")
        compose.onNode(hasText("Trần An có điểm mới · Văn 6") and hasClickAction()).performClick()
        waitForText("Điểm Văn 6")
        back()
        waitTab("Trần An")
    }

    @Test
    fun A12_dau_diem_da_xoa_va_lop_khong_con_diem() {
        launch()
        waitTab("Trần Bình")
        push("p2")
        waitForText("Điểm Toán 9A")
        waitForText("Điểm này không còn nữa")
        assertFalse(shown("Mới"))
        push("p3")
        waitGone("Điểm Toán 9A")
        waitTab("Trần Bình")
        waitForText("Điểm này không còn nữa")
        assertFalse(shown("Điểm Lý 9"))
    }

    @Test
    fun A11_tin_cua_con_da_bi_go() {
        launch()
        waitTab("Trần Bình")
        push("p4")
        waitForText("Không còn xem được thông tin của Lê Khôi")
        waitTab("Trần Bình")
        assertFalse(shown("Điểm Toán 9A"))
    }

    @Test
    fun A11_dang_xem_diem_thi_con_bi_go_ve_tab_Con_xoa_ban_luu() {
        launch()
        waitForText("Trung bình 7,0")
        openClass("Toán 9A")
        waitForText("8/10")
        compose.waitUntil(TIMEOUT_MS) { saved("s1") != null }
        kids = listOf("s2" to "Trần An")
        grades = grades - "s1"
        // App trở lại từ nền: P20 tải lại, máy chủ trả 404 thì màn tự đóng.
        val scenario = ((compose as AndroidComposeTestRule<*, *>).activityRule as ActivityScenarioRule<*>).scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitForText("Không còn xem được thông tin của Trần Bình")
        waitTab("Trần An")
        waitForText("Trung bình 9,5")
        assertFalse(shown("Toán 9A"))
        assertNull(saved("s1"))
    }

    /** L11: tắt hẳn app, mất mạng, mở lại ở P20; Back về tab Con đúng con; đăng xuất thì sạch. */
    @Test
    fun L11_mo_app_khi_mat_mang_xem_ban_luu_roi_dang_xuat_xoa_sach() {
        val tester = launchRestorable()
        waitTab("Trần Bình")
        push("p1")
        waitForText("Điểm Văn 6")
        compose.waitUntil(TIMEOUT_MS) { saved("s2") != null }
        online = false
        tester.emulateSavedInstanceStateRestore()
        waitForText("Đang xem bản tải lúc")
        waitForText("Điểm Văn 6")
        back()
        waitTab("Trần An")
        waitForText("Đang ngoại tuyến")
        waitForText("Trung bình 9,5")
        compose.runOnIdle { runBlocking { container.logout() } }
        runBlocking { container.localStore.rememberUser("u1") }
        assertNull(saved("s2"))
        assertNull(runBlocking { container.familyCache.children() })
    }

    @Test
    fun diem_tai_loi_thi_the_tuan_van_hien_thu_lai_duoc() {
        val ok = api.extraResponse
        api.extraResponse = { r -> if (r.url.encodedPath.endsWith("/grades")) MockResponse.Builder().code(500).build() else ok(r) }
        launch()
        waitForText("Không tải được điểm.")
        compose.onNodeWithText("Tuần này").assertExists()
        api.extraResponse = ok
        compose.onNode(hasText("Thử lại") and hasClickAction()).performScrollTo().performClick()
        waitForText("Trung bình 7,0")
        compose.waitUntil(TIMEOUT_MS) { saved("s1") != null }
        assertNotNull(saved("s1"))
        assertTrue(shown("Lý 9"))
    }
}
