package vn.dayhoc.app.teacher.classes

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import java.time.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.onboarding.ClassDto
import vn.dayhoc.app.teacher.onboarding.ClassPage
import vn.dayhoc.app.teacher.onboarding.CreateClassRequest
import vn.dayhoc.app.teacher.onboarding.CreateStudentRequest
import vn.dayhoc.app.teacher.onboarding.EnrollRequest
import vn.dayhoc.app.teacher.onboarding.EnrollmentDto
import vn.dayhoc.app.teacher.onboarding.FakeOnboardingApi
import vn.dayhoc.app.teacher.onboarding.FeePatch
import vn.dayhoc.app.teacher.onboarding.OnboardingApi
import vn.dayhoc.app.teacher.onboarding.OnboardingDto
import vn.dayhoc.app.teacher.onboarding.RulesRequest
import vn.dayhoc.app.teacher.onboarding.StepStatusRequest
import vn.dayhoc.app.teacher.onboarding.StudentDto
import vn.dayhoc.app.teacher.onboarding.StudentPage
import vn.dayhoc.app.teacher.plan.plan

/**
 * E2E Thêm học sinh (T06a, hỏi bỏ thay đổi J07) và Nhập từ Excel/CSV (T07c). Bộ chọn file là UI của hệ thống nên test
 * đưa nội dung file thẳng vào [StudentImportViewModel.load], như callback của bộ chọn làm.
 */
class StudentAddImportFlowsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun them_hoc_sinh_go_ten_roi_quay_lai_thi_hoi_bo_thay_doi() {
        var done = false
        val vm = AddStudentViewModel(UnusedOnboardingApi, plan(), CLASS_ID)
        compose.setContent { TeachHubTheme { AddStudentScreen(vm, fromContacts = false, onDone = { done = true }) } }
        compose.waitForText("Họ tên học sinh *")

        compose.onNodeWithText("Họ tên học sinh *").performTextInput("Lê Minh Châu")
        compose.onNodeWithContentDescription("Quay lại").performClick()

        compose.waitForText("Bỏ thay đổi?")
        compose.onNodeWithText("Tiếp tục sửa").performClick()
        compose.waitGone("Bỏ thay đổi?")
        compose.runOnIdle { assertFalse(done) }

