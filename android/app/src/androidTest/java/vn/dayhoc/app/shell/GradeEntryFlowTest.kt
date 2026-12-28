package vn.dayhoc.app.shell

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [T20b], [T20c] qua điều hướng, Retrofit và kho mã hóa thật của app; chỉ máy chủ là giả. */
class GradeEntryFlowTest : AppFlowHarness() {
    private class Student(val id: String, val name: String, var score: String = "null", var comment: String = "null", var status: String = "active", val willNotify: Boolean = false)

    private class Write(val key: String?, val body: String)

    private val students = CopyOnWriteArrayList(listOf(Student("s1", "Nguyễn An", willNotify = true), Student("s2", "Trần Bình", "7", "\"Trình bày sạch\""), Student("s3", "Phạm Dũng", status = "paused")))
    private val puts = CopyOnWriteArrayList<Write>()

    @Volatile private var scale = "10"
    @Volatile private var deleted = false
    @Volatile private var offline = false

    /** Trả lời lần lưu kế tiếp; `null` = ghi thật. */
    @Volatile private var answer: ((RecordedRequest) -> MockResponse?)? = null

    @Before
    fun answers() {
        api.extraResponse = ::respond
    }

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build()
    private fun drop() = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
    private fun item() = """{"id":"g1","classId":"c1","name":"Kiểm tra 1 tiết","kind":"test","date":"2026-11-12","scale":$scale,"weight":2,"gradedCount":1,"gradedLeftCount":0,"commentCount":1,"scaleLocked":true}"""
    private fun rows() = students.joinToString(",", "[", "]") {
        """{"studentId":"${it.id}","fullName":"${it.name}","status":"${it.status}","editable":${it.status != "left"},"score":${it.score},"comment":${it.comment},"willNotify":${it.willNotify && it.score == "null"},"average":null}"""
    }

    private val cell = Regex("""\{"studentId":"(\w+)"(?:,"score":\{"base":[^,]+,"value":([^}]+)\})?(?:,"comment":\{"base":(?:null|"[^"]*"),"value":(null|"[^"]*")\})?\}""")

    /** Ghi không so gốc: từng ca tự trả 409 bằng [answer]. */
    private fun write(body: String) = cell.findAll(body).forEach { m ->
        val s = students.first { it.id == m.groupValues[1] }
        m.groups[2]?.let { s.score = it.value }
        m.groups[3]?.let { s.comment = it.value }
    }

    private fun respond(r: RecordedRequest): MockResponse? {
        if (offline) return drop()
        val path = r.url.encodedPath.removePrefix("/v1/")
        return when {
            path.endsWith("/grades") && r.method == "PUT" -> {
                val body = r.body?.utf8().orEmpty()
                puts += Write(r.headers["Idempotency-Key"], body)
                answer?.let { a ->
                    answer = null
                    a(r)?.let { return it }
                }
                write(body)
                json(200, """{"rows":${rows()},"parentsToNotify":2,"notifyAt":null}""")
            }
            path.endsWith("/gradebook") -> if (deleted) json(404, """{"code":"NOT_FOUND"}""") else json(200, """{"item":${item()},"rows":${rows()}}""")
            path == "grade-items/g1" -> json(200, item())
            path.endsWith("grade-items") -> json(200, """{"items":[${if (deleted) "" else item()}]}""")
            path.endsWith("/roster") -> json(200, """{"items":[]}""")
            path == "classes" -> json(200, """{"items":[${cls()}],"total":1}""")
            path == "classes/c1" -> json(200, cls())
            else -> null
        }
    }

    private fun cls() = """{"id":"c1","name":"Toán 9A","subject":"Toán","grade":9,"mode":"offline","startDate":"2026-09-01","enrolledCount":3,"status":"active","readOnly":false}"""

    private fun openEntry(progress: String = "Đã nhập 1/3 em", start: () -> Unit = { launch() }) {
        start()
        waitTeacher()
        tap("Lớp")
        waitForText("Toán 9A")
        tap("Toán 9A")
        waitForText("Lớp chưa có học sinh")
        compose.onNode(hasText("Điểm") and isSelectable()).performClick()
        waitForText("Kiểm tra 1 tiết")
        press("Kiểm tra 1 tiết")
        waitForText(progress)
    }

    private fun openRestorable(): StateRestorationTester {
        lateinit var tester: StateRestorationTester
        openEntry { tester = launchRestorable() }
        return tester
    }

