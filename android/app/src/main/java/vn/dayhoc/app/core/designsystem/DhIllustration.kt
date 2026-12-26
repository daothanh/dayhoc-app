package vn.dayhoc.app.core.designsystem

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/** Loại minh hoạ của Figma Display/Illustration; thêm loại mới bằng một glyph vector. */
enum class DhIllustrationType(@DrawableRes val glyph: Int, val glyphShift: Dp = 0.dp, val badge: Boolean = false) {
    Calendar(R.drawable.ic_calendar_blank),

    /** A34 Thông báo trống. */
    Bell(R.drawable.ic_bell),

    /** I02 Lớp trống. */
    Notebook(R.drawable.ic_notebook),

    /** P05 Phụ huynh chưa kết nối lớp. */
    Student(R.drawable.ic_person),

    /** P03 Chưa có hóa đơn. */
    Wallet(R.drawable.ic_nav_wallet),

    /** Lỗi, chưa rõ kết quả (M09): tông lỗi, đĩa trắng viền liền. */
    Error(R.drawable.ic_illustration_error),

    /** Đang chờ (M06): đĩa trắng viền đứt. */
    Pending(R.drawable.ic_illustration_pending),

    /** Glyph lệch 4 lên trái nhường chỗ cho badge dấu cộng ở góc dưới phải. */
    CalendarPlus(R.drawable.ic_calendar_blank, glyphShift = (-4).dp, badge = true),
}

/**
 * Minh hoạ 120×120 (Figma Display/Illustration): nền primaryContainer, đĩa primary 76 ở giữa,
 * glyph 40 màu onPrimary. Error và Pending: đĩa surface có viền, glyph theo tông. [DhIllustrationType.CalendarPlus] thêm badge 30 nền onPrimary chứa dấu cộng 16 màu primary. Toàn bộ màu theo theme nên tự đổi Light/Dark.
 */
@Composable
fun DhIllustration(type: DhIllustrationType, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val disc = Modifier.size(76.dp)
    val (background, discStyle, tint) = when (type) {
        DhIllustrationType.Error -> Triple(
            colors.errorContainer, disc.background(colors.surface, CircleShape).border(2.dp, colors.error, CircleShape), colors.onErrorContainer,
        )
        DhIllustrationType.Pending -> Triple(
            colors.primaryContainer, disc.background(colors.surface, CircleShape).dashedRing(colors.outline), colors.onSurface,
        )
        else -> Triple(colors.primaryContainer, disc.background(colors.primary, CircleShape), colors.onPrimary)
    }
    Box(
        modifier.size(120.dp).clip(RoundedCornerShape(Dimens.sheetRadius)).background(background),
        contentAlignment = Alignment.Center,
    ) {
        Box(discStyle)
        Icon(
            painterResource(type.glyph),
            contentDescription = null,
            Modifier.size(40.dp).offset(type.glyphShift, type.glyphShift),
            tint = tint,
        )
        if (type.badge) {
            Box(
                Modifier.align(Alignment.TopStart).offset(76.dp, 76.dp).size(30.dp).clip(CircleShape).background(colors.onPrimary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_plus), contentDescription = null, Modifier.size(16.dp), tint = colors.primary)
            }
        }
    }
}

/** Viền đứt 6-4 dày 2 nằm trong đĩa, chia đều 24 nét để không lệch chỗ nối. */
private fun Modifier.dashedRing(color: Color): Modifier = drawBehind {
    val width = 2.dp.toPx()
    val radius = (size.minDimension - width) / 2
    val step = (2 * PI * radius / 24).toFloat()
    val dash = step * 0.6f
    drawCircle(color, radius, style = Stroke(width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, step - dash), dash / 2)))
}
