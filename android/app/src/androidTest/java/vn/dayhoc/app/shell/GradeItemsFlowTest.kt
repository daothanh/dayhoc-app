package vn.dayhoc.app.shell

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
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
import vn.dayhoc.app.R

/** [T20], [T20a] qua điều hướng thật của app: tab Điểm, thêm, sửa, xóa đầu điểm; lớp chỉ xem, lớp lưu trữ. */
class GradeItemsFlowTest : AppFlowHarness() {
    private class Write(val method: String, val key: String?, val query: String?, val body: String)

    private val writes = CopyOnWriteArrayList<Write>()

    @Volatile private var items = listOf<String>()
    @Volatile private var readOnly = false

    /** Trả lời lần ghi kế tiếp; `null` = làm thật. */
    @Volatile private var answer: ((RecordedRequest) -> MockResponse?)? = null

    private fun item(name: String, graded: Int = 0, left: Int = 0) =
        """{"id":"g1","classId":"c1","name":"$name","kind":"test","date":"2026-11-05","scale":10,"weight":1,"gradedCount":$graded,"gradedLeftCount":$left,"commentCount":0,"scaleLocked":${graded > 0}}"""

    @Volatile private var students = 1

    /** 12 em đầu của lớp đông có điểm. */
    private val rows get() = (1..students).joinToString(",", "[", "]") {
        """{"studentId":"s$it","fullName":"${if (it == 1) "Nguyễn An" else "Em $it"}","status":"active","editable":${!readOnly},"score":${if (students > 1 && it <= 12) 8 else null},"comment":null,"willNotify":false,"average":null}"""
    }

    private fun cls(id: String, name: String, status: String) =
        """{"id":"$id","name":"$name","subject":"Toán","grade":9,"mode":"offline","startDate":"2026-09-01","enrolledCount":2,"status":"$status","readOnly":$readOnly}"""

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build()

    @Before
    fun answers() {
        api.extraResponse = ::respond
    }

    /** Mất mạng ở tầng HTTP: mọi kết nối đứt trước khi trả lời. */
    @Volatile private var offline = false

    private fun drop() = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()

    private fun respond(r: RecordedRequest): MockResponse? {
        if (offline) return drop()
        val path = r.url.encodedPath.removePrefix("/v1/")
        val write = path.contains("grade-items") && r.method != "GET"
        if (write) {
            val body = r.body?.utf8().orEmpty()
            writes += Write(r.method, r.headers["Idempotency-Key"], r.url.query, body)
            answer?.let { a ->
                answer = null
                a(r)?.let { return it }
            }
            return when (r.method) {
                "DELETE" -> MockResponse.Builder().code(204).build().also { items = emptyList() }
                "POST" -> item(Regex("\"name\":\"([^\"]*)\"").find(body)!!.groupValues[1]).let { new -> json(201, new).also { items = listOf(new) } }
                else -> item("Đã sửa").let { new -> json(200, new).also { items = listOf(new) } }
            }
        }
        return when {
            path.endsWith("grade-items") -> json(200, """{"items":[${items.joinToString(",")}]}""")
            path.endsWith("/gradebook") -> items.firstOrNull()?.let {
                json(200, """{"item":$it,"rows":$rows}""")
            } ?: json(404, """{"code":"NOT_FOUND"}""")
            path.endsWith("/roster") -> json(200, """{"items":[]}""")
            path == "classes" -> {
                val archived = r.url.queryParameter("status") == "archived"
                json(200, """{"items":[${if (archived) cls("c2", "Toán 8 cũ", "archived") else cls("c1", "Toán 9A", "active")}],"total":1}""")
            }
            path == "classes/c1" -> json(200, cls("c1", "Toán 9A", "active"))
            else -> null
        }
    }

    /** Ô bị khóa không còn thao tác nhập, nên chỉ tìm theo nhãn. */
    private fun field(label: String) = compose.onNode(hasContentDescription(label))
    private fun close() = compose.onNode(hasContentDescription("Đóng") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)

    private fun openClasses(start: () -> Unit = { launch() }) {
        start()
        waitTeacher()
        tap("Lớp")
        waitForText("Toán 9A")
    }

    /** Danh sách → T20b → form sửa. */
    private fun openForm(name: String = "Kiểm tra 15 phút") {
        press(name)
        waitForText("Đã nhập")
        press("Sửa đầu điểm")
        waitForText("Lưu thay đổi")
    }

    private fun tab(name: String) = compose.onNode(hasText(name) and isSelectable()).performClick()

    private fun openGrades(start: () -> Unit = { launch() }) {
        openClasses(start)
        tap("Toán 9A")
        waitForText("Lớp chưa có học sinh")
        tab("Điểm")
    }

