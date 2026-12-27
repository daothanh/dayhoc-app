package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/** Một cột: [fraction] 0 tới 1 so với cột cao nhất (0 = không vẽ cột), [description] là câu TalkBack đọc. */
data class DhBar(val label: String, val fraction: Float, val description: String)

// Kích thước riêng của biểu đồ, không có token (overview-ui.md mục 6).
private val ChartHeight = 120.dp
private val MinBar = 2.dp
private val BarRadius = 4.dp

/**
 * Biểu đồ cột: cột [highlighted] tô đậm, cột [picked] có viền và nhãn đậm. Cả vùng là một vùng chạm, chạm hoặc rê ngang chọn cột
 * gần nhất; TalkBack đọc từng cột, chạm đúp để chọn. Chữ lớn thì bỏ nhãn dưới cột vì không đủ chỗ.
 */
@Composable
fun DhBarChart(bars: List<DhBar>, highlighted: Int?, picked: Int?, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val strong = if (isSystemInDarkTheme()) colors.primary else colors.onSurface
    val pick by rememberUpdatedState(onPick)
    val gap = Arrangement.spacedBy(Dimens.spacingInline)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(ChartHeight)
                .pointerInput(bars.size) { detectTapGestures { pick(nearest(it.x, size.width, bars.size)) } }
                .pointerInput(bars.size) {
                    detectHorizontalDragGestures(onDragStart = { pick(nearest(it.x, size.width, bars.size)) }) { change, _ ->
                        pick(nearest(change.position.x, size.width, bars.size))
                    }
                },
            horizontalArrangement = gap,
        ) {
            bars.forEachIndexed { i, bar ->
                Box(
                    Modifier.weight(1f).fillMaxHeight().semantics {
                        contentDescription = bar.description
                        selected = i == picked
                        onClick {
                            pick(i)
                            true
                        }
                    },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    if (bar.fraction > 0f) {
                        val shape = RoundedCornerShape(topStart = BarRadius, topEnd = BarRadius)
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(maxOf(ChartHeight * bar.fraction, MinBar))
                                .clip(shape)
                                .background(if (i == highlighted) strong else colors.outline)
                                .then(if (i == picked) Modifier.border(2.dp, colors.onSurface, shape) else Modifier),
                        )
                    }
                }
            }
        }
        if (LocalDensity.current.fontScale < STACKED_BUTTONS_FONT_SCALE) {
            Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = gap) {
                bars.forEachIndexed { i, bar ->
                    val on = i == highlighted || i == picked
                    Text(
                        bar.label,
                        Modifier.weight(1f),
                        style = if (on) TeachHubText.label.copy(fontWeight = FontWeight.SemiBold) else TeachHubText.caption,
                        color = if (on) colors.onSurface else colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Visible,
                    )
                }
            }
        }
    }
}

/** Cột gần chỗ chạm nhất; rê ra ngoài thì giữ cột ngoài cùng. */
internal fun nearest(x: Float, width: Int, count: Int): Int = if (width <= 0) 0 else (x / width * count).toInt().coerceIn(0, count - 1)
