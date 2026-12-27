package vn.dayhoc.app.teacher.classes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.onboarding.AddedStudents
import vn.dayhoc.app.teacher.onboarding.DuplicateDialog
import vn.dayhoc.app.teacher.onboarding.JoinBlockedDialog
import vn.dayhoc.app.teacher.onboarding.Notice
import vn.dayhoc.app.teacher.onboarding.StudentEntryFields
import vn.dayhoc.app.teacher.plan.PlanLimitDialog
import vn.dayhoc.app.teacher.plan.PlanNoteLine
import vn.dayhoc.app.teacher.plan.SaveNote
import vn.dayhoc.app.teacher.plan.SaveSubject

/** [T06a] Sheet Thêm học sinh: Nhập thủ công · Chọn từ danh bạ · Nhập từ Excel theo mẫu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddStudentSheet(onManual: () -> Unit, onContacts: () -> Unit, onExcel: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Text(stringResource(R.string.class_detail_add_student), style = TeachHubText.h2)
            DhListRow(stringResource(R.string.add_student_manual), onClick = onManual, trailing = { DhChevron() })
            DhListRow(stringResource(R.string.add_student_contacts), onClick = onContacts, trailing = { DhChevron() })
            DhListRow(
                stringResource(R.string.add_student_excel),
                subtitle = stringResource(R.string.add_student_excel_hint),
                onClick = onExcel,
                trailing = { DhChevron() },
            )
        }
    }
}

/**
 * [T06a] Nhập thủ công / chọn từ danh bạ: họ tên + SĐT phụ huynh, thêm từng em; liên hệ chọn từ danh bạ thành
 * danh sách nháp sửa được, "Lưu n học sinh" lưu lần lượt. "Xong" về lại chi tiết lớp (tải lại roster khi quay về).
 * [fromContacts]: mở bộ chọn liên hệ của máy ngay khi vào.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddStudentScreen(viewModel: AddStudentViewModel, fromContacts: Boolean, onDone: () -> Unit) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val form = s.form
    val plan by viewModel.gate.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val snackText = s.snack?.let { it.text ?: it.res?.let { r -> stringResource(r, *it.args.toTypedArray()) } }
    LaunchedEffect(s.snack) {
        if (snackText != null) {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(snackText)
            viewModel.snackShown()
        }
    }

    val launchContacts = rememberContactPicker(viewModel::pick, viewModel.adder::contactsUnavailable)
    val openContacts: () -> Unit = { if (viewModel.canPickMore()) launchContacts() }
    // Chỉ lần vào đầu: quay lại từ nền, xoay màn hay app được dựng lại không mở lại.
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (fromContacts && !opened) {
            opened = true
            openContacts()
        }
    }

    // Đang tạo / ghi danh dở: chưa cho rời màn, kẻo học viên đã tạo mà không vào lớp.
    val locked = form.busy || form.enrollFailed || form.readingPhone || s.savingAll
    // Còn nháp hoặc ô đang gõ dở: hỏi trước khi bỏ (Figma J07).
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val leave: () -> Unit = { if (s.unsaved && !locked) confirmDiscard = true else if (!locked) onDone() }
    val prompt = if (plan.lost) DiscardPrompt.Sent else DiscardPrompt.Form
    UnsavedChanges.Report(form.enrollFailed || s.unsaved, saving = form.busy || s.savingAll, prompt)
    BackHandler(enabled = locked || s.unsaved) { leave() }
    if (confirmDiscard) {
        DiscardDialog(onKeep = { confirmDiscard = false }, prompt) {
            confirmDiscard = false
            onDone()
        }
    }
    val guardianOf = guardianNamer()

    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.class_detail_add_student),
                onBack = leave,
                backDescription = stringResource(R.string.back),
                trailing = { if (!s.fromContacts) DhTextButton(stringResource(R.string.add_student_contacts), openContacts, enabled = !locked) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            DhBottomActionBar(Modifier.imePadding()) {
                if (s.fromContacts) {
                    // Bàn phím mở thì nhường chỗ cho ô đang gõ.
                    if (!WindowInsets.isImeVisible) {
                        DhSecondaryButton(
                            stringResource(R.string.add_student_contacts_more),
                            openContacts,
                            Modifier.fillMaxWidth().padding(bottom = Dimens.spacingContent),
                            enabled = !locked,
                        )
                    }
                    val saveAll = stringResource(R.string.add_student_save_all, s.pendingCount)
                    PlanNoteLine(plan.note, SaveSubject.Student, saveAll, Modifier.padding(bottom = Dimens.spacingContent), s.savedCount, s.pendingCount)
                    DhPrimaryButton(
                        text = if (s.savingAll) stringResource(R.string.onboarding_saving) else if (plan.note == SaveNote.Unsure) stringResource(R.string.retry) else saveAll,
                        onClick = { viewModel.saveAll(guardianOf) },
                        enabled = !locked,
                    )
                } else {
                    DhPrimaryButton(
                        text = if (form.added.isEmpty()) {
                            stringResource(R.string.add_student_done)
                        } else {
                            stringResource(R.string.add_student_done_count, form.added.size)
                        },
                        onClick = leave,
                        enabled = !locked,
                    )
                }
            }
        },
    ) { padding ->
        val scroll = rememberScrollState()
        // Lưu dừng ở một em: em đó nằm trong form ở đầu màn.
        LaunchedEffect(s.saveStops) { if (s.saveStops > 0 && s.hasFormStudent) scroll.animateScrollTo(0) }
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                StudentEntryFields(form, viewModel.adder, plan.note.takeUnless { s.fromContacts }, enabled = !s.savingAll && s.canEditForm)
                if (s.drafts.isNotEmpty()) {
                    Text(
                        stringResource(R.string.add_student_drafts, s.drafts.size),
                        style = TeachHubText.section,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Text(stringResource(R.string.add_student_drafts_hint), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    s.drafts.forEach { d -> DraftRow(d, enabled = !locked, viewModel) }
                }
                AddedStudents(form.added)
            }
            if (form.enrollFailed) Notice(stringResource(R.string.onboarding_student_not_enrolled), viewModel.adder::retryEnroll)
        }
    }
    PlanLimitDialog(viewModel.gate)
    form.duplicates?.let { DuplicateDialog(it, viewModel.adder) }
    form.blocked?.let { JoinBlockedDialog(it, viewModel.adder) }
}

/** Một nháp từ danh bạ: sửa tên tại chỗ, SĐT hiện dưới, × bỏ khỏi danh sách. */
@Composable
private fun DraftRow(d: StudentDraft, enabled: Boolean, vm: AddStudentViewModel) {
    // Chỉ ô tên và × chung hàng (× canh giữa ô); SĐT nằm dưới, không kéo × lệch xuống.
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
            DhTextField(
                value = d.name,
                onValueChange = { vm.renameDraft(d.key, it) },
                label = null,
                placeholder = stringResource(R.string.onboarding_student_name_hint),
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
            DhIconButton(R.drawable.ic_close, stringResource(R.string.add_student_remove_draft, d.name), { vm.removeDraft(d.key) }, enabled = enabled)
        }
        Text(
            when (val phone = d.phone) {
                null -> stringResource(R.string.contacts_no_phone)
                else -> if (d.phoneCount > 1) stringResource(R.string.contacts_many_phones, d.phoneCount, phone) else phone
            },
            style = TeachHubText.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Dimens.spacingContent),
        )
    }
}

/** "Phụ huynh của <tên>" theo ngôn ngữ app. */
@Composable
private fun guardianNamer(): (String) -> String {
    val res = LocalResources.current
    return { name -> res.getString(R.string.onboarding_guardian_default_name, name) }
}
