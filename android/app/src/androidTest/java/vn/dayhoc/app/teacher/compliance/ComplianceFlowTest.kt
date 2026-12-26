package vn.dayhoc.app.teacher.compliance

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.espresso.Espresso
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError

private const val TIMEOUT_MS = 10_000L
private const val NO_ROW = "Lưu số giấy chứng nhận"

/** T13, T13a (O08–O11, O14, O16–O18) với API giả. */
class ComplianceFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = FakeComplianceApi()
    private val online = MutableStateFlow(true)

    private fun launch(year: Int? = null) = compose.setContent {
        TeachHubTheme { ComplianceScreen(viewModel { ComplianceViewModel(api, year, online) }, {}, {}) }
    }

    private fun count(m: SemanticsMatcher) = compose.onAllNodes(m).fetchSemanticsNodes().size
    private fun waitFor(m: SemanticsMatcher) = compose.waitUntil(TIMEOUT_MS) { count(m) > 0 }
    private fun waitText(text: String) = waitFor(hasText(text, substring = true))
    private fun gone(text: String) = compose.waitUntil(TIMEOUT_MS) { count(hasText(text, substring = true)) == 0 }
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction() and !hasSetTextAction())
    private fun tap(text: String) = button(text).performSemanticsAction(SemanticsActions.OnClick)
    private fun type(text: String) = compose.onNode(hasSetTextAction()).performTextReplacement(text)
    private val box get() = compose.onNode(isToggleable())

    @Test
    fun AC_10_AC_11_canh_bao_thanh_nguong_va_dong_banner() {
        api.dismissErrors["low"] = ApiError.Network
        launch()
        waitText("Doanh thu năm 2026 gần ngưỡng 500 triệu")
        waitText("Tổng tiền đã thu có ngày thu trong năm 2026")
        waitText("Vạch cảnh báo ở 400 triệu. Hai ngưỡng: 500 triệu và 1 tỷ.")
        compose.onNodeWithContentDescription("82,5 phần trăm ngưỡng 500 triệu, đã qua mốc cảnh báo 400 triệu").assertExists()
        compose.onNodeWithContentDescription("Đóng cảnh báo doanh thu").performClick()
        waitText("Chưa đóng được. Thử lại sau.")
        waitText("gần ngưỡng 500 triệu")
        api.dismissErrors.clear()
        compose.onNodeWithContentDescription("Đóng cảnh báo doanh thu").performClick()
        gone("gần ngưỡng 500 triệu")
    }

    @Test
    fun AC_12_nam_cu_tu_thong_bao_ve_nam_nay() {
        api.now = 2027
        api.books[2026] = book(2026, 1_043_200_000, HIGH, LOW)
        launch(2026)
        waitText("đã đạt ngưỡng 1 tỷ")
        waitText("Đã đạt cả hai ngưỡng: 500 triệu và 1 tỷ. Vạch cảnh báo ở 800 triệu.")
        waitText("Về năm nay")
        compose.onNodeWithContentDescription("Năm 2026").assertIsSelected()
        button("Về năm nay").performClick()
        waitText("DOANH THU NĂM 2027")
        gone("đã đạt ngưỡng 1 tỷ")
        compose.onNodeWithContentDescription("Năm 2027").assertIsSelected()
        compose.onNodeWithContentDescription("0 phần trăm ngưỡng 500 triệu, chưa tới mốc cảnh báo 400 triệu").assertExists()
        assertEquals(0, count(hasText("Về năm nay")))
    }

    @Test
    fun AC_13_AC_14_danh_dau_va_luu_sua_bo_so_giay() {
        launch()
        waitText("Đã xong 0/2")
        waitText("Tiếp theo: Đăng ký hộ kinh doanh")
        assertEquals("mục chưa làm được thì không hiện", 0, count(hasText("public_disclosure")))
        val gate = CompletableDeferred<Unit>()
        api.writeGate = gate
        box.performScrollTo().assertIsOff().performClick()
        box.assertIsNotEnabled().assertIsOff()
        gate.complete(Unit)
        waitText("Đã xong 1/2")
        box.assertIsEnabled().assertIsOn()
        waitText("Tiếp theo: $NO_ROW")

        button(NO_ROW).performScrollTo().performClick()
        waitText("Tối đa 50 ký tự")
        button("Lưu").assertIsNotEnabled()
        type("   ")
        button("Lưu").assertIsNotEnabled()
        api.writeError = ApiError.Http(ApiError.VALIDATION_FAILED, 422)
        type("SAI")
        tap("Lưu")
        waitText("Số này chưa lưu được. Nhập từ 1 đến 50 ký tự.")
        api.writeError = null
        type("MAU-0000-0001")
        tap("Lưu")
        waitText("Đã xong 2/2")
        waitText("Đã lưu: MAU-0000-0001")
        gone("Tiếp theo")

        // Sửa, mất phản hồi, lưu lại.
        button(NO_ROW).performSemanticsAction(SemanticsActions.OnClick)
        waitText("Sửa số giấy chứng nhận")
        api.writeError = ApiError.Timeout
        type("MAU-0000-0002")
        tap("Lưu")
        waitText("Chưa rõ đã lưu chưa do lỗi kết nối")
        assertEquals(0, count(hasText("Bỏ số đã lưu")))
        api.writeError = null
        tap("Lưu lại")
        waitText("Đã lưu: MAU-0000-0002")
        assertEquals(1, api.keys.takeLast(2).toSet().size)

        // Bỏ số.
        gone("Sửa số giấy chứng nhận")
        button(NO_ROW).performSemanticsAction(SemanticsActions.OnClick)
        waitText("Bỏ số đã lưu")
        tap("Bỏ số đã lưu")
        waitText("Số MAU-0000-0002 sẽ bị xóa khỏi DayHoc")
        tap("Giữ lại")
        waitText("Sửa số giấy chứng nhận")
        tap("Bỏ số đã lưu")
        waitText("Bỏ số giấy đã lưu?")
        api.writeError = ApiError.Http("FORBIDDEN", 403)
        tap("Bỏ số")
        waitText("Chưa bỏ được. Thử lại sau.")
        api.writeError = null
        tap("Bỏ số")
        waitText("Đã bỏ số giấy đã lưu")
        waitText("Đã xong 1/2")
    }

    @Test
    fun dang_gui_thi_khong_dong_duoc_co_chu_thi_hoi() {
        launch()
        waitText("Đã xong 0/2")
        button(NO_ROW).performSemanticsAction(SemanticsActions.OnClick)
        waitText("Tối đa 50 ký tự")
        type("MAU-1")
        // Bàn phím có thể đang đẩy sheet: bấm qua semantics.
        compose.onNode(hasContentDescription("Đóng") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitText("Bỏ thay đổi?")
        tap("Tiếp tục sửa")
        waitText("MAU-1")
        val gate = CompletableDeferred<Unit>()
        api.writeGate = gate
        tap("Lưu")
        waitText("Đang lưu…")
        Espresso.pressBackUnconditionally()
        compose.waitForIdle()
        waitText("Đang lưu…")
        // Ô khóa thì không còn thao tác nhập.
        assertEquals(0, count(hasSetTextAction()))
        gate.complete(Unit)
        waitText("Đã lưu: MAU-1")
    }

    @Test
    fun danh_dau_mat_phan_hoi_thi_thu_lai_cung_khoa() {
        launch()
        waitText("Đã xong 0/2")
        api.writeError = ApiError.Timeout
        box.performScrollTo().performClick()
        waitText("Chưa rõ đã lưu chưa.")
        api.writeError = null
        tap("Thử lại")
        waitText("Đã xong 1/2")
        assertEquals(1, api.keys.toSet().size)
    }

    @Test
    fun loi_tung_khoi_va_mat_mang() {
        api.bookError = ApiError.Network
        api.listError = ApiError.Network
        launch()
        waitText("Cần có mạng để xem doanh thu trong năm.")
        waitText("Thông tin tham khảo")
        api.listError = null
        tap("Thử lại")
        waitText("Chưa tải được doanh thu trong năm.")
        waitText("Đã xong 0/2")
        api.bookError = null
        tap("Thử lại")
        waitText("412.350.000 đ")
    }
}
