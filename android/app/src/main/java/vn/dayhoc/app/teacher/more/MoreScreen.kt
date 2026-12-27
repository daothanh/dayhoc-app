package vn.dayhoc.app.teacher.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.BuildConfig
import vn.dayhoc.app.R
import vn.dayhoc.app.core.DayHocLinks
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSkeletonBar
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.session.AccountSection
import vn.dayhoc.app.teacher.compliance.TaxLevel
import vn.dayhoc.app.teacher.compliance.level
import vn.dayhoc.app.teacher.compliance.shortVnd
import vn.dayhoc.app.teacher.payout.bankTitle
import vn.dayhoc.app.teacher.payout.maskedNumber
import vn.dayhoc.app.teacher.payout.maskedSpoken
import vn.dayhoc.app.teacher.plan.PlanKind
import vn.dayhoc.app.teacher.plan.PlanView
import vn.dayhoc.app.teacher.settings.quietRange

private val DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy")

/** [T15] Tab Thêm (Figma M01): chỉ mục chạy được. */
@Composable
fun MoreContent(
    vm: MoreViewModel,
    onPlan: () -> Unit,
    onPayout: () -> Unit,
    onDunning: () -> Unit,
    onQuietHours: () -> Unit,
    onCompliance: () -> Unit,
    onLogout: suspend () -> Unit,
    onDeleteAccount: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.spacingPage).padding(bottom = DhBottomNavHeight),
        verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        Block(stringResource(R.string.more_plan_section)) { PlanRow(state, onPlan) }
        Block(stringResource(R.string.nav_fees)) {
            PayoutAccountRow(state.payout, onPayout)
            SettingLine(stringResource(R.string.debt_auto_dunning), state.dunning, onDunning) {
                if (it.enabled) stringResource(R.string.more_dunning_on, it.offsetsDays.size) else stringResource(R.string.debt_auto_dunning_off)
            }
            DhListRow(
                stringResource(R.string.tax_title),
                subtitle = state.tax?.let { stringResource(if (it.level == TaxLevel.Exceeded) R.string.more_tax_reached else R.string.more_tax_near, shortVnd(it.thresholdAmount)) },
                onClick = onCompliance,
                trailing = { DhChevron() },
            )
        }
        Block(stringResource(R.string.notif_title)) {
            SettingLine(stringResource(R.string.quiet_title), state.quiet, onQuietHours) { quietRange(it) }
        }
        Block(stringResource(R.string.more_about_section)) {
            DhListRow(stringResource(R.string.login_terms_link_terms), onClick = { uri.open(DayHocLinks.TERMS) }, trailing = { DhChevron() })
            DhListRow(stringResource(R.string.login_terms_link_privacy), onClick = { uri.open(DayHocLinks.PRIVACY) }, trailing = { DhChevron() })
            DhListRow(stringResource(R.string.more_version), Modifier.semantics(mergeDescendants = true) {}, trailing = { Value("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})") })
        }
        AccountSection(onLogout, onDeleteAccount)
    }
}

@Composable
private fun Block(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
        DhSectionLabel(title)
        DhListGroup { content() }
    }
}

@Composable
private fun PlanRow(state: MoreUiState, onOpen: () -> Unit) {
    val plan = state.plan
    if (plan == null && !state.failed) return LoadingRow(stringResource(R.string.plan_title))
    val title = stringResource(
        when (plan?.kind) {
            null -> R.string.plan_title
            PlanKind.Free -> R.string.more_plan_free
            PlanKind.Pro -> R.string.more_plan_pro
            PlanKind.Trial -> R.string.more_plan_trial
            PlanKind.Expired -> R.string.plan_expired
        },
    )
    val subtitle = if (plan == null) stringResource(R.string.more_plan_failed) else planLine(plan)
    val days = plan?.takeIf { it.isPro }?.daysLeft?.let { stringResource(R.string.more_plan_days_left, it) }
    DhListRow(
        title,
        // Một nút, đọc cả dòng một lần.
        Modifier.clearAndSetSemantics {
            contentDescription = listOfNotNull(title, subtitle, days).joinToString(", ")
            role = Role.Button
            onClick { onOpen(); true }
        },
        subtitle = subtitle,
        onClick = onOpen,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
                days?.let { Value(it) }
                DhChevron()
            }
        },
    )
}

@Composable
private fun planLine(plan: PlanView): String? {
    val date = plan.endsAt?.let(DMY::format)
    return when {
        plan.kind == PlanKind.Free -> if (plan.canTry) stringResource(R.string.more_plan_can_try) else null
        plan.kind == PlanKind.Expired && plan.readOnlyClasses > 0 -> stringResource(R.string.more_plan_read_only, plan.readOnlyClasses)
        date == null -> null
        plan.kind == PlanKind.Expired -> stringResource(R.string.more_plan_ended, date)
        else -> stringResource(if (plan.soon) R.string.more_plan_soon else R.string.more_plan_until, date)
    }
}

@Composable
private fun LoadingRow(title: String) = Column(Modifier.padding(Dimens.spacingContent), verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
    Text(title, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface)
    DhSkeletonBar(140.dp, 9.dp)
}

/** Lỗi thì bỏ phụ đề, dòng vẫn mở được. */
@Composable
private fun <T> SettingLine(title: String, row: SettingRow<T>, onOpen: () -> Unit, subtitle: @Composable (T) -> String) {
    if (row == SettingRow.Loading) return LoadingRow(title)
    DhListRow(title, subtitle = (row as? SettingRow.Loaded)?.let { subtitle(it.value) }, onClick = onOpen, trailing = { DhChevron() })
}

/** Lỗi thì bỏ phụ đề, dòng vẫn mở được T17. */
@Composable
private fun PayoutAccountRow(row: PayoutRow, onOpen: () -> Unit) {
    val title = stringResource(R.string.payout_title)
    if (row == PayoutRow.Loading) return LoadingRow(title)
    val bank = (row as? PayoutRow.Primary)?.let { bankTitle(it.bank, it.bin) }
    val missing = stringResource(R.string.payout_missing)
    val spoken = listOfNotNull(title, bank, (row as? PayoutRow.Primary)?.let { maskedSpoken(it.last4) }, missing.takeIf { row == PayoutRow.Missing }).joinToString(", ")
    DhListRow(
        title,
        Modifier.clearAndSetSemantics {
            contentDescription = spoken
            role = Role.Button
            onClick { onOpen(); true }
        },
        subtitle = if (row is PayoutRow.Primary) "$bank · ${maskedNumber(row.last4)}" else missing.takeIf { row == PayoutRow.Missing },
        onClick = onOpen,
        trailing = { DhChevron() },
    )
}

@Composable
private fun Value(text: String) = Text(text, style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)

/** Máy không có trình duyệt thì bỏ qua, không làm sập app. */
private fun UriHandler.open(url: String) {
    runCatching { openUri(url) }
}
