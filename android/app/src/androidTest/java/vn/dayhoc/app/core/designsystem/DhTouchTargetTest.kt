package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.R

/** Vùng chạm 48dp mà chỗ chiếm trong bố cục không đổi (44 và 40). */
class DhTouchTargetTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun nut_icon_cham_48_chiem_cho_44() {
        var clicked by mutableStateOf(false)
        compose.setContent {
            TeachHubTheme { Column(Modifier.padding(16.dp)) { Box(Modifier.testTag("slot")) { DhIconButton(R.drawable.ic_close, "Đóng", { clicked = true }) } } }
        }
        compose.onNodeWithTag("slot").assertWidthIsEqualTo(44.dp).assertHeightIsEqualTo(44.dp)
        // Vùng chạm hình tròn: chạm giữa cạnh trái, ngoài chỗ chiếm 44.
        compose.onNode(hasContentDescription("Đóng")).assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
            .performTouchInput { click(Offset(1f, height / 2f)) }
        compose.runOnIdle { assertTrue(clicked) }
    }

    @Test
    fun segmented_cham_48_chiem_cho_40() {
        var selected by mutableIntStateOf(0)
        compose.setContent {
            TeachHubTheme { Column(Modifier.padding(16.dp)) { Box(Modifier.testTag("slot")) { DhSegmented(listOf("Đủ", "Một phần"), selected, { selected = it }) } } }
        }
        compose.onNodeWithTag("slot").assertHeightIsEqualTo(40.dp)
        // Chạm sát mép trên, ngoài hình vẽ cao 40.
        compose.onNode(hasContentDescription("Một phần")).assertHeightIsEqualTo(48.dp).performTouchInput { click(Offset(width / 2f, 1f)) }
        compose.onNode(hasContentDescription("Một phần")).assertIsSelected()
    }
}
