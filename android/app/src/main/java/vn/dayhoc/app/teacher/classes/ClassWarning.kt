package vn.dayhoc.app.teacher.classes

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import vn.dayhoc.app.R
import vn.dayhoc.app.core.designsystem.DhDialog
import vn.dayhoc.app.core.designsystem.DhDialogButtons
import vn.dayhoc.app.core.designsystem.TeachHubText
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall
import vn.dayhoc.app.teacher.onboarding.IdempotencyKeys

/** Lớp khối 1–5 dạy môn văn hóa (Thông tư 29). Server biết thêm mã khác thì app này chưa có chữ để hỏi: bỏ qua. */
const val TT29 = "TT29_PRIMARY_ACADEMIC"

/** Cảnh báo không chặn của lớp. [acknowledged] `null` = server cũ, chưa biết đã xác nhận chưa. */
@Serializable
data class ClassWarningDto(val code: String = "", val acknowledged: Boolean? = null)

@Serializable
data class AcknowledgeRequest(val code: String)

fun needsAcknowledge(warnings: List<ClassWarningDto>): Boolean = warnings.any { it.code == TT29 && it.acknowledged == false }

/** Hộp thoại đang mở. [created]: vừa tạo lớp xong, câu chữ khác khi mở lại lớp. */
data class WarningPrompt(val classId: String, val className: String, val created: Boolean, val saving: Boolean = false, val failed: Boolean = false)

enum class WarningAnswer { Acknowledged, Edit, Later }

/** Hỏi và ghi xác nhận Thông tư 29; dùng chung ở tạo lớp, chi tiết lớp và onboarding. */
class WarningAsk(private val scope: CoroutineScope, private val send: suspend (classId: String, key: String, body: AcknowledgeRequest) -> Unit) {
    private val _prompt = MutableStateFlow<WarningPrompt?>(null)
    val prompt: StateFlow<WarningPrompt?> = _prompt.asStateFlow()
    private val keys = IdempotencyKeys()
    private var onAnswer: (WarningAnswer) -> Unit = {}

    fun ask(prompt: WarningPrompt, onAnswer: (WarningAnswer) -> Unit) {
        this.onAnswer = onAnswer
        _prompt.value = prompt
    }

    /** "Tôi đã hiểu". */
    fun acknowledge() {
        val p = _prompt.value ?: return
        if (p.saving) return
        _prompt.value = p.copy(saving = true, failed = false)
        scope.launch {
            try {
                keys.run("warning:${p.classId}", TT29) { key -> apiCall { send(p.classId, key, AcknowledgeRequest(TT29)) } }
                close(WarningAnswer.Acknowledged)
            } catch (e: ApiError) {
                // 422: lớp vừa được sửa ở máy khác nên không còn cảnh báo này.
                if ((e as? ApiError.Http)?.httpStatus == 422) close(WarningAnswer.Acknowledged) else _prompt.update { it?.copy(saving = false, failed = true) }
            }
        }
    }

    /** "Sửa lớp" hoặc để sau (Back, chạm ngoài): không ghi xác nhận. Đang gửi thì khóa. */
    fun answer(answer: WarningAnswer) {
        if (_prompt.value?.saving == false) close(answer)
    }

    private fun close(answer: WarningAnswer) {
        _prompt.value = null
        onAnswer(answer)
    }
}

/** V16, W21. */
@Composable
fun WarningDialog(ask: WarningAsk) {
    val prompt by ask.prompt.collectAsStateWithLifecycle()
    val p = prompt ?: return
    DhDialog(onDismiss = { ask.answer(WarningAnswer.Later) }, buttons = {
        DhDialogButtons(
            stringResource(R.string.class_warning_edit),
            { ask.answer(WarningAnswer.Edit) },
            stringResource(R.string.class_warning_confirm),
            ask::acknowledge,
            loading = p.saving,
            loadingText = stringResource(R.string.payout_saving),
        )
    }) {
        Text(stringResource(R.string.class_warning_title), Modifier.semantics { heading() }, style = TeachHubText.h3)
        Text(stringResource(if (p.created) R.string.class_warning_created else R.string.class_warning_open, p.className), style = TeachHubText.body)
        if (p.failed) {
            Text(
                stringResource(R.string.class_warning_failed),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = TeachHubText.caption,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
