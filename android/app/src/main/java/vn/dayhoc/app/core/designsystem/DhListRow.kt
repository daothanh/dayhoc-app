package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * C08 List Row: [leading] tuỳ ý (avatar), tiêu đề (1 dòng cắt "…" khi [singleLine]) + phụ đề, phần cuối tuỳ ý ([trailing]);
 * Pressed đổi nền sang Fill. [highlighted] (Figma "Highlighted"): nền primaryContainer, viền primary 2, bo 12, không kẻ chân.
 * [state]: trạng thái TalkBack đọc cùng dòng; đặt ở phần chạm được, không phải khung ngoài.
 * [description]: câu TalkBack đọc thay cho chữ của cả dòng.
 */
@Composable
fun DhListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    highlighted: Boolean = false,
    singleLine: Boolean = false,
    state: String? = null,
    description: String? = null,
    /** Chữ TalkBack đọc cho thao tác chạm ("Nhấn đúp để …"). */
    onClickLabel: String? = null,
    /** Nằm dưới phụ đề, vd. số tiền khi chữ lớn. */
    below: @Composable (() -> Unit)? = null,
    leading: @Composable (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    subtitleMaxLines: Int = Int.MAX_VALUE,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(Dimens.fieldRadius)
    val base = if (highlighted) {
        Modifier.clip(shape).background(if (pressed) colors.surfaceContainerLow else colors.primaryContainer).border(2.dp, colors.primary, shape)
    } else {
        Modifier.background(if (pressed) colors.surfaceContainerLow else colors.surface)
    }
    Column(modifier.fillMaxWidth().then(base)) {
        Row(
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .then(if (onClick != null) Modifier.clickable(source, null, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick) else Modifier)
                .then(if (state != null) Modifier.semantics { stateDescription = state } else Modifier)
                .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
                .padding(Dimens.spacingControl),
            verticalAlignment = verticalAlignment,
            horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            leading?.invoke()
            Column(Modifier.weight(1f)) {
                Text(
                    title, style = TeachHubText.body, color = colors.onSurface,
                    maxLines = if (singleLine) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) Text(subtitle, style = TeachHubText.caption, color = colors.onSurfaceVariant, maxLines = subtitleMaxLines, overflow = TextOverflow.Ellipsis)
                below?.invoke()
            }
            trailing?.invoke()
        }
        if (!highlighted) HorizontalDivider(color = colors.surfaceContainerLow)
    }
}