    private fun score(name: String) = compose.onNode(hasSetTextAction() and hasContentDescription("Điểm của $name, thang $scale"))
    private fun student(name: String) = compose.onNode(hasContentDescription("$name,", substring = true) and hasClickAction() and !hasSetTextAction())
    private fun stale(vararg conflicts: String) = json(409, """{"code":"CONFLICT_STALE","details":{"reason":"cells_stale","conflicts":[${conflicts.joinToString(",")}]}}""")
    private fun waitField(name: String, text: String) = compose.waitUntil(TIMEOUT_MS) {
        compose.onAllNodes(hasSetTextAction() and hasContentDescription("Điểm của $name", substring = true) and hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun a3_nhap_ca_lop_tiep_xuong_em_ke_em_cuoi_dong_ban_phim_roi_luu() {
        openEntry()
        compose.onNodeWithText("Lưu").assertIsNotEnabled()
        score("Nguyễn An").performClick()
        score("Nguyễn An").performTextReplacement("8.5")
        waitField("Nguyễn An", "8,5")
        waitForText("Lưu và báo phụ huynh")
        score("Nguyễn An").performImeAction()
        compose.waitForIdle()
        score("Trần Bình").assertIsFocused().performImeAction()
        compose.waitForIdle()
        score("Phạm Dũng").assertIsFocused().performTextReplacement("0")
        score("Phạm Dũng").performImeAction()
        compose.waitForIdle()
        compose.onAllNodes(hasSetTextAction() and SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).assertCountEquals(0)
        waitForText("Đã nhập 3/3 em")
        press("Lưu và báo phụ huynh")
        waitForText("Đã lưu điểm 2 em · sẽ báo 2 phụ huynh")
        assertEquals(
            """{"expectedScale":10.0,"cells":[{"studentId":"s1","score":{"base":null,"value":8.5}},{"studentId":"s3","score":{"base":null,"value":0.0}}]}""",
            puts.single().body,
        )
        // Chưa đổi gì nữa: Back không hỏi.
        pressBack()
        waitForText("+ Thêm đầu điểm")
    }

    @Test
    fun a3_tiep_tu_cuon_toi_em_ngoai_man_va_bam_luu_cuon_ve_o_sai() {
        (4..25).forEach { students += Student("s$it", "Em $it") }
        openEntry("Đã nhập 1/25 em")
        score("Nguyễn An").performClick()
        score("Nguyễn An").performTextReplacement("12")
        score("Nguyễn An").performImeAction()
        (listOf("Trần Bình", "Phạm Dũng") + (4..25).map { "Em $it" }).forEach { name ->
            compose.waitUntil(TIMEOUT_MS) {
                compose.onAllNodes(hasContentDescription("Điểm của $name, thang 10") and SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes().isNotEmpty()
            }
            score(name).performImeAction()
        }
        compose.onAllNodes(hasContentDescription("Điểm của Nguyễn An, thang 10")).assertCountEquals(0)
        press("Lưu và báo phụ huynh")
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasContentDescription("Điểm của Nguyễn An, thang 10")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        score("Nguyễn An").assertIsFocused()
        assertTrue(puts.isEmpty())
    }

    @Test
    fun a3_o_sai_bao_do_bam_luu_khong_gui() {
        openEntry()
        score("Trần Bình").performTextReplacement("12")
        waitForText("Nhập điểm từ 0 đến 10")
        press("Lưu")
        compose.waitForIdle()
        score("Trần Bình").assertIsFocused()
        assertTrue(puts.isEmpty())
        score("Trần Bình").performTextReplacement("8,255")
        waitForText("Tối đa 2 số sau dấu phẩy")
    }

    @Test
    fun nhan_xet_mo_tung_em_mot_va_luu_khong_bao_phu_huynh() {
        openEntry()
        student("Trần Bình").performClick()
        waitForText("Phụ huynh của em đọc được nhận xét này.")
        compose.onNode(hasSetTextAction() and hasContentDescription("Nhận xét của Trần Bình")).performTextReplacement("Tiến bộ")
        waitForText("7/500")
        student("Nguyễn An").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasContentDescription("Nhận xét của Trần Bình")).assertCountEquals(0)
        compose.onAllNodes(hasContentDescription("Nhận xét của Nguyễn An")).assertCountEquals(1)
        score("Phạm Dũng").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasContentDescription("Nhận xét của Nguyễn An")).assertCountEquals(0)
        press("Lưu")
        waitForText("Đã lưu điểm 1 em")
        assertEquals("""{"expectedScale":10.0,"cells":[{"studentId":"s2","comment":{"base":"Trình bày sạch","value":"Tiến bộ"}}]}""", puts.single().body)
    }

    @Test
    fun a6_a17_lech_va_em_roi_lop_chon_xong_gui_lai() {
        openEntry()
        score("Nguyễn An").performTextReplacement("8")
        score("Trần Bình").performTextReplacement("9,25")
        score("Phạm Dũng").performTextReplacement("5")
        answer = {
            students.removeAll { it.id == "s3" }
            stale(
                """{"studentId":"s2","reason":"stale","fields":["score"],"current":{"score":9,"comment":"Trình bày sạch"}}""",
                """{"studentId":"s3","reason":"not_enrolled","fields":[],"current":null}""",
            )
        }
        press("Lưu và báo phụ huynh")
        waitForText("Vừa được sửa ở máy khác")
        waitForText("Phạm Dũng vừa rời lớp")
        waitForText("Còn 1 chỗ chưa chọn")
        compose.onNodeWithText("Lưu và báo phụ huynh").assertIsNotEnabled()
        compose.onNode(hasText("Điểm bạn vừa nhập") and isSelectable()).performClick()
        waitForText("2 em chưa lưu")
        pressBack()
        waitField("Trần Bình", "9,25")
        press("Lưu và báo phụ huynh")
        waitForText("Vừa được sửa ở máy khác")
        press("Lưu và báo phụ huynh")
        waitForText("Đã lưu điểm 2 em")
        assertNotEquals(puts[0].key, puts[1].key)
        assertEquals(
            """{"expectedScale":10.0,"cells":[{"studentId":"s1","score":{"base":null,"value":8.0}},{"studentId":"s2","score":{"base":9.0,"value":9.25}}]}""",
            puts[1].body,
        )
    }

    @Test
    fun a7_a21_mat_phan_hoi_sua_them_roi_thu_lai() {
        openEntry()
        score("Nguyễn An").performTextReplacement("8")
        answer = {
            write(puts.last().body)
            drop()
        }
        press("Lưu và báo phụ huynh")
        waitForText("Chưa rõ đã lưu chưa")
        score("Nguyễn An").performTextReplacement("9")
        press("Thử lại")
        waitForText("Đã lưu điểm 1 em")
        assertEquals(3, puts.size)
        assertEquals(puts[0].key to puts[0].body, puts[1].key to puts[1].body)
        assertEquals("""{"expectedScale":10.0,"cells":[{"studentId":"s1","score":{"base":8.0,"value":9.0}}]}""", puts[2].body)
        assertEquals("9.0", students[0].score)
    }

    @Test
    fun a10_thoat_khi_con_o_chua_luu_thi_hoi() {
        openEntry()
        score("Nguyễn An").performTextReplacement("8")
        waitForText("1 em chưa lưu")
        pressBack()
        // Lần Back đầu có thể chỉ đóng bàn phím.
        if (!shown("Bỏ thay đổi?")) pressBack()
        waitForText("Bỏ thay đổi?")
        press("Tiếp tục sửa")
        waitGone("Bỏ thay đổi?")
        waitField("Nguyễn An", "8")
        press("Sửa đầu điểm")
        waitForText("Bỏ thay đổi?")
        press("Bỏ thay đổi")
        waitForText("Lưu thay đổi")
        pressBack()
        waitForText("Đã nhập 1/3 em")
        assertTrue(puts.isEmpty())
    }

    @Test
    fun a13_em_da_roi_lop_chi_xem_cham_doc_nhan_xet() {
        students += Student("s4", "Mai Sương", comment = "\"Vắng buổi thi, có báo trước\"", status = "left")
        openEntry()
        waitForText("Chỉ xem, không sửa được.")
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(3)
        student("Mai Sương").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Vắng buổi thi, có báo trước") and !hasClickAction()).assertExists()
    }

    @Test
    fun a14_lop_vua_thanh_chi_xem_luc_dang_nhap() {
        openEntry()
        score("Nguyễn An").performTextReplacement("8")
        answer = { json(402, """{"code":"READONLY_PLAN_LIMIT"}""") }
        press("Lưu và báo phụ huynh")
        waitForText("Lớp vừa chuyển sang chỉ xem.")
        compose.onNodeWithText("Lưu").assertIsNotEnabled()
        // Ô chỉ đọc: chữ còn nguyên, không gõ được nữa.
        compose.onNode(hasContentDescription("Điểm của Nguyễn An, thang 10") and SemanticsMatcher("ô còn chữ 8") { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "8" })
            .assertExists()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }

    @Test
    fun a20_thang_vua_doi_o_may_khac() {
        openEntry()
        score("Nguyễn An").performTextReplacement("8")
        answer = {
            scale = "5"
            json(409, """{"code":"CONFLICT_STALE","details":{"reason":"scale_changed","scale":5}}""")
        }
        press("Lưu và báo phụ huynh")
        waitForText("Thang điểm vừa đổi từ 10 thành 5")
        waitForText("Chưa lưu em nào. Xem lại điểm bạn nhập, sửa ô báo đỏ rồi lưu lại.")
        waitForText("Điểm /5")
        score("Nguyễn An").performTextReplacement("4")
        press("Lưu và báo phụ huynh")
        waitForText("Đã lưu điểm 1 em")
        waitGone("Thang điểm vừa đổi")
        assertTrue(puts.last().body.startsWith("""{"expectedScale":5.0"""))
    }

    @Test
    fun a20_thang_10_doi_thanh_100_giu_o_va_luu_lai() {
        openEntry()
        score("Nguyễn An").performTextReplacement("8,5")
        answer = {
            scale = "100"
            json(409, """{"code":"CONFLICT_STALE","details":{"reason":"scale_changed","scale":100}}""")
        }
        press("Lưu và báo phụ huynh")
        waitForText("Thang điểm vừa đổi từ 10 thành 100")
        waitForText("Điểm /100")
        waitField("Nguyễn An", "8,5")
        assertFalse(shown("Nhập điểm từ 0 đến"))
        assertEquals("null", students[0].score)
        score("Nguyễn An").performTextReplacement("85")
        press("Lưu và báo phụ huynh")
        waitForText("Đã lưu điểm 1 em")
        assertEquals("""{"expectedScale":100.0,"cells":[{"studentId":"s1","score":{"base":null,"value":85.0}}]}""", puts.last().body)
    }

    @Test
    fun a3_o_sai_khuat_duoi_dau_cot_dinh_thi_van_cuon_toi() {
        (4..25).forEach { students += Student("s$it", "Em $it") }
        openEntry("Đã nhập 1/25 em")
        score("Nguyễn An").performTextReplacement("12")
        compose.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, with(compose.density) { 45.dp.toPx() }) }
        compose.waitForIdle()
        press("Lưu và báo phụ huynh")
        compose.waitForIdle()
        score("Nguyễn An").assertIsFocused()
        val head = compose.onNodeWithText("Điểm /10").getUnclippedBoundsInRoot().bottom
        assertTrue(score("Nguyễn An").getUnclippedBoundsInRoot().top >= head)
    }

    @Test
    fun thong_bao_da_luu_khong_che_nut_luu() {
        openEntry()
        score("Nguyễn An").performTextReplacement("8")
        press("Lưu và báo phụ huynh")
        waitForText("Đã lưu điểm 1 em")
        val snack = compose.onNode(hasText("Đã lưu điểm 1 em", substring = true)).getUnclippedBoundsInRoot()
        assertTrue(snack.bottom <= compose.onNodeWithText("Lưu").getUnclippedBoundsInRoot().top)
    }

    @Test
    fun a22_he_thong_dung_app_mo_lai_khi_mat_mang_con_nguyen_o_va_sua_duoc() {
        val tester = openRestorable()
        score("Nguyễn An").performTextReplacement("8")
        waitField("Nguyễn An", "8")
        // Chờ ghi xong xuống kho mã hóa.
        Thread.sleep(1500)
        offline = true
        tester.emulateSavedInstanceStateRestore()
        waitField("Nguyễn An", "8")
        score("Nguyễn An").performTextReplacement("9")
        waitField("Nguyễn An", "9")
        offline = false
        press("Lưu và báo phụ huynh")
        waitForText("Đã lưu điểm 1 em")
        assertEquals("9.0", students[0].score)
    }

    @Test
    fun a22_dung_app_khi_chua_ro_thi_mo_lai_van_chua_ro_va_cung_khoa() {
        val tester = openRestorable()
        score("Nguyễn An").performTextReplacement("8")
        answer = { drop() }
        press("Lưu và báo phụ huynh")
        waitForText("Chưa rõ đã lưu chưa")
        tester.emulateSavedInstanceStateRestore()
        waitForText("Chưa rõ đã lưu chưa")
        assertEquals(1, puts.size)
        press("Thử lại")
        waitForText("Đã lưu điểm 1 em")
        assertEquals(puts[0].key to puts[0].body, puts[1].key to puts[1].body)
    }

    @Test
    fun l11_mat_mang_xem_ban_luu_khong_nhap_duoc() {
        openEntry()
        pressBack()
        waitForText("+ Thêm đầu điểm")
        offline = true
        press("Kiểm tra 1 tiết")
        waitForText("Đang xem bản tải lúc")
        waitForText("Cần có mạng để nhập và lưu điểm.")
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithText("Sửa đầu điểm").assertIsNotEnabled()
        waitForText("Trần Bình")
    }

    @Test
    fun dau_diem_da_bi_xoa_thi_bao_roi_ve_so_diem() {
        openEntry()
        score("Nguyễn An").performTextReplacement("8")
        answer = {
            deleted = true
            json(404, """{"code":"NOT_FOUND"}""")
        }
        press("Lưu và báo phụ huynh")
        waitForText("Đầu điểm này đã bị xóa")
        waitForText("Điểm bạn vừa nhập chưa được lưu.")
        press("Về sổ điểm")
        waitForText("Chưa có điểm nào")
        assertFalse(shown("Đầu điểm này đã bị xóa"))
    }
}
