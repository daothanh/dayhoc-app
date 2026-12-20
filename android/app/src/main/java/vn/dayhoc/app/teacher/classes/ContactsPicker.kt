package vn.dayhoc.app.teacher.classes

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhCheckbox
import vn.dayhoc.app.core.designsystem.DhPrimaryButton
import vn.dayhoc.app.core.designsystem.DhSpinner
import vn.dayhoc.app.core.designsystem.DhTextField
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.designsystem.TeachHubTokens.Dimens

/** Một liên hệ có số điện thoại; [id] là CONTACT_ID của danh bạ. */
data class PhoneContact(val id: Long, val name: String, val phone: String)

/** Liên hệ có số, mỗi người một số (số mặc định trước), xếp theo tên. Cần quyền READ_CONTACTS. */
suspend fun loadPhoneContacts(context: Context): List<PhoneContact> = withContext(Dispatchers.IO) {
    val projection = arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER)
    val sort = "${Phone.DISPLAY_NAME_PRIMARY} COLLATE LOCALIZED ASC, ${Phone.IS_SUPER_PRIMARY} DESC"
    val out = LinkedHashMap<Long, PhoneContact>()
    runCatching {
        context.contentResolver.query(Phone.CONTENT_URI, projection, null, null, sort)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1)?.trim().orEmpty()
                val phone = c.getString(2)?.trim().orEmpty()
                if (name.isNotEmpty() && phone.isNotEmpty() && id !in out) out[id] = PhoneContact(id, name, phone)
            }
        }
    }
    out.values.toList()
}

/** Chọn nhiều liên hệ (US-1.4 AC2): tìm không dấu, tick từng người, "Thêm n liên hệ". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsPickerSheet(onPicked: (List<PhoneContact>) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val contacts by produceState<List<PhoneContact>?>(null) { value = loadPhoneContacts(context) }
    var query by rememberSaveable { mutableStateOf("") }
    // LinkedHashSet<Long> là Serializable nên lưu được qua xoay màn / process death.
    var selected by rememberSaveable { mutableStateOf(setOf<Long>()) }
    val colors = MaterialTheme.colorScheme

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.9f).navigationBarsPadding()) {
            Column(Modifier.padding(horizontal = Dimens.spacingPage), verticalArrangement = Arrangement.spacedBy(Dimens.spacingContent)) {
                Text(stringResource(R.string.add_student_contacts), style = TeachHubText.h2)
                DhTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = null,
                    placeholder = stringResource(R.string.contacts_search),
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val all = contacts
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    all == null -> DhSpinner(Modifier.align(Alignment.Center))
                    all.isEmpty() -> Text(
                        stringResource(R.string.contacts_empty),
                        style = TeachHubText.body,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).padding(Dimens.spacingPage),
                    )
                    else -> {
                        val q = fold(query.trim())
                        val shown = if (q.isEmpty()) all else all.filter { fold(it.name).contains(q) || it.phone.filter(Char::isDigit).contains(q) }
                        LazyColumn(Modifier.fillMaxWidth()) {
                            items(shown, key = { it.id }) { c ->
                                val on = c.id in selected
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .toggleable(on, role = Role.Checkbox) { selected = if (it) selected + c.id else selected - c.id }
                                        .padding(horizontal = Dimens.spacingPage),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Dimens.spacingControl),
                                ) {
                                    DhCheckbox(on, null)
                                    Column {
                                        Text(c.name, style = TeachHubText.bodyBold)
                                        Text(c.phone, style = TeachHubText.caption, color = colors.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            DhPrimaryButton(
                text = stringResource(R.string.contacts_add_selected, selected.size),
                onClick = { onPicked(contacts.orEmpty().filter { it.id in selected }) },
                enabled = selected.isNotEmpty(),
                modifier = Modifier.padding(Dimens.spacingPage),
            )
        }
    }
}
