package vn.dayhoc.app.core.designsystem

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * C06 Chip trạng thái (Figma Display/Tag): Outline · Filled · Success · Dashed · Counter.
 * Điểm danh (A03): [Warning] (Muộn) và [Danger] (Vắng) viền theo tông; [WarningFilled] (Vắng CP), [DangerFilled] (Vắng KP) đặc.
 */
enum class DhChipStyle { Outline, Filled, Success, Dashed, Counter, Warning, Danger, WarningFilled, DangerFilled }

@Composable
fun DhChip(text: String, modifier: Modifier = Modifier, style: DhChipStyle = DhChipStyle.Outline) {
    val colors = MaterialTheme.colorScheme
    val success = LocalSuccessColor.current
    val shape = RoundedCornerShape(Dimens.tagRadius)
    val stroke = 1.5.dp
    val warning = LocalWarningColor.current
    val (container, content) = when (style) {
        DhChipStyle.Filled -> colors.inverseSurface to colors.inverseOnSurface
        DhChipStyle.Counter, DhChipStyle.DangerFilled -> colors.onErrorContainer to colors.inverseOnSurface
        DhChipStyle.WarningFilled -> warning to colors.inverseOnSurface
        DhChipStyle.Success -> colors.surface to success
        DhChipStyle.Warning -> colors.surface to warning
        DhChipStyle.Danger -> colors.surface to colors.onErrorContainer
        else -> colors.surface to colors.onSurface
    }
    val borderColor = when (style) {
        DhChipStyle.Success -> success
        DhChipStyle.Warning -> warning
        DhChipStyle.Danger -> colors.error
        else -> colors.outlineVariant
    }
    val bordered = style == DhChipStyle.Outline || style == DhChipStyle.Success ||
        style == DhChipStyle.Warning || style == DhChipStyle.Danger
    Row(
        modifier = modifier
            .heightIn(min = 24.dp)
            .defaultMinSize(minWidth = 24.dp)
            .clip(shape)
            .background(container)
            .then(if (bordered) Modifier.border(BorderStroke(stroke, borderColor), shape) else Modifier)
            .then(if (style == DhChipStyle.Dashed) Modifier.dashedBorder(borderColor, Dimens.tagRadius, stroke) else Modifier)
            .padding(start = if (style == DhChipStyle.Success) Dimens.spacingInline else Dimens.spacingControl, end = Dimens.spacingControl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingInline, Alignment.CenterHorizontally),
    ) {
        if (style == DhChipStyle.Success) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(12.dp), tint = content)
        Text(text, style = TeachHubText.label, color = content, maxLines = if (stackedText()) Int.MAX_VALUE else 1)
    }
}

/** Chip trạng thái ở App Bar. Chữ lớn thì hiện [icon] và [compactLabel] nếu có, TalkBack đọc [text]. */
@Composable
fun DhAppBarChip(text: String, @DrawableRes icon: Int, compactLabel: String? = null) {
    if (stackedText()) {
        val color = MaterialTheme.colorScheme.onSurface
        Row(
            Modifier.padding(horizontal = Dimens.spacingControl).clearAndSetSemantics { contentDescription = text },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.spacingInline),
        ) {
            Icon(painterResource(icon), null, Modifier.size(24.dp), tint = color)
            if (compactLabel != null) Text(compactLabel, style = TeachHubText.label, color = color)
        }
    } else {
        DhChip(text, style = DhChipStyle.Dashed)
    }
}

/** Chữ của một buổi và các chip bên phải. Chữ lớn thì chip xuống dòng dưới chữ. */
@Composable
fun DhTextWithChips(chips: @Composable () -> Unit, text: @Composable ColumnScope.() -> Unit) {
    if (stackedText()) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
            Column(content = text)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl), verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) { chips() }
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            Column(Modifier.weight(1f), content = text)
            chips()
        }
    }
}

/** Viền nét đứt bo góc dùng chung cho chip Dashed và banner. */
fun Modifier.dashedBorder(color: Color, radius: Dp, width: Dp = 1.5.dp): Modifier =
    drawBehind {
        val w = width.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(w / 2f, w / 2f),
            size = Size(size.width - w, size.height - w),
            cornerRadius = CornerRadius(radius.toPx().coerceAtMost((size.height - w) / 2f) - w / 2f),
            style = Stroke(width = w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
        )
    }
