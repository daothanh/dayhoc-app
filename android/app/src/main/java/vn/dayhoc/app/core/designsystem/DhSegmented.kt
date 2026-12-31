package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * C05 Segmented Control (Figma Selection/Segmented Control): 2–4 ô chia đều, cao 40, viền 1.5.
 * Ô chọn nền lime (action/selected-bg), chữ Button S. Vùng chạm cao 48, lấn ra ngoài trên và dưới mỗi phía 4 nên bố cục không đổi.
 * Chữ lớn hoặc [wrap] (nhãn dài, không vừa một dòng ở máy 360dp): nhãn xuống dòng, khung cao theo nhãn dài nhất.
 */
@Composable
fun DhSegmented(options: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, wrap: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(Dimens.cardRadius)
    val sources = remember(options.size) { List(options.size) { MutableInteractionSource() } }
    val stacked = wrap || stackedText()
    Box(modifier.fillMaxWidth().then(if (stacked) Modifier.height(IntrinsicSize.Min) else Modifier.height(40.dp))) {
        // Hình vẽ tách khỏi vùng chạm: clip bo góc cũng cắt vùng chạm.
        Row(Modifier.fillMaxSize().clip(shape).background(colors.surface).border(1.5.dp, colors.outlineVariant, shape)) {
            sources.forEachIndexed { i, source ->
                Box(Modifier.weight(1f).fillMaxHeight().background(if (i == selectedIndex) colors.primary else colors.surface).indication(source, ripple()))
            }
        }
        Row(Modifier.fillMaxWidth().then(if (stacked) Modifier.heightIn(min = 48.dp) else Modifier.requiredHeight(48.dp)).selectableGroup()) {
            options.forEachIndexed { i, label ->
                val selected = i == selectedIndex
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(sources[i], indication = null, role = Role.RadioButton) { onSelect(i) }
                        .semantics { this.selected = selected; role = Role.RadioButton; contentDescription = label }
                        .padding(horizontal = Dimens.spacingControl, vertical = if (stacked) Dimens.spacingControl else 0.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = TeachHubText.buttonSmall,
                        color = if (selected) colors.onPrimary else colors.onSurface,
                        maxLines = if (stacked) Int.MAX_VALUE else 1,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}
