package vn.dayhoc.app.teacher.plan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSkeletonBar
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.stackedText
import vn.dayhoc.app.teacher.fees.Caption

private val HM = DateTimeFormatter.ofPattern("HH:mm")
private val DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy")

/** [T14] Gói của bạn (P01–P09). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanScreen(vm: PlanViewModel, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    s.started?.let { days ->
        val text = stringResource(R.string.plan_trial_done, days)
        LaunchedEffect(days) {
            snackbar.showSnackbar(text)
            vm.startedShown()
        }
    }
    Scaffold(
        topBar = { DhAppBar(title = stringResource(R.string.plan_title), onBack = onBack, backDescription = stringResource(R.string.back)) },
        bottomBar = {
            if (s.plan?.canTry == true) {
                DhBottomActionBar {
                    Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                        s.problem?.let { TrialProblemBanner(it) } ?: Caption(stringResource(R.string.plan_trial_note))
                        DhPrimaryButton(
                            stringResource(if (s.problem == null || s.problem == TrialProblem.Changed) R.string.plan_trial_cta else R.string.retry),
                            vm::startTrial,
                            loading = s.starting,
                            loadingText = stringResource(R.string.plan_trial_starting),
                        )
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(s.refreshing, vm::refresh, Modifier.fillMaxSize().padding(padding)) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.spacingPage),
                verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
            ) {
                val plan = s.plan
                when {
                    s.error != null -> DhEmptyState(
                        title = stringResource(if (s.error == PlanLoadError.Offline) R.string.plan_offline_title else R.string.more_plan_failed),
                        description = stringResource(if (s.error == PlanLoadError.Offline) R.string.plan_offline_body else R.string.plan_failed_body),
                        actionText = stringResource(R.string.retry),
                        onAction = vm::refresh,
                        illustration = DhIllustrationType.Error,
                    )
                    plan == null -> Loading()
                    else -> {
                        // Gói đổi mà không còn thử được: không có thanh dưới, vẫn phải báo.
                        if (!plan.canTry) s.problem?.let { TrialProblemBanner(it) }
                        Plan(plan)
                    }
                }
            }
        }
    }
}

@Composable
private fun Loading() {
    DhCard {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
            DhSkeletonBar(180.dp, 24.dp)
            DhSkeletonBar(null, 12.dp)
        }
    }
    repeat(2) {
        DhSkeletonBar(140.dp, 12.dp)
        DhSkeletonBar(null, 48.dp)
    }
}

@Composable
private fun Plan(p: PlanView) {
    val trial = p.kind == PlanKind.Trial
    if (p.soon) {
        DhInfoBanner(
            stringResource(if (trial) R.string.plan_soon_trial else R.string.plan_soon_pro, p.daysLeft ?: 0),
            stringResource(R.string.plan_after_kept),
            warning = true,
        )
    }
    PlanCard(p)
    DhSectionLabel(stringResource(R.string.plan_usage_section))
    DhListGroup {
        UsageRow(
            stringResource(R.string.plan_usage_classes), p.classes, p.maxClasses, stringResource(R.string.plan_spoken_classes, p.classes),
            if (p.readOnlyClasses > 0) stringResource(R.string.plan_usage_read_only, p.classes - p.readOnlyClasses, p.readOnlyClasses) else null,
        )
        UsageRow(
            stringResource(R.string.plan_usage_students), p.students, p.maxStudents, stringResource(R.string.plan_spoken_students, p.students),
            if (p.maxStudents != null && p.students >= p.maxStudents) stringResource(R.string.plan_usage_students_full) else null,
        )
    }
    if (p.kind == PlanKind.Free || p.canTry) {
        DhSectionLabel(stringResource(R.string.plan_benefits))
        DhListGroup {
            DhListRow(stringResource(R.string.plan_benefit_classes))
            DhListRow(stringResource(R.string.plan_benefit_students))
        }
    }
    val afterFree = if (p.kind == PlanKind.Free && p.canTry) p.maxClasses?.let { stringResource(R.string.plan_after_free, it) } else null
    val after = afterFree ?: if (trial && !p.soon) stringResource(R.string.plan_after) else null
    if (after != null) {
        DhSectionLabel(stringResource(R.string.plan_after_section))
        DhCard {
            Text(stringResource(R.string.plan_kept), style = TeachHubText.bodyBold)
            Text(after, style = TeachHubText.body)
        }
    }
    if (p.readOnlyClasses > 0) {
        DhCard {
            Text(stringResource(R.string.plan_ro_title), Modifier.semantics { heading() }, style = TeachHubText.bodyBold)
            Text(stringResource(R.string.plan_ro_body), style = TeachHubText.body)
            Caption(stringResource(R.string.plan_ro_fee))
        }
    } else if (p.soon) {
        Caption(stringResource(R.string.plan_ro_fee))
    }
    if (p.soon) {
        Caption(stringResource(R.string.plan_no_sale))
    } else if (!p.isPro && !p.canTry) {
        Caption(stringResource(R.string.plan_trial_used))
    }
}

@Composable
private fun PlanCard(p: PlanView) {
    val time = p.endsAt?.let(HM::format)
    val date = p.endsAt?.let(DMY::format)
    val title = when (p.kind) {
        PlanKind.Free -> R.string.more_plan_free
        PlanKind.Trial -> R.string.plan_trial
        PlanKind.Pro -> R.string.more_plan_pro
        PlanKind.Expired -> R.string.plan_expired
    }
    // Thiếu số hoặc ngày thì bỏ câu, không đoán.
    val ends = when {
        time == null || date == null -> null
        p.isPro && p.daysLeft != null -> stringResource(R.string.plan_left_until, p.daysLeft, time, date)
        p.kind == PlanKind.Expired -> stringResource(R.string.plan_ended, time, date)
        else -> null
    }
    val limits = if (p.isPro || p.maxClasses == null || p.maxStudents == null) {
        null
    } else {
        stringResource(if (p.kind == PlanKind.Expired) R.string.plan_expired_limits else R.string.plan_free_limits, p.maxClasses, p.maxStudents)
    }
    DhCard {
        Text(stringResource(title), Modifier.semantics { heading() }, style = TeachHubText.h1, color = MaterialTheme.colorScheme.onSurface)
        listOfNotNull(ends, limits).forEach { Text(it, style = TeachHubText.body, color = MaterialTheme.colorScheme.onSurface) }
    }
}

@Composable
private fun UsageRow(title: String, used: Int, max: Int?, spokenUsed: String, note: String?) {
    val unlimited = stringResource(R.string.plan_unlimited)
    val subtitle = note ?: unlimited.takeIf { max == null }
    val spokenLimit = max?.let { stringResource(R.string.plan_spoken_limit, it) }
    val value = @Composable {
        Text(if (max == null) "$used" else "$used/$max", style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
    }
    val stacked = stackedText()
    // Đọc "5 lớp, giới hạn 3" thay cho "5/3".
    val spoken = listOfNotNull(title, spokenUsed, spokenLimit, subtitle).joinToString(", ")
    DhListRow(
        title,
        Modifier.clearAndSetSemantics { contentDescription = spoken },
        subtitle = subtitle,
        below = value.takeIf { stacked },
        trailing = value.takeIf { !stacked },
    )
}
