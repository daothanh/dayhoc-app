package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/** Tab gạch chân (Figma D07 C, T10): cao 44, mục chọn đậm + gạch 2. Nền màn để dính lên đầu khi cuộn. */
@Composable
fun DhTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().background(colors.background).padding(horizontal = Dimens.spacingPage)) {
        Row {
            labels.forEachIndexed { i, label ->
                val on = i == selected
                Column(
                    Modifier.weight(1f).heightIn(min = 44.dp).selectable(on, role = Role.Tab) { onSelect(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    Text(
                        label,
                        style = TeachHubText.body.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Normal),
                        color = if (on) colors.onSurface else colors.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                    Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) colors.onSurface else colors.background))
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

/** Chip lọc (Figma D07 E, T10): chọn = nền primary; không chọn = nền surface viền mảnh. */
@Composable
fun DhFilterPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(Dimens.pillRadius)
    Surface(
        shape = shape,
        color = if (selected) colors.primary else colors.surface,
        border = if (selected) null else BorderStroke(1.5.dp, colors.outlineVariant),
        modifier = Modifier.clip(shape).selectable(selected, role = Role.Tab, onClick = onClick),
    ) {
        Text(
            text,
            style = TeachHubText.label,
            color = if (selected) colors.onPrimary else colors.onSurface,
            modifier = Modifier.padding(horizontal = Dimens.spacingContent, vertical = Dimens.spacingControl),
        )
    }
}
