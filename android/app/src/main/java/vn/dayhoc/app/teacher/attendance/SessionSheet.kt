package vn.dayhoc.app.teacher.attendance

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import java.time.ZoneId
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.schedule.changeActions
import vn.dayhoc.app.teacher.today.TodaySession
import vn.dayhoc.app.teacher.today.formatSheetDay
import vn.dayhoc.app.teacher.today.formatTimeRange

/**
 * [T05a] Bottom sheet Chi tiết buổi (Figma A02). [loadRepeat] trả "T2-T4-T6" từ quy tắc lặp của lớp (`GET /classes/{id}`);
 * không có thì dòng ngày bỏ phần "lặp". Dời / Tạo buổi bù / Hủy buổi (T05b, T05c) chỉ hiện khi buổi cho phép ([changeActions]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionSheet(
    session: TodaySession,
    zone: ZoneId,
    loadRepeat: suspend (classId: String) -> String?,
    onAttend: () -> Unit,
    onDismiss: () -> Unit,
    /** Đang hiện dữ liệu cũ: khóa dời, hủy, tạo buổi bù. */
    usingSaved: Boolean,
    onReschedule: () -> Unit,
    onMakeup: () -> Unit,
    onCancel: () -> Unit,
    online: Boolean,
    onHistory: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val repeat by produceState<String?>(null, session.classId) { value = loadRepeat(session.classId) }
    val day = stringResource(
        R.string.attendance_subtitle,
        formatSheetDay(session.start.atZone(zone).toLocalDate()),
        formatTimeRange(session.start, session.end, zone),
    )
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(session.className, style = TeachHubText.h2, color = colors.onSurface, maxLines = 1, modifier = Modifier.weight(1f))
                DhIconButton(R.drawable.ic_close, stringResource(R.string.session_sheet_close), onDismiss)
            }
            Text(
                repeat?.let { stringResource(R.string.session_sheet_repeat, day, it) } ?: day,
                style = TeachHubText.body,
                color = colors.onSurfaceVariant,
            )
            if (session.needsNetwork) Text(stringResource(R.string.session_needs_network), style = TeachHubText.body, color = colors.onSurface)
            else when (sheetAction(session.status, session.pending)) {
                SheetAction.Attend -> DhPrimaryButton(stringResource(R.string.today_attendance), onAttend)
                SheetAction.Edit -> DhPrimaryButton(stringResource(R.string.session_sheet_edit_attendance), onAttend)
                SheetAction.None -> Unit
            }
            if (hasHistory(session.status)) {
                Chevron(
                    stringResource(R.string.history_row),
                    stringResource(if (online) R.string.history_row_hint else R.string.history_offline),
                    onHistory.takeIf { online },
                )
            }
            val can = changeActions(session)
            val lockChange = usingSaved || session.readOnly
            if (can.reschedule) Chevron(stringResource(R.string.session_sheet_reschedule), stringResource(R.string.session_sheet_reschedule_hint), onReschedule.takeUnless { lockChange })
            if (can.makeup) Chevron(stringResource(R.string.session_sheet_makeup), null, onMakeup.takeUnless { lockChange })
            if (can.cancel) Chevron(stringResource(R.string.session_sheet_cancel), stringResource(R.string.session_sheet_cancel_hint), onCancel.takeUnless { lockChange })
            val hasChange = can.reschedule || can.makeup || can.cancel
            Text(stringResource(sessionSheetNote(session.readOnly, usingSaved, hasChange)), style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
    }
}

/** Lý do chân sheet Chi tiết buổi: lớp chỉ xem ưu tiên hơn dữ liệu cũ vì có mạng vẫn không sửa được. */
@StringRes
internal fun sessionSheetNote(readOnly: Boolean, usingSaved: Boolean, hasChange: Boolean): Int = when {
    readOnly && hasChange -> R.string.class_settings_read_only
    usingSaved && hasChange -> R.string.session_sheet_locked
    else -> R.string.session_sheet_note
}

@Composable
private fun Chevron(title: String, subtitle: String?, onClick: (() -> Unit)?) {
    val locked = if (onClick == null) Modifier.alpha(0.38f).semantics(mergeDescendants = true) { disabled() } else Modifier
    DhListRow(title, locked, subtitle = subtitle, onClick = onClick, trailing = { DhChevron() })
}
