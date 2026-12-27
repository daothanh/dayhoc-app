package vn.dayhoc.app.teacher.classes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhRadio
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.format.formatVnd

private val DM = DateTimeFormatter.ofPattern("dd/MM")

/**
 * [J04] Xác nhận đổi lịch: số buổi đổi giờ / bỏ / thêm (chỉ dòng khác 0), giữ nguyên, áp dụng từ buổi sớm nhất bị ảnh hưởng;
 * "Báo phụ huynh" chỉ khi server sẽ gửi thông báo Đổi lịch cho ít nhất một phụ huynh.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduleImpactSheet(impact: ScheduleImpactDto, saving: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val days = stringArrayResource(R.array.weekday_short)
    val first = impact.firstAffectedOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    ImpactSheet(stringResource(R.string.class_impact_schedule_title), stringResource(R.string.class_impact_schedule_confirm), saving, onConfirm, onDismiss) {
        if (first != null) {
            Text(
                stringResource(R.string.class_impact_apply_from, "${days[first.dayOfWeek.value - 1]} ${first.format(DM)}"),
                style = TeachHubText.bodyBold,
            )
        }
        Column {
            listOf(
                R.string.class_impact_changed to impact.sessionsChanged,
                R.string.class_impact_removed to impact.sessionsRemoved,
                R.string.class_impact_added to impact.sessionsAdded,
            ).filter { it.second > 0 }.forEach { (label, n) -> CountRow(stringResource(label), null, n) }
            CountRow(stringResource(R.string.class_impact_kept), stringResource(R.string.class_impact_kept_sub), impact.sessionsKept)
            if (impact.parentsToNotify > 0) {
                DhListRow(
                    stringResource(R.string.class_impact_notify),
                    subtitle = stringResource(R.string.class_impact_notify_sub, impact.parentsToNotify),
                    trailing = { Text(stringResource(R.string.class_impact_notify_now), style = TeachHubText.bodyBold) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerLow)
            }
        }
        Text(stringResource(R.string.class_impact_schedule_note), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** [J06] Xác nhận đổi học phí: cũ → mới, kỳ bắt đầu áp dụng; có giá riêng thì chọn bỏ hay giữ (`feeOverrides`). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeeImpactSheet(
    change: FeeChangeDto,
    clearOverrides: Boolean,
    saving: Boolean,
    onClearOverrides: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val res = LocalResources.current
    val str: Str = { id, args -> res.getString(id, *args.toTypedArray()) }
    val (title, detail) = feeChangeLines(change, str)
    ImpactSheet(stringResource(R.string.class_impact_fee_title), stringResource(R.string.class_impact_fee_confirm), saving, onConfirm, onDismiss) {
        Column {
            DhListRow(
                title,
                subtitle = detail,
                trailing = change.after.feeAmount?.let { a -> { Text(formatVnd(a), style = TeachHubText.bodyBold) } },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerLow)
            DhListRow(
                stringResource(R.string.class_impact_fee_apply),
                subtitle = stringResource(R.string.class_impact_fee_apply_sub, periodLabel(change.appliesFromPeriod, monthsBack = 1)),
                trailing = { Text(periodLabel(change.appliesFromPeriod), style = TeachHubText.bodyBold) },
            )
        }
        if (change.overrideCount > 0) {
            Text(
                stringResource(R.string.class_impact_fee_overrides, change.overrideCount),
                style = TeachHubText.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.selectableGroup()) {
                listOf(true to R.string.class_impact_fee_clear, false to R.string.class_impact_fee_keep).forEach { (clear, label) ->
                    DhListRow(
                        stringResource(label),
                        modifier = Modifier.selectable(clearOverrides == clear, role = Role.RadioButton) { onClearOverrides(clear) },
                        leading = { DhRadio(selected = clearOverrides == clear) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImpactSheet(
    title: String,
    confirmText: String,
    saving: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    // Đang gửi thật thì chưa cho đóng (như form J07).
    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            SheetHeader(title) { if (!saving) onDismiss() }
            // Chữ lớn, nhiều dòng: cuộn phần giữa, nút luôn thấy.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) { content() }
            DhPrimaryButton(confirmText, onConfirm, Modifier.fillMaxWidth(), enabled = enabled, loading = saving)
        }
    }
}

@Composable
private fun CountRow(title: String, subtitle: String?, n: Int) {
    DhListRow(title, subtitle = subtitle, trailing = { Text(stringResource(R.string.class_impact_sessions, n), style = TeachHubText.bodyBold) })
    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerLow)
}
