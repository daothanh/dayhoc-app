package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * App Bar `Root` (Figma Navigation/App Bar, A01): [leading] (chip vai trò), [title] H2 tuỳ chọn,
 * [trailing] bên phải. Khoảng cách giữa các phần tử 4 (Figma A02/A25); tiêu đề co trước, chip và nút không co, cắt bằng "…". Biến thể `Detail` (A03): [onBack] thêm nút quay lại 44 ở đầu, [subtitle] là dòng Caption dưới tiêu đề. Cao ít nhất 56 (chữ lớn thì cao theo chữ), nền surface, viền dưới outlineVariant 1.5. Tiêu đề nhường chỗ trước.
 * Chữ lớn: tiêu đề và phụ đề xuống dòng; có [leading] thì tiêu đề xuống hàng riêng dưới chip và nút.
 */
@Composable
fun DhAppBar(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    backDescription: String? = null,
    /** App Bar `Modal` (Figma I05): nút đóng ✕ thay cho mũi tên quay lại. */
    backIcon: Int = R.drawable.ic_arrow_back,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val stacked = stackedText()
    val titleBelow = stacked && leading != null && title != null
    val titleBlock: @Composable (Modifier) -> Unit = { m ->
        Column(m) {
            if (title != null) Text(title, style = TeachHubText.h2, maxLines = if (stacked) 3 else 1, overflow = TextOverflow.Ellipsis)
            if (title != null && subtitle != null) {
                Text(
                    subtitle,
                    style = TeachHubText.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (stacked) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = if (onBack != null) Dimens.spacingInline else Dimens.spacingPage, end = Dimens.spacingInline),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.spacingInline),
            ) {
                if (onBack != null) {
                    DhIconButton(backIcon, backDescription, onBack)
                }
                leading?.invoke()
                if (titleBelow) Spacer(Modifier.weight(1f)) else titleBlock(Modifier.weight(1f))
                trailing()
            }
            if (titleBelow) titleBlock(Modifier.fillMaxWidth().padding(start = Dimens.spacingPage, end = Dimens.spacingPage, bottom = Dimens.spacingControl))
            HorizontalDivider(thickness = 1.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}
