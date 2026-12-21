package vn.dayhoc.app.teacher.attendance

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.teacher.classes.TIMEOUT_MS
import vn.dayhoc.app.teacher.classes.waitForText

/**
 * E2E "Hoàn tác" 5 giây sau khi lưu điểm danh trên máy (#17, Figma A08): chỉ hủy được lô chưa gửi.
 * Hermetic: [AttendanceEnv] ngoại tuyến. Tên hàm ASCII snake_case.
 */
class AttendanceUndoFlowsTest {
    @get:Rule
    val compose = createComposeRule()

    private val saveLocal = "Lưu trên máy · gửi sau"
    private val savedLocal = "Đã lưu trên máy · sẽ đồng bộ khi có mạng"
    private val undo = "Hoàn tác"

    /** Đánh An "Vắng KP", ghi chú cho Bình, lưu trên máy; chờ toast có "Hoàn tác". */
    private fun saveOffline(env: AttendanceEnv) {
        compose.setContent { env.Harness("today") }
        compose.waitForText(CLASS_NAME)
        compose.onNode(hasText("Điểm danh") and hasClickAction()).performClick()
        compose.waitForText(saveLocal)
        compose.onNodeWithText("Nguyễn Văn An").performClick()
        compose.onNode(hasText("Vắng KP") and hasClickAction()).performClick()
        compose.onNodeWithText("Trần Thị Bình").performClick()
        compose.waitForText("Ghi chú")
        compose.onNode(hasSetTextAction()).performTextInput("Đến muộn")
        compose.onNodeWithText(saveLocal).performClick()
        compose.waitForText(savedLocal)
        compose.waitForText(undo)
        compose.waitUntil(TIMEOUT_MS) { runBlocking { env.outbox.all().size == 1 } }
    }

    @Test
    fun hoan_tac_lo_chua_gui_thi_xoa_lo_va_mo_lai_diem_danh_voi_gia_tri_da_nhap() {
        val env = AttendanceEnv(online = false)
        saveOffline(env)

        compose.onNodeWithText(undo).performClick()

        compose.waitForText(saveLocal)
        assertTrue(runBlocking { env.outbox.all().isEmpty() })
        compose.onNodeWithText("Vắng KP", useUnmergedTree = true).assertIsDisplayed()
        // Hàng thu hiện ghi chú sau nhãn "đã đổi": giá trị là thay đổi chưa lưu.
        compose.onNodeWithText("· Đến muộn", substring = true, useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, env.api.syncCalls)

        // Lưu lại: lô mới, khóa mới, đủ giá trị.
        compose.onNodeWithText(saveLocal).performClick()
        compose.waitForText(savedLocal)
        val again = runBlocking { env.outbox.all() }.single()
        assertEquals(mapOf("s1" to "unexcused", "s2" to "present"), again.mutations.associate { it.studentId to it.status })
        assertEquals("Đến muộn", again.mutations.first { it.studentId == "s2" }.note)
    }

    @Test
    fun lo_da_gui_truoc_khi_bam_hoan_tac_thi_mo_ban_server_va_bao_khong_hoan_tac_duoc() {
        val env = AttendanceEnv(online = false)
        saveOffline(env)
        // Đồng bộ nền vừa gửi xong lô (outbox không còn lô).
        runBlocking { env.outbox.all().forEach { env.outbox.remove(it.idempotencyKey) } }

        compose.onNodeWithText(undo).performClick()

        compose.waitForText("Đã gửi lên máy chủ, không hoàn tác được")
        compose.onNodeWithText("· Đến muộn", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun hoan_tac_ma_tai_diem_danh_loi_thi_lo_van_nam_trong_outbox() {
        val env = AttendanceEnv(online = false)
        saveOffline(env)
        val key = runBlocking { env.outbox.all() }.single().idempotencyKey
        env.api.getFails = true

        compose.onNodeWithText(undo).performClick()

        compose.waitUntil(TIMEOUT_MS) { env.api.getCalls >= 2 }
        compose.waitForIdle()
        assertEquals(key, runBlocking { env.outbox.all() }.single().idempotencyKey)
    }

    @Test
    fun sau_5_giay_nut_hoan_tac_bien_mat() {
        val env = AttendanceEnv(online = false)
        saveOffline(env)
        // Hiệu ứng chạy trên đồng hồ ảo của test (chỉ chạy khi có khung hình): tua quá 5 giây. Mốc 5 s đúng: DhSnackbarTest.
        compose.mainClock.advanceTimeBy(6_000)
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText(undo)).fetchSemanticsNodes().isEmpty() }
        assertEquals(1, runBlocking { env.outbox.all().size })
    }
}
