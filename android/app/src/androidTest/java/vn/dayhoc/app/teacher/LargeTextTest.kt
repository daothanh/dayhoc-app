package vn.dayhoc.app.teacher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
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
private const val PENDING_CHIP = "Chờ đồng bộ — phụ huynh chưa được báo"

/** Chữ 200% ở màn rộng 360dp: app bar, thẻ buổi, thanh tab không cắt chữ; cỡ thường giữ bố cục cũ. */
class LargeTextTest {
    @get:Rule
    val compose = createComposeRule()

    private val inTab = hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
    private val title = hasText("Hôm nay") and !inTab
    private val role = hasContentDescription("Vai trò Giáo viên")

    private fun showToday(scale: Float, pending: Boolean = false) {
        val start = Instant.now().plusSeconds(3600)
        val session = TodaySession("s1", "Toán 9 nâng cao", start, start.plusSeconds(5400), SessionKind.Upcoming, 12, "Phòng 302", null, null, pending = pending, isMakeup = true)
        val state = TodayUiState(
            TodayData(LocalDate.now(ZONE), listOf(session), null, emptyList(), null, 0, Instant.now()),
            loading = false,
            pending = if (pending) setOf(session.id) else emptySet(),
        )
        show(scale) {
            Column {
                TodayAppBar(state)
                Box(Modifier.weight(1f)) {
                    TodayContent(state, ZONE, {}, {}, {}, {}, {}, {})
                    DhBottomNav(TABS.map { DhNavItem(it, R.drawable.ic_nav_calendar, R.drawable.ic_nav_calendar_bold) }, 0, {}, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
    }

    @Composable
    private fun TodayAppBar(state: TodayUiState) {
        val me = MembershipDto("m1", Roles.TEACHER, "Giáo viên · Cô Lan")
        DhAppBar(title = "Hôm nay", leading = { RoleChip(MembershipStore.State(listOf(me), me)) {} }, trailing = { TeacherAppBarActions(state) {} })
    }

    private fun show(scale: Float, content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            TeachHubTheme { Box(Modifier.width(360.dp)) { content() } }
        }
    }

    private fun layout(matcher: SemanticsMatcher): TextLayoutResult {
        val node = compose.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        compose.runOnIdle { node.config[SemanticsActions.GetTextLayoutResult].action!!(results) }
        return results.single()
    }

    private fun assertWhole(result: TextLayoutResult, singleLine: Boolean = false) {
        val text = result.layoutInput.text.text
        val lastLine = result.lineCount - 1
        assertEquals("$text thiếu phần cuối", text.length, result.getLineEnd(lastLine))
        assertFalse("$text có dấu …", result.isLineEllipsized(lastLine))
        // Kích thước ô là số pixel nguyên, còn bề rộng và chiều cao của chữ là số thực.
        assertTrue("$text bị cắt chiều cao", result.getLineBottom(lastLine) <= result.size.height + 1)
        if (singleLine) {
            assertEquals("$text xuống dòng", 1, result.lineCount)
            val width = result.multiParagraph.maxIntrinsicWidth
            assertTrue("$text cần $width px, chỉ có ${result.size.width} px", width <= result.size.width + 1)
        } else {
            for (line in 0..lastLine) {
                val width = result.getLineRight(line) - result.getLineLeft(line)
                assertTrue("$text bị cắt chiều ngang ở dòng ${line + 1}", width <= result.size.width + 1)
            }
        }
    }

    @Test
    fun chu_200_khong_cat_chu_nao() {
        showToday(2f)
        // Chip đồng bộ còn biểu tượng, TalkBack vẫn đọc đủ câu.
        compose.onNode(hasContentDescription("Đã đồng bộ")).assertIsDisplayed()
        compose.onNode(hasText("Đã đồng bộ")).assertDoesNotExist()
        TABS.forEach { tab ->
            val label = layout(hasText(tab) and inTab)
            assertEquals(1.15f, label.layoutInput.density.fontScale, 0.01f)
            assertWhole(label, singleLine = true)
        }
        assertWhole(layout(title), singleLine = true)
        assertTrue(bounds(title).top >= bounds(role).bottom)
        listOf("Giáo viên", "Buổi bù", "Sắp tới").forEach {
            assertWhole(layout(hasText(it)), singleLine = true)
        }
        assertWhole(layout(hasText("Toán 9 nâng cao")))
        assertWhole(layout(hasText("Phòng 302", substring = true)))
        // Chip nằm dưới tên lớp, không chen ngang.
        assertTrue(bounds("Buổi bù").top >= bounds("Phòng 302").bottom)
    }

    @Test
    fun co_thuong_giu_bo_cuc_cu() {
        showToday(1f)
        compose.onNode(hasText("Đã đồng bộ")).assertIsDisplayed()
        val chip = bounds(role)
        assertEquals(32f, (chip.bottom - chip.top).value, 1f)
        assertTrue(bounds(title).top < chip.bottom)
        assertEquals(1f, layout(hasText("Hôm nay") and inTab).layoutInput.density.fontScale, 0.01f)
        assertTrue(bounds("Buổi bù").top < bounds("Phòng 302").bottom)
    }

    @Test
    fun chip_cho_dong_bo_trong_the_xuong_dong_va_hien_du_o_chu_200() {
        showToday(2f, pending = true)
        val chip = layout(hasText(PENDING_CHIP))
        assertTrue(chip.lineCount > 1)
        assertWhole(chip)
    }

    @Test
    fun chip_cho_dong_bo_o_co_thuong_giu_nhan_va_mot_dong() {
        showToday(1f, pending = true)
        assertEquals(1, layout(hasText(PENDING_CHIP)).layoutInput.maxLines)
        compose.onNode(hasText("Chờ đồng bộ (1)")).assertIsDisplayed()
    }

    @Test
    fun app_bar_chu_200_hien_so_buoi_cho_va_giu_nhan_talkback() {
        show(2f) {
            Column {
                TodayAppBar(TodayUiState(loading = false, pending = (1..12).map { "s$it" }.toSet()))
                TodayAppBar(TodayUiState(loading = true))
            }
        }
        val pending = hasContentDescription("Chờ đồng bộ (12)")
        val syncing = hasContentDescription("Đang đồng bộ…")
        compose.onNode(pending).assertIsDisplayed()
        compose.onNode(syncing).assertIsDisplayed()
        val count = hasText("12") and hasAnyAncestor(pending)
        compose.onNode(count, useUnmergedTree = true).assertIsDisplayed()
        assertWhole(layout(count), singleLine = true)
        compose.onNode(hasText("12")).assertDoesNotExist()
        compose.onNode(hasText("12") and hasAnyAncestor(syncing), useUnmergedTree = true).assertDoesNotExist()
    }

    private fun bounds(text: String) = bounds(hasText(text, substring = true))

    private fun bounds(matcher: SemanticsMatcher) = compose.onNode(matcher, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun showSchedule(scale: Float) {
        val day = LocalDate.of(2026, 12, 23)
        val start = day.atTime(18, 0).atZone(ZONE).toInstant()
        val s = TodaySession("s1", "Toán 9 nâng cao", start, start.plusSeconds(5400), SessionKind.Upcoming, 12, "Phòng 302", null, null)
        show(scale) { ScheduleContent(ScheduleUiState(day, sessions = listOf(s), loading = false), ZONE, {}, {}, {}, {}) }
    }

    @Test
    fun lich_chu_200_bo_cot_gio_va_chip_xuong_dong() {
        showSchedule(2f)
        compose.onNode(hasText("18:00")).assertDoesNotExist()
        assertWhole(layout(hasText("18:00–19:30", substring = true)))
        assertTrue(bounds("Sắp tới").top >= bounds("Phòng 302").bottom)
    }

    @Test
    fun lich_co_thuong_giu_cot_gio_va_chip_ngang_hang() {
        showSchedule(1f)
        compose.onNode(hasText("18:00")).assertIsDisplayed()
        assertTrue(bounds(hasText("18:00")).right <= bounds("Toán 9 nâng cao").left)
        assertTrue(bounds("Sắp tới").top < bounds("Phòng 302").bottom)
    }

    @Test
    fun phu_de_app_bar_xuong_dong_o_chu_lon() {
        show(2f) { DhAppBar(title = "Hóa đơn · Nguyễn Minh Anh", subtitle = "Kỳ tháng 12/2026 · Toán 9 nâng cao", onBack = {}, backDescription = "Quay lại") }
        assertWhole(layout(hasText("Hóa đơn", substring = true)))
        val subtitle = layout(hasText("Kỳ tháng 12/2026", substring = true))
        assertTrue(subtitle.lineCount in 2..3)
        assertWhole(subtitle)
    }

    @Test
    fun phu_de_app_bar_mot_dong_o_co_thuong() {
        show(1f) { DhAppBar(title = "Hóa đơn · Nguyễn Minh Anh", subtitle = "Kỳ tháng 12/2026 · Toán 9 nâng cao", onBack = {}, backDescription = "Quay lại") }
        assertEquals(1, layout(hasText("Kỳ tháng 12/2026", substring = true)).lineCount)
    }
}
