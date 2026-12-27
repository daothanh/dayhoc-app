package vn.dayhoc.app.core.designsystem

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
class DhOtpFieldTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun ma_mot_lan_dung_ban_phim_so_va_giu_nhan_talkback() {
        val inputType = AtomicReference<Int>()
        compose.setContent {
            TeachHubTheme {
                InterceptPlatformTextInput(interceptor = { request, _ ->
                    val info = EditorInfo()
                    request.createInputConnection(info)
                    inputType.set(info.inputType)
                    awaitCancellation()
                }) {
                    DhOtpField("", 6, locked = false, error = false, enabled = true, onValueChange = {}, onDone = {})
                }
            }
        }

        compose.onNodeWithContentDescription("Mã 6 số")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.SmsOtpCode))
        compose.waitUntil { inputType.get() != null }
        val mask = InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION
        assertEquals(InputType.TYPE_CLASS_NUMBER, inputType.get() and mask)
    }
}
