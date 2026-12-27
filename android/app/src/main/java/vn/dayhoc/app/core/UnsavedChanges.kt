package vn.dayhoc.app.core

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import vn.dayhoc.app.R

/** Chữ của hộp thoại bỏ thay đổi có sẵn ở từng màn. */
enum class DiscardPrompt(@StringRes val title: Int, @StringRes val body: Int, @StringRes val stay: Int, @StringRes val discard: Int) {
    Form(R.string.discard_changes_title, R.string.discard_changes_body, R.string.discard_changes_keep, R.string.discard_changes_confirm),
    Attendance(R.string.attendance_discard_title, R.string.attendance_discard_body, R.string.attendance_discard_stay, R.string.attendance_discard_confirm),
    Absence(R.string.absence_discard_title, R.string.absence_discard_body, R.string.absence_discard_stay, R.string.absence_discard_confirm),
    Payout(R.string.payout_discard_title, R.string.discard_changes_body, R.string.attendance_discard_stay, R.string.payout_discard_confirm),

    /** Link mời chưa chia sẻ: chỉ có trong màn, rời là mất. */
    Links(R.string.invite_all_prompt_title, R.string.invite_all_prompt_body, R.string.student_edit_leave_stay, R.string.student_edit_leave_confirm),

    /** Lệnh đã gửi mà chưa biết kết quả: không nói là sẽ không được lưu. */
    Sent(R.string.discard_changes_title, R.string.discard_sent_body, R.string.discard_changes_keep, R.string.discard_changes_confirm),
}

/** Nội dung chưa lưu của các màn đang mở, để thứ sắp thay cả màn (nhận lời mời) hỏi trước. Đọc trong composition thì tự cập nhật. */
object UnsavedChanges {
    /** Của một màn, sống theo back stack: màn bị che (push mở Thông báo chồng lên) vẫn còn dữ liệu để mất. */
    private class Mark : ViewModel() {
        var prompt by mutableStateOf<DiscardPrompt?>(null)
        var saving by mutableStateOf(false)

        init {
            marks.add(this)
        }

        override fun onCleared() {
            marks.remove(this)
        }
    }

    private val marks = mutableStateListOf<Mark>()

    /** `null` = không có gì để mất. */
    val prompt: DiscardPrompt? get() = marks.lastOrNull { it.prompt != null }?.prompt

    /** Có form đang gửi: chờ xong hẵng thay màn, vì chưa biết dữ liệu có được lưu không. */
    val saving: Boolean get() = marks.any { it.saving }

    /**
     * [unsaved] = rời màn sẽ mất dữ liệu; [saving] = đang gửi lên server. Mỗi màn gọi đúng một lần và luôn gọi, tính từ state, kể cả
     * cho sheet và hộp thoại của nó: gọi bên trong sheet thì màn bị che rồi hiện lại không ai xóa dấu cũ.
     */
    @Composable
    fun Report(unsaved: Boolean, saving: Boolean, prompt: DiscardPrompt = DiscardPrompt.Form) {
        val mark = viewModel { Mark() }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(mark, unsaved, saving, prompt) {
            mark.prompt = prompt.takeIf { unsaved }
            mark.saving = saving
            onDispose {
                // Màn bị che không còn báo được lúc gửi xong: chỉ biết là lệnh có thể đã được lưu, tới khi màn hiện lại.
                val covered = !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                mark.prompt = if (covered && saving) DiscardPrompt.Sent else prompt.takeIf { covered && unsaved }
                mark.saving = false
            }
        }
    }
}
