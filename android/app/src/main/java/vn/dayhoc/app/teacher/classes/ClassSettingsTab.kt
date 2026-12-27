package vn.dayhoc.app.teacher.classes

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import java.util.Locale
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhRadio
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhSwitch
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.settings.QuietHoursDto

/** Chữ của từng loại thông báo ngoài tên ([ParentNotice.title]); nội dung xem trước chép từ push-copy của backend. */
private data class NoticeText(@param:StringRes val subtitle: Int, @param:StringRes val pushTitle: Int, @param:StringRes val pushBody: Int)

private fun ParentNotice.text() = when (this) {
    ParentNotice.Absence -> NoticeText(R.string.notice_absence_sub, R.string.notice_absence_push_title, R.string.notice_absence_push_body)
    ParentNotice.Grade -> NoticeText(R.string.notice_grade_sub, R.string.notice_grade_push_title, R.string.notice_grade_push_body)
    ParentNotice.Homework -> NoticeText(R.string.notice_homework_sub, R.string.notice_homework_push_title, R.string.notice_homework_push_body)
    ParentNotice.Invoice -> NoticeText(R.string.notice_invoice_sub, R.string.notice_invoice_push_title, R.string.notice_invoice_push_body)
    ParentNotice.Dunning -> NoticeText(R.string.notice_dunning_sub, R.string.notice_dunning_push_title, R.string.notice_dunning_push_body)
    ParentNotice.Schedule -> NoticeText(R.string.notice_schedule_sub, R.string.notice_schedule_push_title, R.string.notice_schedule_push_body)
}

/**
 * [T06f] Tab Cài đặt của lớp (Figma I17): Thông tin lớp · Nhắc lịch & bản tin · Thông báo cho phụ huynh (một dòng tóm tắt, mở
 * [ParentNoticesScreen]) · Vùng cẩn thận. Ba dòng Thông tin lớp / Lịch học / Học phí mở màn sửa riêng (J02, J03, J05).
 * Lớp chỉ đọc ([editable] `false`, Figma I22): banner nằm ở [ClassDetailScreen]; khóa các dòng sửa, nhắc lịch, thông báo và công tắc,
 * lưu trữ vẫn được. Server từ chối (READONLY_PLAN_LIMIT) vẫn báo snackbar.
 */
@Composable
internal fun ClassSettingsTab(
    d: ClassDetailDto,
    archiving: Boolean,
    editable: Boolean,
    onEdit: (ClassSection) -> Unit,
    onNotices: () -> Unit,
    onReminder: () -> Unit,
    onWeeklyDigest: (Boolean) -> Unit,
    onArchive: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val res = LocalResources.current
    val str: Str = { id, args -> res.getString(id, *args.toTypedArray()) }
    Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
        Section(stringResource(R.string.class_form_section_info))
        DhListGroup {
            DhListRow(
                stringResource(R.string.class_form_section_info),
                subtitle = infoLine(d, withCapacity = true, str),
                onClick = if (editable) ({ onEdit(ClassSection.Info) }) else null,
                trailing = { DhChevron() },
            )
            DhListRow(
                stringResource(R.string.class_settings_schedule),
                subtitle = scheduleLine(d.scheduleRules) ?: stringResource(R.string.class_detail_no_schedule),
                onClick = if (editable) ({ onEdit(ClassSection.Schedule) }) else null,
                trailing = { DhChevron() },
            )
            DhListRow(
                stringResource(R.string.class_form_section_fee),
                subtitle = feeLine(d, withType = true, str),
                onClick = if (editable) ({ onEdit(ClassSection.Fee) }) else null,
                trailing = { DhChevron() },
            )
        }

        Section(stringResource(R.string.class_settings_reminder_section))
        DhListGroup {
            DhListRow(
                stringResource(R.string.class_settings_reminder),
                onClick = onReminder.takeIf { editable },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                        Text(reminderLabel(d.reminderMinutes, inSheet = false), style = TeachHubText.bodyBold)
                        DhChevron()
                    }
                },
            )
            SwitchListRow(
                stringResource(R.string.class_settings_digest),
                stringResource(R.string.class_settings_digest_sub),
                d.weeklyDigest,
                onWeeklyDigest,
                enabled = editable,
            )
        }

        Section(stringResource(R.string.class_settings_notify))
        DhListGroup {
            DhListRow(
                stringResource(R.string.class_settings_notify),
                subtitle = noticeSummary(d.notificationSettings, str),
                onClick = onNotices.takeIf { editable },
                trailing = { DhChevron() },
            )
        }

        Section(stringResource(R.string.class_form_section_danger))
        DhCard(onClick = if (archiving) null else onArchive) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.class_form_archive), style = TeachHubText.body)
                    Text(stringResource(R.string.class_form_archive_sub), style = TeachHubText.caption, color = colors.onSurfaceVariant)
                }
                if (archiving) DhSpinner(small = true) else DhChevron()
            }
        }
    }
}

/** Cả hàng là một công tắc (TalkBack đọc tên, phụ đề và trạng thái một lần). */
@Composable
internal fun SwitchListRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    DhListRow(
        title,
        subtitle = subtitle,
        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        trailing = { DhSwitch(checked, null, enabled = enabled) },
    )
}

/** "60 phút"; trong sheet mốc mặc định thêm "(mặc định)" (Figma I21). */
@Composable
private fun reminderLabel(minutes: Int?, inSheet: Boolean): String = when {
    minutes == null -> stringResource(R.string.class_settings_reminder_off)
    inSheet && minutes == DEFAULT_REMINDER_MINUTES -> stringResource(R.string.class_settings_reminder_default, minutes)
    else -> stringResource(R.string.class_settings_reminder_value, minutes)
}

