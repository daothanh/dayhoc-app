package vn.dayhoc.app.core.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Hai nút hộp thoại ở màn 411dp (nội dung còn 272dp): không nhãn nào xuống dòng, kể cả lúc đang gửi. */
class DhDialogButtonsTest {
    @get:Rule
    val compose = createComposeRule()

    private var labels by mutableStateOf(Triple("", "", ""))
    private var loading by mutableStateOf(false)

    private fun show(dismiss: String, confirm: String, sending: String = confirm) {
        labels = Triple(dismiss, confirm, sending)
        compose.setContent {
            TeachHubTheme {
                Box(Modifier.width(272.dp)) { DhDialogButtons(labels.first, {}, labels.second, {}, loading, labels.third) }
            }
        }
    }

    private fun bounds(text: String) = compose.onNode(hasText(text)).getUnclippedBoundsInRoot()

    private fun assertOneLine(text: String) {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
        assertEquals(text, 1, results.single().lineCount)
    }

    @Test
    fun nhan_ngan_thi_ngang_hang() {
        show("Xem lại", "Chốt")
        assertEquals(bounds("Xem lại").top, bounds("Chốt").top)
        assertTrue(bounds("Xem lại").right < bounds("Chốt").left)
    }

    @Test
    fun nhan_dai_thi_xep_doc_nut_chinh_o_tren_va_khong_doi_khi_dang_gui() {
        show("Giữ hóa đơn", "Hủy hóa đơn", "Đang hủy…")
        assertTrue(bounds("Hủy hóa đơn").bottom <= bounds("Giữ hóa đơn").top)
        listOf("Giữ hóa đơn", "Hủy hóa đơn").forEach(::assertOneLine)
        val top = bounds("Giữ hóa đơn").top
        // Đổi lựa chọn, bấm gửi: hai nút đứng yên.
        labels = Triple("Giữ hóa đơn", "Chỉ hủy", "Đang hủy…")
        assertEquals(top, bounds("Giữ hóa đơn").top)
        loading = true
        assertEquals(top, bounds("Giữ hóa đơn").top)
        assertOneLine("Đang hủy…")
    }
}
