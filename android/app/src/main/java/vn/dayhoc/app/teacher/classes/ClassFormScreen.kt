package vn.dayhoc.app.teacher.classes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhRadio
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSegmented
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhSwitch
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.onboarding.DateDialog
import vn.dayhoc.app.teacher.onboarding.FeeTypes
import vn.dayhoc.app.teacher.onboarding.OptionsSheet
import vn.dayhoc.app.teacher.onboarding.ScheduleRowsEditor
import vn.dayhoc.app.teacher.onboarding.firstSession
import vn.dayhoc.app.teacher.onboarding.hhmm
import vn.dayhoc.app.teacher.onboarding.minutesOf
import vn.dayhoc.app.teacher.onboarding.parseVnd
import vn.dayhoc.app.teacher.today.formatVnd

private val DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy")
private const val MAX_INSTALLMENTS = 12

// Cuộn tới lỗi mà vẫn thấy nhãn khối phía trên.
private const val SCROLL_MARGIN_PX = 120

/**
 * [T06c] Tạo lớp, [T06e] học phí (Figma I05–I12): một màn cuộn ba khối, App Bar `Modal` và nút lưu đứng yên.
 * Sửa lớp mở từng khối thành một màn riêng (Figma J02 Thông tin, J03 Lịch học, J05 Học phí; [ClassFormViewModel.section]).
 * Nhãn đặt trên ô, lỗi kèm icon dưới ô (I07). Lưu trữ lớp nằm ở tab Cài đặt.
 * J03/J05: nút lưu là "Xem thay đổi", có tác động thì mở sheet J04 ([ScheduleImpactSheet]) / J06 ([FeeImpactSheet]).
 * shortcut: chưa có dialog TT29 (US-9.3) và màn T14 khi chạm hạn mức gói (chỉ báo snackbar); làm khi có hai màn đó.
 */
