package vn.dayhoc.app.teacher.classes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.teacher.onboarding.DuplicateDialog
import vn.dayhoc.app.teacher.onboarding.Notice
import vn.dayhoc.app.teacher.onboarding.StudentEntryFields

/** [T06a] Sheet Thêm học sinh: Nhập thủ công · Chọn từ danh bạ · Nhập từ Excel theo mẫu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddStudentSheet(onManual: () -> Unit, onComingSoon: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal = Dimens.spacingPage).padding(bottom = Dimens.spacingSection),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
        ) {
            Text(stringResource(R.string.class_detail_add_student), style = TeachHubText.h2)
            DhListRow(stringResource(R.string.add_student_manual), onClick = onManual, trailing = { DhChevron() })
            // shortcut: danh bạ nhiều liên hệ và nhập Excel chưa làm (cần API nhập hàng loạt); báo "sắp có".
            DhListRow(stringResource(R.string.add_student_contacts), onClick = onComingSoon, trailing = { DhChevron() })
            DhListRow(
                stringResource(R.string.add_student_excel),
                subtitle = stringResource(R.string.add_student_excel_hint),
                onClick = onComingSoon,
                trailing = { DhChevron() },
            )
        }
    }
}

/** [T06a] Nhập thủ công: họ tên + SĐT phụ huynh, thêm từng em; "Xong" về lại chi tiết lớp (tải lại roster khi quay về). */
@Composable
fun AddStudentScreen(viewModel: AddStudentViewModel, onDone: () -> Unit) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val form = s.form
    val snackbar = remember { SnackbarHostState() }
    val snackText = s.snack?.let { it.text ?: it.res?.let { r -> stringResource(r) } }
    LaunchedEffect(s.snack) {
        if (snackText != null) {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(snackText)
            viewModel.snackShown()
        }
    }
    // Đang tạo / ghi danh dở: chưa cho rời màn, kẻo học viên đã tạo mà không vào lớp.
    val locked = form.busy || form.enrollFailed
    BackHandler(enabled = locked) {}

    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.class_detail_add_student),
                onBack = { if (!locked) onDone() },
                backDescription = stringResource(R.string.back),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            DhBottomActionBar {
                DhPrimaryButton(
                    text = if (form.added.isEmpty()) {
                        stringResource(R.string.add_student_done)
                    } else {
                        stringResource(R.string.add_student_done_count, form.added.size)
                    },
                    onClick = onDone,
                    enabled = !locked,
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                StudentEntryFields(form, viewModel.adder)
            }
            if (form.enrollFailed) Notice(stringResource(R.string.onboarding_student_not_enrolled), viewModel.adder::retryEnroll)
        }
    }
    form.duplicates?.let { DuplicateDialog(it, viewModel.adder) }
}
