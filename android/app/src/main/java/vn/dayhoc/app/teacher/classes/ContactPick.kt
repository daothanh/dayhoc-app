package vn.dayhoc.app.teacher.classes

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsPickerSessionContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Một người vừa chọn trong danh bạ; [phones] là số thô, theo thứ tự của máy. */
data class PickedContact(val name: String, val phones: List<String>)

/** Một dòng kết quả của bộ chọn: người nhiều số thì nhiều dòng cùng [lookupKey]. */
internal data class ContactRow(val lookupKey: String?, val name: String, val phone: String?)

/** Mỗi người một mục; dòng không có khóa thì không đoán là cùng người. */
internal fun groupContacts(rows: List<ContactRow>): List<PickedContact> =
    rows.withIndex().groupBy { (i, r) -> r.lookupKey?.takeIf { it.isNotBlank() } ?: i }.values
        .map { same -> PickedContact(same.first().value.name, same.mapNotNull { it.value.phone }) }

/** Quyền đọc [uri] chỉ là tạm: đọc ngay, một lần. Bộ chọn của Android 17 không nhận điều kiện lọc hay sắp xếp. */
private suspend fun readContacts(resolver: ContentResolver, uri: Uri): List<PickedContact> = withContext(Dispatchers.IO) {
    val projection = arrayOf(Phone.LOOKUP_KEY, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER)
    val cursor = resolver.query(uri, projection, null, null, null) ?: throw IOException("no cursor")
    cursor.use { it.readPickedContacts() }
}

internal fun Cursor.readPickedContacts(): List<PickedContact> {
    val lookup = getColumnIndex(Phone.LOOKUP_KEY).takeIf { it >= 0 }
    val name = getColumnIndex(Phone.DISPLAY_NAME_PRIMARY)
    val phone = getColumnIndex(Phone.NUMBER)
    if (name < 0 || phone < 0) return emptyList()
    val rows = buildList {
        while (moveToNext()) {
            add(ContactRow(lookup?.let { getString(it) }, getString(name).orEmpty(), getString(phone)))
        }
    }
    return groupContacts(rows)
}

/**
 * Mở bộ chọn liên hệ của máy, không cần quyền danh bạ. Android 17 trở lên chọn nhiều người; cũ hơn, hoặc máy không có
 * bộ chọn mới, thì chọn một số. [onPicked] nhận hàm đọc kết quả; hủy thì không gọi gì.
 */
@Composable
internal fun rememberContactPicker(onPicked: (suspend () -> List<PickedContact>) -> Unit, onUnavailable: () -> Unit): () -> Unit {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data
        if (res.resultCode == Activity.RESULT_OK) onPicked { uri?.let { readContacts(resolver, it) }.orEmpty() }
    }
    fun open(intent: Intent) = try {
        launcher.launch(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
    return {
        val opened = Build.VERSION.SDK_INT >= 37 && open(
            Intent(ContactsPickerSessionContract.ACTION_PICK_CONTACTS)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .putStringArrayListExtra(
                    ContactsPickerSessionContract.EXTRA_PICK_CONTACTS_REQUESTED_DATA_FIELDS,
                    arrayListOf(Phone.CONTENT_ITEM_TYPE),
                ),
        )
        if (!opened && !open(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI))) onUnavailable()
    }
}
