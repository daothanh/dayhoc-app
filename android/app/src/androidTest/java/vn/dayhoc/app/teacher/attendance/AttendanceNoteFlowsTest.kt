package vn.dayhoc.app.teacher.attendance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.teacher.classes.TIMEOUT_MS
import vn.dayhoc.app.teacher.classes.waitForText

/**
 * E2E ghi chú từng học sinh khi điểm danh (#18, Figma A28). Hermetic: [AttendanceEnv]. Tên hàm ASCII snake_case.
 */
class AttendanceNoteFlowsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun AttendanceEnv.acceptAll(): MutableList<SyncRequestDto> {
        val bodies = mutableListOf<SyncRequestDto>()
        api.syncHandler = { req ->
            bodies += req
            SyncResultDto(req.sessionId, "taught", req.mutations.map { MutationResultDto(it.clientMutationId, it.studentId, "applied") }, 0)
        }
        return bodies
    }

    private fun openAttendance() {
        compose.waitForText(CLASS_NAME)
        compose.onNode(hasText("Điểm danh") and hasClickAction()).performClick()
        compose.waitForText("Lưu điểm danh")
    }

    @Test
    fun nhap_ghi_chu_roi_luu_thi_body_gui_ghi_chu_da_cat_khoang_trang() {
        val env = AttendanceEnv()
        val bodies = env.acceptAll()
        compose.setContent { env.Harness("today") }
        openAttendance()

        compose.onNodeWithText("Nguyễn Văn An").performClick()
        compose.waitForText("Ghi chú")
        compose.onNode(hasSetTextAction()).performTextInput("  Đến muộn 15 phút  ")
        compose.waitForText("20/500")
        compose.onNodeWithText("Lưu điểm danh").performClick()

        compose.waitUntil(TIMEOUT_MS) { bodies.isNotEmpty() }
        val notes = bodies.single().mutations.associate { it.studentId to it.note }
        assertEquals(mapOf("s1" to "Đến muộn 15 phút", "s2" to null), notes)
    }

    @Test
    fun lop_40_hs_ten_va_ghi_chu_dai_khong_vo_bo_cuc() {
        val longName = "Tôn Nữ Khánh Linh Phương Nguyễn Hoàng Bảo Ngọc Anh Thư"
        val longNote = "Đến muộn 15 phút vì xe buýt hỏng giữa đường, phụ huynh đã gọi báo trước cho giáo viên chủ nhiệm. ".repeat(5).trim()
        val env = AttendanceEnv()
        env.api.attendance = attendanceDto(
            canEdit = true,
            items = (1..40).map { i -> AttendanceItemDto("s$i", "$longName $i", status = if (i == 1) "late" else null, note = if (i == 1) longNote else null) },
        )
        compose.setContent { env.Harness("today") }
        openAttendance()

        val width = compose.onRoot().getBoundsInRoot().right
        val name = compose.onNodeWithText("$longName 1", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val chip = compose.onNodeWithText("Muộn", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val note = compose.onNodeWithText(longNote, substring = true, useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        // Cây chưa gộp: hàng bấm được gộp tên, ghi chú và chip vào một node. Tên và ghi chú một dòng, cắt "…"; chip trạng thái vẫn nằm trọn trong màn, không bị đẩy ra ngoài.
        assertTrue(chip.right <= width)
        assertTrue(name.right <= chip.left)
        assertTrue(note.bottom - note.top < (name.bottom - name.top) * 2)
        assertTrue(note.bottom - note.top < 40.dp)
        compose.onAllNodesWithText("$longName 2").fetchSemanticsNodes().let { assertEquals(1, it.size) }
    }

    /** Lý do phụ huynh báo phải đọc được trọn ở màn hẹp 360dp. */
    private fun parentReason(fontScale: Float) {
        val env = AttendanceEnv()
        env.api.attendance = attendanceDto(canEdit = true, items = listOf(AttendanceItemDto("s1", "Nguyễn Văn An", parentReport = ParentReportDto("sick"))))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                Box(Modifier.width(360.dp)) { env.Harness("today") }
            }
        }
        openAttendance()
        val node = compose.onNode(hasText("PH đã báo vắng trước · Lý do cá nhân"), useUnmergedTree = true).fetchSemanticsNode()
        val layout = mutableListOf<TextLayoutResult>()
        compose.runOnIdle { node.config[SemanticsActions.GetTextLayoutResult].action!!(layout) }
        assertFalse(layout.single().hasVisualOverflow)
    }

    @Test
    fun ly_do_phu_huynh_bao_khong_bi_cat_o_chu_thuong() = parentReason(1f)

    @Test
    fun ly_do_phu_huynh_bao_khong_bi_cat_o_chu_200() = parentReason(2f)

    @Test
    fun bao_vang_kem_ghi_chu_hien_ca_hai_dong() {
        val env = AttendanceEnv()
        env.api.attendance = attendanceDto(
            canEdit = true,
            items = listOf(AttendanceItemDto("s1", "Nguyễn Văn An", note = "Xin bài tập về nhà", parentReport = ParentReportDto("sick"))),
        )
        compose.setContent { Box(Modifier.width(360.dp)) { env.Harness("today") } }
        openAttendance()
        val reason = compose.onNodeWithText("PH đã báo vắng trước · Lý do cá nhân", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val note = compose.onNodeWithText("Xin bài tập về nhà", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertTrue(note.top >= reason.bottom)
    }
}
