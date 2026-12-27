package vn.dayhoc.app.teacher.classes

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

private const val ZALO = "com.zing.zalo"
private const val MESSENGER = "com.facebook.orca"

/** Cách giáo viên đã chọn để đưa link đi. App không biết tin đã gửi thật hay chưa. */
enum class ShareWay { Sent, Copied }

/**
 * [T06b] Sheet chia sẻ link mời (Figma D15): Zalo · Messenger · Sao chép · Khác. Zalo, Messenger gửi thẳng vào app
 * đó; máy chưa cài thì báo [onMessage] và giữ sheet. Chọn xong (gửi đi, sao chép, mở bảng chia sẻ) thì đóng.
 * [onShared] chỉ gọi khi đã chọn xong một cách: ✕, vuốt đóng, app chưa cài thì không gọi.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InviteShareSheet(
    invite: ShareInvite,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.class_detail_share_title, invite.studentName),
    onShared: (ShareWay) -> Unit = {},
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val text = stringResource(R.string.class_detail_share_text, invite.studentName, invite.url, invite.shortCode)
    val notInstalled = stringResource(R.string.invite_share_not_installed)
    val copied = stringResource(R.string.invite_share_copied)
    // Lỗi hiện ngay trong sheet: snackbar của màn nằm dưới sheet, không thấy được.
    var note by remember { mutableStateOf<String?>(null) }
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

    fun sendTo(pkg: String, app: String) {
        try {
            context.startActivity(Intent(send).setPackage(pkg))
            onShared(ShareWay.Sent)
            onDismiss()
        } catch (e: ActivityNotFoundException) {
            note = notInstalled.format(app)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
    ) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal = Dimens.spacingPage).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingPage),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = TeachHubText.h2, color = colors.onSurface, modifier = Modifier.weight(1f))
                DhIconButton(R.drawable.ic_close, stringResource(R.string.session_sheet_close), onDismiss)
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    ShareTarget(R.drawable.ic_chat_dots, "Zalo") { sendTo(ZALO, "Zalo") }
                    ShareTarget(R.drawable.ic_messenger, "Messenger") { sendTo(MESSENGER, "Messenger") }
                    ShareTarget(R.drawable.ic_copy, stringResource(R.string.invite_share_copy)) {
                        copyText(context, title, text)
                        // Android 13+ tự hiện xác nhận khi chép; máy cũ thì app báo.
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) onMessage(copied)
                        onShared(ShareWay.Copied)
                        onDismiss()
                    }
                    ShareTarget(R.drawable.ic_dots_three, stringResource(R.string.invite_share_more)) {
                        context.startActivity(Intent.createChooser(send, title))
                        onShared(ShareWay.Sent)
                        onDismiss()
                    }
                }
                Text(
                    note ?: stringResource(R.string.invite_share_caption, invite.studentName),
                    style = TeachHubText.caption,
                    color = if (note != null) colors.error else colors.onSurfaceVariant,
                )
            }
        }
    }
}

/** Ô icon 44 nền primary bo 14 + nhãn Caption bên dưới (Figma Actions/Icon Button). */
@Composable
private fun ShareTarget(icon: Int, label: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        // Không bo cả cột: bo góc cắt mất chân chữ của nhãn (g, p).
        Modifier.clickable(role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(colors.primary), Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(24.dp), tint = colors.onPrimary)
        }
        Text(label, style = TeachHubText.caption, color = colors.onSurfaceVariant)
    }
}

private fun copyText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}
