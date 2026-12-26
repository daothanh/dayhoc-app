package vn.dayhoc.app.teacher.payout

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DiscardPrompt
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.core.billing.bankShortName
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhConfirmDialog
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIconButton
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.otp.OtpForm
import vn.dayhoc.app.core.otp.OtpUiState

private val Polite = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/** "•••• 5678". */
@Composable
fun maskedNumber(last4: String): String = stringResource(R.string.payout_masked, last4)

@Composable
fun maskedSpoken(last4: String): String = stringResource(R.string.payout_masked_spoken, spellDigits(last4))

/** Tên ngắn; BIN lạ hoặc chưa tải được danh mục thì "Mã ngân hàng {BIN}". */
@Composable
fun bankTitle(name: String?, bin: String): String = name ?: stringResource(R.string.payout_unknown_bank, bin)

@Composable
private fun PayoutUiState.bankOf(bin: String): String = bankTitle(bankShortName(banks, bin), bin)

/** [T17] Tài khoản nhận tiền (Figma M11…M17): danh sách, thêm, sửa, xem lại, nhập mã trong một màn để giữ nội dung khi lùi. [onClose] nhận `true` khi mở thẳng màn thêm và vừa thêm xong. */
@Composable
fun PayoutScreen(vm: PayoutViewModel, onClose: (added: Boolean) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val otp by vm.otp.state.collectAsStateWithLifecycle()
    UnsavedChanges.Report(vm.hasUnsavedChanges(), saving = state.submitting, if (vm.resultUnknown()) DiscardPrompt.Sent else DiscardPrompt.Payout)
    val snackbar = remember { SnackbarHostState() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val numberFocus = remember { FocusRequester() }
    val nameFocus = remember { FocusRequester() }
    val back: () -> Unit = { if (!vm.back()) onClose(false) }
    BackHandler(onBack = back)
    LaunchedEffect(state.step) { scroll.scrollTo(0) }
    LaunchedEffect(state.closed) { state.closed?.let(onClose) }
    state.message?.let { m ->
        val text = stringResource(messageText(m))
        LaunchedEffect(m) {
            snackbar.showSnackbar(text)
            vm.messageShown()
        }
    }
    val submit: () -> Unit = {
        when (vm.submitForm()) {
            PayoutField.Bank -> {
                focusManager.clearFocus()
                scope.launch { scroll.animateScrollTo(0) }
            }
            PayoutField.Number -> numberFocus.requestFocus()
            PayoutField.Name -> nameFocus.requestFocus()
            null -> Unit
        }
    }

    Scaffold(
        topBar = {
            DhAppBar(
                title = stringResource(
                    when (state.step) {
                        PayoutStep.List -> R.string.payout_title
                        PayoutStep.Form -> if (state.editing == null) R.string.payout_add_title else R.string.payout_edit_title
                        PayoutStep.Review -> R.string.payout_review
                        PayoutStep.Code -> R.string.payout_code_title
                    },
                ),
                onBack = back,
                backDescription = stringResource(R.string.back),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            when (state.step) {
                PayoutStep.List -> ListActions(state, vm::openAdd)
                PayoutStep.Form -> FormActions(state, submit)
                PayoutStep.Review -> ReviewActions(vm::confirmReview, back)
                PayoutStep.Code -> CodeActions(state, otp, vm::submitCode)
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(if (state.step == PayoutStep.List) Dimens.spacingContent else Dimens.spacingPage),
        ) {
            when (state.step) {
                PayoutStep.List -> AccountList(state, vm)
                PayoutStep.Form -> Form(state, vm, numberFocus, nameFocus, submit)
                PayoutStep.Review -> Review(state)
                PayoutStep.Code -> Code(state, otp, vm)
            }
        }
    }
    Dialogs(state, vm)
}

private fun messageText(m: PayoutMessage): Int = when (m) {
    PayoutMessage.Added -> R.string.payout_added
    PayoutMessage.Saved -> R.string.payout_saved
    PayoutMessage.PrimaryChanged -> R.string.payout_primary_changed
    PayoutMessage.Deleted -> R.string.payout_deleted
    PayoutMessage.Gone -> R.string.payout_gone
    PayoutMessage.LimitReached -> R.string.payout_full
    PayoutMessage.ListChanged -> R.string.payout_list_changed
    PayoutMessage.DeleteUnknown -> R.string.payout_delete_unknown
    PayoutMessage.LoadFailed -> R.string.payout_load_failed
    PayoutMessage.NotSent -> R.string.payout_not_sent
    PayoutMessage.Rate -> R.string.fees_error_rate
    PayoutMessage.Failed -> R.string.payout_failed
}

// --- M11, M12 ---

@Composable
private fun AccountList(state: PayoutUiState, vm: PayoutViewModel) {
    val items = state.items
    when {
        state.failed -> DhEmptyState(
            title = stringResource(R.string.payout_load_failed),
            description = stringResource(R.string.payout_load_failed_body),
            actionText = stringResource(R.string.retry),
            onAction = vm::load,
            illustration = DhIllustrationType.Error,
        )
        items == null -> repeat(3) { DhSkeletonRow() }
        items.isEmpty() -> DhEmptyState(
            title = stringResource(R.string.payout_empty_title),
            description = stringResource(R.string.payout_empty_body),
            actionText = stringResource(R.string.payout_add),
            onAction = vm::openAdd,
            illustration = DhIllustrationType.Wallet,
        )
        else -> {
            items.firstOrNull { it.id == state.savedBefore }?.let {
                DhInfoBanner(stringResource(R.string.payout_saved_before_title, last4(it.accountNoMasked)), stringResource(R.string.payout_saved_before_body), Polite)
            }
            DhListGroup { items.forEach { AccountRow(state, it) { vm.openAccount(it) } } }
            DhInfoBanner(stringResource(R.string.payout_banner_title), stringResource(R.string.payout_banner_body))
        }
    }
}

@Composable
private fun AccountRow(state: PayoutUiState, account: PayoutAccountDto, onOpen: () -> Unit) {
    val bank = state.bankOf(account.bankBin)
    val spoken = listOfNotNull(
        bank,
        if (account.isPrimary) stringResource(R.string.payout_primary_spoken) else null,
        account.accountName,
        maskedSpoken(last4(account.accountNoMasked)),
    ).joinToString(", ")
    DhListRow(
        bank,
        Modifier.clearAndSetSemantics {
            contentDescription = spoken
            role = Role.Button
            onClick { onOpen(); true }
        },
        subtitle = "${account.accountName} · ${maskedNumber(last4(account.accountNoMasked))}",
        onClick = onOpen,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                if (account.isPrimary) DhChip(stringResource(R.string.payout_primary), style = DhChipStyle.Filled)
                DhChevron()
            }
        },
    )
}

@Composable
private fun ListActions(state: PayoutUiState, onAdd: () -> Unit) {
    val count = state.items?.size ?: return
    if (count == 0) return
    val full = count >= MAX_PAYOUT_ACCOUNTS
    DhBottomActionBar {
        CenterNote(if (full) stringResource(R.string.payout_full) else stringResource(R.string.payout_count, count, MAX_PAYOUT_ACCOUNTS))
        DhPrimaryButton(stringResource(R.string.payout_add), onAdd, enabled = !full)
    }
}

// --- M13, M16 ---

/** Chỉ đổi cách hiện, mỗi ký tự vẫn một ký tự: bộ gõ Telex không bị ngắt giữa chừng. */
private val BankNameTransformation = VisualTransformation { text ->
    TransformedText(AnnotatedString(text.text.map(::plainUpper).joinToString("")), OffsetMapping.Identity)
}

@Composable
private fun Form(state: PayoutUiState, vm: PayoutViewModel, numberFocus: FocusRequester, nameFocus: FocusRequester, onDone: () -> Unit) {
    val form = state.form
    val editing = state.editing
    val invalid = if (state.showErrors) invalidFields(form, editing) else emptyList()
    var picking by rememberSaveable { mutableStateOf(false) }
    val bank = form.bankBin?.let { state.bankOf(it) }

    Labeled(stringResource(R.string.payout_bank_label)) {
        val name = stringResource(R.string.payout_bank)
        val placeholder = stringResource(R.string.payout_bank_required)
        val error = placeholder.takeIf { PayoutField.Bank in invalid }
        Box {
            DhTextField(
                value = bank.orEmpty(),
                onValueChange = {},
                label = null,
                placeholder = placeholder,
                supportingText = error,
                isError = error != null,
                readOnly = true,
                trailingIcon = { Icon(painterResource(R.drawable.ic_caret_down), null, Modifier.size(20.dp)) },
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
            )
            // Ô chỉ đọc: lớp phủ nhận chạm để mở danh sách, không bật bàn phím.
            Box(
                Modifier.matchParentSize().clickable(enabled = !state.submitting, role = Role.Button) { picking = true }.semantics {
                    contentDescription = listOfNotNull(name, bank).joinToString(", ")
                    if (error != null) error(error)
                },
            )
        }
    }
    Labeled(stringResource(if (numberRequired(form, editing)) R.string.payout_number_label else R.string.payout_number)) {
        val name = stringResource(R.string.payout_number)
        val wrong = PayoutField.Number in invalid
        DhTextField(
            value = form.accountNo,
            onValueChange = vm::onNumber,
            label = null,
            placeholder = editing?.takeIf { !numberRequired(form, it) }?.let { maskedNumber(last4(it.accountNoMasked)) },
            supportingText = when {
                wrong -> stringResource(R.string.payout_number_invalid)
                editing == null -> null
                numberRequired(form, editing) -> stringResource(R.string.payout_number_again)
                else -> stringResource(R.string.payout_number_keep)
            },
            isError = wrong,
            enabled = !state.submitting,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().focusRequester(numberFocus).semantics { contentDescription = name },
        )
    }
    Labeled(stringResource(R.string.payout_name_label)) {
        val name = stringResource(R.string.payout_name)
        val wrong = PayoutField.Name in invalid
        DhTextField(
            value = form.accountName,
            onValueChange = vm::onName,
            label = null,
            supportingText = stringResource(if (wrong) R.string.payout_name_required else R.string.payout_name_hint),
            isError = wrong,
            enabled = !state.submitting,
            visualTransformation = BankNameTransformation,
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (editing == null || isDirty(form, editing)) onDone() }),
            modifier = Modifier.fillMaxWidth().focusRequester(nameFocus).semantics { contentDescription = name },
        )
    }
    if (editing == null) {
        if (state.items?.isEmpty() == true) Caption(stringResource(R.string.payout_first_note))
    } else {
        DhListGroup {
            if (!editing.isPrimary) {
                DhListRow(
                    stringResource(R.string.payout_make_primary),
                    subtitle = stringResource(R.string.payout_make_primary_hint),
                    onClick = vm::makePrimary,
                    trailing = { DhChevron() },
                )
            }
            DhListRow(stringResource(R.string.payout_delete), onClick = vm::askDelete, trailing = { DhChevron() })
        }
    }
    if (picking) {
        BankSheet(
            state,
            onRetry = vm::retryBanks,
            onPick = {
                vm.onBank(it)
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun Labeled(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingInline)) {
        // Ô bên dưới tự đọc nhãn.
        Text(label, Modifier.clearAndSetSemantics {}, style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
        content()
    }
}

@Composable
private fun FormActions(state: PayoutUiState, onSubmit: () -> Unit) {
    val editing = state.editing
    val target = editing == null || changesTarget(state.form, editing)
    DhBottomActionBar(Modifier.imePadding()) {
        NoticeText(state)
        if (editing != null) CenterNote(stringResource(if (target) R.string.payout_code_note else R.string.payout_name_only_note))
        DhPrimaryButton(
            stringResource(if (target) R.string.payout_review else R.string.payout_save),
            onSubmit,
            enabled = editing == null || isDirty(state.form, editing),
            // Đang tải lại danh sách để hỏi xóa cũng khóa nút, nhưng không phải đang lưu.
            loading = state.submitting && editing != null && isDirty(state.form, editing),
            loadingText = stringResource(R.string.payout_saving),
        )
    }
}

// --- M14 ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BankSheet(state: PayoutUiState, onRetry: () -> Unit, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxHeight(0.9f).navigationBarsPadding().imePadding().padding(horizontal = Dimens.spacingPage),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingPage),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.payout_banks_title), Modifier.weight(1f).semantics { heading() }, style = TeachHubText.h3, color = colors.onSurface)
                DhIconButton(R.drawable.ic_close, stringResource(R.string.payout_banks_close), onDismiss)
            }
            val banks = state.banks
            when {
                banks != null -> {
                    DhTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = null,
                        placeholder = stringResource(R.string.payout_banks_search),
                        leadingIcon = { Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    BankRows(searchBanks(banks, query), query.trim(), state.form.bankBin, onPick)
                }
                state.banksFailed -> DhEmptyState(
                    title = stringResource(R.string.payout_banks_failed),
                    description = stringResource(R.string.payout_load_failed_body),
                    actionText = stringResource(R.string.retry),
                    onAction = onRetry,
                    illustration = DhIllustrationType.Error,
                )
                else -> repeat(6) { DhSkeletonRow() }
            }
        }
    }
}