    @Test
    fun a1_them_dau_diem_loi_duoi_o_roi_tao_xong_mo_man_nhap_diem_back_ve_danh_sach() {
        openGrades()
        waitForText("Chưa có điểm nào")
        compose.onAllNodes(hasText("Bài tập") and isSelectable()).assertCountEquals(0)
        press("+ Thêm đầu điểm")
        waitForText("Thêm đầu điểm · Toán 9A")
        press("Tạo và nhập điểm")
        waitForText("Vui lòng nhập tên")
        field("Thang điểm").performTextReplacement("100.5")
        waitForText("Nhập số lớn hơn 0, tối đa 100")
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
        field("Thang điểm").performTextReplacement("10")
        field("Tên").performTextReplacement("Giữa kỳ")
        press("Tạo và nhập điểm")
        waitForText("Đã nhập 0/1 em")
        pressBack()
        waitForText("Chưa nhập điểm")
        compose.runOnIdle {
            assertEquals("POST", writes.single().method)
            assertTrue(writes.single().body.contains("\"kind\":\"test\""))
            assertFalse(writes.single().key.isNullOrBlank())
        }
    }

    @Test
    fun a2_a12_khoa_thang_va_hop_thoai_xoa_neu_so_em() {
        items = listOf(item("Kiểm tra 15 phút", graded = 19, left = 1))
        openGrades()
        waitForText("19 em có điểm, gồm 1 em đã rời lớp")
        openForm()
        waitForText("Đã có điểm, không đổi được")
        field("Thang điểm").assertIsNotEnabled()
        compose.onNodeWithText("Lưu thay đổi").assertIsNotEnabled()
        press("Xóa đầu điểm")
        waitForText("Xóa “Kiểm tra 15 phút”?")
        waitForText("19 em đang có điểm, gồm 1 em đã rời lớp. Phụ huynh sẽ không còn thấy")
        press("Giữ lại")
        waitGone("Xóa “Kiểm tra 15 phút”?")
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
        press("Xóa đầu điểm")
        waitForText("Giữ lại")
        confirmDelete()
        waitForText("Đã xóa đầu điểm")
        waitForText("Chưa có điểm nào")
        compose.runOnIdle { assertEquals("force=true", writes.single().query) }
    }

