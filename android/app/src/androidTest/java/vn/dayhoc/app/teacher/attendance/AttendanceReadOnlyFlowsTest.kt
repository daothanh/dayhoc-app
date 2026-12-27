package vn.dayhoc.app.teacher.attendance

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.classes.waitFor
import vn.dayhoc.app.teacher.classes.waitForText
import vn.dayhoc.app.teacher.classes.waitGone

/**
 * E2E lô điểm danh bị từ chối vì lớp chỉ đọc (`READONLY_PLAN_LIMIT`): chip "Chờ mở lớp" ở Hôm nay / Lịch, banner
 * "Gửi lại" + "Bỏ điểm danh này" ở màn điểm danh. Hermetic: [AttendanceEnv]. Tên hàm ASCII snake_case (DEX minSdk < 30).
 */
class AttendanceReadOnlyFlowsTest {
    @get:Rule
    val compose = createComposeRule()

    private val kept = "Điểm danh vẫn lưu trên máy, sẽ gửi khi lớp mở lại."
    private val discard = "Bỏ điểm danh này"

    private fun AttendanceEnv.codes() = runBlocking { outbox.all().map { it.errorCode } }

    private fun back() = compose.onNodeWithContentDescription("Quay lại").performClick()

    private fun openFromTodayCard() {
        compose.waitForText("Chờ mở lớp")
        compose.onNode(hasText(CLASS_NAME) and hasClickAction()).performClick()
        compose.waitForText(kept)
    }

    private fun confirmDiscard() {
        compose.onNodeWithText(discard).performClick()
        compose.waitForText("Bỏ điểm danh chưa gửi?")
        compose.onNode(hasText(discard) and hasAnyAncestor(isDialog())).performClick()
    }

    @Test
    fun luu_lop_chi_doc_bi_tu_choi_thi_giu_lo_hien_banner_va_chip_cho_mo_lop() {
        val env = AttendanceEnv()
        compose.setContent { env.Harness("today") }
        compose.waitForText(CLASS_NAME)

        compose.onNode(hasText("Điểm danh") and hasClickAction()).performClick()
        compose.waitForText("Lưu điểm danh")
        compose.onNodeWithText("Lưu điểm danh").performClick()

        compose.waitForText(kept)
        compose.onNodeWithText("Lớp này chỉ xem").assertIsDisplayed()
        compose.onNodeWithContentDescription("Xem gói của bạn").performClick()
        compose.runOnIdle { assertEquals(1, env.openedPlan) }
        compose.onNodeWithText("Gửi lại").assertIsDisplayed()
        compose.onNodeWithText(discard).assertIsDisplayed()
        compose.onAllNodesWithText("Lưu điểm danh").assertCountEquals(0)
        assertEquals(1, env.api.syncCalls)
        assertEquals(listOf(ApiError.READONLY_PLAN_LIMIT), env.codes())

        back()
        compose.waitForText("Chờ mở lớp")
        compose.onAllNodesWithText("Đồng bộ lỗi").assertCountEquals(0)
    }

    @Test
    fun lo_loi_khac_readonly_hien_chip_dong_bo_loi() {
        val env = AttendanceEnv(failedBatch("FORBIDDEN"))
        compose.setContent { env.Harness("today") }

        compose.waitForText("Đồng bộ lỗi")
        compose.onAllNodesWithText("Chờ mở lớp").assertCountEquals(0)
    }

    @Test
    fun bo_diem_danh_huy_thi_giu_lo_xac_nhan_thi_xoa_tai_lai_va_het_chip() {
        val env = AttendanceEnv(failedBatch(ApiError.READONLY_PLAN_LIMIT))
        env.api.attendance = attendanceDto(canEdit = false)
        compose.setContent { env.Harness("today") }
        openFromTodayCard()

        compose.onNodeWithText(discard).performClick()
        compose.waitForText("Bỏ điểm danh chưa gửi?")
        compose.onNodeWithText("Ở lại").performClick()
        compose.waitGone("Bỏ điểm danh chưa gửi?")
        compose.onNodeWithText(kept).assertIsDisplayed()
        assertEquals(listOf(ApiError.READONLY_PLAN_LIMIT), env.codes())

        val gets = env.api.getCalls
        confirmDiscard()
        // Tải lại bản server: lớp vẫn chỉ đọc nhưng không còn lô giữ lại.
        compose.waitForText("Lớp đang chỉ xem nên chưa điểm danh được.")
        compose.onAllNodesWithText("Gửi lại").assertCountEquals(0)
        compose.onAllNodesWithText(discard).assertCountEquals(0)
        assertEquals(emptyList<String?>(), env.codes())
        assertEquals(gets + 1, env.api.getCalls)
        assertEquals(0, env.api.syncCalls)

        back()
        compose.waitForText(CLASS_NAME)
        compose.waitGone("Chờ mở lớp")
        compose.onAllNodesWithText("Đồng bộ lỗi").assertCountEquals(0)
    }

    @Test
    fun bo_diem_danh_loi_thi_bao_loi_giu_lo_va_chip() {
        val env = AttendanceEnv(failedBatch(ApiError.READONLY_PLAN_LIMIT))
        env.api.attendance = attendanceDto(canEdit = false)
        env.outbox.failRemove = true
        compose.setContent { env.Harness("today") }
        openFromTodayCard()

        confirmDiscard()
        compose.waitForText("Không bỏ được điểm danh đã lưu trên máy. Hãy thử lại.")
        compose.onNodeWithText(kept).assertIsDisplayed()
        compose.onNodeWithText("Gửi lại").assertIsDisplayed()
        compose.onNodeWithText(discard).assertIsDisplayed()
        assertEquals(listOf(ApiError.READONLY_PLAN_LIMIT), env.codes())

        back()
        compose.waitForText("Chờ mở lớp")
    }

    @Test
    fun the_buoi_o_tab_lich_hien_chip_cho_mo_lop() {
        val env = AttendanceEnv(failedBatch(ApiError.READONLY_PLAN_LIMIT))
        compose.setContent { env.Harness("schedule") }

        compose.waitFor(hasText(CLASS_NAME))
        compose.waitForText("Chờ mở lớp")
        compose.onAllNodesWithText("Đồng bộ lỗi").assertCountEquals(0)
    }
}
