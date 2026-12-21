package vn.dayhoc.app.teacher.attendance

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.showWithAction

/**
 * Toast T03 khi T04 đóng hoặc đồng bộ nền bỏ lô: báo một lần rồi xóa (như mã Apple ở màn đăng nhập).
 * Lô vừa lưu trên máy ([AttendanceNotice.SavedLocal]) có "Hoàn tác" 5 giây (Figma A08): [undo] bỏ lô nếu còn chờ gửi
 * (`false` = đã gửi), xong thì [onReopen] mở lại T04 của buổi.
 */
@Composable
fun AttendanceNoticeEffect(
    attendanceNotice: MutableStateFlow<AttendanceNotice?>,
    snackbar: SnackbarHostState,
    undo: suspend (idempotencyKey: String) -> Boolean,
    onReopen: (sessionId: String, endsAt: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val notice by attendanceNotice.collectAsStateWithLifecycle()
    val saved = stringResource(R.string.attendance_saved)
    val savedLocal = stringResource(R.string.attendance_saved_local)
    val undoLabel = stringResource(R.string.attendance_undo)
    val undoTooLate = stringResource(R.string.attendance_undo_too_late)
    val undoFailed = stringResource(R.string.attendance_error_discard)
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
            if (n !is AttendanceNotice.SavedLocal) {
                snackbar.showSnackbar(text)
            } else if (snackbar.showWithAction(text, undoLabel) == SnackbarResult.ActionPerformed) {
                // Chỉ lô còn chờ gửi mới hoàn tác được (quyết định của Owner); lô đã lên server thì báo và thôi.
                val undone = try {
                    undo(n.idempotencyKey)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                when (undone) {
                    true -> onReopen(n.sessionId, n.endsAt)
                    false -> snackbar.showSnackbar(undoTooLate)
                    // Xóa outbox lỗi: lô vẫn còn, sẽ được gửi; báo chứ không nuốt.
                    null -> snackbar.showSnackbar(undoFailed)
                }
            }
        }
    }
}
