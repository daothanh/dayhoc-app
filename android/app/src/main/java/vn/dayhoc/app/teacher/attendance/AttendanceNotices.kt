package vn.dayhoc.app.teacher.attendance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhCardStyle
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.showWithAction

@Composable
internal fun rememberResStr(): (Int, List<Any>) -> String {
    val res = LocalResources.current
    return { id, args -> if (args.isEmpty()) res.getString(id) else res.getString(id, *args.toTypedArray()) }
}

/** Hộp sau khi lưu (W17): "Mở Công nợ" chỉ có khi giáo viên phải tự xử lý tiền. */
@Composable
internal fun FollowUpDialog(f: AttendanceFollowUp, onClose: () -> Unit, onOpenDebts: () -> Unit) {
    val close = stringResource(R.string.followup_close)
    DhDialog(onClose, buttons = {
        if (f.byHand.isEmpty()) DhPrimaryButton(close, onClose) else DhDialogButtons(close, onClose, stringResource(R.string.followup_open_debts), onOpenDebts)
    }) {
        followUpTexts(f, rememberResStr()).forEach {
            Text(it.title, style = TeachHubText.h3)
            if (it.body.isNotEmpty()) Text(it.body, style = TeachHubText.body)
        }
    }
}

/** Thẻ cùng nội dung ở Hôm nay khi lô gửi nền xong, còn tới khi bấm "Đã hiểu". */
@Composable
internal fun FollowUpCard(f: AttendanceFollowUp, onRead: () -> Unit, onOpenDebts: () -> Unit) {
    DhCard(style = DhCardStyle.Emphasis) {
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
            followUpTexts(f, rememberResStr()).forEach {
                Text(it.title, style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
                if (it.body.isNotEmpty()) Text(it.body, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            DhSecondaryButton(stringResource(R.string.followup_read), onRead, small = true)
            if (f.byHand.isNotEmpty()) DhTextButton(stringResource(R.string.followup_open_debts), onOpenDebts)
        }
    }
}

/**
 * Toast T03 khi T04 đóng hoặc đồng bộ nền bỏ lô: báo một lần rồi xóa (như mã Apple ở màn đăng nhập).
 * Lô vừa lưu trên máy mà chưa từng gửi ([AttendanceNotice.SavedLocal.undoKey]) có "Hoàn tác" 5 giây (Figma A08):
 * [onUndo] mở lại T04 với khóa lô; T04 tự bỏ lô (nếu vẫn chưa gửi) sau khi tải xong.
 */
@Composable
fun AttendanceNoticeEffect(
    attendanceNotice: MutableStateFlow<AttendanceNotice?>,
    snackbar: SnackbarHostState,
    onUndo: (sessionId: String, endsAt: String, undoKey: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val notice by attendanceNotice.collectAsStateWithLifecycle()
    val saved = stringResource(R.string.attendance_saved)
    val savedLocal = stringResource(R.string.attendance_saved_local)
    val undoLabel = stringResource(R.string.attendance_undo)
    val dropped = stringResource(R.string.attendance_dropped)
    val windowClosed = stringResource(R.string.attendance_error_window_closed)
    val cancelled = stringResource(R.string.attendance_error_cancelled)
    val savedNotified = notice.let { n ->
        when {
            n is AttendanceNotice.Saved && n.followUp != null -> followUpTexts(n.followUp, rememberResStr()).first().title
            n is AttendanceNotice.Saved && n.parentsToNotify > 0 -> stringResource(R.string.attendance_saved_notified, n.parentsToNotify)
            else -> saved
        }
    }
    val partlyRejected = (notice as? AttendanceNotice.PartlyRejected)?.let { stringResource(R.string.attendance_partly_rejected, it.count) }
    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        val text = when (n) {
            is AttendanceNotice.Saved -> savedNotified
            is AttendanceNotice.SavedLocal -> savedLocal
            is AttendanceNotice.PartlyRejected -> partlyRejected.orEmpty()
            is AttendanceNotice.Dropped -> when (n.code) {
                "ATTENDANCE_EDIT_WINDOW_CLOSED" -> windowClosed
                "SESSION_CANCELLED" -> cancelled
                else -> dropped
            }
        }
        // Xóa thông báo đổi khóa và hủy effect này: hiện toast (và chờ "Hoàn tác") ở scope của màn để không bị hủy theo.
        attendanceNotice.value = null
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val undoKey = (n as? AttendanceNotice.SavedLocal)?.undoKey
            if (n !is AttendanceNotice.SavedLocal || undoKey == null) {
                snackbar.showSnackbar(text)
            } else if (snackbar.showWithAction(text, undoLabel) == SnackbarResult.ActionPerformed) {
                // T04 mở lại tự bỏ lô (chỉ khi chưa gửi) sau khi tải xong, rồi hiện lại giá trị đã nhập.
                onUndo(n.sessionId, n.endsAt, undoKey)
            }
        }
    }
}
