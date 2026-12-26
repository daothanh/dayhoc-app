package vn.dayhoc.app.core.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhChevron
import vn.dayhoc.app.core.designsystem.DhListGroup
import vn.dayhoc.app.core.designsystem.DhListRow
import vn.dayhoc.app.core.designsystem.DhSectionLabel
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhTextButton
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/** Khối "Tài khoản": Đăng xuất, Xóa tài khoản. Dùng ở không gian của mọi vai trò (Figma M01, M02). */
@Composable
fun AccountSection(onLogout: suspend () -> Unit, onDelete: () -> Unit) {
    WithLogout(onLogout) { busy, logout ->
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.spacingControl)) {
            DhSectionLabel(stringResource(R.string.account_section))
            DhListGroup {
                DhListRow(
                    stringResource(R.string.logout),
                    onClick = if (busy) null else logout,
                    subtitle = LocalAccountEmail.current,
                    trailing = { if (busy) DhSpinner(small = true) else DhChevron() },
                )
                DhListRow(
                    stringResource(R.string.delete_account),
                    onClick = if (busy) null else onDelete,
                    subtitle = stringResource(R.string.delete_account_hint),
                    trailing = { DhChevron() },
                )
            }
        }
    }
}

/** Bản hai nút chữ cạnh nhau, chật thì xuống hàng, cho màn chưa vào không gian nào (Figma M03, P01a). */
@Composable
fun AccountTextButtons(onLogout: suspend () -> Unit, onDelete: () -> Unit) {
    WithLogout(onLogout) { busy, logout ->
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl, Alignment.CenterHorizontally)) {
            DhTextButton(stringResource(R.string.logout), logout, enabled = !busy)
            DhTextButton(stringResource(R.string.delete_account), onDelete, enabled = !busy)
        }
    }
}

@Composable
private fun WithLogout(onLogout: suspend () -> Unit, content: @Composable (busy: Boolean, logout: () -> Unit) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    content(busy) {
        if (!busy) {
            busy = true
            scope.launch {
                onLogout()
                // Có hộp thoại "còn buổi chưa đồng bộ" thì chưa đăng xuất: trả nút về bình thường.
                busy = false
            }
        }
    }
}