        compose.onNodeWithContentDescription("Quay lại").performClick()
        compose.waitForText("Bỏ thay đổi?")
        compose.onNode(hasText("Bỏ thay đổi") and !hasText("Bỏ thay đổi?")).performClick()
        compose.waitUntil(TIMEOUT_MS) { done }
    }

    @Test
    fun em_da_co_hoa_don_thang_nay_thi_hoi_roi_cho_vao_lop_tu_thang_sau() {
        val candidate = JsonObject(mapOf("id" to JsonPrimitive("s9"), "fullName" to JsonPrimitive("Lê Minh Châu")))
        val message = "Tháng 12 đã gửi hóa đơn. Chọn từ 01/01."
        val api = FakeOnboardingApi().apply {
            createStudentError = ApiError.Http(ApiError.STUDENT_POSSIBLE_DUPLICATE, 409, JsonObject(mapOf("candidates" to JsonArray(listOf(candidate)))))
            enrollError = { body ->
                if (body.joinedOn != null) null
                else ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = JsonObject(mapOf("joinedOn" to JsonArray(listOf(JsonPrimitive(message))))))
            }
        }
        val vm = AddStudentViewModel(api, plan(), CLASS_ID) { LocalDate.of(2026, 12, 27) }
        compose.setContent { TeachHubTheme { AddStudentScreen(vm, fromContacts = false, onDone = {}) } }
        compose.waitForText("Họ tên học sinh *")
        compose.onNodeWithText("Họ tên học sinh *").performTextInput("Lê Minh Châu")
        compose.onNode(ADD).performClick()
        compose.waitForText("Đúng, là em này")
        compose.onNodeWithText("Đúng, là em này").performClick()
        compose.waitForText("Tháng 12 đã gửi hóa đơn")
        compose.onNodeWithText(
            "Em vào lớp từ 01/01 và có tên trong điểm danh từ ngày đó. Nếu em học buổi nào trong tháng 12, bạn thêm phụ thu khi chốt tháng 1.",
        ).assertIsDisplayed()

        // "Để sau": tên vừa gõ còn nguyên.
        compose.onNodeWithText("Để sau").performClick()
        compose.waitGone("Tháng 12 đã gửi hóa đơn")
        compose.onNodeWithText("Lê Minh Châu").assertIsDisplayed()

        compose.onNode(ADD).performClick()
        compose.waitForText("Đúng, là em này")
        compose.onNodeWithText("Đúng, là em này").performClick()
        compose.waitForText("Cho vào lớp từ 01/01")
        compose.onNodeWithText("Cho vào lớp từ 01/01").performClick()
        compose.waitForText("Lê Minh Châu vào lớp từ 01/01.")
        compose.runOnIdle { assertEquals(listOf(null, null, "2027-01-01"), api.enrolls.map { it.joinedOn }) }
    }

    @Test
    fun em_da_nghi_trong_file_thi_ghi_hoc_lai() {
        val api = FakeClassesApi().apply {
            val plain = importResult
            importResult = { req -> plain(req).let { r -> r.copy(rows = r.rows.mapIndexed { i, x -> if (i == 0) x.copy(returning = ImportReturningDto("2026-11-15", "2026-12-27")) else x }) } }
        }
        val vm = StudentImportViewModel(api, plan(), CLASS_ID)
        compose.setContent { TeachHubTheme { StudentImportScreen(vm, onDone = {}) } }
        compose.waitForText("Chọn file")
        compose.runOnIdle { vm.load("hs.csv") { "Họ tên\nLê Chi\nTrần Bình".toByteArray() } }
        compose.waitForText("Học lại", substring = true)
        compose.onNode(hasText("Dùng lại hồ sơ và học phí riêng cũ.", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Nếu là em khác trùng tên, bỏ dòng này khỏi file rồi thêm em ở form thêm học sinh.").assertIsDisplayed()
    }

    @Test
    fun nhap_csv_co_dong_tieu_de_lop_phia_tren_thi_bo_dong_do_va_hien_danh_sach_xem_truoc() {
        val api = FakeClassesApi()
        val vm = StudentImportViewModel(api, plan(), CLASS_ID)
        compose.setContent { TeachHubTheme { StudentImportScreen(vm, onDone = {}) } }
        compose.waitForText("Chọn file")

        val csv = """
            Danh sách lớp Toán 9A,,,,,,
            Họ tên,Ngày sinh,Trường,Lớp,Tên phụ huynh,SĐT phụ huynh,Ghi chú
            Nguyễn Văn An,01/02/2011,THCS A,9A,Nguyễn Văn Ba,912345678,
            Trần Thị Bình,,,,,,
        """.trimIndent()
        compose.runOnIdle { vm.load("hs.csv") { csv.toByteArray() } }

        compose.waitForText("HỢP LỆ (2)")
        compose.onNodeWithText("hs.csv · 2 dòng").assertIsDisplayed()
        compose.onNodeWithText("Dòng 3 · Nguyễn Văn An").assertIsDisplayed()
        compose.onNodeWithText("THCS A · 9A").assertIsDisplayed()
        compose.onNodeWithText("Dòng 4 · Trần Thị Bình").assertIsDisplayed()
        compose.onAllNodes(hasText("Danh sách lớp", substring = true)).assertCountEquals(0)
        compose.onNodeWithText("Nhập 2 học sinh").assertIsEnabled()
        compose.runOnIdle {
            val req = api.bodies.filterIsInstance<StudentImportRequest>().single()
            assertFalse(req.commit)
            assertEquals(listOf("Nguyễn Văn An", "Trần Thị Bình"), req.rows.map { it.fullName })
            assertEquals("0912345678", req.rows[0].guardianPhone)
            assertEquals("Nguyễn Văn Ba", req.rows[0].guardianName)
        }
    }

    @Test
    fun nhap_csv_khong_phai_utf8_thi_bao_loi_luu_lai_csv_utf8() {
        val api = FakeClassesApi()
        val vm = StudentImportViewModel(api, plan(), CLASS_ID)
        compose.setContent { TeachHubTheme { StudentImportScreen(vm, onDone = {}) } }
        compose.waitForText("Chọn file")

        // Excel lưu "CSV" kiểu ANSI: chữ có dấu không phải UTF-8.
        val ansi = "Họ tên,SĐT phụ huynh\nNguyên An,0912345678\n".toByteArray(Charsets.ISO_8859_1)
        compose.runOnIdle { vm.load("hs.csv") { ansi } }

        compose.waitForText("Không dùng được file này")
        compose.onNode(hasText("\"CSV UTF-8\"", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Chọn file").assertIsDisplayed()
        compose.onAllNodesWithText("Nhập 0 học sinh").assertCountEquals(0)
        compose.runOnIdle { assertTrue(api.calls.none { it.startsWith("import") }) }
    }
}

/** Nút thêm em, không lẫn với tiêu đề màn. */
private val ADD = hasText("Thêm học sinh", substring = true) and hasClickAction()

/** Màn Thêm học sinh chỉ gõ rồi bỏ: không lời gọi API nào được chạy tới. */
private object UnusedOnboardingApi : OnboardingApi {
    override suspend fun get(): OnboardingDto = error("không dùng")
    override suspend fun setStep(step: String, key: String, body: StepStatusRequest): OnboardingDto = error("không dùng")
    override suspend fun classes(status: String, pageSize: Int): ClassPage = error("không dùng")
    override suspend fun createClass(key: String, body: CreateClassRequest): ClassDto = error("không dùng")
    override suspend fun setFee(id: String, key: String, body: FeePatch): ClassDto = error("không dùng")
    override suspend fun putRules(id: String, key: String, body: RulesRequest) = error("không dùng")
    override suspend fun acknowledgeWarning(id: String, key: String, body: AcknowledgeRequest) = error("không dùng")
    override suspend fun students(classId: String, pageSize: Int): StudentPage = error("không dùng")
    override suspend fun createStudent(key: String, body: CreateStudentRequest): StudentDto = error("không dùng")
    override suspend fun enroll(classId: String, key: String, body: EnrollRequest): EnrollmentDto = error("không dùng")
}
