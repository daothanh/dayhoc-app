package vn.dayhoc.app.parent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhCardStyle
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.files.PickedFile
import vn.dayhoc.app.core.format.ThousandsTransformation

/** "1,2 MB" (MB thập phân như trần 10 MB của backend). */
fun formatMegabytes(bytes: Long): String = String.format(Locale.forLanguageTag("vi"), "%.1f MB", bytes / 1_000_000.0)

/**
 * Bộ chọn ảnh hệ thống (Photo Picker, không cần quyền bộ nhớ). Trả hàm mở bộ chọn; ảnh đọc xong gọi [onPicked]
 * (`null` khi hủy hoặc không đọc được). E2E thay bằng nguồn ảnh giả vì không điều khiển được Photo Picker.
 */
@Composable
fun rememberPhotoPicker(onPicked: (PickedFile?) -> Unit): () -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri == null) onPicked(null) else scope.launch { onPicked(withContext(Dispatchers.IO) { readReceipt(context, uri) }) }
    }
    return { launcher.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
}

/** Cạnh dài tối đa khi phải nén lại: đủ đọc chữ trên biên lai. */
private const val MAX_EDGE = 2560

/**
 * Đọc ảnh đã chọn. JPEG/PNG/HEIC ≤ 10 MB gửi nguyên; còn lại (WebP, GIF, ảnh quá lớn) giải mã, thu nhỏ và nén JPEG.
 * Không giải mã được: trả tệp rỗng với MIME gốc để màn báo "Ảnh không hỗ trợ" (H02).
 */
private fun readReceipt(context: Context, uri: Uri): PickedFile? = try {
    val resolver = context.contentResolver
    val mime = resolver.getType(uri)?.lowercase() ?: "application/octet-stream"
    var name = "bien-lai"
    var size = -1L
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            c.getString(0)?.let { name = it }
            if (!c.isNull(1)) size = c.getLong(1)
        }
    }
    if (mime in RECEIPT_MIME_TYPES && size in 1..RECEIPT_MAX_BYTES) {
        resolver.openInputStream(uri)?.use { PickedFile(it.readBytes(), mime, name) }
    } else {
        // ImageDecoder xoay theo EXIF, đọc được HEIF/WebP.
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val scale = MAX_EDGE.toFloat() / max(info.size.width, info.size.height)
            if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        PickedFile(out.toByteArray(), "image/jpeg", name.substringBeforeLast('.') + ".jpg")
    }
} catch (e: Exception) {
    // shortcut: mọi lỗi đọc/giải mã coi như ảnh không hỗ trợ; tách "không đọc được tệp" khi có báo lỗi thực tế.
    PickedFile(ByteArray(0), "application/octet-stream", "bien-lai")
}

/**
 * [P03] Sheet "Báo đã chuyển khoản" (Figma C08 chưa chọn ảnh, H01 đã chọn, H02 ảnh không hợp lệ).
 * [pickPhoto] mở bộ chọn ảnh ([rememberPhotoPicker]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaymentClaimSheet(vm: PaymentClaimViewModel, pickPhoto: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val error = s.error?.let {
        stringResource(
            when (it) {
                ClaimError.Network -> R.string.claim_error_network
                ClaimError.RateLimited -> R.string.claim_error_rate_limited
                ClaimError.InvalidPhoto -> R.string.claim_error_invalid_photo
                ClaimError.Upload -> R.string.claim_error_upload
                ClaimError.Generic -> R.string.claim_error_generic
            },
        )
    }
    ModalBottomSheet(onDismissRequest = vm::dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.claim_title), Modifier.weight(1f), style = TeachHubText.h3, color = colors.onSurface)
                DhIconButton(R.drawable.ic_close, stringResource(R.string.claim_close), vm::dismiss)
            }
            if (s.offline) DhOfflineBanner(stringResource(R.string.parent_offline_title), stringResource(R.string.claim_offline_body))
            Text(stringResource(R.string.claim_body), style = TeachHubText.body, color = colors.onSurfaceVariant)
            Text(stringResource(R.string.claim_amount), style = TeachHubText.bodyBold, color = colors.onSurface)
            DhTextField(
                value = s.amount,
                onValueChange = vm::setAmount,
                label = null,
                placeholder = "0",
                suffix = "đ",
                enabled = !s.sending,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                visualTransformation = ThousandsTransformation,
                modifier = Modifier.fillMaxWidth(),
            )
            val photo = s.photo
            val problem = s.problem
            when {
                photo == null -> DhCard(style = DhCardStyle.Muted, onClick = pickPhoto) {
                    Column(Modifier.fillMaxWidth().padding(vertical = Dimens.spacingContent), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(painterResource(R.drawable.ic_plus), null, Modifier.size(24.dp), tint = colors.onSurface)
                        Text(stringResource(R.string.claim_pick), style = TeachHubText.bodyBold, color = colors.secondary)
                        Text(stringResource(R.string.claim_pick_hint), style = TeachHubText.caption, color = colors.onSurfaceVariant)
                    }
                }
                problem != null -> DhInfoBanner(
                    title = when (problem) {
                        is ReceiptProblem.TooLarge -> stringResource(R.string.claim_photo_too_large, formatMegabytes(problem.sizeBytes))
                        ReceiptProblem.Type -> stringResource(R.string.claim_photo_type)
                    },
                    description = stringResource(R.string.claim_photo_rule),
                    actionText = stringResource(R.string.claim_pick_other),
                    onAction = pickPhoto,
                    warning = true,
                )
                else -> DhCard(style = DhCardStyle.Muted) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                        Thumbnail(photo)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.claim_picked), style = TeachHubText.bodyBold, color = colors.onSurface)
                            Text("${photo.fileName} · ${formatMegabytes(photo.size)}", style = TeachHubText.caption, color = colors.onSurfaceVariant, maxLines = 1)
                        }
                        DhTextButton(stringResource(R.string.claim_change), pickPhoto, enabled = !s.sending)
                    }
                }
            }
            DhTextField(
                value = s.note,
                onValueChange = vm::setNote,
                label = stringResource(R.string.claim_note),
                placeholder = stringResource(R.string.claim_note_hint),
                enabled = !s.sending,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            if (error != null) Text(error, style = TeachHubText.caption, color = colors.error)
            DhPrimaryButton(
                stringResource(R.string.claim_send),
                vm::send,
                enabled = s.canSend,
                loading = s.sending,
                loadingText = stringResource(R.string.claim_sending),
            )
        }
    }
}

/** Ảnh thu nhỏ 56 dp; không giải mã được thì ô trống. */
@Composable
private fun Thumbnail(photo: PickedFile) {
    val bitmap by produceState<Bitmap?>(null, photo) {
        value = withContext(Dispatchers.Default) {
            try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(photo.bytes))) { decoder, info, _ ->
                    val scale = 168f / max(info.size.width, info.size.height)
                    if (scale < 1f) decoder.setTargetSize(max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()))
                }
            } catch (e: Exception) {
                null
            }
        }
    }
    val shape = RoundedCornerShape(Dimens.fieldRadius)
    Box(Modifier.size(56.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.size(56.dp), contentScale = ContentScale.Crop) }
    }
}
