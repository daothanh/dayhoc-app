package vn.dayhoc.app.teacher.attendance

import androidx.compose.material3.SnackbarHostState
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
import vn.dayhoc.app.core.designsystem.showWithAction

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
            n is AttendanceNotice.Saved && n.rejected.isNotEmpty() ->
                stringResource(R.string.attendance_saved_rejected, n.rejected.joinToString(", "))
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
