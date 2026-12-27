package vn.dayhoc.app.teacher.classes

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.shell.StudentProfileRoute
import vn.dayhoc.app.shell.studentProfile
import vn.dayhoc.app.teacher.plan.plan

internal fun feeStudent(override: FeeOverrideDto? = null, type: String = "per_session", fee: Long = 200_000, rules: FeeRulesDto = FeeRulesDto()) = editableStudent().copy(
    enrollments = listOf(
        StudentProfileEnrollmentDto(
            "e1", "c1", "Toán 9A", "Toán", "offline", "active", "2026-09-07",
            feeType = type, classFeeAmount = fee, feeOverrideAmount = override?.feeAmount, classFeeRules = rules, feeOverride = override,
        ),
        StudentProfileEnrollmentDto("e2", "c2", "Lý 9", "Vật lý", "offline", "active", "2026-12-01", feeType = "monthly", classFeeAmount = 800_000, classFeeRules = FeeRulesDto()),
        // Lớp chưa đặt học phí: không có việc gì để làm, không bấm được.
        StudentProfileEnrollmentDto("e3", "c3", "Hóa 9", "Hóa học", "offline", "active", "2026-12-01"),
    ),
)

internal val OWN_FEE = FeeOverrideDto(150_000, chargeExcused = false, discounts = listOf(FeeDiscountDto(PERCENT, "Anh em cùng học", percent = 20)))

/** E2E [T07] → [T07g] → [T07e] → sheet xác nhận → [T07] trên route thật. */
class FeeOverrideFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = fakeApi().apply { profile = feeStudent() }
    private val online = MutableStateFlow(true)

    private fun openForm() {
        compose.setContent {
            TeachHubTheme {
                val nav = rememberNavController()
                NavHost(nav, startDestination = "home") {
                    composable("home") { DhTextButton("Mở hồ sơ", { nav.navigate(StudentProfileRoute("s1")) }) }
                    studentProfile(nav, api, online, NoPendingAttendance, { plan() })
                }
            }
        }
        press(hasText("Mở hồ sơ"))
        press(hasText("Toán 9A"))
        press(hasText("Học phí riêng"))
        compose.waitForText("Đơn giá mỗi buổi")
    }

    private fun press(m: SemanticsMatcher) {
        compose.waitFor(m and hasClickAction())
        compose.onNode(m and hasClickAction()).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }

    private val amount get() = compose.onAllNodes(hasSetTextAction()).onFirst()

    @Test
    fun D2_04_49_dat_gia_rieng_them_giam_tru_xem_thang_roi_luu() {
        openForm()
        compose.onNode(hasText("Chưa có giảm trừ.")).assertExists()
        amount.performTextReplacement("150000")
        compose.onNode(isToggleable() and hasText("Tính tiền vắng có phép")).assertIsOn().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForText("Riêng em này: không thu")

        press(hasText("+ Thêm giảm trừ"))
        press(hasText("Thêm giảm trừ"))
        compose.waitForText("Nhập tên giảm trừ")
        compose.onNode(hasText("Nhập từ 1 đến 100")).assertExists()
        compose.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("20")
        compose.onNode(hasSetTextAction() and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Error)).performTextReplacement("Anh em cùng học")
        press(hasText("Thêm giảm trừ"))
        compose.waitForText("GIẢM TRỪ (1/5)")
        compose.onNode(hasText("150.000 đ − 20%", substring = true)).assertExists()
        compose.onNode(hasText("120.000 đ", substring = true)).assertExists()

        press(hasText("Xem thay đổi"))
        compose.waitForText("Xác nhận học phí riêng")
        compose.onNode(hasContentDescription("Trần Bình · Toán 9A. 200.000 đ/buổi đổi thành 120.000 đ/buổi sau giảm\nvắng có phép không thu")).assertExists()
        compose.onNode(hasText("Tháng 12/2026")).assertExists()
        compose.onNode(hasText("Từ tháng 01/2027")).assertExists()
        compose.runOnIdle { assertNull(api.profile!!.enrollments[0].feeOverride) }
        press(hasText("Lưu học phí riêng"))
        compose.waitForText("Đã lưu học phí riêng của Trần Bình")
        compose.waitForText("Giá riêng 150.000 đ/buổi · giảm 20% · vắng có phép không thu", substring = true)
        compose.runOnIdle { assertEquals(OWN_FEE, api.profile!!.enrollments[0].feeOverride) }
    }

    @Test
    fun giam_100_bao_khong_thu_dung_gia_lop_van_qua_xac_nhan() {
        api.profile = feeStudent(FeeOverrideDto(discounts = listOf(FeeDiscountDto(PERCENT, "Học bổng", percent = 100))))
        api.feeResult = { FeeOverrideResultDto(emptyList(), "2026-12") }
        openForm()
        compose.waitForText("Lớp này không thu")
        compose.onNode(hasText("Nợ cũ và lớp khác vẫn tính, vẫn nhắc.")).assertExists()
        press(hasText("Dùng giá của lớp"))
        compose.waitGone("Lớp này không thu")
        press(hasText("Xem thay đổi"))
        compose.waitForText("Tháng 12/2026 (chưa chốt)")
        compose.onNode(hasContentDescription("0 đ/buổi đổi thành 200.000 đ/buổi, như lớp", substring = true)).assertExists()
        press(hasText("Lưu học phí riêng"))
        compose.waitForText("Đã lưu học phí riêng của Trần Bình")
        compose.runOnIdle { assertNull(api.profile!!.enrollments[0].feeOverride) }
    }

    @Test
    fun mat_mang_khong_luu_duoc_mat_phan_hoi_roi_roi_man_thi_tai_lai() {
        openForm()
        amount.performTextReplacement("150000")
        online.value = false
        compose.waitForText("Cần có mạng để lưu.")
        compose.onNode(hasText("Xem thay đổi") and hasClickAction()).assertIsNotEnabled()
        online.value = true
        press(hasText("Xem thay đổi"))
        compose.waitForText("Xác nhận học phí riêng")
        api.failAfter = { if (it == "override") ApiError.Timeout else null }
        press(hasText("Lưu học phí riêng"))
        compose.waitForText("Chưa rõ đã lưu chưa do lỗi kết nối. Bấm lại để kiểm tra.")
        press(hasContentDescription("Đóng") and hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasAnyDescendant(hasText("Xác nhận học phí riêng"))))
        compose.waitGone("Xác nhận học phí riêng")
        press(hasContentDescription("Đóng"))
        compose.waitForText("Rời màn này?")
        press(hasText("Rời màn"))
        compose.waitForText("Giá riêng 150.000 đ/buổi", substring = true)
    }

    @Test
    fun lop_chi_doc_xem_duoc_khong_sua_duoc() {
        api.detail = api.detail!!.copy(readOnly = true)
        api.profile = feeStudent(OWN_FEE)
        openForm()
        compose.waitForText("Lớp này chỉ xem nên chưa sửa được.")
        compose.onNode(hasText("150.000")).assertIsNotEnabled()
        compose.onNode(hasContentDescription("Bỏ giảm trừ Anh em cùng học")).assertIsNotEnabled()
        compose.onNode(hasText("Xem thay đổi")).assertDoesNotExist()
    }
}
