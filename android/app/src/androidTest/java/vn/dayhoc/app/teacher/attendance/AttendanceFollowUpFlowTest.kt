package vn.dayhoc.app.teacher.attendance

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.teacher.classes.waitForText
import vn.dayhoc.app.teacher.classes.waitGone

/** Lưu điểm danh của em đã nghỉ (W17, C9, C12): hộp ở T04, thẻ ở Hôm nay. */
class AttendanceFollowUpFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val env = AttendanceEnv()

    private fun press(text: String) {
        compose.waitForText(text)
        compose.onNode(hasText(text) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun save(vararg shifts: AttendanceAdjustmentDto, rejected: String? = null) {
        env.api.syncHandler = { req ->
            SyncResultDto(
                req.sessionId, "taught",
                req.mutations.map { m -> if (m.studentId == rejected) MutationResultDto(m.clientMutationId, m.studentId, "rejected", "NOT_FOUND") else MutationResultDto(m.clientMutationId, m.studentId, "applied") },
                0, shifts.toList(),
            )
        }
        compose.setContent { env.Harness("today") }
        press("Điểm danh")
        press("Lưu điểm danh")
    }

    @Test
    fun D2_36_het_ky_sau_thi_hien_hop_mo_cong_no() {
        save(AttendanceAdjustmentDto("s1", -200_000))
        compose.waitForText("Đã lưu. Học phí Nguyễn Văn An lệch 200.000 đ")
        compose.onNode(hasText("Em không còn kỳ sau để trừ. Hãy tự xử lý với phụ huynh.", substring = true)).assertIsDisplayed()
        press("Mở Công nợ")
        compose.waitGone("Đã lưu. Học phí Nguyễn Văn An lệch 200.000 đ")
        compose.runOnIdle { assertEquals(listOf("s1"), env.openedDebts.single().byHand.map { it.studentId }) }
    }

    @Test
    fun D2_35_con_ky_sau_thi_chi_bao_thoang_qua() {
        save(AttendanceAdjustmentDto("s1", -200_000, "2026-12"))
        compose.waitForText("Đã lưu. Nguyễn Văn An: sẽ trừ vào hóa đơn tháng 12.")
        compose.waitForText(CLASS_NAME)
    }

    @Test
    fun D2_14_em_khong_con_trong_lop_thi_neu_ten_cac_em_khac_da_luu() {
        save(rejected = "s2")
        compose.waitForText("Chưa lưu điểm danh của Trần Thị Bình buổi", substring = true)
        press("Đóng")
        compose.waitGone("Lưu điểm danh")
    }

    @Test
    fun the_o_hom_nay_con_toi_khi_bam_da_hieu() {
        env.followUps.value = listOf(
            AttendanceFollowUp("x", "2026-11-30", listOf(FeeShift("s1", "Lê Chi", -200_000), FeeShift("s2", "Trần Bình", 150_000, "2026-12"))),
        )
        compose.setContent { env.Harness("today") }
        compose.waitForText("Đã lưu. Học phí 2 em bị lệch", substring = true)
        press("Đã hiểu")
        compose.waitGone("Đã hiểu")
        compose.runOnIdle { assertEquals(emptyList<AttendanceFollowUp>(), env.followUps.value) }
    }
}