    /** Nút của hộp thoại, không phải dòng "Xóa đầu điểm" phía dưới (dòng đó có thêm phụ đề). */
    private fun confirmDelete() = compose.onNode(
        hasClickAction() and SemanticsMatcher("chỉ có chữ Xóa đầu điểm") { n -> n.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } == listOf("Xóa đầu điểm") },
    ).performSemanticsAction(SemanticsActions.OnClick)

    @Test
    fun a12_vua_co_diem_luc_xoa_thi_hoi_lai_voi_so_moi() {
        items = listOf(item("Kiểm tra 15 phút"))
        openGrades()
        waitForText("Chưa nhập điểm")
        openForm()
        waitForText("Chưa em nào có điểm")
        press("Xóa đầu điểm")
        waitForText("Giữ lại")
        answer = { json(409, """{"code":"GRADE_ITEM_HAS_GRADES","details":{"gradedCount":3,"gradedLeftCount":0,"commentCount":1}}""") }
        confirmDelete()
        waitForText("3 em đang có điểm. Phụ huynh sẽ")
        compose.runOnIdle { assertEquals(1, writes.size) }
        confirmDelete()
        waitForText("Đã xóa đầu điểm")
        compose.runOnIdle {
            assertEquals(listOf(null, "force=true"), writes.map { it.query })
            assertNotEquals(writes[0].key, writes[1].key)
        }
    }

    @Test
    fun mat_phan_hoi_thi_noi_chua_ro_va_thu_lai_cung_khoa() {
        openGrades()
        waitForText("Chưa có điểm nào")
        press("+ Thêm đầu điểm")
        waitForText("Thêm đầu điểm · Toán 9A")
        field("Tên").performTextReplacement("Giữa kỳ")
        answer = { drop() }
        press("Tạo và nhập điểm")
        waitForText("Chưa rõ đã lưu chưa")
        close()
        waitForText("Lệnh vừa gửi có thể đã được lưu.")
        press("Tiếp tục sửa")
        waitGone("Lệnh vừa gửi có thể đã được lưu.")
        press("Thử lại")
        waitForText("Đã nhập 0/1 em")
        compose.runOnIdle {
            assertEquals(2, writes.size)
            assertEquals(writes[0].key, writes[1].key)
            assertEquals(writes[0].body, writes[1].body)
        }
    }

    @Test
    fun a2_may_khac_vua_nhap_diem_thi_giu_thang_cu_va_o_khac() {
        items = listOf(item("Kiểm tra 15 phút"))
        openGrades()
        waitForText("Chưa nhập điểm")
        openForm()
        field("Tên").performTextReplacement("Tên mới")
        field("Thang điểm").performTextReplacement("100")
        answer = { json(409, """{"code":"GRADE_ITEM_HAS_GRADES","details":{"gradedCount":1,"gradedLeftCount":0,"commentCount":0}}""") }
        press("Lưu thay đổi")
        waitForText("Thang chưa đổi")
        field("Thang điểm").assertIsNotEnabled()
        compose.onNode(hasSetTextAction() and hasText("Tên mới")).assertExists()
        press("Lưu thay đổi")
        waitForText("Đã lưu đầu điểm")
        compose.runOnIdle { assertEquals("""{"name":"Tên mới"}""", writes.last().body) }
    }

    @Test
    fun a10_dong_form_khi_da_sua_thi_hoi_bo_thay_doi() {
        openGrades()
        waitForText("Chưa có điểm nào")
        press("+ Thêm đầu điểm")
        waitForText("Thêm đầu điểm · Toán 9A")
        field("Tên").performTextReplacement("Giữa kỳ")
        close()
        waitForText("Bỏ thay đổi?")
        press("Tiếp tục sửa")
        waitGone("Bỏ thay đổi?")
        compose.onNode(hasSetTextAction() and hasText("Giữa kỳ")).assertExists()
        close()
        waitForText("Bỏ thay đổi?")
        press("Bỏ thay đổi")
        // Về đúng tab Điểm.
        waitForText("+ Thêm đầu điểm")
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
    }

    @Test
    fun a14_lop_chi_xem_do_goi_khoa_nut_van_mo_xem_duoc() {
        readOnly = true
        items = listOf(item("Kiểm tra 15 phút", graded = 2))
        openGrades()
        waitForText("2 em có điểm")
        waitForText("Lớp này chỉ xem")
        compose.onNodeWithText("+ Thêm đầu điểm").assertIsNotEnabled()
        press("Kiểm tra 15 phút")
        waitForText("Lớp đang chỉ xem nên chưa nhập điểm được.")
        compose.onNodeWithText("Sửa đầu điểm").assertIsNotEnabled()
        compose.onNodeWithText("Lưu").assertIsNotEnabled()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        waitForText("Xem gói")
    }

    @Test
    fun a14_a15_the_lop_luu_tru_mo_so_diem_va_bang_du_20_em_khong_co_nut_ghi() {
        items = listOf(item("Thi thử cuối kỳ", graded = 12))
        openClasses()
        compose.onNode(hasContentDescription("Đã lưu trữ 1") and hasClickAction()).performClick()
        waitForText("Toán 8 cũ")
        tap("Toán 8 cũ")
        waitForText("Lớp đã lưu trữ")
        waitForText("12 em có điểm")
        compose.onAllNodes(hasText("Thêm đầu điểm", substring = true)).assertCountEquals(0)
        readOnly = true
        students = 20
        press("Thi thử cuối kỳ")
        waitForText("12/20 em có điểm")
        waitForText("Lớp đã lưu trữ")
        compose.onAllNodes(hasText("Sửa đầu điểm") or hasText("Lưu") or hasSetTextAction()).assertCountEquals(0)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Em 20"))
        waitForText("Em 20")
        pressBack()
        waitForText("12 em có điểm")
        pressBack()
        waitForText("Lớp lưu trữ không hiện trên lịch.")
    }

    private fun openGradesRestorable(): StateRestorationTester {
        lateinit var tester: StateRestorationTester
        openGrades { tester = launchRestorable() }
        return tester
    }

    private fun waitField(text: String) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasSetTextAction() and hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun l11_he_thong_dung_app_o_form_them_mo_lai_khi_mat_mang_con_nguyen_noi_dung() {
        val tester = openGradesRestorable()
        waitForText("Chưa có điểm nào")
        press("+ Thêm đầu điểm")
        waitForText("Thêm đầu điểm · Toán 9A")
        field("Tên").performTextReplacement("Giữa kỳ")
        field("Thang điểm").performTextReplacement("8,25")
        offline = true
        tester.emulateSavedInstanceStateRestore()
        waitForText("Thêm đầu điểm · Toán 9A")
        waitField("Giữa kỳ")
        waitField("8,25")
        offline = false
        press("Tạo và nhập điểm")
        waitForText("Đã nhập 0/1 em")
        compose.runOnIdle { assertTrue(writes.single().body.contains("8.25")) }
    }

    @Test
    fun l11_he_thong_dung_app_o_form_sua_mo_lai_khi_mat_mang_chi_gui_truong_doi() {
        items = listOf(item("Kiểm tra 15 phút", graded = 2))
        val tester = openGradesRestorable()
        waitForText("2 em có điểm")
        openForm()
        field("Tên").performTextReplacement("Tên mới")
        offline = true
        tester.emulateSavedInstanceStateRestore()
        waitForText("Lưu thay đổi")
        waitField("Tên mới")
        field("Thang điểm").assertIsNotEnabled()
        offline = false
        press("Lưu thay đổi")
        waitForText("Đã lưu đầu điểm")
        compose.runOnIdle { assertEquals("""{"name":"Tên mới"}""", writes.single().body) }
    }

    @Test
    fun l11_he_thong_dung_app_khi_lenh_tao_chua_ro_thi_gui_lai_dung_khoa_cu() {
        val tester = openGradesRestorable()
        waitForText("Chưa có điểm nào")
        press("+ Thêm đầu điểm")
        waitForText("Thêm đầu điểm · Toán 9A")
        field("Tên").performTextReplacement("Giữa kỳ")
        answer = { drop() }
        press("Tạo và nhập điểm")
        waitForText("Chưa rõ đã lưu chưa")
        tester.emulateSavedInstanceStateRestore()
        waitForText("Chưa rõ đã lưu chưa")
        press("Thử lại")
        waitForText("Đã nhập 0/1 em")
        compose.runOnIdle {
            assertEquals(2, writes.size)
            assertEquals(writes[0].key, writes[1].key)
            assertEquals(writes[0].body, writes[1].body)
        }
    }

    @Test
    fun l11_mo_lai_app_bang_nguoi_khac_thi_khong_thay_noi_dung_cua_nguoi_truoc() {
        val tester = openGradesRestorable()
        waitForText("Chưa có điểm nào")
        press("+ Thêm đầu điểm")
        waitForText("Thêm đầu điểm · Toán 9A")
        field("Tên").performTextReplacement("Giữa kỳ")
        api.roles = listOf(AppServer.TEACHER.replace("\"m1\"", "\"m9\"").replace("\"t1\"", "\"t9\""))
        tester.emulateSavedInstanceStateRestore()
        waitTeacher()
        assertFalse(shown("Giữa kỳ") || shown("Thêm đầu điểm"))
    }

    @Test
    fun l11_mat_mang_o_tab_diem_xem_ban_luu_khong_sua_duoc_co_mang_thi_mo_lai() {
        items = listOf(item("Kiểm tra 15 phút"))
        openGrades()
        waitForText("Chưa nhập điểm")
        offline = true
        tab("Học sinh")
        tab("Điểm")
        waitForText("Đang ngoại tuyến")
        compose.onAllNodes(hasText("Kiểm tra 15 phút")).assertCountEquals(1)
        compose.onNodeWithText("+ Thêm đầu điểm").assertIsNotEnabled()
        press("Kiểm tra 15 phút")
        waitForText("Cần có mạng để xem điểm này.")
        pressBack()
        waitForText("+ Thêm đầu điểm")
        offline = false
        tab("Học sinh")
        tab("Điểm")
        waitGone("Đang ngoại tuyến")
        openForm()
    }

    @Test
    fun l11_mat_mang_chua_co_ban_luu_thi_bao_va_thu_lai_duoc() {
        openClasses()
        tap("Toán 9A")
        waitForText("Lớp chưa có học sinh")
        offline = true
        tab("Điểm")
        waitForText("Đang ngoại tuyến")
        compose.onNodeWithText("+ Thêm đầu điểm").assertIsNotEnabled()
        offline = false
        press("Thử lại")
        waitForText("Chưa có điểm nào")
    }

    @Test
    fun sua_dau_diem_da_bi_xoa_o_may_khac_thi_bao_roi_ve_danh_sach() {
        items = listOf(item("Kiểm tra 15 phút"))
        openGrades()
        waitForText("Chưa nhập điểm")
        openForm()
        field("Tên").performTextReplacement("Tên mới")
        answer = { json(404, """{"code":"NOT_FOUND"}""").also { items = emptyList() } }
        press("Lưu thay đổi")
        waitForText(target.getString(R.string.grade_gone_title))
        waitForText(target.getString(R.string.grade_gone_body))
        press(target.getString(R.string.grade_gone_back))
        waitForText("Chưa có điểm nào")
    }

    @Test
    fun luu_chua_ro_roi_xoa_thi_xoa_xong_ve_danh_sach() {
        items = listOf(item("Kiểm tra 15 phút"))
        openGrades()
        waitForText("Chưa nhập điểm")
        openForm()
        field("Tên").performTextReplacement("Tên mới")
        answer = { drop() }
        press("Lưu thay đổi")
        waitForText("Chưa rõ đã lưu chưa")
        press("Xóa đầu điểm")
        waitForText("Giữ lại")
        confirmDelete()
        waitForText("Đã xóa đầu điểm")
        waitForText("Chưa có điểm nào")
        compose.runOnIdle { assertEquals(listOf("PATCH", "DELETE"), writes.map { it.method }) }
    }
}
