package vn.dayhoc.app.teacher.grades

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.StateFlow
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhAppBar
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhEmptyState
import vn.dayhoc.app.core.designsystem.DhIllustrationType
import vn.dayhoc.app.core.designsystem.DhInfoBanner
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhOfflineBanner
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSkeletonRow
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens
import vn.dayhoc.app.core.session.LocalTenantZone
import vn.dayhoc.app.teacher.classes.SnackEffect
import vn.dayhoc.app.teacher.classes.Str

/** Tải mỗi khi sổ điểm hiện lên ([visible]) và khi mạng vừa đổi. */
@Composable
internal fun GradeBookLoad(viewModel: GradeBookViewModel, visible: Boolean, online: Boolean) {
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(viewModel, lifecycle, visible, online) {
        if (visible) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.refresh() }
    }
}

/**
 * [T20] Nội dung sổ điểm (Figma G01–G04), đặt trong danh sách cuộn của màn chứa nó. [writable]: lớp còn tạo, sửa được đầu điểm.
 * shortcut: [onOpen] mở form sửa vì chưa có màn nhập điểm; PR T20b cho mở màn đó, kể cả khi lớp chỉ xem, lưu trữ (`null` = dòng không chạm được).
 */
internal fun LazyListScope.gradeBook(s: GradeBookUiState, offline: Boolean, writable: Boolean, onRetry: () -> Unit, onOpen: ((GradeItemDto) -> Unit)?) {
    val items = s.items
    when {
        items == null && s.failed -> item {
            DhEmptyState(
                title = stringResource(if (offline) R.string.today_offline_title else R.string.grades_load_failed),
                description = if (offline) stringResource(R.string.grades_offline_none) else null,
                actionText = stringResource(R.string.retry),
                onAction = onRetry,
                illustration = DhIllustrationType.Notebook,
            )
        }
        items == null -> item {
            Column(Modifier.padding(Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingPage)) { repeat(4) { DhSkeletonRow() } }
        }
        else -> {
            if (offline || s.stale) {
                item {
                    DhOfflineBanner(
                        stringResource(if (offline) R.string.today_offline_title else R.string.saved_stale_title),
                        stringResource(R.string.grades_saved_at, savedAtText(s.loadedAt, LocalTenantZone.current)),
                    )
                }
            }
            if (items.isEmpty()) {
                item {
                    DhEmptyState(
                        title = stringResource(if (writable) R.string.grades_empty_title else R.string.grades_empty_view_only),
                        description = if (writable) stringResource(R.string.grades_empty_body) else null,
                        actionText = null,
                        onAction = {},
                        illustration = DhIllustrationType.Notebook,
                    )
                }
            } else {
                item { Items(items, onOpen) }
            }
        }
    }
}

@Composable
private fun Items(items: List<GradeItemDto>, onOpen: ((GradeItemDto) -> Unit)?) {
    val res = LocalResources.current
    val str: Str = { id, args -> res.getString(id, *args.toTypedArray()) }
    DhListGroup(Modifier.padding(Dimens.spacingPage)) {
        items.forEach { d ->
            DhListRow(
                d.name,
                subtitle = gradeItemSubtitle(d, str),
                onClick = onOpen?.let { { it(d) } },
                trailing = onOpen?.let { { DhChevron() } },
            )
        }
    }
}

/** Sổ điểm của lớp đã lưu trữ (Figma G04): chỉ xem, không có tab. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedGradesScreen(viewModel: GradeBookViewModel, className: String, online: StateFlow<Boolean>, onBack: () -> Unit) {
    val s by viewModel.state.collectAsStateWithLifecycle()
    val hasNetwork by online.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    GradeBookLoad(viewModel, visible = true, hasNetwork)
    SnackEffect(s.snack, snackbar, viewModel::snackShown)
    Scaffold(
        topBar = { DhAppBar(title = className, onBack = onBack, backDescription = stringResource(R.string.back)) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(s.loading && s.items != null, viewModel::refresh, Modifier.fillMaxSize().padding(padding)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Dimens.spacingPage)) {
                item {
                    DhInfoBanner(
                        stringResource(R.string.grades_archived_title),
                        stringResource(R.string.grades_archived_body),
                        Modifier.padding(Dimens.spacingPage),
                    )
                }
                item { DhSectionLabel(stringResource(R.string.grades_section), Modifier.padding(horizontal = Dimens.spacingPage)) }
                gradeBook(s, offline = !hasNetwork || s.offline, writable = false, onRetry = viewModel::refresh, onOpen = null)
            }
        }
    }
}
