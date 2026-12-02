package vn.dayhoc.app.teacher.classes

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhRadio
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.onboarding.FeeTypes

/** Chữ hiển thị của từng loại thông báo; nội dung xem trước chép từ push-copy của backend. */
private data class NoticeText(
    @param:StringRes val title: Int,
    @param:StringRes val subtitle: Int,
    @param:StringRes val pushTitle: Int,
    @param:StringRes val pushBody: Int,
)

private fun ParentNotice.text() = when (this) {
    ParentNotice.Absence -> NoticeText(R.string.notice_absence, R.string.notice_absence_sub, R.string.notice_absence_push_title, R.string.notice_absence_push_body)
    ParentNotice.Schedule -> NoticeText(R.string.notice_schedule, R.string.notice_schedule_sub, R.string.notice_schedule_push_title, R.string.notice_schedule_push_body)
    ParentNotice.Homework -> NoticeText(R.string.notice_homework, R.string.notice_homework_sub, R.string.notice_homework_push_title, R.string.notice_homework_push_body)
    ParentNotice.Grade -> NoticeText(R.string.notice_grade, R.string.notice_grade_sub, R.string.notice_grade_push_title, R.string.notice_grade_push_body)
    ParentNotice.Invoice -> NoticeText(R.string.notice_invoice, R.string.notice_invoice_sub, R.string.notice_invoice_push_title, R.string.notice_invoice_push_body)
    ParentNotice.Dunning -> NoticeText(R.string.notice_dunning, R.string.notice_dunning_sub, R.string.notice_dunning_push_title, R.string.notice_dunning_push_body)
}

/**
 * [T06f] Tab Cài đặt của lớp (Figma I17–I19): Thông tin lớp, Quy tắc buổi vắng (chỉ lớp thu theo buổi), Nhắc lịch, Thông báo
 * cho phụ huynh, Bản tin tuần, Vùng cẩn thận. Ba dòng thông tin mở form sửa lớp (đã có đủ thông tin, lịch, học phí).
 * shortcut: bản chỉ đọc khi hết Pro (I22) chưa có banner vì API lớp chưa trả cờ chỉ đọc; server từ chối thì báo snackbar.
 */
@Composable
internal fun ClassSettingsTab(
    d: ClassDetailDto,
    onEdit: () -> Unit,
    onNotice: (ParentNotice, Boolean) -> Unit,
    onPreview: (ParentNotice) -> Unit,
    onAbsenceRule: (excused: Boolean, on: Boolean) -> Unit,
    onReminder: () -> Unit,
    onWeeklyDigest: (Boolean) -> Unit,
    onArchive: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
        Section(stringResource(R.string.class_form_section_info))
        Column {
            DhListRow(stringResource(R.string.class_form_section_info), subtitle = d.name, onClick = onEdit, trailing = { DhChevron() })
            DhListRow(stringResource(R.string.class_settings_schedule), subtitle = scheduleLine(d.scheduleRules), onClick = onEdit, trailing = { DhChevron() })
            DhListRow(stringResource(R.string.class_form_section_fee), onClick = onEdit, trailing = { DhChevron() })
        }

        val rules = d.feeRules
        if (d.feeType == FeeTypes.PER_SESSION && rules != null) {
            Section(stringResource(R.string.class_form_absence_rules))
            Column {
                SwitchListRow(R.string.class_form_charge_excused, R.string.class_form_charge_excused_sub, rules.chargeExcused) { onAbsenceRule(true, it) }
                SwitchListRow(R.string.class_form_charge_unexcused, R.string.class_form_charge_unexcused_sub, rules.chargeUnexcused) { onAbsenceRule(false, it) }
            }
        }

        Section(stringResource(R.string.class_settings_reminder_section))
        DhListRow(
            stringResource(R.string.class_settings_reminder),
            subtitle = reminderLabel(d.reminderMinutes),
            onClick = onReminder,
            trailing = { DhChevron() },
        )

        Section(stringResource(R.string.class_settings_notify))
        Column {
            ParentNotice.entries.forEach { n ->
                val t = n.text()
                val on = d.notificationSettings.isOn(n)
                DhListRow(
                    stringResource(t.title),
                    subtitle = stringResource(t.subtitle),
                    onClick = { onNotice(n, !on) },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            DhTextButton(stringResource(R.string.class_settings_preview), { onPreview(n) })
                            Switch(checked = on, onCheckedChange = { onNotice(n, it) })
                        }
                    },
                )
            }
        }
        Text(stringResource(R.string.class_settings_notify_caption), style = TeachHubText.caption, color = colors.onSurfaceVariant)

        Section(stringResource(R.string.class_settings_digest_section))
        SwitchListRow(R.string.class_settings_digest, R.string.class_settings_digest_sub, d.weeklyDigest, onWeeklyDigest)

        Section(stringResource(R.string.class_form_section_danger))
        DhCard(onClick = onArchive) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.class_form_archive), style = TeachHubText.body)
                    Text(stringResource(R.string.class_form_archive_sub), style = TeachHubText.caption, color = colors.onSurfaceVariant)
                }
                DhChevron()
            }
        }
    }
}

