package vn.dayhoc.app.teacher.classes

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.teacher.onboarding.RuleDto
import vn.dayhoc.app.teacher.onboarding.RulesRequest

/**
 * E2E sửa lớp từ tab Cài đặt: Thông tin (J02, hỏi bỏ thay đổi J07), Lịch học (J03 → J04), Học phí (J05 → J06), khóa ngày
 * bắt đầu khi đã điểm danh. Hermetic qua [ClassesHarness]: lưu xong màn sửa đóng, chi tiết lớp tải lại và báo "Đã lưu thay đổi".
 */
class ClassEditFlowsTest {
    @get:Rule
    val compose = createComposeRule()

    private val notice = MutableStateFlow<ClassFormDone?>(null)
    private var formVm: ClassFormViewModel? = null

    private fun launch(api: FakeClassesApi) {
        compose.setContent { ClassesHarness(api, "detail", notice, onFormVm = { formVm = it }) }
        compose.waitForText("Nguyễn Văn An")
        compose.onNode(hasText("Cài đặt") and isSelectable()).performClick()
        compose.waitForText("Nhắc trước buổi học")
    }

    /** Mở dòng [row] của tab Cài đặt, chờ màn sửa tải xong (nút lưu hiện). */
    private fun openEdit(row: String, title: String, saveText: String) {
        compose.onNode(hasText(row) and hasClickAction()).performScrollTo().performClick()
        compose.waitForText(title)
        compose.waitForText(saveText)
    }

    private fun waitSaved() {
        compose.waitForText("Đã lưu thay đổi")
        compose.onAllNodesWithText("Đã lưu thay đổi").assertCountEquals(1)
    }

    @Test
    fun sua_thong_tin_doi_ten_roi_dong_thi_hoi_bo_thay_doi_tiep_tuc_sua_roi_luu_bao_da_luu_mot_lan() {
        val api = fakeApi()
        launch(api)
        openEdit("Thông tin lớp", "Sửa thông tin · Toán 9A", "Lưu thay đổi")

        compose.onNode(hasSetTextAction() and hasText("Toán 9A")).performTextReplacement("Toán 9B")
        compose.onNodeWithContentDescription("Đóng").performClick()
        compose.waitForText("Bỏ thay đổi?")
        compose.onNodeWithText("Tiếp tục sửa").performClick()

        compose.waitGone("Bỏ thay đổi?")
        compose.onNode(hasSetTextAction() and hasText("Toán 9B")).assertIsDisplayed()
        compose.runOnIdle { assertFalse(api.calls.contains("info")) }

        compose.onNodeWithText("Lưu thay đổi").performClick()
        waitSaved()
        compose.waitForText("Toán 9B")
        compose.runOnIdle {
            assertEquals(1, api.calls.count { it == "info" })
            val body = api.bodies.filterIsInstance<JsonObject>().single()
            assertEquals("Toán 9B", body["name"]?.jsonPrimitive?.content)
            assertNull(notice.value)
        }

        // Mở lại màn sửa rồi đóng (không đổi gì): đóng thẳng, quay về không báo lần hai.
        openEdit("Thông tin lớp", "Sửa thông tin · Toán 9B", "Lưu thay đổi")
        compose.onNodeWithContentDescription("Đóng").performClick()
        compose.waitForText("Nhắc trước buổi học")
        compose.onAllNodesWithText("Bỏ thay đổi?").assertCountEquals(0)
        compose.onAllNodesWithText("Đã lưu thay đổi").assertCountEquals(0)
    }

