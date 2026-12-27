package vn.dayhoc.app.parent

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/** P05a nhận mã 8 và 10 ký tự. */
class InviteSheetTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun nut_bat_o_8_va_10_ky_tu_tat_o_9_khong_tu_gui() {
        val sent = mutableListOf<String>()
        compose.setContent { TeachHubTheme { InviteSheet(ParentUiState(), { sent += it }, {}, {}) } }
        compose.onNodeWithText("Mã 8 hoặc 10 ký tự trong tin nhắn giáo viên gửi.").assertExists()
        val field = compose.onNode(hasSetTextAction())
        val next = compose.onNode(hasText("Tiếp tục") and hasClickAction())
        next.assertIsNotEnabled()
        field.performTextInput("7k3q-z9xm")
        next.assertIsEnabled()
        field.performTextReplacement("7K3QZ9XM4")
        next.assertIsNotEnabled()
        field.performTextReplacement("7K3QZ9XM4W")
        next.assertIsEnabled()
        compose.runOnIdle { assertEquals("không tự gửi", emptyList<String>(), sent) }
        next.performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(listOf("7K3QZ9XM4W"), sent) }
    }

    /** Máy hẹp 360dp, cỡ chữ 200%. */
    @Test
    fun ma_10_ky_tu_khong_bi_cat_o_chu_200() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                TeachHubTheme { DhTextField("7K3QZ9XM4W", {}, modifier = Modifier.width(360.dp).padding(horizontal = Dimens.spacingPage), label = "Mã mời hoặc link") }
            }
        }
        val node = compose.onNode(hasSetTextAction()).fetchSemanticsNode()
        val layout = mutableListOf<TextLayoutResult>()
        compose.runOnIdle { node.config[SemanticsActions.GetTextLayoutResult].action!!(layout) }
        // Trừ lề trong 16dp mỗi bên của ô.
        val inner = with(compose.density) { node.size.width - 32.dp.roundToPx() }
        assertTrue("${layout[0].getLineRight(0)} > $inner", layout[0].getLineRight(0) <= inner)
    }
}
