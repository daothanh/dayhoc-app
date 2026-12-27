package vn.dayhoc.app.teacher.classes

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.plan.PlanLimitDialog
import vn.dayhoc.app.teacher.plan.PlanNoteLine
import vn.dayhoc.app.teacher.plan.SaveNote
import vn.dayhoc.app.teacher.plan.SaveSubject

private const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
private const val TEMPLATE_ASSET = "mau-nhap-hoc-sinh.xlsx"

/** File lớn hơn thế này không phải danh sách ≤ 1.000 học sinh. */
private const val MAX_FILE_BYTES = 5_000_000

/**
 * [T07c] Nhập từ Excel (Figma H16): chọn file .xlsx/.csv (hoặc tải file mẫu) → bản xem trước chia "Cần xem lại" ·
 * "Đã trong lớp" · "Hợp lệ"; chạm dòng lỗi để sửa; "Nhập n học sinh". Xong thì báo số em và về T06.
 */
@Composable
fun StudentImportScreen(viewModel: StudentImportViewModel, onDone: () -> Unit) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val plan by viewModel.gate.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val snackText = s.snack?.let { it.text ?: it.res?.let { r -> stringResource(r) } }
    LaunchedEffect(s.snack) {
        if (snackText != null) {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(snackText)
            viewModel.snackShown()
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = displayName(context, uri) ?: "file"
        val resolver = context.contentResolver
        // ViewModel gọi trên luồng IO.
        viewModel.load(name) { runCatching { resolver.openInputStream(uri)?.use(::readLimited) }.getOrNull() }
    }
    val saveTemplate = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(XLSX)) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out -> context.assets.open(TEMPLATE_ASSET).use { it.copyTo(out) } }
        }.isSuccess
        viewModel.notify(Snack(if (ok) R.string.import_template_saved else R.string.onboarding_error_generic))
    }
    // Excel, CSV; vài trình quản lý file gắn CSV là text/plain hoặc vnd.ms-excel.
    val openFile = { pick.launch(arrayOf(XLSX, "text/csv", "text/comma-separated-values", "application/vnd.ms-excel", "text/plain")) }

    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    UnsavedChanges.Report(s.rows.isNotEmpty() && s.done == null, saving = s.saving, if (plan.lost) DiscardPrompt.Sent else DiscardPrompt.Form)
    BackHandler(enabled = s.saving) {}
    val preview = s.preview
    val fileName = s.fileName

    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(R.string.import_title),
                subtitle = if (fileName != null && s.rows.isNotEmpty()) stringResource(R.string.import_subtitle, fileName, s.rows.size) else null,
                onBack = { if (!s.saving) onDone() },
                backDescription = stringResource(R.string.back),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            when {
                s.done != null -> DhBottomActionBar { DhPrimaryButton(stringResource(R.string.add_student_done), onDone) }
                preview != null -> DhBottomActionBar {
                    val n = s.valid.size
                    val note = when {
                        preview.plan.exceeds -> null
                        s.invalid.isNotEmpty() -> stringResource(R.string.import_invalid_note, s.invalid.size)
                        s.enrolled.isNotEmpty() -> stringResource(R.string.import_enrolled_note, s.enrolled.size)
                        else -> null
                    }
                    val commit = stringResource(R.string.import_commit, n)
                    if (plan.note != null) {
                        PlanNoteLine(plan.note, SaveSubject.Import, commit, Modifier.padding(bottom = Dimens.spacingContent))
                    } else if (note != null) {
                        Text(
                            note,
                            style = TeachHubText.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    DhPrimaryButton(
                        text = when {
                            s.saving -> stringResource(R.string.onboarding_saving)
                            s.previewFailed || plan.note == SaveNote.Unsure -> stringResource(R.string.retry)
                            else -> commit
                        },
                        onClick = if (s.previewFailed) viewModel::preview else viewModel::commit,
                        enabled = (s.previewFailed || n > 0) && !s.saving && !s.loading,
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val done = s.done
            when {
                done != null -> DhEmptyState(
                    title = stringResource(R.string.import_done_title, done),
                    description = stringResource(R.string.import_done_body),
                    actionText = null,
                    onAction = {},
                    illustration = DhIllustrationType.Notebook,
                    modifier = Modifier.align(Alignment.Center),
                )
                preview != null -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Dimens.spacingPage)) {
                    if (preview.plan.exceeds) {
                        item {
                            DhInfoBanner(
                                title = stringResource(R.string.import_plan_title),
                                description = stringResource(
                                    R.string.import_plan_body,
                                    ((preview.plan.limit ?: 0) - preview.plan.current).coerceAtLeast(0),
                                    preview.plan.adding,
                                ),
                                warning = true,
                                modifier = Modifier.padding(Dimens.spacingPage),
                            )
                        }
                    }
                    section(R.string.import_section_review, s.invalid) { r ->
                        DhListRow(
                            title = rowTitle(r.row, s.row(r.row)?.fullName),
                            subtitle = r.errors.joinToString(" · ") { it.message },
                            onClick = if (s.saving) null else ({ editing = r.row }),
                            trailing = { DhChip(stringResource(R.string.import_tag_fix), style = DhChipStyle.Danger) },
                        )
                    }
                    section(R.string.import_section_enrolled, s.enrolled) { r ->
                        DhListRow(
                            title = rowTitle(r.row, s.row(r.row)?.fullName),
                            subtitle = schoolLine(s.row(r.row)),
                            trailing = { DhChip(stringResource(R.string.import_tag_enrolled), style = DhChipStyle.Outline) },
                        )
                    }
                    section(R.string.import_section_valid, s.valid) { r ->
                        val back = r.returning
                        DhListRow(
                            title = rowTitle(r.row, s.row(r.row)?.fullName),
                            subtitle = when {
                                back == null -> schoolLine(s.row(r.row))
                                back.leftOn == null -> stringResource(R.string.import_returning_sub_no_date)
                                else -> stringResource(R.string.import_returning_sub, formatDay(back.leftOn))
                            },
                            trailing = {
                                if (back != null) {
                                    DhChip(stringResource(R.string.status_return), style = DhChipStyle.Dashed)
                                } else if (r.status == "existing") {
                                    DhChip(stringResource(R.string.import_tag_existing), style = DhChipStyle.Outline)
                                } else {
                                    // Kiểu Success tự vẽ dấu ✓.
                                    DhChip(stringResource(R.string.import_tag_valid), style = DhChipStyle.Success)
                                }
                            },
                        )
                    }
                    if (s.valid.any { it.returning != null }) item {
                        Text(
                            stringResource(R.string.import_returning_note),
                            Modifier.padding(horizontal = Dimens.spacingPage, vertical = Dimens.spacingControl),
                            style = TeachHubText.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                s.loading -> DhSpinner(Modifier.align(Alignment.Center))
                s.previewFailed -> DhEmptyState(
                    title = stringResource(R.string.today_load_failed),
                    description = null,
                    actionText = stringResource(R.string.today_retry),
                    onAction = viewModel::preview,
                    modifier = Modifier.align(Alignment.Center),
                )
                else -> PickFile(s.fileError, openFile) { saveTemplate.launch(TEMPLATE_ASSET) }
            }
            // Đang kiểm tra lại sau khi sửa dòng: giữ danh sách, hiện vòng chờ phía trên.
            if (s.loading && preview != null) DhSpinner(Modifier.align(Alignment.Center))
        }
    }

    PlanLimitDialog(viewModel.gate)
    editing?.let { n ->
        s.row(n)?.let { row ->
            EditRowDialog(row, onDismiss = { editing = null }) {
                editing = null
                viewModel.edit(it)
            }
        }
    }
}

private fun LazyListScope.section(title: Int, rows: List<ImportRowResult>, content: @Composable (ImportRowResult) -> Unit) {
    if (rows.isEmpty()) return
    item(key = "h$title") {
        Text(
            stringResource(title, rows.size),
            style = TeachHubText.section,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Dimens.spacingPage, end = Dimens.spacingPage, top = Dimens.spacingPage, bottom = 8.dp),
        )
    }
    items(rows, key = { it.row }) { r ->
        Box(Modifier.padding(horizontal = Dimens.spacingPage)) { content(r) }
    }
}

@Composable
private fun rowTitle(n: Int, name: String?) =
    stringResource(R.string.import_row_title, n, name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.import_row_no_name))

private fun schoolLine(r: ImportRow?) = listOfNotNull(r?.school, r?.schoolClass).joinToString(" · ").ifEmpty { null }

/** Chưa chọn file: hướng dẫn ngắn, "Chọn file", "Tải file mẫu"; file lỗi thì báo lý do ở trên. */
@Composable
private fun PickFile(error: ImportFileResult.Reason?, onPick: () -> Unit, onTemplate: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(Dimens.spacingPage),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (error != null) {
            DhInfoBanner(
                title = stringResource(R.string.import_file_error_title),
                description = stringResource(
                    when (error) {
                        ImportFileResult.Reason.Unreadable -> R.string.import_file_unreadable
                        ImportFileResult.Reason.NotUtf8 -> R.string.import_file_not_utf8
                        ImportFileResult.Reason.TooLarge -> R.string.import_file_too_large
                        ImportFileResult.Reason.Empty -> R.string.import_file_empty
                        ImportFileResult.Reason.TooMany -> R.string.import_file_too_many
                    },
                ),
                warning = true,
            )
        }
        DhEmptyState(
            title = stringResource(R.string.import_pick_title),
            description = stringResource(R.string.import_pick_body),
            actionText = null,
            onAction = {},
            illustration = DhIllustrationType.Notebook,
        )
        DhPrimaryButton(stringResource(R.string.import_pick_file), onPick)
        DhSecondaryButton(stringResource(R.string.import_template), onTemplate, Modifier.fillMaxWidth())
    }
}

