package vn.dayhoc.app.core

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import vn.dayhoc.app.R

/** Chữ của hộp thoại bỏ thay đổi có sẵn ở từng màn. */
enum class DiscardPrompt(@StringRes val title: Int, @StringRes val body: Int, @StringRes val stay: Int, @StringRes val discard: Int) {
    Form(R.string.discard_changes_title, R.string.discard_changes_body, R.string.discard_changes_keep, R.string.discard_changes_confirm),
    Attendance(R.string.attendance_discard_title, R.string.attendance_discard_body, R.string.attendance_discard_stay, R.string.attendance_discard_confirm),
    Absence(R.string.absence_discard_title, R.string.absence_discard_body, R.string.absence_discard_stay, R.string.absence_discard_confirm),
}

/** Nội dung chưa lưu của các màn đang mở, để thứ sắp thay cả màn (nhận lời mời) hỏi trước. Đọc trong composition thì tự cập nhật. */
object UnsavedChanges {
    private val open = mutableStateListOf<DiscardPrompt>()

    /** `null` = không có gì để mất. */
    val prompt: DiscardPrompt? get() = open.lastOrNull()

    private var savingForms by mutableIntStateOf(0)

    /** Có form đang gửi: chờ xong hẵng thay màn, vì chưa biết dữ liệu có được lưu không. */
    val saving: Boolean get() = savingForms > 0

    /** Khai báo trong form: [unsaved] = rời màn lúc này sẽ mất dữ liệu; [saving] = đang gửi lên server. */
    @Composable
    fun Report(unsaved: Boolean, saving: Boolean, prompt: DiscardPrompt = DiscardPrompt.Form) {
        if (unsaved) {
            DisposableEffect(prompt) {
                open.add(prompt)
                onDispose { open.remove(prompt) }
            }
        }
        if (saving) {
            DisposableEffect(Unit) {
                savingForms++
                onDispose { savingForms-- }
            }
        }
    }
}
