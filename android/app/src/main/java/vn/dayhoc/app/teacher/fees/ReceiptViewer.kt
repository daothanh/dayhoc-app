package vn.dayhoc.app.teacher.fees

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.LocalMediaBackground
import vn.dayhoc.app.core.designsystem.LocalOnMedia
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

private const val ZOOM_MAX = 5f
private const val ZOOM_STEP = 2.5f

/** [T11b] Biên lai toàn màn, chụm hoặc chạm hai lần để phóng to. Đóng bằng nút hoặc Back. [caption] = lúc gửi và số tiền khai. */
@Composable
internal fun ReceiptViewer(photo: ReceiptPhoto, studentName: String, caption: String, onRetry: () -> Unit, onClose: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(LocalMediaBackground.current)) {
            DhAppBar(
                title = stringResource(R.string.transfer_viewer_title, studentName),
                onBack = onClose,
                backDescription = stringResource(R.string.transfer_viewer_close),
                backIcon = R.drawable.ic_close,
            )
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when (photo) {
                    ReceiptPhoto.Loading -> DhSpinner(color = LocalOnMedia.current)
                    ReceiptPhoto.Failed -> Box(Modifier.padding(Dimens.spacingPage)) { PhotoFailedCard(R.string.transfer_viewer_failed, onRetry) }
                    is ReceiptPhoto.Ready -> ZoomableImage(photo, scale) { scale = it }
                }
            }
            if (photo is ReceiptPhoto.Ready && scale == 1f) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(Dimens.spacingPage),
                    verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline),
                ) {
                    listOf(caption, stringResource(R.string.transfer_viewer_hint)).forEach {
                        Text(it, Modifier.fillMaxWidth(), style = TeachHubText.caption, color = LocalOnMedia.current, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomableImage(photo: ReceiptPhoto.Ready, scale: Float, onScale: (Float) -> Unit) {
    var pan by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val zoomTo = { next: Float, moved: Offset ->
        val z = next.coerceIn(1f, ZOOM_MAX)
        // Không kéo ảnh ra khỏi khung.
        val maxX = size.width * (z - 1) / 2
        val maxY = size.height * (z - 1) / 2
        pan = Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY))
        onScale(z)
    }
    // Khối cử chỉ sống qua các lần vẽ lại nên đọc giá trị mới nhất ở đây.
    val current by rememberUpdatedState(scale)
    val zoomIn = stringResource(R.string.transfer_viewer_zoom_in)
    val zoomOut = stringResource(R.string.transfer_viewer_zoom_out)
    Image(
        photo.image,
        stringResource(R.string.transfer_viewer_photo),
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { size = it }
            .pointerInput(Unit) { detectTransformGestures { _, moved, zoom, _ -> zoomTo(current * zoom, pan + moved) } }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoomTo(if (current > 1f) 1f else ZOOM_STEP, Offset.Zero) }) }
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(zoomIn) { zoomTo(current * ZOOM_STEP, pan); true },
                    CustomAccessibilityAction(zoomOut) { zoomTo(1f, Offset.Zero); true },
                )
            }
            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = pan.x, translationY = pan.y),
        contentScale = ContentScale.Fit,
    )
}