/** Sửa dòng lỗi (US-1.5 AC3 "sửa trực tiếp"): họ tên, ngày sinh, SĐT phụ huynh. */
@Composable
private fun EditRowDialog(row: ImportRow, onDismiss: () -> Unit, onSave: (ImportRow) -> Unit) {
    var name by rememberSaveable { mutableStateOf(row.fullName) }
    var dob by rememberSaveable { mutableStateOf(row.dob.orEmpty()) }
    var phone by rememberSaveable { mutableStateOf(row.guardianPhone.orEmpty()) }
    DhDialog(onDismiss, buttons = {
        DhDialogButtons(stringResource(R.string.import_edit_cancel), onDismiss, stringResource(R.string.import_edit_save), {
            onSave(row.copy(fullName = name.trim(), dob = dob.trim().ifEmpty { null }, guardianPhone = phone.trim().ifEmpty { null }))
        })
    }) {
        Text(stringResource(R.string.import_edit_title, row.row), style = TeachHubText.h3)
        DhTextField(name, { name = it.take(120) }, label = stringResource(R.string.onboarding_student_name))
        DhTextField(dob, { dob = it.take(20) }, label = stringResource(R.string.import_field_dob), placeholder = "dd/mm/yyyy")
        DhTextField(phone, { phone = it.take(20) }, label = stringResource(R.string.onboarding_guardian_phone), placeholder = "09xx xxx xxx")
    }
}

/** Đọc tối đa [MAX_FILE_BYTES]; lớn hơn thì `null` (báo "không đọc được"). */
private fun readLimited(input: java.io.InputStream): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) return out.toByteArray()
        if (out.size() + n > MAX_FILE_BYTES) return null
        out.write(buf, 0, n)
    }
}

private fun displayName(context: android.content.Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
