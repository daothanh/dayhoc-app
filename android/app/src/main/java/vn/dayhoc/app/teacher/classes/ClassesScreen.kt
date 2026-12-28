package vn.dayhoc.app.teacher.classes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhBottomActionBar
import vn.dayhoc.app.core.designsystem.DhBottomNavHeight
import vn.dayhoc.app.core.designsystem.DhCard
import vn.dayhoc.app.core.designsystem.DhCardStyle
import vn.dayhoc.app.core.designsystem.DhChip
import vn.dayhoc.app.core.designsystem.DhChipStyle
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSegmented
import vn.dayhoc.app.core.designsystem.DhSkeletonCard
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/**
 * [T06L] Danh sách lớp (Figma I01 đang mở, I02 trống, I03 đã lưu trữ), nội dung tab Lớp.
 * Chạm thẻ lớp đang mở → [T06] Chi tiết lớp; thẻ lớp lưu trữ → sổ điểm chỉ xem. shortcut: chưa có "Khôi phục" vì backend chưa có API bỏ lưu trữ;
 * chưa có banner hết Pro (I04) vì app chưa đọc gói. Làm khi có các màn và API đó.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClassesContent(
    state: ClassesUiState,
    onRefresh: () -> Unit,
    onOpenClass: (String) -> Unit,
    onOpenArchived: (ClassCard) -> Unit,
    onCreate: () -> Unit,
) {
    var filter by rememberSaveable { mutableIntStateOf(0) }
    when {
        state.failed -> DhEmptyState(
            title = stringResource(R.string.today_load_failed),
            description = null,
            actionText = stringResource(R.string.today_retry),
            onAction = onRefresh,
        )
        state.loading -> Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
            repeat(3) { DhSkeletonCard() }
        }
        state.activeTotal == 0 && state.archivedTotal == 0 -> PullToRefreshBox(state.refreshing, onRefresh, Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Box(Modifier.fillParentMaxSize().padding(bottom = DhBottomNavHeight), Alignment.Center) {
                        DhEmptyState(
                            title = stringResource(R.string.classes_empty_title),
                            description = stringResource(R.string.classes_empty_body),
                            actionText = stringResource(R.string.classes_empty_action),
                            onAction = onCreate,
                            illustration = DhIllustrationType.Notebook,
                        )
                    }
                }
            }
        }
        else -> Column(Modifier.fillMaxSize()) {
            val archived = filter == 1
            PullToRefreshBox(state.refreshing, onRefresh, Modifier.weight(1f)) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(Dimens.spacingPage),
                    verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent),
                ) {
                    item {
                        DhSegmented(
                            listOf(
                                stringResource(R.string.classes_filter_active, state.activeTotal),
                                stringResource(R.string.classes_filter_archived, state.archivedTotal),
                            ),
                            filter,
                            { filter = it },
                        )
                    }
                    if (archived) {
                        item {
                            Text(stringResource(R.string.classes_archived_caption), style = TeachHubText.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (!archived && state.active.isEmpty()) {
                        item {
                            DhEmptyState(
                                title = stringResource(R.string.classes_no_active_title),
                                description = stringResource(R.string.classes_no_active_body),
                                actionText = null,
                                onAction = {},
                                illustration = DhIllustrationType.Notebook,
                            )
                        }
                    }
                    items(if (archived) state.archived else state.active, key = { it.id }) { c -> ClassCardView(c, archived) { if (archived) onOpenArchived(c) else onOpenClass(c.id) } }
                }
            }
            if (!archived) {
                DhBottomActionBar(Modifier.padding(bottom = DhBottomNavHeight)) {
                    DhPrimaryButton(stringResource(R.string.classes_create), onCreate)
                }
            } else {
                Box(Modifier.padding(bottom = DhBottomNavHeight))
            }
        }
    }
}

@Composable
private fun ClassCardView(c: ClassCard, archived: Boolean, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    DhCard(style = if (archived) DhCardStyle.Muted else DhCardStyle.Default, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            Text(c.name, Modifier.weight(1f), style = TeachHubText.h3, color = if (archived) muted else MaterialTheme.colorScheme.onSurface)
            if (archived) {
                DhChip(stringResource(R.string.classes_archived_tag), style = DhChipStyle.Dashed)
            } else {
                val size = if (c.capacity != null) {
                    stringResource(R.string.classes_size_of, c.enrolled, c.capacity)
                } else {
                    stringResource(R.string.classes_size, c.enrolled)
                }
                DhChip(size, style = if (c.full) DhChipStyle.Warning else DhChipStyle.Outline)
            }
        }
        val mode = stringResource(if (c.online) R.string.classes_mode_online else R.string.classes_mode_offline)
        Text(stringResource(R.string.classes_info, c.subject, c.grade, mode), style = TeachHubText.body, color = muted)
        c.schedule?.let { Text(it, style = TeachHubText.caption, color = muted) }
    }
}
