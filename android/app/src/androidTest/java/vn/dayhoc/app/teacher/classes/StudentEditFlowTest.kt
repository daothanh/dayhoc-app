package vn.dayhoc.app.teacher.classes

import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.shell.StudentProfileRoute
import vn.dayhoc.app.shell.studentProfile
import vn.dayhoc.app.teacher.plan.plan

internal fun editableStudent() = StudentProfileDto(
    id = "s1",
    fullName = "Trần Bình",
    dob = "2012-05-12",
    school = "Trường THCS Mẫu",
    schoolClass = "Lớp 9",
    note = "Cần kèm thêm phần hình học.",
    status = "active",
    guardians = listOf(
        GuardianDto("g1", "Trần Thị Mẫu", "mother", "0900000003", "phuhuynh1@example.com", "activated"),
        GuardianDto(
            "g2", "Trần Văn Mẫu", "father", "0900000004", "phuhuynh2@example.com", "invited",
            LatestInviteDto("i2", Instant.now().plus(5, ChronoUnit.DAYS).toString()),
        ),
    ),
    enrollments = listOf(
        StudentProfileEnrollmentDto("e1", "c1", "Toán 9A", "Toán", "offline", "active", "2026-12-01", feeType = "per_session", classFeeAmount = 200_000),
        StudentProfileEnrollmentDto("e2", "c2", "Lý 9", "Vật lý", "offline", "active", "2026-12-01"),
    ),
    receivables = StudentReceivableHistoryDto(
        "s1", "Trần Bình", 1_200_000, 1_200_000, 0, tenantDunningEnabled = true, dunningEnabled = true,
        enrollments = listOf(ReceivableEnrollmentDto("e1", "c1", "Toán 9A", true), ReceivableEnrollmentDto("e2", "c2", "Lý 9", true)),
    ),
)

