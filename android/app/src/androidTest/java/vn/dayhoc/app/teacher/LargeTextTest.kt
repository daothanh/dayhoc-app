package vn.dayhoc.app.teacher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomNav
import vn.dayhoc.app.core.designsystem.DhNavItem
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.session.MembershipDto
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.RoleChip
import vn.dayhoc.app.core.session.Roles
import vn.dayhoc.app.teacher.schedule.ScheduleContent
import vn.dayhoc.app.teacher.schedule.ScheduleUiState
import vn.dayhoc.app.teacher.today.SessionKind
import vn.dayhoc.app.teacher.today.TodayContent
import vn.dayhoc.app.teacher.today.TodayData
import vn.dayhoc.app.teacher.today.TodaySession
import vn.dayhoc.app.teacher.today.TodayUiState

private val ZONE: ZoneId = ZoneId.of("Asia/Ho_Chi_Minh")
private val TABS = listOf("Hôm nay", "Lịch", "Lớp", "Học phí", "Thêm")

/** Chữ 200% ở màn rộng 360dp: app bar, thẻ buổi, thanh tab không cắt chữ; cỡ thường giữ bố cục cũ. */
class LargeTextTest {
    @get:Rule
    val compose = createComposeRule()

    private fun showToday(scale: Float) {
        val start = Instant.now().plusSeconds(3600)
        val session = TodaySession("s1", "Toán 9 nâng cao", start, start.plusSeconds(5400), SessionKind.Upcoming, 12, "Phòng 302", null, null, isMakeup = true)
        val state = TodayUiState(TodayData(LocalDate.now(ZONE), listOf(session), null, emptyList(), null, 0, Instant.now()), loading = false)
        val me = MembershipDto("m1", Roles.TEACHER, "Giáo viên · Cô Lan")
        show(scale) {
            Column {
                DhAppBar(title = "Hôm nay", leading = { RoleChip(MembershipStore.State(listOf(me), me)) {} }, trailing = { TeacherAppBarActions(state) {} })
                Box(Modifier.weight(1f)) {
                    TodayContent(state, ZONE, {}, {}, {}, {}, {}, {})
                    DhBottomNav(TABS.map { DhNavItem(it, R.drawable.ic_nav_calendar, R.drawable.ic_nav_calendar_bold) }, 0, {}, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
    }

    private fun show(scale: Float, content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            TeachHubTheme { Box(Modifier.width(360.dp)) { content() } }
        }
    }

    private fun layouts(text: String): List<TextLayoutResult> = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true)
        .fetchSemanticsNodes().map { node ->
            mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()
        }.also { assertTrue("không thấy $text", it.isNotEmpty()) }

    private fun assertWhole(text: String) = layouts(text).forEach {
        assertFalse("$text bị cắt", it.hasVisualOverflow || (0 until it.lineCount).any(it::isLineEllipsized))
    }

    private fun assertOneLine(text: String) = layouts(text).forEach {
        assertEquals("$text xuống dòng", 1, it.lineCount)
        val need = it.multiParagraph.maxIntrinsicWidth
        assertTrue("$text cần $need, chỉ có ${it.size.width}", need <= it.size.width + 1)
    }

    @Test
    fun chu_200_khong_cat_chu_nao() {
        showToday(2f)
        // Chip đồng bộ còn biểu tượng, TalkBack vẫn đọc đủ câu.
        compose.onNode(hasContentDescription("Đã đồng bộ")).assertIsDisplayed()
        compose.onNode(hasText("Đã đồng bộ")).assertDoesNotExist()
        TABS.forEach(::assertOneLine)
        assertOneLine("Giáo viên")
        assertWhole("Toán 9 nâng cao")
        assertWhole("Phòng 302")
        assertOneLine("Buổi bù")
        assertOneLine("Sắp tới")
        // Chip nằm dưới tên lớp, không chen ngang.
        assertTrue(bounds("Buổi bù").top >= bounds("Phòng 302").bottom)
    }

    @Test
    fun co_thuong_giu_bo_cuc_cu() {
        showToday(1f)
        compose.onNode(hasText("Đã đồng bộ")).assertIsDisplayed()
        assertTrue(bounds("Buổi bù").top < bounds("Phòng 302").bottom)
    }

    private fun bounds(text: String) = compose.onNode(hasText(text, substring = true), useUnmergedTree = true).getUnclippedBoundsInRoot()

    @Test
    fun lich_chu_200_bo_cot_gio_va_chip_xuong_dong() {
        val today = LocalDate.now(ZONE)
        val start = today.atTime(18, 0).atZone(ZONE).toInstant()
        val s = TodaySession("s1", "Toán 9 nâng cao", start, start.plusSeconds(5400), SessionKind.Upcoming, 12, "Phòng 302", null, null)
        show(2f) { ScheduleContent(ScheduleUiState(today, sessions = listOf(s), loading = false), ZONE, {}, {}, {}, {}) }
        compose.onNode(hasText("18:00")).assertDoesNotExist()
        assertWhole("18:00–19:30")
        assertTrue(bounds("Sắp tới").top >= bounds("Phòng 302").bottom)
    }

    @Test
    fun phu_de_app_bar_xuong_dong_o_chu_lon() {
        show(2f) { DhAppBar(title = "Hóa đơn · Nguyễn Minh Anh", subtitle = "Kỳ tháng 12/2026 · Toán 9 nâng cao", onBack = {}, backDescription = "Quay lại") }
        assertWhole("Hóa đơn")
        assertWhole("Kỳ tháng 12/2026")
    }

    @Test
    fun phu_de_app_bar_mot_dong_o_co_thuong() {
        show(1f) { DhAppBar(title = "Hóa đơn · Nguyễn Minh Anh", subtitle = "Kỳ tháng 12/2026 · Toán 9 nâng cao", onBack = {}, backDescription = "Quay lại") }
        assertEquals(1, layouts("Kỳ tháng 12/2026").single().lineCount)
    }
}
