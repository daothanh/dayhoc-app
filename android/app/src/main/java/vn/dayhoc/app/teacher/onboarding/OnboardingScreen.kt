package vn.dayhoc.app.teacher.onboarding

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.database.Cursor
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.R
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhAvatar
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhRadio
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.LocalButtonBorderColor
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.classes.WarningDialog
import vn.dayhoc.app.teacher.plan.PlanLimitDialog
import vn.dayhoc.app.teacher.plan.PlanNoteLine
import vn.dayhoc.app.teacher.plan.SaveNote
import vn.dayhoc.app.teacher.plan.SaveSubject

private const val TOTAL_STEPS = 3
internal val DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy")
internal const val DAY_MS = 86_400_000L
internal val DURATIONS = listOf(60, 90, 120)

/** [T02] Thiết lập lớp học 3 bước (Figma B07–B09). Thiết lập bắt buộc, chỉ rời khi hoàn tất. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(viewModel: OnboardingViewModel, onFinished: () -> Unit, onEditClass: (String) -> Unit = {}) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    WarningDialog(viewModel.warning)
    LaunchedEffect(Unit) { viewModel.shown() }
    LaunchedEffect(state.editClass) {
        state.editClass?.let {
            viewModel.editClassShown()
            onEditClass(it)
        }
    }
    LaunchedEffect(state.finished) { if (state.finished) onFinished() }
    val snackText = state.snack?.let { it.text ?: it.res?.let { res -> stringResource(res, *it.args.toTypedArray()) } }
    LaunchedEffect(state.snack) {
        if (snackText != null) {
            snackbar.showSnackbar(snackText)
            viewModel.snackShown()
        }
    }
    // Sang bước khác: bỏ snackbar cũ để không che nút của bước mới.
    LaunchedEffect(state.step) { snackbar.currentSnackbarData?.dismiss() }

    UnsavedChanges.Report(state.hasInput, saving = state.saving || state.students.busy)
    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.onboarding_title),
                trailing = {
                    val step = state.step
                    // Bước 1 bắt buộc (US-0.2 AC2) nên không có nút bỏ qua; bước 2, 3 mới có (Figma B08, B09).
                    if (step != null && !state.loading && step.skippable) {
                        DhTextButton(stringResource(R.string.onboarding_skip), viewModel::skip, enabled = !state.saving)
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        // Báo đã chừa thanh điều hướng, nếu không imePadding và ActionBar chừa thêm lần nữa.
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            val step = state.step
            when {
                state.loading -> Loading()
                state.loadFailed -> Retry(stringResource(R.string.onboarding_load_failed), viewModel::load)
                step == null -> Loading()
                else -> {
                    ProgressHeader(step)
                    StepBody(state, step, viewModel)
                }
            }
        }
    }
}

/** "Bước N/3" + thanh 3 đoạn, tô tới bước đang làm. */
@Composable
private fun ProgressHeader(step: OnboardingStep) {
    val n = step.ordinal + 1
    Column(Modifier.padding(start = Dimens.spacingPage, end = Dimens.spacingPage, top = 8.dp)) {
        Text(
            stringResource(R.string.onboarding_progress, n, TOTAL_STEPS),
            style = TeachHubText.label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(TOTAL_STEPS) { i ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(5.dp)
                        .clip(CircleShape)
                        .background(
                            if (i < n) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.StepBody(state: OnboardingUiState, step: OnboardingStep, vm: OnboardingViewModel) {
    when {
        state.stepLoading -> Loading()
        state.stepLoadFailed -> Retry(stringResource(R.string.onboarding_load_failed), vm::retryStep)
        step == OnboardingStep.CreateClass && state.classItem != null -> {
            // Lớp đã có, đang ghi bước (ghi lỗi thì có thông báo + Thử lại ở dưới).
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                if (!state.recordFailed) CircularProgressIndicator()
            }
            RecordNotice(state, vm)
        }
        step == OnboardingStep.CreateClass -> CreateClassStep(state, vm)
        state.noClass -> Retry(stringResource(R.string.onboarding_schedule_no_class), vm::retryStep)
        state.classChoices.isNotEmpty() -> ChooseClass(step, state.classChoices, vm::chooseClass)
        state.classItem == null -> Loading()
        step == OnboardingStep.AddStudents -> AddStudentsStep(state, vm)
        else -> ScheduleStep(state, vm)
    }
}

// ───────────────────────────── Bước 1 (Figma B07) ─────────────────────────────

@Composable
private fun ColumnScope.CreateClassStep(state: OnboardingUiState, vm: OnboardingViewModel) {
    val f = state.classForm
    var sheet by remember { mutableStateOf<String?>(null) }
    var pickDate by remember { mutableStateOf(false) }
    val subjects = stringArrayResource(R.array.onboarding_subjects).toList()

    ScrollBody {
        Heading(stringResource(R.string.onboarding_step_create_class), stringResource(R.string.onboarding_class_caption))
        DhTextField(
            value = f.name,
            onValueChange = { v -> vm.updateClassForm { it.copy(name = v.take(120)) } },
            label = stringResource(R.string.onboarding_class_name) + " *",
            placeholder = stringResource(R.string.onboarding_class_name_hint),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PickerField(
                value = f.subject,
                label = stringResource(R.string.onboarding_subject) + " *",
                placeholder = stringResource(R.string.onboarding_subject_hint),
                onClick = { sheet = "subject" },
                modifier = Modifier.weight(1f),
            )
            PickerField(
                value = f.grade?.toString().orEmpty(),
                label = stringResource(R.string.onboarding_grade) + " *",
                placeholder = stringResource(R.string.onboarding_grade_hint),
                onClick = { sheet = "grade" },
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            stringResource(R.string.onboarding_fee_section) + " *",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 4.dp),
        )
        Column(Modifier.selectableGroup()) {
            listOf(
                FeeTypes.PER_SESSION to R.string.fee_type_per_session,
                FeeTypes.MONTHLY to R.string.fee_type_monthly,
                FeeTypes.COURSE to R.string.fee_type_course,
            ).forEach { (type, label) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .selectable(f.feeType == type, role = Role.RadioButton) {
                            vm.updateClassForm { it.copy(feeType = type) }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DhRadio(selected = f.feeType == type)
                    Text(stringResource(label), style = TeachHubText.body, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
        if (f.feeType == FeeTypes.COURSE) {
            PickerField(
                value = f.endDate?.format(DATE).orEmpty(),
                label = stringResource(R.string.onboarding_end_date) + " *",
                placeholder = null,
                onClick = { pickDate = true },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        DhTextField(
            value = f.amount,
            onValueChange = vm::setAmount,
            label = stringResource(
                when (f.feeType) {
                    FeeTypes.MONTHLY -> R.string.onboarding_fee_amount_monthly
                    FeeTypes.COURSE -> R.string.onboarding_fee_amount_course
                    else -> R.string.onboarding_fee_amount_per_session
                },
            ),
            placeholder = "0",
            suffix = "đ",
            supportingText = stringResource(R.string.onboarding_fee_caption),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    ActionBar(
        text = stringResource(if (state.saving) R.string.onboarding_saving else R.string.onboarding_continue),
        enabled = f.valid && !state.saving,
        onClick = vm::createClass,
    )

    when (sheet) {
        "subject" -> OptionsSheet(stringResource(R.string.onboarding_subject), subjects, { sheet = null }) { v ->
            vm.updateClassForm { it.copy(subject = v) }
        }
        "grade" -> OptionsSheet(stringResource(R.string.onboarding_grade), (1..12).map(Int::toString), { sheet = null }) { v ->
            vm.updateClassForm { it.copy(grade = v.toInt()) }
        }
    }
    if (pickDate) {
        DateDialog(f.endDate, { pickDate = false }) { d -> vm.updateClassForm { it.copy(endDate = d) } }
    }
}

// ───────────────────────────── Bước 2 (Figma B08) ─────────────────────────────

@Composable
private fun ColumnScope.AddStudentsStep(state: OnboardingUiState, vm: OnboardingViewModel) {
    val form = state.students
    val plan by vm.gate.state.collectAsStateWithLifecycle()
    PlanLimitDialog(vm.gate)
    ScrollBody {
        Heading(stringResource(R.string.onboarding_students_title), stringResource(R.string.onboarding_students_caption))
        StudentEntryFields(form, vm.adder, plan.note)
        AddedStudents(form.added)
    }
    if (form.enrollFailed) Notice(stringResource(R.string.onboarding_student_not_enrolled), vm.adder::retryEnroll)
    RecordNotice(state, vm)
    ActionBar(
        text = stringResource(R.string.onboarding_students_continue, form.added.size),
        enabled = form.added.isNotEmpty() && vm.adder.idle && !state.saving && !state.recordFailed,
        onClick = vm::finishStudents,
    )

    form.duplicates?.let { candidates -> DuplicateDialog(candidates, vm.adder) }
    form.blocked?.let { JoinBlockedDialog(it, vm.adder) }
}

/** Ô họ tên, SĐT phụ huynh (+ chọn từ danh bạ), nút "+ Thêm học sinh". Dùng ở B08 và [T06a]. */
@Composable
internal fun StudentEntryFields(form: StudentsForm, adder: StudentAdder, note: SaveNote? = null, enabled: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Chọn 1 số từ danh bạ hệ thống: không cần quyền danh bạ, máy chỉ cho đọc đúng số đã chọn (US-0.2 AC5).
    val pickPhone = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = res.data?.data ?: return@rememberLauncherForActivityResult
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            adder.pickedPhone {
                readPickedPhone { context.contentResolver.query(uri, arrayOf(Phone.NUMBER), null, null, null) }
            }
        }
    }
    val guardian = stringResource(R.string.onboarding_guardian_default_name, form.normalizedName)
    val editable = enabled && !form.busy && !form.enrollFailed
    val canAdd = editable && !form.readingPhone

    DhTextField(
        value = form.name,
        onValueChange = { adder.update(name = it.take(120)) },
        label = stringResource(R.string.onboarding_student_name) + " *",
        placeholder = stringResource(R.string.onboarding_student_name_hint),
        isError = form.nameError,
        supportingText = if (form.nameError) stringResource(R.string.students_full_name_required) else null,
        enabled = editable,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DhTextField(
            value = form.phone,
            onValueChange = { adder.update(phone = it.take(20)) },
            label = stringResource(R.string.onboarding_guardian_phone),
            placeholder = "09xx xxx xxx",
            isError = form.phoneError,
            supportingText = if (form.phoneError) stringResource(R.string.students_phone_invalid) else null,
            enabled = editable,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.weight(1f),
        )
        OutlinedIconButton(
            onClick = {
                try {
                    pickPhone.launch(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI))
                } catch (e: ActivityNotFoundException) {
                    adder.contactsUnavailable()
                } catch (e: SecurityException) {
                    adder.contactsUnavailable()
                }
            },
            enabled = canAdd,
            shape = RoundedCornerShape(Dimens.fieldRadius),
            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outlineVariant),
            // Vuông bằng đúng ô nhập bên cạnh (Figma B08); OutlinedTextField có nhãn chừa 8dp phía trên.
            modifier = Modifier.padding(top = 8.dp).size(OutlinedTextFieldDefaults.MinHeight),
        ) {
            Icon(painterResource(R.drawable.ic_address_book), stringResource(R.string.contacts_pick_phone))
        }
    }
    // Đã nhập tên: viền đậm dần và nút nảy nhẹ một lần để báo đây là bước tiếp theo.
    val ready = form.name.isNotBlank() && canAdd
    val addBorder by animateColorAsState(
        if (ready) MaterialTheme.colorScheme.onSurface else LocalButtonBorderColor.current,
        label = "addStudentBorder",
    )
    val addScale by animateFloatAsState(
        if (ready) 1f else 0.97f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "addStudentScale",
    )
    val addText = stringResource(R.string.onboarding_add_student)
    PlanNoteLine(note, SaveSubject.Student, addText)
    CompositionLocalProvider(LocalButtonBorderColor provides addBorder) {
        DhSecondaryButton(
            text = if (form.busy) stringResource(R.string.onboarding_saving) else if (note == SaveNote.Unsure) stringResource(R.string.retry) else addText,
            onClick = { adder.add(guardian) },
            enabled = canAdd,
            icon = painterResource(R.drawable.ic_add),
            modifier = Modifier.fillMaxWidth().graphicsLayer { scaleX = addScale; scaleY = addScale },
        )
    }
}

internal suspend fun readPickedPhone(query: () -> Cursor?): String? = withContext(Dispatchers.IO) {
    try {
        query()?.use { cursor ->
            val phone = cursor.getColumnIndex(Phone.NUMBER)
            if (phone >= 0 && cursor.moveToFirst()) cursor.getString(phone) else null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

/** "ĐÃ THÊM (n)": các em đã vào lớp ở màn này. */
@Composable
internal fun AddedStudents(added: List<AddedStudent>) {
    if (added.isEmpty()) return
    Text(
        stringResource(R.string.onboarding_added_count, added.size),
        style = TeachHubText.section,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
    added.forEach { s -> AddedRow(s) }
}

@Composable
private fun AddedRow(s: AddedStudent) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        DhAvatar(s.name)
        Column {
            Text(s.name, style = TeachHubText.bodyBold)
            if (s.phone != null) {
                Text(
                    stringResource(R.string.onboarding_added_phone, s.phone),
                    style = TeachHubText.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Hồ sơ trùng họ tên (409 `STUDENT_POSSIBLE_DUPLICATE`): chọn đúng em, thêm em mới, hoặc quay lại sửa. */
@Composable
internal fun DuplicateDialog(candidates: List<StudentCandidate>, adder: StudentAdder) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.students_duplicate_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.students_duplicate_body))
                candidates.forEach { c ->
                    Text(c.fullName, style = MaterialTheme.typography.titleSmall)
                    listOfNotNull(c.dob, c.school).takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(" · ")) }
                    DhSecondaryButton(
                        text = stringResource(R.string.students_duplicate_same),
                        onClick = { adder.pickExisting(c) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            DhTextButton(stringResource(R.string.students_duplicate_new), adder::confirmNew)
        },
        dismissButton = {
            DhTextButton(stringResource(R.string.students_duplicate_cancel), adder::dismissDuplicates)
        },
    )
}

/** Tháng này đã gửi hóa đơn cho em: hỏi cho vào lớp từ tháng sau. Không có ngày đề nghị thì chỉ báo câu của server. */
@Composable
internal fun JoinBlockedDialog(block: EnrollBlock, adder: StudentAdder) {
    val from = block.from
    if (from == null) {
        AlertDialog(
            onDismissRequest = adder::dismissBlocked,
            text = { Text(block.message) },
            confirmButton = { DhTextButton(stringResource(R.string.class_form_close), adder::dismissBlocked) },
        )
        return
    }
    val day = DAY_MONTH.format(from)
    val month = from.minusMonths(1).monthValue
    AlertDialog(
        onDismissRequest = adder::dismissBlocked,
        title = { Text(stringResource(R.string.student_join_blocked_title, month)) },
        text = {
            Text(
                stringResource(R.string.student_join_blocked_body, day, month, from.monthValue),
                Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { DhTextButton(stringResource(R.string.student_join_blocked_confirm, day), adder::joinLater) },
        dismissButton = { DhTextButton(stringResource(R.string.student_join_blocked_later), adder::dismissBlocked) },
    )
}

// ───────────────────────────── Bước 3 (Figma B09) ─────────────────────────────

@Composable
private fun ColumnScope.ScheduleStep(state: OnboardingUiState, vm: OnboardingViewModel) {
    val days = stringArrayResource(R.array.weekday_short)
    val rows = state.rows
    val valid = rowsValid(rows)

    ScrollBody {
        Heading(stringResource(R.string.onboarding_schedule_title), stringResource(R.string.onboarding_schedule_caption))
        if (state.pendingCourseFee != null) {
            Text(
                stringResource(R.string.onboarding_course_fee_pending),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(stringResource(R.string.onboarding_rules_label) + " *", style = TeachHubText.label)
        ScheduleRowsEditor(rows, vm::updateRow, vm::addRow, vm::removeRow)
        val cls = state.classItem
        val rules = rows.mapNotNull { r -> r.weekday?.let { RuleDto(it, r.start, r.duration) } }
        val first = if (valid && cls != null) firstSession(rules, LocalDate.parse(cls.startDate), LocalDate.now(LocalTenantZone.current)) else null
        if (first != null) {
            val (date, rule) = first
            val whenText = "${days[rule.weekday - 1]} ${date.dayOfMonth}/${date.monthValue} · " +
                "${rule.startTime}–${hhmm(minutesOf(rule.startTime) + rule.durationMin)}"
            DhInfoBanner(
                title = stringResource(R.string.onboarding_first_session, whenText),
                description = rules.sortedWith(compareBy({ it.weekday }, { minutesOf(it.startTime) }))
                    .joinToString(" · ") { "${days[it.weekday - 1]} ${it.startTime}" },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
    RecordNotice(state, vm)
    ActionBar(
        text = stringResource(if (state.saving) R.string.onboarding_saving else R.string.onboarding_finish_setup),
        enabled = valid && !state.saving && !state.recordFailed,
        onClick = vm::saveSchedule,
    )
}

/** Hàng lịch Thứ · Giờ · Thời lượng (Figma Schedule/Rule Row) kèm lỗi chồng giờ và nút "+ Thêm buổi"; dùng ở T02 bước 3 và T06c. */
@Composable
internal fun ScheduleRowsEditor(
    rows: List<ScheduleRow>,
    onUpdate: (Int, (ScheduleRow) -> ScheduleRow) -> Unit,
    onAdd: () -> Unit,
    onRemove: (Int) -> Unit,
    minRows: Int = 1,
    addLabel: String? = null,
) {
    val days = stringArrayResource(R.array.weekday_short)
    val overlap = findOverlap(rows)
    var timeRow by remember { mutableStateOf<Int?>(null) }
    val durationLabels = DURATIONS.map { stringResource(R.string.onboarding_rule_duration_value, it) }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Figma Schedule/Rule Row vẽ ở khung 390 với Thứ 80 · Thời lượng 112 cố định; máy 360dp có nút xóa thì ô giờ
        // chỉ còn 68dp, mất chữ. Chia theo tỉ lệ nội dung để "CN" · "17:30" · "120 phút" luôn hiện đủ.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val style = TeachHubText.label
            Text(stringResource(R.string.onboarding_rule_weekday) + " *", style = style, modifier = Modifier.weight(W_DAY))
            Text(stringResource(R.string.onboarding_rule_start) + " *", style = style, modifier = Modifier.weight(W_TIME))
            Text(stringResource(R.string.onboarding_rule_duration), style = style, modifier = Modifier.weight(W_DURATION))
            if (rows.size > minRows) Spacer(Modifier.width(44.dp))
        }
        rows.forEachIndexed { i, row ->
            // Key theo hàng: xóa hàng giữa không lẫn trạng thái menu của hàng khác.
            key(row.key) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MenuField(
                            text = row.weekday?.let { days[it - 1] } ?: stringResource(R.string.onboarding_rule_weekday),
                            placeholder = row.weekday == null,
                            options = days.toList(),
                            onSelect = { d -> onUpdate(i) { it.copy(weekday = d + 1) } },
                            modifier = Modifier.weight(W_DAY),
                        )
                        CompactField(
                            row.start,
                            onClick = { timeRow = i },
                            modifier = Modifier.weight(W_TIME),
                            leadingIcon = painterResource(R.drawable.ic_clock),
                        )
                        MenuField(
                            text = stringResource(R.string.onboarding_rule_duration_value, row.duration),
                            options = durationLabels,
                            onSelect = { k -> onUpdate(i) { it.copy(duration = DURATIONS[k]) } },
                            modifier = Modifier.weight(W_DURATION),
                        )
                        if (rows.size > minRows) {
                            IconButton(onClick = { onRemove(i) }, modifier = Modifier.size(44.dp)) {
                                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.onboarding_rule_remove, i + 1))
                            }
                        }
                    }
                    if (overlap?.first == i) {
                        val other = overlap.second
                        Text(
                            stringResource(R.string.onboarding_rule_overlap, days[other.weekday!! - 1], other.start),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
        // Nút phụ trung tính (Figma Actions/Button Secondary, size S): Figma chép giờ và thời lượng
        // của hàng cuối, thứ để trống.
        DhSecondaryButton(
            text = addLabel ?: stringResource(R.string.onboarding_rule_add),
            onClick = onAdd,
            enabled = rows.size < OnboardingViewModel.MAX_RULES,
            icon = painterResource(R.drawable.ic_add),
            small = true,
        )
    }
    timeRow?.let { i ->
        rows.getOrNull(i)?.let { row ->
            TimeDialog(row.start, { timeRow = null }) { t -> onUpdate(i) { it.copy(start = t) } }
        }
    }
}

// Độ rộng cột Thứ · Giờ · Thời lượng: "90 phút" cần chỗ hơn "T2".
private const val W_DAY = 26f
private const val W_TIME = 33f
private const val W_DURATION = 41f

@Composable
private fun ColumnScope.ChooseClass(step: OnboardingStep, classes: List<ClassDto>, onChoose: (ClassDto) -> Unit) {
    ScrollBody {
        if (step == OnboardingStep.SetSchedule) {
            Heading(stringResource(R.string.onboarding_schedule_title), stringResource(R.string.onboarding_schedule_caption))
        } else {
            Heading(stringResource(R.string.onboarding_students_title), stringResource(R.string.onboarding_students_caption))
        }
        Text(stringResource(R.string.onboarding_schedule_choose_class))
        classes.forEach { c ->
            Text(
                c.name,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.fillMaxWidth().clickable { onChoose(c) }.padding(vertical = 14.dp),
            )
        }
    }
}

// ───────────────────────────── Thành phần chung ─────────────────────────────

@Composable
private fun ColumnScope.ScrollBody(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .weight(1f)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(Dimens.spacingPage),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Composable
private fun Heading(title: String, caption: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 4.dp)) {
        Text(title, style = TeachHubText.h1)
        Text(caption, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Thanh hành động đáy: một nút chính (Figma Bottom Action Bar), nền trắng, vạch kẻ trên. */
@Composable
private fun ActionBar(text: String, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
        HorizontalDivider(thickness = 1.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        DhPrimaryButton(
            text = text,
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
        )
    }
}

@Composable
private fun RecordNotice(state: OnboardingUiState, vm: OnboardingViewModel) {
    if (state.recordFailed) Notice(stringResource(R.string.onboarding_saved), vm::retryRecord)
}

/** Thông báo "đã lưu nhưng chưa xong" kèm Thử lại, nằm trên thanh hành động. */
@Composable
internal fun Notice(message: String, onRetry: () -> Unit) {
    Column(Modifier.padding(horizontal = Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(message)
        DhSecondaryButton(stringResource(R.string.retry), onRetry, Modifier.fillMaxWidth())
    }
}

@Composable
private fun ColumnScope.Loading() {
    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }
}

@Composable
private fun ColumnScope.Retry(message: String, onRetry: () -> Unit) {
    Column(
        Modifier.weight(1f).fillMaxWidth().padding(Dimens.spacingPage),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge)
        DhPrimaryButton(stringResource(R.string.retry), onRetry)
    }
}

/** Ô chỉ đọc, chạm thì mở bộ chọn. */
@Composable
internal fun PickerField(
    value: String,
    label: String,
    placeholder: String?,
    onClick: () -> Unit,
    modifier: Modifier,
    error: String? = null,
    helper: String? = null,
) {
    Box(modifier) {
        DhTextField(
            value = value,
            onValueChange = {},
            label = label,
            placeholder = placeholder,
            supportingText = error ?: helper,
            isError = error != null,
            readOnly = true,
            trailingIcon = { Icon(painterResource(R.drawable.ic_caret_down), null) },
            modifier = Modifier.fillMaxWidth(),
        )
        Box(Modifier.matchParentSize().padding(top = 8.dp).clickable(role = Role.Button, onClick = onClick))
    }
}

/** Ô gọn cho hàng lịch (cao 44, viền outline). */
@Composable
internal fun CompactField(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
    placeholder: Boolean = false,
    leadingIcon: Painter? = null,
) {
    val shape = RoundedCornerShape(Dimens.fieldRadius)
    Surface(
        shape = shape,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier.height(44.dp).clip(shape).clickable(role = Role.Button, onClick = onClick),
    ) {
        // Lề 8, cách 4: ba ô cùng hàng với nút xóa phải vừa máy 360dp.
        Row(
            Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (leadingIcon != null) {
                Icon(leadingIcon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                text,
                maxLines = 1,
                style = TeachHubText.body,
                color = if (placeholder) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            // Ô có icon đầu (giờ) đã báo chạm để chọn; bỏ mũi tên để nhường chỗ cho chữ.
            if (leadingIcon == null) Icon(painterResource(R.drawable.ic_caret_down), null, Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun MenuField(
    text: String,
    options: List<String>,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
    placeholder: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        CompactField(text, onClick = { open = true }, modifier = Modifier.fillMaxWidth(), placeholder = placeholder)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { i, o ->
                DropdownMenuItem(text = { Text(o) }, onClick = {
                    open = false
                    onSelect(i)
                })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OptionsSheet(title: String, options: List<String>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState())) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = Dimens.spacingPage, vertical = Dimens.spacingControl),
            )
            options.forEach { o ->
                Text(
                    o,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onPick(o)
                            onDismiss()
                        }
                        .padding(horizontal = Dimens.spacingPage, vertical = 14.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateDialog(
    initial: LocalDate?,
    onDismiss: () -> Unit,
    minDate: LocalDate? = LocalDate.now(LocalTenantZone.current),
    maxDate: LocalDate? = null,
    /** Có thì nút phụ là "Bỏ chọn" (ngày không bắt buộc) thay cho "Hủy". */
    onClear: (() -> Unit)? = null,
    clearText: String = stringResource(R.string.date_clear),
    onPick: (LocalDate) -> Unit,
) {
    val today = LocalDate.now(LocalTenantZone.current)
    val st = rememberDatePickerState(
        initialSelectedDateMillis = (initial ?: today.plusDays(90)).toEpochDay() * DAY_MS,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) =
                (minDate == null || utcTimeMillis >= minDate.toEpochDay() * DAY_MS) && (maxDate == null || utcTimeMillis <= maxDate.toEpochDay() * DAY_MS)
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            DhTextButton(stringResource(R.string.ok), {
                st.selectedDateMillis?.let { onPick(LocalDate.ofEpochDay(it / DAY_MS)) }
                onDismiss()
            })
        },
        dismissButton = {
            if (onClear != null) {
                DhTextButton(clearText, {
                    onClear()
                    onDismiss()
                })
            } else {
                DhTextButton(stringResource(R.string.cancel), onDismiss)
            }
        },
    ) {
        DatePicker(st)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimeDialog(initial: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val m = minutesOf(initial)
    val st = rememberTimePickerState(initialHour = m / 60, initialMinute = m % 60, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            DhTextButton(stringResource(R.string.ok), {
                onPick(hhmm(st.hour * 60 + st.minute))
                onDismiss()
            })
        },
        dismissButton = { DhTextButton(stringResource(R.string.cancel), onDismiss) },
        text = { TimePicker(st) },
    )
}