@Composable
private fun SwitchListRow(@StringRes title: Int, @StringRes subtitle: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    DhListRow(
        stringResource(title),
        subtitle = stringResource(subtitle),
        onClick = { onChange(!checked) },
        trailing = { Switch(checked = checked, onCheckedChange = onChange) },
    )
}

@Composable
private fun reminderLabel(minutes: Int?): String =
    if (minutes == null) stringResource(R.string.class_settings_reminder_off) else stringResource(R.string.class_settings_reminder_value, minutes)

/** [T06h] Sheet nhắc trước buổi học (Figma I21): Tắt, 15, 30, 60, 120 phút; "Lưu" mới gửi. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReminderSheet(current: Int?, onSave: (Int?) -> Unit, onDismiss: () -> Unit) {
    var picked by rememberSaveable { mutableStateOf(current) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Text(stringResource(R.string.class_settings_reminder), style = TeachHubText.h2)
            Column {
                REMINDER_OPTIONS.forEach { m ->
                    DhListRow(
                        reminderLabel(m),
                        modifier = Modifier.selectable(picked == m, role = Role.RadioButton) { picked = m },
                        trailing = { DhRadio(selected = picked == m) },
                    )
                }
            }
            Text(stringResource(R.string.class_settings_reminder_caption), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DhPrimaryButton(stringResource(R.string.class_settings_save), { onSave(picked) }, Modifier.fillMaxWidth())
        }
    }
}

/** [T06g] Sheet xem trước thông báo (Figma I20): khung thông báo như phụ huynh nhận, công tắc của loại này, "Đóng". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoticePreviewSheet(n: ParentNotice, on: Boolean, onToggle: (Boolean) -> Unit, onDismiss: () -> Unit) {
    val t = n.text()
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Text(stringResource(R.string.class_settings_preview_title, stringResource(t.title)), style = TeachHubText.h2)
            DhCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                    Icon(painterResource(R.drawable.ic_bell), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                    Text(stringResource(R.string.app_name), style = TeachHubText.caption, color = colors.onSurfaceVariant)
                }
                Text(stringResource(t.pushTitle), style = TeachHubText.bodyBold)
                Text(stringResource(t.pushBody), style = TeachHubText.body)
            }
            Text(stringResource(R.string.class_settings_preview_channel), style = TeachHubText.caption, color = colors.onSurfaceVariant)
            SwitchListRow(R.string.class_settings_preview_switch, t.subtitle, on, onToggle)
            DhSecondaryButton(stringResource(R.string.session_sheet_close), onDismiss, Modifier.fillMaxWidth())
        }
    }
}