@Composable
fun ClassFormScreen(viewModel: ClassFormViewModel, onClose: () -> Unit, onDone: (ClassFormDone) -> Unit) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val f = s.fields
    val editing = viewModel.editing
    val section = viewModel.section
    val snackbar = remember { SnackbarHostState() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    // Vị trí từng trường trong cột cuộn, để nút lưu cuộn tới lỗi đầu tiên.
    val anchors = remember { mutableStateMapOf<FormError, Int>() }
    val anchor: Modifier.(FormError) -> Modifier = { e -> onGloballyPositioned { anchors[e] = it.positionInParent().y.toInt() } }

    LaunchedEffect(s.done) { s.done?.let(onDone) }
    val snackText = s.snack?.let { it.text ?: it.res?.let { r -> stringResource(r) } }
    LaunchedEffect(s.snack) {
        if (snackText != null) {
            // Hiện trước rồi mới xóa: xóa trước đổi khóa của effect và hủy luôn snackbar đang hiện.
            snackbar.showSnackbar(snackText)
            viewModel.snackShown()
        }
    }

    // Figma J07: đang lưu thì chưa cho đóng; form đã đổi thì hỏi trước khi bỏ.
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val dirty = viewModel.hasUnsavedChanges()
    val close: () -> Unit = {
        if (dirty && !s.saving) confirmDiscard = true else if (!s.saving) onClose()
    }
    BackHandler(enabled = s.saving || dirty) { close() }
    if (confirmDiscard) {
        DiscardDialog(onKeep = { confirmDiscard = false }) {
            confirmDiscard = false
            onClose()
        }
    }

    val title = when (section) {
        ClassSection.Info -> stringResource(R.string.class_edit_info_title, f.name)
        ClassSection.Schedule -> stringResource(R.string.class_edit_schedule_title, f.name)
        ClassSection.Fee -> stringResource(R.string.class_edit_fee_title, f.name)
        null -> stringResource(R.string.class_form_create_title)
    }
    Scaffold(
        topBar = {
            DhAppBar(
                title = title,
                onBack = close,
                backDescription = stringResource(R.string.class_form_close),
                backIcon = R.drawable.ic_close,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!s.loading && !s.loadFailed) {
                DhBottomActionBar {
                    DhPrimaryButton(
                        text = stringResource(
                            when {
                                !editing -> R.string.class_form_create
                                section == ClassSection.Schedule || section == ClassSection.Fee -> R.string.class_form_review
                                else -> R.string.class_form_save
                            },
                        ),
                        loading = s.saving,
                        onClick = {
                            if (!viewModel.save()) {
                                // Khối, Ngày kết thúc nằm cùng hàng với Môn, Ngày bắt đầu: cuộn tới hàng đó.
                                val first = when (val e = formErrors(viewModel.state.value.fields, section).firstOrNull()) {
                                    FormError.Grade -> FormError.Subject
                                    FormError.EndDate -> FormError.StartDate
                                    else -> e
                                }
                                anchors[first]?.let { y -> scope.launch { scroll.animateScrollTo((y - SCROLL_MARGIN_PX).coerceAtLeast(0)) } }
                            }
                        },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                s.loading -> DhSpinner(Modifier.align(Alignment.Center))
                s.loadFailed -> DhEmptyState(
                    title = stringResource(R.string.today_load_failed),
                    description = null,
                    actionText = stringResource(R.string.today_retry),
                    onAction = viewModel::load,
                    modifier = Modifier.align(Alignment.Center),
                )
                else -> Column(
                    Modifier.fillMaxSize().verticalScroll(scroll).padding(Dimens.spacingPage),
                    verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
                ) {
                    if (section == null || section == ClassSection.Info) InfoBlock(s, viewModel, anchor)
                    if (section == null || section == ClassSection.Schedule) ScheduleBlock(s, viewModel, anchor)
                    if (section == null || section == ClassSection.Fee) FeeBlock(s, viewModel, anchor)
                }
            }
        }
    }
    s.schedulePreview?.let { ScheduleImpactSheet(it, s.saving, viewModel::confirmSchedule, viewModel::dismissPreview) }
    s.feePreview?.let { FeeImpactSheet(it, s.clearOverrides, s.saving, viewModel::setClearOverrides, viewModel::confirmFee, viewModel::dismissPreview) }
}

// ───────────────────────────── Thành phần form (Figma Inputs/Text Field, nhãn trên ô) ─────────────────────────────

@Composable
internal fun Section(text: String) {
    Text(text.uppercase(), style = TeachHubText.section, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
}

/** Nhãn trên ô; dưới ô là dòng lỗi (icon + chữ đỏ) rồi tới dòng gợi ý (I07 giữ cả hai). */
@Composable
private fun FormField(
    label: String,
    modifier: Modifier = Modifier,
    required: Boolean = false,
    error: String? = null,
    helper: String? = null,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (required) "$label *" else label, style = TeachHubText.label, color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
        content()
        if (error != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(painterResource(R.drawable.ic_alert_circle), null, Modifier.size(14.dp), tint = colors.error)
                Text(error, style = TeachHubText.caption, color = colors.error)
            }
        }
        if (helper != null) Text(helper, style = TeachHubText.caption, color = colors.onSurfaceVariant)
    }
}

/**
 * Ô chọn (Select, Figma I05): chạm mở bộ chọn; icon đầu tùy chọn (lịch cho ô ngày) và mũi tên xuống.
 * Tự vẽ thay cho OutlinedTextField: ô nửa hàng trên máy 360dp chỉ còn ~158dp, icon đầu 48dp của M3 làm cắt "29/11/2026".
 */
@Composable
internal fun SelectInput(
    value: String,
    placeholder: String?,
    isError: Boolean,
    onClick: () -> Unit,
    leadingIcon: Int? = null,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(Dimens.fieldRadius)
    Surface(
        shape = shape,
        color = if (enabled) colors.surface else colors.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (isError) colors.error else if (enabled) colors.outline else colors.outlineVariant),
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(shape).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 8.dp).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (leadingIcon != null) Icon(painterResource(leadingIcon), null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
            val empty = value.isEmpty()
            Text(
                if (empty) placeholder.orEmpty() else value,
                style = TeachHubText.body,
                color = if (empty || !enabled) colors.onSurfaceVariant else colors.onSurface,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.weight(1f),
            )
            Icon(painterResource(R.drawable.ic_caret_down), null, Modifier.size(20.dp), tint = if (enabled) colors.onSurface else colors.onSurfaceVariant)
        }
    }
}

/** Số tiền hiện "200.000" khi gõ; giá trị vẫn là chữ số trơn. */
private object ThousandsTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val out = raw.reversed().chunked(3).joinToString(".").reversed()
        // Số dấu chấm đứng trước vị trí i của chuỗi gốc = số nhóm 3 đã trọn bên trái.
        val dotsBefore = { i: Int -> if (raw.isEmpty()) 0 else (raw.length - 1) / 3 - (raw.length - i) / 3 }
        return TransformedText(
            AnnotatedString(out),
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = offset + dotsBefore(offset).coerceAtLeast(0)
                override fun transformedToOriginal(offset: Int) = out.take(offset).count { it != '.' }
            },
        )
    }
}