    @Test
    fun sua_lich_xem_thay_doi_mo_sheet_tac_dong_roi_luu_lich_moi_gui_chay_thu_va_ban_that() {
        val api = fakeApi()
        api.impact = ScheduleImpactDto(sessionsChanged = 3, sessionsKept = 2, firstAffectedOn = "2026-12-21", parentsToNotify = 18)
        launch(api)
        openEdit("Lịch học", "Sửa lịch học · Toán 9A", "Xem thay đổi")

        compose.runOnIdle { formVm!!.updateRow(0) { it.copy(start = "18:00") } }
        compose.onNodeWithText("Xem thay đổi").performClick()

        compose.waitForText("Xác nhận đổi lịch")
        compose.onNodeWithText("Áp dụng từ T2 21/12").assertIsDisplayed()
        compose.onNodeWithText("Đổi giờ").assertIsDisplayed()
        compose.onNodeWithText("3 buổi").assertIsDisplayed()
        compose.onNodeWithText("Giữ nguyên").assertIsDisplayed()
        compose.onNodeWithText("2 buổi").assertIsDisplayed()
        compose.onAllNodesWithText("Bỏ buổi").assertCountEquals(0)
        compose.onNodeWithText("Thông báo Đổi lịch tới 18 phụ huynh").assertIsDisplayed()
        compose.onNodeWithText("Gửi ngay").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("rules:dry"), api.calls.filter { it.startsWith("rules") }) }

        compose.onNodeWithText("Lưu lịch mới").performClick()
        waitSaved()
        compose.runOnIdle {
            val rules = listOf(RuleDto(1, "18:00", 90))
            assertEquals(
                listOf(RulesRequest(rules, dryRun = true), RulesRequest(rules, dryRun = false)),
                api.bodies.filterIsInstance<RulesRequest>(),
            )
            assertEquals(listOf("rules:dry", "rules"), api.calls.filter { it.startsWith("rules") })
            // Chạy thử không gửi Idempotency-Key, bản thật có.
            assertNull(api.writeKeys[0])
            assertNotNull(api.writeKeys[1])
        }
    }

    @Test
    fun sua_lich_khong_tac_dong_buoi_nao_thi_luu_thang_khong_mo_sheet() {
        val api = fakeApi()
        api.impact = ScheduleImpactDto(sessionsKept = 4)
        launch(api)
        openEdit("Lịch học", "Sửa lịch học · Toán 9A", "Xem thay đổi")

        compose.runOnIdle { formVm!!.updateRow(0) { it.copy(duration = 120) } }
        compose.onNodeWithText("Xem thay đổi").performClick()

        waitSaved()
        compose.onAllNodesWithText("Xác nhận đổi lịch").assertCountEquals(0)
        compose.runOnIdle {
            assertEquals(listOf("rules:dry", "rules"), api.calls.filter { it.startsWith("rules") })
            assertEquals(listOf(RuleDto(1, "17:30", 120)), api.bodies.filterIsInstance<RulesRequest>().last().rules)
        }
    }

    @Test
    fun sua_hoc_phi_xem_thay_doi_chon_bo_gia_rieng_thi_patch_that_co_fee_overrides_clear() {
        val api = fakeApi()
        api.feeChange = FeeChangeDto(
            before = FeeSnapshotDto("per_session", 200_000, FeeRulesDto()),
            after = FeeSnapshotDto("monthly", 200_000, FeeRulesDto()),
            appliesFromPeriod = "2027-01",
            overrideCount = 2,
        )
        launch(api)
        openEdit("Học phí", "Sửa học phí · Toán 9A", "Xem thay đổi")

        compose.onNode(hasText("Theo tháng") and isSelectable()).performClick()
        compose.onNodeWithText("Xem thay đổi").performClick()

        compose.waitForText("Xác nhận đổi học phí")
        compose.onNodeWithText("2 học sinh đang có giá riêng. Khi đổi học phí:").assertIsDisplayed()
        compose.onNodeWithText("Hóa đơn 12/2026 giữ mức cũ").assertIsDisplayed()
        compose.onNodeWithText("01/2027").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("fee:dry"), api.calls.filter { it.startsWith("fee") }) }

        compose.onNode(hasText("Bỏ giá riêng, dùng giá lớp") and isSelectable()).performClick()
        compose.onNodeWithText("Lưu học phí mới").performClick()

        waitSaved()
        compose.runOnIdle {
            assertEquals(listOf("fee:dry", "fee"), api.calls.filter { it.startsWith("fee") })
            val (dry, real) = api.bodies.filterIsInstance<JsonObject>()
            assertEquals("true", dry["dryRun"]?.jsonPrimitive?.content)
            assertNull(dry["feeOverrides"])
            assertEquals("clear", real["feeOverrides"]?.jsonPrimitive?.content)
            assertEquals("monthly", real["feeType"]?.jsonPrimitive?.content)
            assertNull(real["dryRun"])
            assertNull(api.writeKeys[0])
            assertNotNull(api.writeKeys[1])
        }
    }

    @Test
    fun lop_da_diem_danh_thi_khoa_ngay_bat_dau_va_hien_goi_y() {
        val api = fakeApi(classDetail(firstAttendedOn = "2026-12-07"))
        launch(api)
        openEdit("Thông tin lớp", "Sửa thông tin · Toán 9A", "Lưu thay đổi")

        compose.onNodeWithText("Đã có buổi điểm danh").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("01/12/2026") and hasClickAction()).assertIsNotEnabled()
        // Ngày kết thúc vẫn sửa được.
        compose.onNode(hasText("Chưa chọn") and hasClickAction()).assertIsEnabled()
    }

    /** W21: mở lớp tiểu học chưa xác nhận thì hỏi; "Sửa lớp" mở J02, lưu xong hỏi lại, "Tôi đã hiểu" thì thôi. */
    @Test
    fun mo_lop_tieu_hoc_hoi_thong_tu_29() {
        val api = fakeApi(classDetail().copy(name = "Toán 4", grade = 4, warnings = listOf(ClassWarningDto(TT29, false))))
        compose.setContent { ClassesHarness(api, "detail", MutableStateFlow(null)) }
        compose.waitForText("Lớp tiểu học môn văn hóa bị hạn chế")
        compose.onNode(hasText("Sửa lớp") and hasClickAction()).performClick()
        compose.waitForText("Lưu thay đổi")
        compose.onNodeWithText("Lưu thay đổi").performClick()
        compose.waitForText("Lớp tiểu học môn văn hóa bị hạn chế")
        compose.onNode(hasText("Tôi đã hiểu") and hasClickAction()).performClick()
        compose.waitGone("Lớp tiểu học môn văn hóa bị hạn chế")
        compose.runOnIdle { assertEquals(1, api.ackKeys.size) }
    }
}
