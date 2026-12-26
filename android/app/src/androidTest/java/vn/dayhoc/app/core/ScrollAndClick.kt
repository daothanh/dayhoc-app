package vn.dayhoc.app.core

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction

/**
 * Cuộn tới nút rồi bấm qua semantics, dùng ngay sau khi gõ chữ: `performClick` tính tọa độ trước, bàn phím thật
 * còn đang đẩy bố cục nên cú chạm rơi vào nút khác (`waitForIdle` không chờ hoạt ảnh bàn phím).
 */
fun SemanticsNodeInteraction.scrollAndClick() {
    performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
}