/**
 * [T06i] Màn "Thông báo cho phụ huynh" (Figma I18): 6 loại theo thứ tự Figma, mỗi hàng là công tắc; chạm tên loại (gạch chân)
 * mở sheet xem trước (I20). Tắt Hóa đơn mới phải xác nhận (I19). Dùng chung [ClassDetailViewModel] với màn chi tiết lớp.
 */
@Composable
internal fun ParentNoticesContent(d: ClassDetailDto, quiet: QuietHoursDto?, onNotice: (ParentNotice, Boolean) -> Unit) {
    var preview by rememberSaveable { mutableStateOf<ParentNotice?>(null) }
    var confirmInvoiceOff by rememberSaveable { mutableStateOf(false) }
    val set: (ParentNotice, Boolean) -> Unit = { n, on -> if (confirmsNotice(n, on)) confirmInvoiceOff = true else onNotice(n, on) }
    Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
        Section(stringResource(R.string.class_settings_notify_types))
        DhListGroup {
            ParentNotice.entries.forEach { n -> NoticeRow(n, d.notificationSettings.isOn(n), { set(n, it) }, { preview = n }) }
        }
        val hours = if (quiet == null) stringResource(R.string.quiet_caption_unknown) else stringResource(R.string.quiet_caption, quiet.start, quiet.end)
        Text(stringResource(R.string.class_settings_notify_caption, hours), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    preview?.let { n ->
        NoticePreviewSheet(n, on = d.notificationSettings.isOn(n), onToggle = { set(n, it) }, onDismiss = { preview = null })
    }
    if (confirmInvoiceOff) {
        DhConfirmDialog(
            title = stringResource(R.string.class_settings_invoice_off_title),
            body = stringResource(R.string.class_settings_invoice_off_body, d.name),
            dismissText = stringResource(R.string.class_settings_invoice_off_keep),
            onDismiss = { confirmInvoiceOff = false },
            confirmText = stringResource(R.string.class_settings_invoice_off_confirm),
            onConfirm = {
                confirmInvoiceOff = false
                onNotice(ParentNotice.Invoice, false)
            },
        )
    }
}

/** Hàng công tắc của một loại; tên loại là nút riêng "Xem trước <loại>" (nút con tách khỏi nút công tắc của hàng). */
@Composable
private fun NoticeRow(n: ParentNotice, on: Boolean, onChange: (Boolean) -> Unit, onPreview: () -> Unit) {
    val title = stringResource(n.title)
    val previewLabel = stringResource(R.string.class_settings_preview, title)
    Row(
        Modifier
            .fillMaxWidth()
            .semantics { contentDescription = title }
            .toggleable(on, role = Role.Switch, onValueChange = onChange)
            .padding(Dimens.spacingControl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = TeachHubText.body.copy(textDecoration = TextDecoration.Underline),
                modifier = Modifier
                    .clickable(onClickLabel = previewLabel, role = Role.Button, onClick = onPreview)
                    .semantics { contentDescription = previewLabel }
                    .padding(vertical = Dimens.spacingInline),
            )
            Text(stringResource(n.text().subtitle), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DhSwitch(on, null)
    }
}

/** Đầu sheet: tiêu đề H2 và nút ✕ (Figma I20, I21). */
@Composable
internal fun SheetHeader(title: String, onClose: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = TeachHubText.h2, modifier = Modifier.weight(1f))
        DhIconButton(R.drawable.ic_close, stringResource(R.string.session_sheet_close), onClose)
    }
}

/** [T06h] Sheet nhắc trước buổi học (Figma I21): Tắt, 15, 30, 60 (mặc định), 120 phút; "Lưu" mới gửi. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReminderSheet(current: Int?, onSave: (Int?) -> Unit, onDismiss: () -> Unit) {
    var picked by rememberSaveable { mutableStateOf(current) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            SheetHeader(stringResource(R.string.class_settings_reminder), onDismiss)
            Column {
                REMINDER_OPTIONS.forEach { m ->
                    DhListRow(
                        reminderLabel(m, inSheet = true),
                        modifier = Modifier.selectable(picked == m, role = Role.RadioButton) { picked = m },
                        leading = { DhRadio(selected = picked == m) },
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
    val title = stringResource(n.title)
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            SheetHeader(stringResource(R.string.class_settings_preview_title, title), onDismiss)
            DhCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                    Icon(painterResource(R.drawable.ic_bell), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                    Text(
                        stringResource(R.string.class_settings_preview_now, stringResource(R.string.app_name)),
                        style = TeachHubText.caption,
                        color = colors.onSurfaceVariant,
                    )
                }
                Text(stringResource(t.pushTitle), style = TeachHubText.bodyBold)
                Text(stringResource(t.pushBody), style = TeachHubText.body)
            }
            Text(stringResource(R.string.class_settings_preview_channel), style = TeachHubText.caption, color = colors.onSurfaceVariant)
            DhListGroup {
                SwitchListRow(
                    stringResource(R.string.class_settings_preview_switch, title.lowercase(Locale.forLanguageTag("vi"))),
                    stringResource(R.string.class_settings_preview_switch_sub),
                    on,
                    onToggle,
                )
            }
            DhSecondaryButton(stringResource(R.string.session_sheet_close), onDismiss, Modifier.fillMaxWidth())
        }
    }
}
