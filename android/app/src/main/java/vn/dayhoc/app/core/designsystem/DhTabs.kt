package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * Tab gạch chân (Figma D07 C, T10): mục chọn đậm + gạch 2. Nền màn để dính lên đầu khi cuộn.
 * Cao tối thiểu 48 (vùng chạm Material; token `touchTarget` = 44 là mức của iOS). Đệm chữ 10, gạch 2: DS chưa có token.
 * Chữ lớn thì nhãn xuống dòng, các gạch chân vẫn thẳng hàng.
 */
@Composable
fun DhTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().background(colors.background).padding(horizontal = Dimens.spacingPage)) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            labels.forEachIndexed { i, label ->
                val on = i == selected
                Column(
                    Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).selectable(on, role = Role.Tab) { onSelect(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    Text(
                        label,
                        style = TeachHubText.body.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.Normal),
                        color = if (on) colors.onSurface else colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                    Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) colors.onSurface else colors.background))
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

/**
 * Chip lọc (Figma D07 E, T10): chọn = nền primary; không chọn = nền surface viền mảnh 1.5 (DS chưa có token độ dày viền).
 * [description]: chữ TalkBack đọc thay cho [text] viết tắt.
 * Surface chọn được của Material tự nới vùng chạm lên 48 mà không đổi hình; đọc là nút có trạng thái đã chọn.
 */
@Composable
fun DhFilterPill(text: String, selected: Boolean, description: String? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(Dimens.pillRadius)
    Surface(
        shape = shape,
        color = if (selected) colors.primary else colors.surface,
        border = if (selected) null else BorderStroke(1.5.dp, colors.outlineVariant),
        modifier = Modifier.semantics {
            role = Role.Button
            if (description != null) contentDescription = description
        },
        selected = selected,
        onClick = onClick,
    ) {
        Text(
            text,
            style = TeachHubText.label,
            color = if (selected) colors.onPrimary else colors.onSurface,
            modifier = Modifier.padding(horizontal = Dimens.spacingContent, vertical = Dimens.spacingControl),
        )
    }
}