@Composable
private fun BankRows(shown: List<BankDto>, query: String, selected: String?, onPick: (String) -> Unit) {
    val selectedLabel = stringResource(R.string.payout_banks_selected)
    LazyColumn(Modifier.fillMaxWidth()) {
        items(shown, key = { it.bin }) { bank ->
            val on = bank.bin == selected
            DhListRow(
                bank.shortName.ifBlank { bank.name },
                subtitle = bank.name,
                highlighted = on,
                onClick = { onPick(bank.bin) },
                trailing = if (on) ({ DhChip(selectedLabel, style = DhChipStyle.Filled) }) else null,
            )
        }
        item {
            Column(Modifier.padding(vertical = Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                if (shown.isEmpty() && query.isNotEmpty()) {
                    Text(stringResource(R.string.payout_banks_not_found, query), Polite, style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
                }
                Caption(stringResource(R.string.payout_banks_note))
            }
        }
    }
}

// --- M15 ---

@Composable
private fun Review(state: PayoutUiState) {
    val op = state.op ?: return
    val colors = MaterialTheme.colorScheme
    val makePrimary = op as? PayoutOp.MakePrimary
    val old = (op as? PayoutOp.Edit)?.account
    val bin = makePrimary?.account?.bankBin ?: state.form.bankBin ?: return
    val full = state.banks?.firstOrNull { it.bin == bin }?.name?.takeIf { it.isNotBlank() }
    // Số đang có trên server chỉ biết 4 số cuối.
    val typed = state.form.accountNo.takeIf { makePrimary == null && it.isNotEmpty() }
    val masked = last4((makePrimary?.account ?: old)?.accountNoMasked.orEmpty())

    Text(
        stringResource(if (makePrimary == null) R.string.payout_review_heading else R.string.payout_primary_heading),
        Modifier.semantics { heading() },
        style = TeachHubText.h1,
        color = colors.onSurface,
    )
    DhListGroup {
        Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
            Fact(
                stringResource(R.string.payout_number),
                typed?.let(::groupAccountNo) ?: maskedNumber(masked),
                typed?.let(::spellDigits) ?: maskedSpoken(masked),
                TeachHubText.h1,
            )
            if (old != null) Caption(stringResource(R.string.payout_old_number, masked))
            val bank = listOfNotNull(state.bankOf(bin), full).joinToString(" · ")
            Fact(stringResource(R.string.payout_bank), bank, bank)
            val name = makePrimary?.account?.accountName ?: state.form.accountName
            Fact(stringResource(R.string.payout_name), name, name)
        }
    }
    if (makePrimary == null) {
        DhInfoBanner(stringResource(R.string.payout_warning_title), stringResource(R.string.payout_warning_body), warning = true)
    } else {
        makePrimary.current?.let { Caption(stringResource(R.string.payout_replaces, state.bankOf(it.bankBin), last4(it.accountNoMasked))) }
    }
    Caption(
        stringResource(
            when {
                old?.isPrimary == true -> R.string.payout_is_primary
                makePrimary != null || op is PayoutOp.Add && state.items?.isEmpty() == true -> R.string.payout_will_be_primary
                else -> R.string.payout_not_primary
            },
        ),
    )
    state.email?.let { Caption(stringResource(R.string.payout_code_to, it)) }
}

/** Nhãn nhỏ trên giá trị; TalkBack đọc liền một mục. */
@Composable
private fun Fact(label: String, value: String, spoken: String, style: TextStyle = TeachHubText.bodyBold) {
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "$label, $spoken" }) {
        Caption(label)
        Text(value, style = style, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun ReviewActions(onConfirm: () -> Unit, onEdit: () -> Unit) {
    DhBottomActionBar {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            DhPrimaryButton(stringResource(R.string.payout_review_confirm), onConfirm)
            DhSecondaryButton(stringResource(R.string.payout_review_edit), onEdit, Modifier.fillMaxWidth())
        }
    }
}

// --- Nhập mã (bố cục M08) ---

@Composable
private fun Code(state: PayoutUiState, otp: OtpUiState, vm: PayoutViewModel) {
    val op = state.op ?: return
    val account = when (op) {
        is PayoutOp.Add -> null
        is PayoutOp.Edit -> op.account
        is PayoutOp.MakePrimary -> op.account
        is PayoutOp.Delete -> op.account
    }
    val typing = op is PayoutOp.Add || op is PayoutOp.Edit
    val bin = state.form.bankBin.takeIf { typing } ?: account?.bankBin.orEmpty()
    val digits = state.form.accountNo.takeIf { typing && it.isNotEmpty() } ?: account?.accountNoMasked.orEmpty()
    val spoken = "${state.bankOf(bin)}, ${maskedSpoken(last4(digits))}"
    OtpForm(
        stringResource(
            when (op) {
                is PayoutOp.Add -> R.string.payout_code_add
                is PayoutOp.Edit -> R.string.payout_code_edit
                is PayoutOp.MakePrimary -> R.string.payout_code_primary
                is PayoutOp.Delete -> R.string.payout_code_delete
            },
        ),
        otp,
        busy = state.submitting || state.unknown,
        onCodeChange = vm::onCodeChange,
        onSendCode = vm::resendCode,
        subtitle = {
            Text(
                "${state.bankOf(bin)} · ${maskedNumber(last4(digits))}",
                Modifier.clearAndSetSemantics { contentDescription = spoken },
                style = TeachHubText.bodyBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
    )
}

@Composable
private fun CodeActions(state: PayoutUiState, otp: OtpUiState, onSubmit: () -> Unit) {
    val (label, running) = when (state.op) {
        is PayoutOp.Edit -> R.string.payout_code_edit_action to R.string.payout_saving
        is PayoutOp.MakePrimary -> R.string.payout_code_primary_action to R.string.payout_code_primary_running
        is PayoutOp.Delete -> R.string.payout_code_delete_action to R.string.delete_running
        else -> R.string.payout_add to R.string.payout_adding
    }
    DhBottomActionBar(Modifier.imePadding()) {
        NoticeText(state)
        DhPrimaryButton(
            stringResource(if (state.unknown) R.string.retry else label),
            onSubmit,
            enabled = state.unknown || otp.canSubmit,
            loading = state.submitting,
            loadingText = stringResource(running),
        )
    }
}

@Composable
private fun NoticeText(state: PayoutUiState) {
    // "Không tạo tài khoản trùng", "nội dung đã nhập" chỉ đúng khi thêm hoặc sửa.
    val adding = state.op is PayoutOp.Add
    val typed = adding || state.op is PayoutOp.Edit
    val text = when (state.notice ?: return) {
        PayoutNotice.NotSent -> R.string.payout_not_sent
        PayoutNotice.Rate -> R.string.fees_error_rate
        PayoutNotice.Failed -> R.string.payout_failed
        PayoutNotice.Unknown -> if (adding) R.string.payout_unknown else R.string.payout_unknown_other
        PayoutNotice.CodeUsed -> if (typed) R.string.payout_code_used else R.string.payout_code_used_other
    }
    Text(
        stringResource(text),
        Polite.fillMaxWidth().padding(bottom = Dimens.spacingControl),
        style = TeachHubText.caption,
        color = MaterialTheme.colorScheme.error,
        textAlign = TextAlign.Center,
    )
}

// --- Hộp thoại ---

@Composable
private fun Dialogs(state: PayoutUiState, vm: PayoutViewModel) {
    when (val d = state.dialog) {
        null -> Unit
        is PayoutDialog.Discard -> DhConfirmDialog(
            title = stringResource(R.string.payout_discard_title),
            body = "",
            dismissText = stringResource(R.string.attendance_discard_stay),
            onDismiss = vm::dismissDialog,
            confirmText = stringResource(R.string.payout_discard_confirm),
            onConfirm = vm::confirmDiscard,
        )
        is PayoutDialog.Delete -> {
            val op = d.op
            DhDialog(vm::dismissDialog, buttons = {
                DhDialogButtons(
                    stringResource(R.string.delete_drop_keep),
                    vm::dismissDialog,
                    stringResource(if (op.successor == null) R.string.payout_delete_confirm else R.string.role_continue),
                    vm::confirmDelete,
                    loading = state.submitting,
                    loadingText = stringResource(R.string.delete_running),
                )
            }) {
                val colors = MaterialTheme.colorScheme
                Text(
                    stringResource(if (op.successor == null) R.string.payout_delete_title else R.string.payout_delete_primary_title),
                    Modifier.semantics { heading() },
                    style = TeachHubText.h3,
                    color = colors.onSurface,
                )
                val account = describe(state, op.account)
                Text(
                    if (op.successor == null) stringResource(R.string.payout_delete_body, account)
                    else stringResource(R.string.payout_delete_primary_body, account, describe(state, op.successor)),
                    style = TeachHubText.body,
                    color = colors.onSurface,
                )
                if (op.last) Text(stringResource(R.string.payout_delete_last), style = TeachHubText.body, color = colors.onSurface)
            }
        }
    }
}

@Composable
private fun describe(state: PayoutUiState, a: PayoutAccountDto): String =
    "${state.bankOf(a.bankBin)} · ${a.accountName} · ${maskedNumber(last4(a.accountNoMasked))}"

@Composable
private fun Caption(text: String) = Text(text, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun CenterNote(text: String) = Text(
    text,
    Modifier.fillMaxWidth().padding(bottom = Dimens.spacingControl),
    style = TeachHubText.caption,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = TextAlign.Center,
)
