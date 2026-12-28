package vn.dayhoc.app.teacher.grades

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhRadio
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.designsystem.stackedText
import vn.dayhoc.app.core.format.formatDecimal
import vn.dayhoc.app.teacher.attendance.cleanNote

/** [T20c] Chọn điểm, nhận xét đúng cho từng em vừa được sửa ở máy khác (Figma G14, G23, G26). */
@Composable
internal fun GradeConflictScreen(s: GradeEntryUiState, online: Boolean, noParents: Boolean, onChoose: (String, GradePart, Side) -> Unit, onBack: () -> Unit, onSave: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val cells = s.cells.orEmpty().associateBy { it.id }
    val asked = s.conflicts.mapNotNull { c -> cells[c.studentId]?.let { it to c } }.filter { (cell, c) -> liveParts(cell, c).isNotEmpty() }
    Scaffold(
        topBar = { DhAppBar(title = stringResource(R.string.grade_conflict_title), subtitle = s.item.name, onBack = onBack, backDescription = stringResource(R.string.back)) },
        bottomBar = {
            val after = resolved(s.cells.orEmpty(), s.conflicts)
            GradeSaveBar(
                note = when {
                    s.open > 0 -> stringResource(R.string.grade_conflict_open, s.open)
                    s.nothingToSend -> null
                    !online -> stringResource(R.string.grade_entry_offline_edit)
                    else -> unsavedNote(after, noParents, stackedText(), gradeStr())
                },
                label = stringResource(
                    when {
                        s.nothingToSend -> R.string.grade_entry_done
                        willNotify(after) -> R.string.grade_entry_save_notify
                        else -> R.string.grade_entry_save
                    },
                ),
                enabled = s.canSave && (online || s.nothingToSend),
                saving = s.saving,
                onSave = onSave,
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
            item {
                Text("${notSavedText(s)} ${stringResource(R.string.grade_conflict_body)}", style = TeachHubText.body, color = colors.onSurfaceVariant)
            }
            if (s.left.isNotEmpty()) {
                item {
                    val one = s.left.size == 1
                    val body = when {
                        one -> stringResource(if (s.savedBefore > 0) R.string.grade_entry_left_lost_partly else R.string.grade_entry_left_lost)
                        else -> stringResource(if (s.savedBefore > 0) R.string.grade_entry_left_lost_partly_many else R.string.grade_entry_left_lost_many, s.left.joinToString())
                    }
                    DhInfoBanner(leftText(s.left), body, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, warning = true)
                }
            }
            items(asked, key = { it.first.id }) { (cell, c) -> ConflictCard(cell, c) { part, side -> onChoose(cell.id, part, side) } }
        }
    }
}

@Composable
private fun ConflictCard(cell: GradeCell, c: GradeConflict, onChoose: (GradePart, Side) -> Unit) {
    DhCard {
        Text(cell.row.fullName, Modifier.semantics { heading() }, style = TeachHubText.bodyBold, color = MaterialTheme.colorScheme.onSurface)
        liveParts(cell, c).forEachIndexed { i, part ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val score = part == GradePart.Score
            // Giá trị gốc lúc này là giá trị máy khác vừa lưu.
            val theirs = if (score) cell.score?.base?.let(::formatDecimal) else cleanNote(cell.comment?.base)
            val mine = if (score) cell.scoreText.ifBlank { null } else cleanNote(cell.commentText)
            Column(Modifier.selectableGroup()) {
                Choice(if (score) R.string.grade_conflict_score_theirs else R.string.grade_conflict_comment_theirs, theirs, score, c.choices[part] == Side.Theirs) { onChoose(part, Side.Theirs) }
                Choice(if (score) R.string.grade_conflict_score_mine else R.string.grade_conflict_comment_mine, mine, score, c.choices[part] == Side.Mine) { onChoose(part, Side.Mine) }
            }
        }
    }
}

@Composable
private fun Choice(label: Int, value: String?, score: Boolean, selected: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected, role = Role.RadioButton, onClick = onSelect).padding(horizontal = Dimens.spacingContent, vertical = Dimens.spacingInline),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.spacingPageLarge),
    ) {
        DhRadio(selected)
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), style = TeachHubText.caption, color = colors.onSurfaceVariant)
            Text(
                value ?: stringResource(if (score) R.string.grade_entry_no_average else R.string.grade_conflict_no_comment),
                style = if (score) TeachHubText.bodyBold else TeachHubText.body,
                color = colors.onSurface,
            )
        }
    }
}
