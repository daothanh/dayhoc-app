package vn.dayhoc.app.teacher.attendance

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.today.SessionKind
import vn.dayhoc.app.teacher.today.TodaySession

/** T05a → "Lịch sử sửa" → T05d (V14, V15) với API giả. */
class AttendanceHistoryFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val api = FakeAttendanceApi()
    private val online = MutableStateFlow(true)
    private val session = TodaySession(
        "s1", "Toán 9A", Instant.parse("2026-11-11T10:30:00Z"), Instant.parse("2026-11-11T12:00:00Z"), SessionKind.Taught, 18, null, 17, 18, status = "taught", classId = "c1", pending = true,
    )

    private fun launch() = compose.setContent {
        TeachHubTheme {
            val zone = ZoneId.of("Asia/Ho_Chi_Minh")
            val nav = rememberNavController()
            val on by online.collectAsState()
            NavHost(nav, "sheet") {
                composable("sheet") {
                    SessionSheet(session, zone, { null }, {}, {}, usingSaved = false, {}, {}, {}, online = on, onHistory = { nav.navigate("history") })
                }
                composable("history") {
                    AttendanceHistoryScreen(viewModel { AttendanceHistoryViewModel(api, "s1") }, "Toán 9A · T4 11/11 · 17:30–19:00", pending = true, zone) { nav.popBackStack() }
                }
            }
        }
    }

    private fun wait(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    private fun row(id: String, name: String, before: AttendanceMarkDto?, after: AttendanceMarkDto, by: String? = "Cô Thu Mẫu") =
        AttendanceHistoryItemDto(id, name, by, "2026-11-11T12:05:00Z", before, after)

    @Test
    fun xem_lich_su_sua_xem_them_va_loi_trang_sau() {
        var fail = true
        api.historyPages = {
            when {
                it == null -> AttendanceHistoryDto(
                    listOf(
                        row("1", "Lê Chi", AttendanceMarkDto("unexcused"), AttendanceMarkDto("excused")),
                        row("2", "Trần Bình", AttendanceMarkDto("late", "đến trễ 10 phút"), AttendanceMarkDto("late", null)),
                        row("3", "Lần đầu", null, AttendanceMarkDto("present")),
                    ),
                    "c1",
                )
                fail -> throw ApiError.Network
                else -> AttendanceHistoryDto(listOf(row("4", "Nguyễn Nam", AttendanceMarkDto("present"), AttendanceMarkDto("late", "xe hỏng"), by = null)), null)
            }
        }
        launch()
        wait("Lịch sử sửa")
        compose.onNode(hasText("Lịch sử sửa") and hasClickAction()).performClick()
        wait("Vắng KP → Vắng CP")
        compose.onNode(hasContentDescription("Vắng KP đổi thành Vắng CP")).assertIsDisplayed()
        compose.onNode(hasText("Thay đổi chờ đồng bộ chưa có trong lịch sử.")).assertIsDisplayed()
        wait("Đổi ghi chú (Muộn)")
        wait("Sau: Không có")
        compose.onNode(hasText("Lần đầu")).assertDoesNotExist()
        compose.onNode(hasText("Xem thêm") and hasClickAction()).performScrollTo().performClick()
        wait("Chưa tải thêm được.")
        fail = false
        compose.onNode(hasText("Thử lại") and hasClickAction()).performScrollTo().performClick()
        wait("Ghi chú: xe hỏng")
        wait("Không rõ người sửa · 19:05 11/11")
    }

    @Test
    fun mat_mang_thi_dong_lich_su_tat() {
        online.value = false
        launch()
        wait("Cần có mạng để xem lịch sử sửa.")
        compose.onNode(hasText("Lịch sử sửa")).assertIsNotEnabled()
    }

    @Test
    fun lop_chi_xem_thi_khoa_doi_huy_buoi_bu_va_hien_ly_do() {
        val planned = session.copy(kind = SessionKind.Upcoming, status = "planned", pending = false, readOnly = true)
        compose.setContent {
            TeachHubTheme {
                SessionSheet(planned, ZoneId.of("Asia/Ho_Chi_Minh"), { null }, {}, {}, usingSaved = false, {}, {}, {}, online = true, onHistory = {})
            }
        }
        wait("Lớp này chỉ xem nên chưa sửa được.")
        compose.onNode(hasText("Dời buổi")).assertIsNotEnabled()
        compose.onNode(hasText("Hủy buổi")).assertIsNotEnabled()
    }
}
