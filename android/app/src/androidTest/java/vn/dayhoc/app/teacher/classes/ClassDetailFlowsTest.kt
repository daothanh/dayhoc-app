package vn.dayhoc.app.teacher.classes

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * E2E danh sách lớp → chi tiết lớp (D07), lớp chỉ đọc (D35, I22), lưu trữ từ tab Cài đặt (I13). Hermetic: NavHost thật
 * của [ClassesHarness] trên [FakeClassesApi]. Tên hàm ASCII snake_case (DEX androidTest minSdk < 30 không nhận khoảng trắng).
 */
class ClassDetailFlowsTest {
    @get:Rule
    val compose = createComposeRule()

    private val notice = MutableStateFlow<ClassFormDone?>(null)

    private fun openSettingsTab() = compose.onNode(hasText("Cài đặt") and isSelectable()).performClick()

    @Test
    fun danh_sach_mo_lop_khong_co_nut_sua_va_cham_the_tom_tat_mo_tab_cai_dat() {
        val api = fakeApi()
        compose.setContent { ClassesHarness(api, "list", notice) }
        compose.waitForText("Toán 9A")

        compose.onNode(hasText("Toán 9A") and hasClickAction()).performClick()
        compose.waitForText("Nguyễn Văn An")

        // App Bar chi tiết lớp không còn nút "Sửa" (sửa từng khối ở tab Cài đặt).
        compose.onAllNodesWithText("Sửa").assertCountEquals(0)
        compose.onAllNodesWithText("Nhắc trước buổi học").assertCountEquals(0)

        compose.onNodeWithText("2/20 HS").performClick()
        compose.waitForText("Nhắc trước buổi học")
        compose.onNodeWithText("Lịch học").assertIsDisplayed()
        compose.onNodeWithText("Lưu trữ lớp").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Nguyễn Văn An").assertCountEquals(0)
    }

    @Test
    fun lop_chi_doc_hien_banner_chip_khoa_them_moi_va_cong_tac_nhung_van_luu_tru_duoc() {
        val api = fakeApi(classDetail(readOnly = true))
        compose.setContent { ClassesHarness(api, "detail", notice) }
        compose.waitForText("Pro đã hết hạn · lớp ở chế độ chỉ đọc")

        compose.onNodeWithText("Chỉ đọc").assertIsDisplayed()
        compose.onNodeWithText("Nâng cấp").assertIsDisplayed()
        compose.onNodeWithText("+ Thêm học sinh").assertIsNotEnabled()
        compose.onNodeWithText("Mời").assertIsNotEnabled()

        openSettingsTab()
        compose.waitForText("Lớp này đang ở chế độ chỉ xem")
        compose.onNode(hasText("Bản tin tuần cho phụ huynh") and isToggleable()).assertIsNotEnabled()
        // Dòng sửa bị khóa: không còn node bấm được mang tên dòng.
        listOf("Thông tin lớp", "Lịch học", "Học phí", "Thông báo cho phụ huynh", "Nhắc trước buổi học").forEach {
            compose.onAllNodes(hasText(it) and hasClickAction()).assertCountEquals(0)
        }
        compose.onNodeWithText("Lưu trữ lớp").performScrollTo().assertHasClickAction().assertIsEnabled()

        compose.onNodeWithText("Lưu trữ lớp").performClick()
        compose.waitForText("Lưu trữ lớp Toán 9A?")
    }

    @Test
    fun luu_tru_tu_cai_dat_hoi_xac_nhan_khong_hua_khoi_phuc_roi_goi_callback() {
        val api = fakeApi()
        var archived = false
        compose.setContent { ClassesHarness(api, "detail", notice, onArchived = { archived = true }) }
        compose.waitForText("Nguyễn Văn An")
        openSettingsTab()
        compose.waitForText("Lưu trữ lớp")

        compose.onNodeWithText("Lưu trữ lớp").performScrollTo().performClick()
        compose.waitForText("Lưu trữ lớp Toán 9A?")
        compose.onNodeWithText("Học sinh rời lớp từ hôm nay, lớp ẩn khỏi lịch và không tính vào giới hạn gói. Điểm danh, điểm số và hóa đơn vẫn giữ nguyên.")
            .assertIsDisplayed()
        compose.onAllNodes(hasText("khôi phục", substring = true, ignoreCase = true)).assertCountEquals(0)
        compose.onNodeWithText("Để sau").assertIsDisplayed()
        compose.runOnIdle { assertFalse(api.calls.contains("archive")) }

        compose.onNodeWithText("Lưu trữ").performClick()
        compose.waitUntil(TIMEOUT_MS) { archived }
        compose.runOnIdle { assertEquals(1, api.calls.count { it == "archive" }) }
        assertTrue(archived)
    }
}
