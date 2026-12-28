package vn.dayhoc.app.shell

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

    private fun cls(id: String, name: String, status: String) =
        """{"id":"$id","name":"$name","subject":"Toán","grade":9,"mode":"offline","startDate":"2026-09-01","enrolledCount":2,"status":"$status","readOnly":$readOnly}"""

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build()

    @Before
    fun answers() {
        api.extraResponse = ::respond
    }

    private fun respond(r: RecordedRequest): MockResponse? {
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
            path.endsWith("/roster") -> json(200, """{"items":[]}""")
            path == "classes" -> {
                val archived = r.url.queryParameter("status") == "archived"
                json(200, """{"items":[${if (archived) cls("c2", "Toán 8 cũ", "archived") else cls("c1", "Toán 9A", "active")}],"total":1}""")
            }
            path == "classes/c1" -> json(200, cls("c1", "Toán 9A", "active"))
            else -> null
        }
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasContentDescription(label))
    private fun close() = compose.onNode(hasContentDescription("Đóng") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)

    private fun openClasses() {
        launch()
        waitTeacher()
        tap("Lớp")
        waitForText("Toán 9A")
    }

    private fun openGrades() {
        openClasses()
        tap("Toán 9A")
        waitForText("Lớp chưa có học sinh")
        compose.onNode(hasText("Điểm") and isSelectable()).performClick()
    }

    @Test
    fun a1_them_dau_diem_loi_duoi_o_roi_tao_xong_ve_danh_sach() {
        openGrades()
        waitForText("Chưa có điểm nào")
        compose.onAllNodes(hasText("Bài tập") and isSelectable()).assertCountEquals(0)
        press("+ Thêm đầu điểm")
        waitForText("Thêm đầu điểm · Toán 9A")
        press("Tạo")
        waitForText("Vui lòng nhập tên")
        field("Thang điểm").performTextReplacement("100.5")
        waitForText("Nhập số lớn hơn 0, tối đa 100")
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
        field("Thang điểm").performTextReplacement("10")
        field("Tên").performTextReplacement("Giữa kỳ")
        press("Tạo")
        waitForText("Đã lưu đầu điểm")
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
        press("Kiểm tra 15 phút")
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
        press("Kiểm tra 15 phút")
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
        answer = { MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() }
        press("Tạo")
        waitForText("Chưa rõ đã lưu chưa")
        close()
        waitForText("Lệnh vừa gửi có thể đã được lưu.")
        press("Tiếp tục sửa")
        waitGone("Lệnh vừa gửi có thể đã được lưu.")
        press("Thử lại")
        waitForText("Đã lưu đầu điểm")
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
        press("Kiểm tra 15 phút")
        waitForText("Sửa đầu điểm")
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
    fun a14_lop_chi_xem_do_goi_khoa_nut_va_dong_khong_cham_duoc() {
        readOnly = true
        items = listOf(item("Kiểm tra 15 phút", graded = 2))
        openGrades()
        waitForText("2 em có điểm")
        waitForText("Lớp này chỉ xem")
        compose.onNodeWithText("+ Thêm đầu điểm").assertIsNotEnabled()
        compose.onAllNodes(hasText("Kiểm tra 15 phút") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun a14_the_lop_luu_tru_mo_so_diem_chi_xem_khong_co_nut_ghi() {
        items = listOf(item("Thi thử cuối kỳ", graded = 12))
        openClasses()
        compose.onNode(hasContentDescription("Đã lưu trữ 1") and hasClickAction()).performClick()
        waitForText("Toán 8 cũ")
        tap("Toán 8 cũ")
        waitForText("Lớp đã lưu trữ")
        waitForText("12 em có điểm")
        compose.onAllNodes(hasText("Thêm đầu điểm", substring = true)).assertCountEquals(0)
        compose.onAllNodes(hasText("Thi thử cuối kỳ") and hasClickAction()).assertCountEquals(0)
        pressBack()
        waitForText("Lớp lưu trữ không hiện trên lịch.")
    }
}
