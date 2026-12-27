package vn.dayhoc.app.teacher

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBarChip
import vn.dayhoc.app.core.designsystem.DhBellButton
import vn.dayhoc.app.teacher.today.TodayUiState

/**
 * Phần phải của App Bar `Root` ở mọi tab giáo viên (Figma A01, A10, A18…): chip đồng bộ nét đứt + chuông
 * có chấm khi còn thông báo chưa đọc. Phản ánh lần tải gần nhất của Hôm nay; đổi tab không gọi thêm API.
 */
@Composable
fun RowScope.TeacherAppBarActions(state: TodayUiState, onBell: () -> Unit) {
    // Số buổi còn chờ đồng bộ đọc từ outbox (Figma A25): hiện cả khi mất mạng.
    val pendingCount = state.pending.size
    when {
        pendingCount > 0 -> DhAppBarChip(
            stringResource(R.string.today_sync_pending, pendingCount),
            R.drawable.ic_clock,
            compactLabel = pendingCount.toString(),
        )
        state.offline || state.nothingSaved -> DhAppBarChip(stringResource(R.string.today_sync_offline), R.drawable.ic_wifi_off)
        state.syncing -> DhAppBarChip(stringResource(R.string.today_sync_busy), R.drawable.ic_clock)
        state.stale -> DhAppBarChip(stringResource(R.string.saved_stale_title), R.drawable.ic_warning)
        else -> DhAppBarChip(stringResource(R.string.today_sync_done), R.drawable.ic_check)
    }
    DhBellButton(state.data?.unread ?: 0, stringResource(R.string.today_notifications), onBell)
}
