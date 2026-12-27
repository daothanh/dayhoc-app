package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp

/**
 * Thanh tiến độ tới một ngưỡng, có vạch mốc: rãnh cao 12, vạch cao 20 nhô khỏi rãnh. [progress] quá 1 thì thanh đầy; [warning] do nơi gọi
 * quyết định, không suy từ [progress]. Hình không có chữ cho TalkBack: nơi gọi đặt câu đọc.
 */
@Composable
fun DhThresholdBar(progress: Float, mark: Float, warning: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val fill = if (warning) LocalWarningColor.current else colors.onSurface
    Canvas(modifier.fillMaxWidth().height(20.dp)) {
        val stroke = 1.5.dp.toPx()
        val track = 12.dp.toPx()
        val top = (size.height - track) / 2
        val corner = CornerRadius(track / 2)
        val shape = Path().apply { addRoundRect(RoundRect(0f, top, size.width, top + track, corner)) }
        clipPath(shape) {
            drawRect(colors.surfaceContainerLow)
            drawRect(fill, size = Size(size.width * progress.coerceIn(0f, 1f), size.height))
        }
        drawRoundRect(
            if (progress >= 1f) fill else colors.outline,
            Offset(stroke / 2, top + stroke / 2),
            Size(size.width - stroke, track - stroke),
            CornerRadius((track - stroke) / 2),
            Stroke(stroke),
        )
        val width = 2.dp.toPx()
        val gap = 1.dp.toPx()
        val x = (size.width * mark.coerceIn(0f, 1f)).coerceIn(width / 2, size.width - width / 2) - width / 2
        // Chừa hai bên để vạch vẫn rõ trên phần đã tô ở Dark.
        drawRect(colors.surface, Offset(x - gap, 0f), Size(width + gap * 2, size.height))
        drawRect(colors.onSurface, Offset(x, 0f), Size(width, size.height))
    }
}
