package vn.dayhoc.app.teacher.plan

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSecondaryButton
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.teacher.fees.Caption
import vn.dayhoc.app.teacher.onboarding.Snack

internal val Polite = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

/** Hộp thoại chạm giới hạn gói (P10–P14). Đặt một lần trong màn có form. */
@Composable
fun PlanLimitDialog(gate: PlanGate) {
    val state by gate.state.collectAsStateWithLifecycle()
    val d = state.dialog ?: return
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) {
        keyboard?.hide()
        focus.clearFocus()
    }
    val res = LocalResources.current
    val text = limitText(d.limit, d.usage) { id, args -> res.getString(id, *args.toTypedArray()) }
    val used = d.usage != null && !d.canTry
    val retry = d.usage == null || d.problem?.let { it != TrialProblem.Changed && it != TrialProblem.InProgress } == true
    DhDialog(gate::dismiss, buttons = {
        Column(Modifier.padding(top = Dimens.spacingInline), verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            DhPrimaryButton(
                stringResource(if (used) R.string.plan_understood else if (retry) R.string.retry else R.string.plan_trial_cta),
                gate::primary,
                loading = d.busy,
                loadingText = stringResource(if (d.usage == null) R.string.retry else R.string.plan_trial_starting),
            )
            if (!used) DhSecondaryButton(stringResource(R.string.plan_later), gate::dismiss, Modifier.fillMaxWidth(), enabled = !d.busy)
        }
    }) {
        Text(text.title, Modifier.semantics { heading() }, style = TeachHubText.h3)
        text.body.forEach { Text(it, style = TeachHubText.body) }
        if (text.archive) {
            DhInfoBanner(stringResource(R.string.plan_limit_archive_title), stringResource(R.string.plan_limit_archive_body), warning = true)
            Text(stringResource(R.string.plan_limit_archive_how), style = TeachHubText.body)
            Caption(stringResource(R.string.class_archive_final))
        }
        when {
            d.usage == null -> DhInfoBanner(stringResource(R.string.plan_problem_unchecked), null, Polite, warning = true)
            used -> Caption(stringResource(R.string.plan_trial_used))
            else -> Caption(stringResource(R.string.plan_limit_trial_note))
        }
        if (d.usage != null) d.problem?.let { TrialProblemBanner(it) }
    }
}

/** Lỗi khi bật dùng thử, dùng ở hộp thoại và màn Gói. */
@Composable
internal fun TrialProblemBanner(problem: TrialProblem) {
    val (title, body) = when (problem) {
        TrialProblem.Unsure -> R.string.plan_problem_unsure to R.string.plan_problem_unsure_body
        TrialProblem.Offline -> R.string.plan_offline_title to R.string.plan_problem_offline_body
        TrialProblem.InProgress -> R.string.plan_problem_in_progress to null
        TrialProblem.Changed -> R.string.plan_problem_changed to null
        TrialProblem.RateLimited -> R.string.invite_rate_limited to null
        TrialProblem.Failed -> R.string.plan_problem_failed to null
    }
    DhInfoBanner(stringResource(title), body?.let { stringResource(it) }, Polite, warning = problem != TrialProblem.InProgress)
}

/** Thứ đang lưu, cho dòng "Đang lưu…" và câu báo lưu xong. */
enum class SaveSubject(@StringRes val saving: Int, @StringRes val saved: Int) {
    Class(R.string.plan_note_saving_class, R.string.plan_saved_class),
    Student(R.string.plan_note_saving_student, R.string.plan_saved_student),
    Import(R.string.plan_note_saving_import, R.string.plan_saved_import),
    Return(R.string.plan_note_saving_return, R.string.plan_saved_return),
}

/** Dòng báo ngay trên nút lưu (P15, P16). [button]: chữ trên nút lưu; [savedCount], [left] chỉ có khi thêm nhiều em. */
@Composable
fun PlanNoteLine(note: SaveNote?, subject: SaveSubject, button: String, modifier: Modifier = Modifier, savedCount: Int = 0, left: Int = 0) {
    if (note == null) return
    val text = when (note) {
        SaveNote.Later -> if (savedCount > 0) stringResource(R.string.plan_note_stopped, savedCount, left) else stringResource(R.string.plan_note_later)
        SaveNote.LaterUnsure -> stringResource(R.string.plan_note_later_unsure, button)
        SaveNote.Saving -> stringResource(subject.saving)
        is SaveNote.Rejected -> stringResource(R.string.plan_note_rejected, note.reason.string())
        is SaveNote.ClassPartly -> stringResource(R.string.plan_note_class_partly, note.reason.string())
        SaveNote.Unsure -> stringResource(R.string.plan_note_unsure)
        SaveNote.Partly -> stringResource(R.string.plan_note_partly, savedCount, left)
    }
    Text(
        text,
        modifier.then(Polite),
        style = TeachHubText.caption,
        color = if (note == SaveNote.Saving) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun Snack.string(): String = text ?: res?.let { stringResource(it, *args.toTypedArray()) }.orEmpty()