@Composable
private fun errorText(e: FormError, errors: List<FormError>): String? = if (e in errors) {
    stringResource(
        when (e) {
            FormError.Name -> R.string.class_form_error_name
            FormError.Subject -> R.string.class_form_error_subject
            FormError.Grade -> R.string.class_form_error_grade
            FormError.Location -> R.string.class_form_error_location
            FormError.Capacity -> R.string.class_form_error_capacity
            FormError.StartDate -> R.string.class_form_error_start
            FormError.EndDate -> R.string.class_form_error_end
            FormError.Rows -> R.string.class_form_error_rows
            FormError.Amount -> R.string.class_form_error_amount
            FormError.CourseNeedsSchedule -> R.string.class_form_error_course
        },
    )
} else {
    null
}

// ───────────────────────────── Khối Thông tin lớp (I05, I07) ─────────────────────────────

@Composable
private fun InfoBlock(s: ClassFormUiState, vm: ClassFormViewModel, anchor: Modifier.(FormError) -> Modifier) {
    val f = s.fields
    val errors = s.errors
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var pickDate by rememberSaveable { mutableStateOf<String?>(null) }
    val subjects = stringArrayResource(R.array.onboarding_subjects).toList()
    val dateHint = stringResource(R.string.class_form_date_hint)

    Section(stringResource(R.string.class_form_section_info))
    FormField(stringResource(R.string.onboarding_class_name), Modifier.anchor(FormError.Name), required = true, error = errorText(FormError.Name, errors)) {
        DhTextField(
            value = f.name,
            onValueChange = { v -> vm.update { it.copy(name = v.take(120)) } },
            label = null,
            placeholder = stringResource(R.string.class_form_name_hint),
            isError = FormError.Name in errors,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.anchor(FormError.Subject)) {
        FormField(stringResource(R.string.onboarding_subject), Modifier.weight(1f), required = true, error = errorText(FormError.Subject, errors)) {
            SelectInput(f.subject, stringResource(R.string.onboarding_subject_hint), FormError.Subject in errors, { sheet = "subject" })
        }
        FormField(stringResource(R.string.onboarding_grade), Modifier.weight(1f), required = true, error = errorText(FormError.Grade, errors)) {
            SelectInput(f.grade?.toString().orEmpty(), stringResource(R.string.onboarding_grade_hint), FormError.Grade in errors, { sheet = "grade" })
        }
    }
    FormField(stringResource(R.string.class_form_mode), required = true) {
        DhSegmented(
            listOf(stringResource(R.string.classes_mode_offline), stringResource(R.string.classes_mode_online)),
            if (f.online) 1 else 0,
            { i -> vm.update { it.copy(online = i == 1) } },
        )
    }
    if (!f.online) {
        FormField(
            stringResource(R.string.class_form_location),
            Modifier.anchor(FormError.Location),
            required = true,
            error = errorText(FormError.Location, errors),
            helper = stringResource(R.string.class_form_location_helper),
        ) {
            DhTextField(
                value = f.location,
                onValueChange = { v -> vm.update { it.copy(location = v.take(200)) } },
                label = null,
                placeholder = stringResource(R.string.class_form_location_hint),
                isError = FormError.Location in errors,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    FormField(stringResource(R.string.class_form_capacity), Modifier.anchor(FormError.Capacity), error = errorText(FormError.Capacity, errors)) {
        DhTextField(
            value = f.capacity,
            onValueChange = { v -> vm.update { it.copy(capacity = v.filter(Char::isDigit).take(3)) } },
            label = null,
            isError = FormError.Capacity in errors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.anchor(FormError.StartDate)) {
        // J02: lớp đã có buổi điểm danh thì khóa ngày bắt đầu (server cũng chặn bằng 409 CLASS_HAS_ATTENDANCE).
        FormField(
            stringResource(R.string.class_form_start),
            Modifier.weight(1f),
            required = true,
            error = errorText(FormError.StartDate, errors),
            helper = if (s.startLocked) stringResource(R.string.class_form_start_locked) else null,
            enabled = !s.startLocked,
        ) {
            SelectInput(
                f.startDate?.format(DMY).orEmpty(), dateHint, FormError.StartDate in errors, { pickDate = "start" }, R.drawable.ic_calendar_blank,
                enabled = !s.startLocked,
            )
        }
        FormField(stringResource(R.string.class_form_end), Modifier.weight(1f), error = errorText(FormError.EndDate, errors)) {
            SelectInput(f.endDate?.format(DMY).orEmpty(), dateHint, FormError.EndDate in errors, { pickDate = "end" }, R.drawable.ic_calendar_blank)
        }
    }
    Text(stringResource(R.string.class_form_end_caption), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)

    when (sheet) {
        "subject" -> OptionsSheet(stringResource(R.string.onboarding_subject), subjects, { sheet = null }) { v -> vm.update { it.copy(subject = v) } }
        "grade" -> OptionsSheet(stringResource(R.string.onboarding_grade), (1..12).map(Int::toString), { sheet = null }) { v ->
            vm.update { it.copy(grade = v.toInt()) }
        }
    }
    when (pickDate) {
        // Lớp đã bắt đầu từ trước vẫn giữ được ngày cũ: không chặn ngày quá khứ.
        "start" -> DateDialog(f.startDate ?: LocalDate.now(), { pickDate = null }, minDate = null) { d -> vm.update { it.copy(startDate = d) } }
        "end" -> DateDialog(
            f.endDate ?: (f.startDate ?: LocalDate.now()).plusWeeks(12),
            { pickDate = null },
            minDate = f.startDate,
            onClear = { vm.update { it.copy(endDate = null) } },
        ) { d -> vm.update { it.copy(endDate = d) } }
    }
}

// ───────────────────────────── Khối Lịch học hằng tuần (I06, I08) ─────────────────────────────

@Composable
private fun ScheduleBlock(s: ClassFormUiState, vm: ClassFormViewModel, anchor: Modifier.(FormError) -> Modifier) {
    val f = s.fields
    val days = stringArrayResource(R.array.weekday_short)
    val span = { start: String, dur: Int -> "$start–${hhmm((minutesOf(start) + dur) % (24 * 60))}" }
    Section(stringResource(R.string.class_form_section_schedule))
    Column(Modifier.anchor(FormError.Rows)) {
        ScheduleRowsEditor(f.rows, vm::updateRow, vm::addRow, vm::removeRow, minRows = 0, addLabel = stringResource(R.string.class_form_add_row))
    }
    errorText(FormError.Rows, s.errors)?.let { Text(it, style = TeachHubText.caption, color = MaterialTheme.colorScheme.error) }
    clashWith(f.rows, s.others, vm.classId)?.let { c ->
        DhInfoBanner(
            title = stringResource(R.string.class_form_clash, c.name),
            description = stringResource(
                R.string.class_form_clash_detail,
                days[c.mine.weekday - 1],
                span(c.mine.startTime, c.mine.durationMin),
                span(c.theirs.startTime, c.theirs.durationMin),
            ),
            warning = true,
        )
    }
    val rules = rulesOf(f)
    val start = f.startDate
    val first = if (start != null && FormError.Rows !in formErrors(f)) firstSession(rules, start, LocalDate.now()) else null
    if (first != null) {
        val (date, rule) = first
        val list = rules.joinToString(" · ") { "${days[it.weekday - 1]} ${it.startTime}" }
        val end = f.endDate
        DhInfoBanner(
            // J03: sửa lịch chỉ đổi từ buổi kế tiếp theo lịch mới.
            title = if (vm.editing) {
                stringResource(R.string.class_form_schedule_apply_from, "${days[rule.weekday - 1]} ${date.dayOfMonth}/${date.monthValue}")
            } else {
                stringResource(
                    R.string.onboarding_first_session,
                    "${days[rule.weekday - 1]} ${date.dayOfMonth}/${date.monthValue} · ${span(rule.startTime, rule.durationMin)}",
                )
            },
            description = when {
                vm.editing -> stringResource(R.string.class_form_schedule_edit_note)
                end != null && start != null -> stringResource(R.string.class_form_preview_end, list, sessionCount(rules, start, end), end.format(DMY))
                else -> list
            },
        )
    }
}

// ───────────────────────────── Khối Học phí (I06, I09–I12) ─────────────────────────────

@Composable
private fun FeeBlock(s: ClassFormUiState, vm: ClassFormViewModel, anchor: Modifier.(FormError) -> Modifier) {
    val f = s.fields
    val errors = s.errors
    var pickInstallments by rememberSaveable { mutableStateOf(false) }
    Section(stringResource(R.string.class_form_section_fee))
    if (vm.editing) {
        DhInfoBanner(stringResource(R.string.class_form_fee_edit_title), stringResource(R.string.class_form_fee_edit_body))
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.class_form_fee_how), style = TeachHubText.label)
        Column(Modifier.selectableGroup()) {
            listOf(
                FeeTypes.PER_SESSION to R.string.fee_type_per_session,
                FeeTypes.MONTHLY to R.string.fee_type_monthly,
                FeeTypes.COURSE to R.string.fee_type_course,
            ).forEach { (type, label) ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(f.feeType == type, role = Role.RadioButton) {
                        vm.update { it.copy(feeType = type) }
                    }.padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DhRadio(selected = f.feeType == type)
                    Text(stringResource(label), style = TeachHubText.body, modifier = Modifier.padding(start = 16.dp))
                }
            }
        }
    }
    val type = f.feeType
    FormField(
        stringResource(
            when (type) {
                FeeTypes.MONTHLY -> R.string.onboarding_fee_amount_monthly
                FeeTypes.COURSE -> R.string.class_form_fee_course_total
                else -> R.string.class_form_fee_per_session
            },
        ),
        Modifier.anchor(FormError.Amount),
        error = errorText(FormError.Amount, errors),
        helper = when (type) {
            FeeTypes.MONTHLY -> stringResource(R.string.class_form_fee_monthly_helper)
            FeeTypes.PER_SESSION -> stringResource(R.string.class_form_fee_per_session_helper)
            else -> null
        },
    ) {
        DhTextField(
            value = f.amount,
            onValueChange = { v -> vm.update { it.copy(amount = v.filter(Char::isDigit).take(10)) } },
            label = null,
            placeholder = "0",
            suffix = "đ",
            isError = FormError.Amount in errors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            visualTransformation = ThousandsTransformation,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    when (type) {
        FeeTypes.PER_SESSION -> {
            Section(stringResource(R.string.class_form_absence_rules))
            DhCard {
                SwitchRow(stringResource(R.string.class_form_charge_excused), stringResource(R.string.class_form_charge_excused_sub), f.chargeExcused) { v ->
                    vm.update { it.copy(chargeExcused = v) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerLow)
                SwitchRow(stringResource(R.string.class_form_charge_unexcused), stringResource(R.string.class_form_charge_unexcused_sub), f.chargeUnexcused) { v ->
                    vm.update { it.copy(chargeUnexcused = v) }
                }
            }
            Text(stringResource(R.string.class_form_absence_caption), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FeeTypes.MONTHLY -> {
            Section(stringResource(R.string.class_form_on_cancel))
            DhCard {
                SwitchRow(stringResource(R.string.class_form_deduct_cancelled), stringResource(R.string.class_form_deduct_cancelled_sub), f.deductCancelled) { v ->
                    vm.update { it.copy(deductCancelled = v) }
                }
            }
        }
        else -> {
            val per = parseVnd(f.amount)?.let { formatVnd(it / f.installments) }
            FormField(
                stringResource(R.string.class_form_installments),
                Modifier.anchor(FormError.CourseNeedsSchedule),
                error = errorText(FormError.CourseNeedsSchedule, errors),
                helper = per?.let { stringResource(R.string.class_form_installments_each, it) },
            ) {
                SelectInput(stringResource(R.string.class_form_installments_value, f.installments), null, false, { pickInstallments = true })
            }
        }
    }
    if (pickInstallments) {
        val labels = (1..MAX_INSTALLMENTS).map { stringResource(R.string.class_form_installments_value, it) }
        OptionsSheet(stringResource(R.string.class_form_installments), labels, { pickInstallments = false }) { v ->
            vm.update { it.copy(installments = labels.indexOf(v) + 1) }
        }
    }
}

@Composable
internal fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = TeachHubText.body)
            Text(subtitle, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DhSwitch(checked, null)
    }
}

// ───────────────────────────── Dialog lưu trữ (I13, mở từ tab Cài đặt) và bỏ thay đổi (J07) ─────────────────────────────

@Composable
internal fun ArchiveDialog(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = DhConfirmDialog(
    stringResource(R.string.class_archive_title, name),
    stringResource(R.string.class_archive_body),
    stringResource(R.string.class_archive_later),
    onDismiss,
    stringResource(R.string.class_archive_confirm),
    onConfirm,
)

/** Figma J07 "Bỏ thay đổi chưa lưu?": dùng chung cho form lớp và Thêm học sinh. */
@Composable
internal fun DiscardDialog(onKeep: () -> Unit, onDiscard: () -> Unit) = DhConfirmDialog(
    stringResource(R.string.discard_changes_title),
    stringResource(R.string.discard_changes_body),
    stringResource(R.string.discard_changes_keep),
    onKeep,
    stringResource(R.string.discard_changes_confirm),
    onDiscard,
)