/** E2E [T07] → [T07f] → [T07] trên route thật của app, API giả thay danh sách phụ huynh như server. */
class StudentEditFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = FakeClassesApi().apply { profile = editableStudent() }
    private val online = MutableStateFlow(true)

    private fun open() {
        compose.setContent {
            TeachHubTheme {
                val nav = rememberNavController()
                NavHost(nav, startDestination = "home") {
                    composable("home") {
                        Text("Màn gốc")
                        DhTextButton("Mở hồ sơ", { nav.navigate(StudentProfileRoute("s1")) })
                    }
                    studentProfile(nav, api, online, NoPendingAttendance, { plan() })
                }
            }
        }
        press(hasText("Mở hồ sơ"))
        // Hàng công tắc chỉ có một nhãn cho TalkBack, chữ con đã ẩn.
        compose.waitFor(hasContentDescription("Nhắc nợ tự động cho mọi lớp", substring = true))
    }

    private fun openForm() {
        press(hasText("Sửa"))
        compose.waitForText("Sửa hồ sơ học sinh")
    }

    /** Bấm qua semantics vì bàn phím có thể đang đẩy bố cục. */
    private fun press(m: SemanticsMatcher) = compose.onNode(m and hasClickAction()).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)

    private fun type(old: String, new: String) = compose.onNode(hasSetTextAction() and hasText(old)).performScrollTo().performTextReplacement(new)
    private val save = hasText("Lưu thay đổi") and hasClickAction()

    @Test
    fun D2_01_44_doi_so_nguoi_cho_moi_canh_bao_truoc_nguoi_kia_con_nguyen() {
        open()
        openForm()
        compose.onNode(save).assertIsNotEnabled()
        type("0900000004", "0900 000 014")
        compose.waitForText("Link đã gửi sẽ hết hiệu lực khi lưu")
        compose.onNode(hasText("Bạn đổi số điện thoại nên cần mời lại Trần Văn Mẫu.")).assertExists()
        // Ngay dưới ô vừa gõ, trên ô Email.
        val top = { m: SemanticsMatcher -> compose.onAllNodes(m).fetchSemanticsNodes().last().positionInRoot.y }
        assertTrue(top(hasText("Link đã gửi sẽ hết hiệu lực khi lưu")) in top(hasSetTextAction() and hasText("0900 000 014"))..top(hasText("Email")))
        type("0900 000 014", "0900 000 004")
        compose.waitGone("Link đã gửi sẽ hết hiệu lực khi lưu")
        // Bàn phím đang mở: cảnh báo hiện ra vẫn nằm trong phần nhìn thấy.
        type("0900 000 004", "0900 000 014")
        val warning = hasText("Link đã gửi sẽ hết hiệu lực khi lưu")
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(warning).fetchSemanticsNodes().any { it.boundsInRoot.height > 0 } }
        compose.onNode(warning).assertIsDisplayed()
        press(save)
        compose.waitForText("Đã lưu hồ sơ. Hãy mời lại Trần Văn Mẫu.")
        compose.waitForText("Chưa mời")
        compose.onNode(hasText("Đã kích hoạt")).assertExists()
        compose.runOnIdle {
            assertEquals(listOf("g1", "g2"), api.profile!!.guardians.map { it.id })
            assertEquals("0900000014", api.profile!!.guardians[1].phone)
            assertEquals("phuhuynh1@example.com", api.profile!!.guardians[0].email)
        }
    }

    @Test
    fun D2_02_go_nguoi_da_kich_hoat_phai_xac_nhan_hoan_tac_duoc() {
        open()
        openForm()
        press(hasContentDescription("Gỡ phụ huynh Trần Thị Mẫu"))
        compose.waitForText("Sẽ gỡ khi bạn lưu")
        press(hasContentDescription("Hoàn tác gỡ phụ huynh Trần Thị Mẫu"))
        compose.waitGone("Sẽ gỡ khi bạn lưu")
        compose.onNode(save).assertIsNotEnabled()

        press(hasContentDescription("Gỡ phụ huynh Trần Thị Mẫu"))
        press(save)
        compose.waitForText("Gỡ Trần Thị Mẫu khỏi hồ sơ?")
        compose.onNode(hasText("sẽ không xem được thông tin của Trần Bình", substring = true)).assertExists()
        compose.onNode(hasText("Khi đó không còn phụ huynh nào nhận hóa đơn", substring = true)).assertExists()
        press(hasText("Xem lại"))
        compose.waitGone("Gỡ Trần Thị Mẫu khỏi hồ sơ?")
        compose.runOnIdle { assertFalse("student" in api.calls) }
        press(save)
        press(hasText("Gỡ và lưu"))
        compose.waitForText("Đã lưu hồ sơ")
        compose.waitGone("Trần Thị Mẫu")
        compose.runOnIdle { assertEquals(listOf("g2"), api.profile!!.guardians.map { it.id }) }
    }

    @Test
    fun loi_o_mat_mang_mat_phan_hoi_roi_roi_man_thi_tai_lai() {
        open()
        openForm()
        type("Trần Văn Mẫu", "")
        press(save)
        compose.waitForText("Nhập họ tên phụ huynh")
        compose.onNode(hasText("Nhập họ tên phụ huynh")).assertIsDisplayed()
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(androidx.compose.ui.test.isFocused() and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.isFocused()).performTextReplacement("Trần Văn Mới")

        online.value = false
        compose.waitForText("Cần có mạng để lưu.")
        compose.onNode(save).assertIsNotEnabled()
        online.value = true
        compose.waitGone("Cần có mạng để lưu.")

        api.failAfter = { ApiError.Timeout }
        press(save)
        compose.waitForText("Chưa rõ đã lưu chưa", substring = true)
        press(hasContentDescription("Đóng"))
        compose.waitForText("Rời màn này?")
        press(hasText("Rời màn"))
        compose.waitForText("Hồ sơ học sinh")
        compose.waitForText("Trần Văn Mới")
    }

    @Test
    fun phu_huynh_vua_sua_o_may_khac_thi_tai_lai_giu_thong_tin_hoc_sinh() {
        open()
        openForm()
        type("Lớp 9", "Lớp 10")
        type("Trần Thị Mẫu", "Trần Thị A")
        api.fail = {
            if (it == "student") ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = JsonObject(mapOf("guardians.1.id" to JsonArray(listOf(JsonPrimitive("Sai")))))) else null
        }
        press(save)
        compose.waitForText("Phụ huynh của Trần Bình vừa được sửa ở máy khác")
        api.fail = { null }
        api.profile = api.profile!!.copy(guardians = api.profile!!.guardians.take(1))
        press(hasText("Tải lại"))
        compose.waitForText("PHỤ HUYNH (1/2)")
        compose.onNode(hasSetTextAction() and hasText("Lớp 10")).assertExists()
        compose.onNode(hasSetTextAction() and hasText("Trần Thị Mẫu")).assertExists()
    }

    @Test
    fun D2_44_go_email_thi_canh_bao_chen_vao_khong_day_o_dang_go_khoi_man() {
        api.profile = editableStudent().let { p -> p.copy(guardians = p.guardians.map { if (it.phone == "0900000004") it.copy(email = "me@example.com") else it }) }
        open()
        openForm()
        val email = hasSetTextAction() and hasText("me@example.com")
        compose.onNode(email).performScrollTo().performTextReplacement("me@example.com")
        // Bàn phím mở xong rồi mới đổi, như khi gõ thật.
        compose.waitForIdle()
        Thread.sleep(1_000)
        compose.onNode(email).performTextReplacement("ba@example.com")
        compose.waitForText("Link đã gửi sẽ hết hiệu lực khi lưu")
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasText("ba@example.com")).assertIsDisplayed()
    }

    @Test
    fun dang_mo_form_sua_thi_khoa_dong_cong_no() {
        open()
        val debt = hasContentDescription("Công nợ hiện tại", substring = true)
        compose.onNode(debt).assertIsEnabled()
        val gate = CompletableDeferred<Unit>()
        api.profileGate = { gate.await() }
        press(hasText("Sửa"))
        compose.waitForIdle()
        compose.onNode(debt).assertIsNotEnabled()
        gate.complete(Unit)
        compose.waitForText("Sửa hồ sơ học sinh")
    }

    @Test
    fun D2_21_tat_nhac_no_mot_lop_loi_thi_bao_chua_tat_het() {
        open()
        val switch = isToggleable() and hasContentDescription("Nhắc nợ tự động cho mọi lớp của Trần Bình")
        compose.onNode(switch).assertIsOn()
        api.fail = { if (it == "dunning:e2:false") ApiError.Http("", 500) else null }
        compose.onNode(switch).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForText("Chưa tắt hết")
        compose.onNode(hasText("Lớp Lý 9 chưa lưu được", substring = true)).assertExists()
        compose.onNode(switch).assertIsOn()
        api.fail = { null }
        press(hasText("Thử lại"))
        compose.waitForText("Đã tắt nhắc nợ cho Trần Bình")
        compose.waitGone("Chưa tắt hết")
        compose.onNode(switch).assertIsOff()
        online.value = false
        compose.waitForIdle()
        compose.onNode(switch).assertIsNotEnabled()
    }
}
