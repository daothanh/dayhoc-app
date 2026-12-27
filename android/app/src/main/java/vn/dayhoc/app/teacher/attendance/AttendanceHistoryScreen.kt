package vn.dayhoc.app.teacher.attendance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.network.ApiError

private val AT = DateTimeFormatter.ofPattern("HH:mm dd/MM")

/** [T05d] Lịch sử sửa điểm danh (V15). [pending]: còn điểm danh của buổi chờ gửi, chưa có trong lịch sử. */
@Composable
fun AttendanceHistoryScreen(vm: AttendanceHistoryViewModel, subtitle: String, pending: Boolean, zone: ZoneId, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            DhAppBar(title = stringResource(R.string.history_title), subtitle = subtitle, onBack = onBack, backDescription = stringResource(R.string.back))
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            if (pending) Text(stringResource(R.string.history_pending), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val edits = s.edits
            when {
                edits == null && s.error != null -> DhEmptyState(
                    title = stringResource(R.string.history_load_failed),
                    description = stringResource(if (s.error == ApiError.Network) R.string.history_offline else R.string.debts_check_network),
                    actionText = stringResource(R.string.retry),
                    onAction = vm::load,
                    illustration = DhIllustrationType.Error,
                )
                edits == null -> repeat(5) { DhSkeletonRow() }
                edits.isEmpty() -> DhEmptyState(stringResource(R.string.history_empty_title), stringResource(R.string.history_empty_body), actionText = null, onAction = {})
                else -> {
                    DhListGroup {
                        edits.forEachIndexed { i, e ->
                            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerLow)
                            EditRow(e, zone)
                        }
                    }
                    More(s, vm::load)
                }
            }
        }
    }
}

@Composable
private fun More(s: AttendanceHistoryUiState, onLoad: () -> Unit) {
    if (s.error != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.history_more_failed),
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                style = TeachHubText.body,
                color = MaterialTheme.colorScheme.onSurface,
            )
            DhTextButton(stringResource(R.string.retry), onLoad)
        }
    } else if (s.nextCursor != null) {
        DhTextButton(stringResource(if (s.loadingMore) R.string.history_loading_more else R.string.history_more), onLoad, enabled = !s.loadingMore)
    }
}

@Composable
private fun EditRow(e: HistoryEdit, zone: ZoneId) {
    val colors = MaterialTheme.colorScheme
    val none = stringResource(R.string.history_note_none)
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(Dimens.spacingContent),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline),
    ) {
        Text(e.studentName, style = TeachHubText.bodyBold, color = colors.onSurface)
        if (e.statusChanged) {
            val spoken = stringResource(R.string.history_change_spoken, statusText(e.from), statusText(e.to))
            Body(stringResource(R.string.history_change, statusText(e.from), statusText(e.to)), Modifier.semantics { contentDescription = spoken })
            if (e.noteChanged) Body(stringResource(R.string.history_note, e.noteAfter ?: none))
        } else {
            Body(stringResource(R.string.history_note_only, statusText(e.to)))
            Body(stringResource(R.string.history_note_before, e.noteBefore ?: none))
            Body(stringResource(R.string.history_note_after, e.noteAfter ?: none))
        }
        val by = e.by ?: stringResource(R.string.history_unknown_editor)
        Text(listOfNotNull(by, e.at?.let { AT.format(it.atZone(zone)) }).joinToString(" · "), style = TeachHubText.caption, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun Body(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface)

@Composable
private fun statusText(wire: String): String = when (AttStatus.fromWire(wire)) {
    AttStatus.Present -> stringResource(R.string.attendance_status_present)
    AttStatus.Late -> stringResource(R.string.attendance_status_late)
    AttStatus.Excused -> stringResource(R.string.attendance_status_excused)
    AttStatus.Unexcused -> stringResource(R.string.attendance_status_unexcused)
    null -> wire
}
