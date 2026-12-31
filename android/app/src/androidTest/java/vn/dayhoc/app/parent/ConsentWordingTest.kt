package vn.dayhoc.app.parent

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.espresso.Espresso
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.DhSegmented
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/** Câu đồng ý và nhãn "Lý do cá nhân" đọc được trọn ở màn hẹp và chữ lớn. */
class ConsentWordingTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(fontScale: Float, content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) { TeachHubTheme(content = content) }
    }

    private fun assertWhole(matcher: SemanticsMatcher) {
        val node = compose.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode()
        val layout = mutableListOf<TextLayoutResult>()
        compose.runOnIdle { node.config[SemanticsActions.GetTextLayoutResult].action!!(layout) }
        val text = layout.single()
        val last = text.lineCount - 1
        assertEquals("thiếu phần cuối", text.layoutInput.text.length, text.getLineEnd(last))
        assertFalse("có dấu …", text.isLineEllipsized(last))
        // Ô là số pixel nguyên, chữ là số thực: cho lệch 1px.
        for (i in 0..last) assertTrue("cắt ngang dòng ${i + 1}", text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        assertTrue("cắt chiều cao", text.getLineBottom(last) <= text.size.height + 1)
    }

    /** Tấm chi tiết là cửa sổ riêng, theo cỡ chữ của máy: chạy thêm với `font_scale` 2.0 để kiểm chữ lớn. */
    @Test
    fun dong_y_doc_het_va_bam_duoc_o_chu_200() {
        var accepted = 0
        show(2f) { Box(Modifier.size(360.dp, 640.dp)) { ConsentContent("2026-12-31", false, null, { accepted++ }) } }
        val accept = compose.onNode(hasText("Đồng ý & tiếp tục") and hasClickAction())
        compose.onNode(isToggleable()).assertIsOff()
        accept.assertIsNotEnabled()
        assertWhole(hasText("Tôi là cha mẹ hoặc người giám hộ", substring = true))

        compose.onNode(hasText("Xem chi tiết") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText("Dữ liệu được lưu tại Singapore", substring = true).assertExists()
        assertWhole(hasText("hello@dayhoc.app", substring = true))
        compose.onNodeWithText("Phiên bản điều khoản: 2026-12-31").performScrollTo().assertIsDisplayed()
        Espresso.pressBack()
        compose.waitForIdle()

        compose.onNode(isToggleable()).performScrollTo().performClick()
        accept.assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, accepted) }
    }

    private fun reasons(fontScale: Float, width: Dp = 360.dp) {
        show(fontScale) {
            DhSegmented(listOf("Lý do cá nhân", "Việc gia đình", "Khác"), 0, {}, Modifier.width(width).padding(horizontal = Dimens.spacingPage), wrap = true)
        }
        assertWhole(hasText("Lý do cá nhân"))
        assertWhole(hasText("Việc gia đình"))
    }

    @Test
    fun ly_do_ca_nhan_khong_bi_cat_o_chu_thuong() = reasons(1f)

    @Test
    fun ly_do_ca_nhan_khong_bi_cat_o_man_320dp() = reasons(1f, 320.dp)

    @Test
    fun ly_do_ca_nhan_khong_bi_cat_o_chu_115() = reasons(1.15f)

    /** Màn báo vắng thật: hỏng nếu màn quên bật `wrap`. */
    @Test
    fun man_bao_vang_khong_cat_ly_do_o_chu_115() {
        show(1.15f) {
            Box(Modifier.width(360.dp)) {
                AbsenceScreen(viewModel { AbsenceViewModel(FlowParentApi(consented = true), "s1", null, AlwaysOnline) }, "Nguyễn Nam", {})
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Lý do cá nhân")).fetchSemanticsNodes().isNotEmpty() }
        assertWhole(hasText("Lý do cá nhân"))
        assertWhole(hasText("Việc gia đình"))
    }

    @Test
    fun ly_do_ca_nhan_khong_bi_cat_o_chu_200() = reasons(2f)
}
