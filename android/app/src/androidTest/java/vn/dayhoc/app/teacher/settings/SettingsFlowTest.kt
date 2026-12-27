package vn.dayhoc.app.teacher.settings

import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.compliance.FakeComplianceApi
import vn.dayhoc.app.teacher.more.MoreApi
import vn.dayhoc.app.teacher.more.MoreContent
import vn.dayhoc.app.teacher.more.MoreViewModel
import vn.dayhoc.app.teacher.more.PlanDto
import vn.dayhoc.app.teacher.more.PlanUsageDto
import vn.dayhoc.app.teacher.payout.PayoutAccountListDto
import vn.dayhoc.app.teacher.payout.PayoutApi

private const val TIMEOUT_MS = 10_000L

/** Tab Thêm → T18 (V18–V21) và T19 (V22) với API giả. */
class SettingsFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = FakeSettingsApi()
    private val online = MutableStateFlow(true)

    private object Plan : MoreApi {
        override suspend fun planUsage() = PlanUsageDto(PlanDto())
    }

    private object NoPayout : PayoutApi {
        override suspend fun list() = PayoutAccountListDto(emptyList())
    }

    private fun launch() = compose.setContent {
        TeachHubTheme {
            val nav = rememberNavController()
            NavHost(nav, startDestination = "more") {
                composable("more") {
                    val more = viewModel { MoreViewModel(Plan, ZoneId.of("Asia/Ho_Chi_Minh"), NoPayout, api, FakeComplianceApi()) { emptyList() } }
                    LaunchedEffect(Unit) { more.refresh() }
                    MoreContent(more, {}, { nav.navigate("dunning") }, { nav.navigate("quiet") }, {}, {}, {})
                }
                composable("dunning") { DunningScreen(viewModel { DunningViewModel(api) }, online) { nav.popBackStack() } }
                composable("quiet") { QuietHoursScreen(viewModel { QuietHoursViewModel(api) }, online) { nav.popBackStack() } }
            }
        }
    }

    private fun waitFor(m: SemanticsMatcher) = compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
    private fun waitText(text: String) = waitFor(hasText(text))
    private fun gone(text: String) = compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty() }
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    private fun tap(text: String) = button(text).performSemanticsAction(SemanticsActions.OnClick)
    private val switch get() = compose.onNode(isToggleable())

    @Test
    fun doi_moc_nhac_xem_truoc_luu_va_dong_o_tab_Them_doi_theo() {
        launch()
        waitText("Đang bật · 4 mốc nhắc")
        button("Nhắc nợ tự động").performScrollTo().performClick()
        waitText("NHẮC PHỤ HUYNH VÀO (4/6)")
        button("Lưu thay đổi").assertIsNotEnabled()

        tap("Quá hạn 3 ngày")
        waitText("Xem trước · Quá hạn 3 ngày")
        waitText("mốc 3")
        compose.onNode(hasText("Đóng") and hasClickAction()).performClick()
        gone("Xem trước · Quá hạn 3 ngày")

        compose.onNodeWithContentDescription("Bỏ mốc đúng ngày đến hạn").performClick()
        waitText("NHẮC PHỤ HUYNH VÀO (3/6)")
        button("+ Thêm mốc nhắc").performScrollTo().performClick()
        waitText("Thêm mốc")
        compose.onNode(hasSetTextAction()).performTextInput("7")
        tap("Thêm mốc")
        waitText("Đã có mốc này. Chọn số ngày khác.")
        compose.onNode(hasContentDescription("Trước hạn")).performClick()
        tap("Thêm mốc")
        waitText("Trước hạn 7 ngày")
        tap("Lưu thay đổi")
        waitText("Đã lưu lịch nhắc nợ")
        compose.runOnIdle { assertEquals(listOf<Any>(DunningSettingsDto(true, listOf(-7, -1, 3, 7))), api.puts) }
        button("Lưu thay đổi").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Quay lại").performClick()
        waitText("Đang bật · 4 mốc nhắc")
    }

    @Test
    fun tat_nhac_no_phai_xac_nhan_giu_bat_thi_cong_tac_bat_lai() {
        launch()
        waitText("Đang bật · 4 mốc nhắc")
        button("Nhắc nợ tự động").performScrollTo().performClick()
        waitText("NHẮC PHỤ HUYNH VÀO (4/6)")
        switch.performClick()
        waitText("Lời nhắc chưa gửi sẽ bị hủy khi lưu")
        tap("Lưu thay đổi")
        waitText("Tắt nhắc nợ tự động?")
        tap("Giữ bật")
        gone("Tắt nhắc nợ tự động?")
        switch.assertIsOn()
        switch.performClick()
        tap("Lưu thay đổi")
        waitText("Tắt nhắc nợ tự động?")
        tap("Tắt và lưu")
        waitText("Đã tắt nhắc nợ tự động")
        switch.assertIsOff()
        waitText("Đang tắt nhắc nợ tự động")
        compose.onNodeWithContentDescription("Quay lại").performClick()
        waitText("Đang tắt")
    }

    @Test
    fun gio_yen_lang_loi_mang_giu_noi_dung_lui_thi_hoi_ngoai_tuyen_khoa_nut() {
        api.quiet = QuietHoursDto("22:00", "09:30")
        launch()
        waitText("22:00 đến 09:30 hôm sau")
        button("Giờ yên lặng").performScrollTo().performClick()
        waitText("Từ 22:00 đến 09:30 hôm sau, 11 giờ 30 phút.")
        compose.onNode(hasText("Lời nhắc học phí lúc 09:00 sẽ chờ tới 09:30.")).assertIsDisplayed()
        compose.onNode(hasContentDescription("Bắt đầu, 22:00")).assertIsEnabled().performClick()
        waitText("Chọn")
        // Đồng hồ mở ở phần giờ: chọn 23.
        compose.onNode(hasContentDescription("23 giờ") or hasContentDescription("23 hours")).performClick()
        tap("Chọn")
        waitFor(hasContentDescription("Bắt đầu, 23:00"))
        api.error = ApiError.Network
        tap("Lưu thay đổi")
        waitText("Chưa rõ đã lưu chưa do lỗi kết nối. Giữ nguyên nội dung rồi lưu lại.")
        compose.onNodeWithContentDescription("Quay lại").performClick()
        waitText("Bỏ thay đổi?")
        tap("Tiếp tục sửa")
        online.value = false
        waitText("Đang ngoại tuyến")
        button("Lưu thay đổi").assertIsNotEnabled()
        online.value = true
        api.error = null
        gone("Đang ngoại tuyến")
        tap("Lưu thay đổi")
        waitText("Đã lưu giờ yên lặng")
        compose.runOnIdle { assertTrue(api.puts.last() == QuietHoursDto("23:00", "09:30")) }
    }

    @Test
    fun loi_tai_thi_thu_lai() {
        api.error = ApiError.Network
        launch()
        waitText("Giờ yên lặng")
        button("Giờ yên lặng").performScrollTo().performClick()
        waitText("Chưa tải được cài đặt")
        api.error = null
        tap("Thử lại")
        waitText("Từ 21:30 đến 07:00 hôm sau, 9 giờ 30 phút.")
    }
}
