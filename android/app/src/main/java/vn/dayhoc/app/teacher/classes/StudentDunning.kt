package vn.dayhoc.app.teacher.classes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhSwitch
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

// Công tắc nhắc nợ của một em, áp cho mọi lớp đang học: dùng chung ở T07 (V05) và T11d (V23).

/** Lần bật/tắt vừa gửi. [gone]: lớp trả 409, 404 (em vừa rời lớp). [clean]: mọi lớp đều báo đã lưu. */
data class DunningChange(val on: Boolean, val targets: Set<String>, val gone: Set<String> = emptySet(), val clean: Boolean = true)

sealed interface DunningOutcome {
    data object Done : DunningOutcome
    data object Failed : DunningOutcome

    /** Còn lớp chưa theo. */
    data class Partial(val classes: List<ReceivableEnrollmentDto>) : DunningOutcome
}

/** Kết luận theo trạng thái server sau khi tải lại, không theo từng phản hồi. */
fun dunningOutcome(change: DunningChange, d: StudentReceivableHistoryDto): DunningOutcome {
    val left = d.enrollments.filter { it.dunningEnabled != change.on && it.enrollmentId !in change.gone }
    return when {
        left.isEmpty() -> if (d.enrollments.isEmpty() || d.dunningEnabled == change.on) DunningOutcome.Done else DunningOutcome.Failed
        left.map { it.enrollmentId }.containsAll(change.targets - change.gone) -> DunningOutcome.Failed
        else -> DunningOutcome.Partial(left)
    }
}

/** [busy]: đang gửi hoặc đang tải lại để kết luận. */
data class DunningSwitch(
    val busy: Boolean = false,
    /** Có lớp lỗi mà tải lại cũng lỗi: khóa công tắc tới khi tải được. */
    val unknown: Boolean = false,
    /** Lớp chưa theo lần bật ([on]) hoặc tắt vừa rồi. */
    val unsaved: List<ReceivableEnrollmentDto> = emptyList(),
    val on: Boolean = false,
) {
    /** Lớp phải gọi để về [on]; rỗng = không gửi được lúc này. */
    fun targets(on: Boolean, d: StudentReceivableHistoryDto?) = if (busy || unknown) emptyList() else d?.enrollments.orEmpty().filter { it.dunningEnabled != on }

    fun started(on: Boolean) = copy(busy = true, unsaved = if (this.on == on) unsaved else emptyList(), on = on)

    /** Có dữ liệu mới; [change] `null` = tải lại thường: máy khác vừa đổi nốt lớp còn lại thì banner không còn đúng. */
    fun concluded(change: DunningChange?, outcome: DunningOutcome?, d: StudentReceivableHistoryDto): DunningSwitch = when (outcome) {
        null -> copy(unknown = false, unsaved = unsaved.filter { u -> d.enrollments.any { it.enrollmentId == u.enrollmentId && it.dunningEnabled != on } })
        DunningOutcome.Done -> DunningSwitch()
        // Thử lại vẫn lỗi hết thì giữ banner nêu lớp.
        DunningOutcome.Failed -> copy(busy = false, unknown = false)
        is DunningOutcome.Partial -> DunningSwitch(unsaved = outcome.classes, on = change!!.on)
    }
}

/** Gọi lần lượt từng ghi danh. Mất kết nối hoặc 429 thì dừng: các lớp sau cũng sẽ lỗi, lần tải lại nói lớp nào còn thiếu. */
suspend fun sendDunning(on: Boolean, targets: List<ReceivableEnrollmentDto>, put: suspend (enrollmentId: String, body: DunningRequest) -> Unit): DunningChange {
    var change = DunningChange(on, targets.map { it.enrollmentId }.toSet())
    for (e in targets) {
        try {
            apiCall { put(e.enrollmentId, DunningRequest(on)) }
        } catch (error: ApiError) {
            val status = (error as? ApiError.Http)?.httpStatus
            change = change.copy(clean = false, gone = if (status == 404 || status == 409) change.gone + e.enrollmentId else change.gone)
            if (error == ApiError.Network || error == ApiError.Timeout || status == 429) break
        }
    }
    return change
}

/** Mọi lớp trong [ids] đã báo lưu [on]. */
fun StudentReceivableHistoryDto.withDunning(ids: Set<String>, on: Boolean): StudentReceivableHistoryDto {
    val list = enrollments.map { if (it.enrollmentId in ids) it.copy(dunningEnabled = on) else it }
    return copy(enrollments = list, dunningEnabled = list.any { it.dunningEnabled })
}

/** Cả hàng là một nút, đổi xong mới kết luận theo server. [locked]: màn đang bận việc khác; [lockedUntil] `yyyy-MM-dd`: đang chờ chuyển lớp (C10). */
@Composable
fun StudentDunningRow(
    d: StudentReceivableHistoryDto,
    dunning: DunningSwitch,
    online: Boolean,
    onChange: (Boolean) -> Unit,
    onReload: () -> Unit,
    locked: Boolean = false,
    reloading: Boolean = false,
    lockedUntil: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val on = d.dunningEnabled
    val title = stringResource(R.string.debt_auto_dunning)
    if (d.enrollments.isEmpty()) {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.SpaceBetween) {
            Text(title, style = TeachHubText.body, color = colors.onSurfaceVariant)
            Text(stringResource(if (on) R.string.debt_auto_dunning_on else R.string.debt_auto_dunning_off), style = TeachHubText.bodyBold, color = colors.onSurface)
        }
        Caption(stringResource(R.string.student_dunning_no_class))
        return
    }
    val enabled = online && !locked && lockedUntil == null && !dunning.busy && !dunning.unknown
    val spoken = stringResource(R.string.student_dunning_a11y, d.studentName)
    val lock = lockedUntil?.let { stringResource(R.string.class_locked_transfer, dayMonth(it)) }
    val spokenState = listOfNotNull(stringResource(if (on) R.string.student_dunning_state_on else R.string.student_dunning_state_off), lock).joinToString(". ")
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .semantics {
                contentDescription = spoken
                stateDescription = spokenState
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.clearAndSetSemantics {}, style = TeachHubText.body, color = colors.onSurface)
            Text(lock ?: stringResource(R.string.student_dunning_sub, d.studentName), Modifier.clearAndSetSemantics {}, style = TeachHubText.caption, color = colors.onSurfaceVariant)
        }
        if (dunning.busy) DhSpinner(small = true) else DhSwitch(on, null, enabled = enabled)
    }
    if (d.tenantDunningEnabled == false) Caption(stringResource(R.string.student_dunning_tenant_off))
    val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (dunning.unknown) {
        DhInfoBanner(
            stringResource(R.string.student_dunning_unknown), null, live,
            actionText = stringResource(R.string.student_dunning_reload), onAction = onReload, warning = true, actionEnabled = !reloading,
        )
    } else if (dunning.unsaved.isNotEmpty() && !dunning.busy) {
        val classes = dunning.unsaved.joinToString(", ") { it.className }
        DhInfoBanner(
            stringResource(if (dunning.on) R.string.student_dunning_partial_on_title else R.string.student_dunning_partial_off_title),
            if (dunning.on) stringResource(R.string.student_dunning_partial_on_body, classes) else stringResource(R.string.student_dunning_partial_off_body, classes, d.studentName),
            live,
            actionText = stringResource(R.string.retry), onAction = { onChange(dunning.on) }, warning = true, actionEnabled = online && !locked && lockedUntil == null,
        )
    }
}

@Composable
private fun Caption(text: String) = Text(text, style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
