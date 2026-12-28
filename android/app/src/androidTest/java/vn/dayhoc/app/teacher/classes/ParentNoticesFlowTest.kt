package vn.dayhoc.app.teacher.classes

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/**
 * E2E màn Thông báo cho phụ huynh (Figma I18–I20) mở từ tab Cài đặt, dùng chung ViewModel với chi tiết lớp như AppRoot:
 * bật/tắt một loại cập nhật dòng tóm tắt; tắt Hóa đơn mới phải xác nhận (I19); chạm tên loại mở sheet xem trước (I20).
 */
class ParentNoticesFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val notice = MutableStateFlow<ClassFormDone?>(null)

    private fun row(title: String) = compose.onNode(hasContentDescription(title) and isToggleable())

    /** Chạm gần công tắc bên phải: tên loại bên trái là nút xem trước riêng. */
    private fun SemanticsNodeInteraction.toggle() = performTouchInput { click(centerRight - Offset(48f, 0f)) }

    @Test
    fun bat_tat_loai_thong_bao_cap_nhat_tom_tat_tat_hoa_don_phai_xac_nhan_va_cham_ten_mo_xem_truoc() {
        val api = fakeApi()
        compose.setContent { ClassesHarness(api, "detail", notice) }
        compose.waitForText("Nguyễn Văn An")
        compose.onNode(hasText("Cài đặt") and isSelectable()).performClick()
        compose.waitForText("Đang bật cả 5 loại")

        compose.onNode(hasText("Thông báo cho phụ huynh") and hasClickAction()).performScrollTo().performClick()
        compose.waitFor(hasContentDescription("Xem trước Vắng học"))

        // Giờ yên lặng theo cài đặt của giáo viên, không ghi cứng.
        compose.onNode(hasText("Giờ yên lặng 22:00–06:30", substring = true)).performScrollTo().assertIsDisplayed()
        // Loại "Bài tập" ẩn tới khi có bài tập (L18).
        compose.onNode(hasContentDescription("Bài tập")).assertDoesNotExist()
        // Tắt Nhắc nợ: đổi ngay, PATCH chỉ gửi khóa đổi.
        row("Nhắc nợ").toggle()
        row("Nhắc nợ").assertIsOff()
        compose.waitUntil(TIMEOUT_MS) { api.calls.contains("notify") }
        compose.runOnIdle {
            val body = api.bodies.filterIsInstance<JsonObject>().single()["notificationSettings"]!!.jsonObject
            assertEquals(setOf("dunning"), body.keys)
            assertFalse(body["dunning"]!!.jsonPrimitive.boolean)
        }

        // Tắt Hóa đơn mới: hỏi trước, "Giữ bật" thì giữ nguyên và không gửi gì.
        row("Hóa đơn mới").toggle()
        compose.waitForText("Tắt thông báo hóa đơn?")
        compose.onNodeWithText("Giữ bật").performClick()
        compose.waitGone("Tắt thông báo hóa đơn?")
        row("Hóa đơn mới").assertIsOn()
        compose.runOnIdle { assertEquals(1, api.calls.count { it == "notify" }) }

        // Chạm tên loại: sheet xem trước, công tắc của loại đó.
        compose.onNodeWithContentDescription("Xem trước Vắng học").performClick()
        compose.waitForText("Xem trước · Vắng học")
        compose.onNodeWithText("Gửi thông báo vắng học").assertIsDisplayed()
        compose.onNode(hasText("Đóng") and hasClickAction() and !hasContentDescription("Đóng")).performClick()
        compose.waitGone("Xem trước · Vắng học")
        compose.onNode(hasText("Khi em có điểm lần đầu")).assertExists()
        compose.onNodeWithContentDescription("Xem trước Điểm mới").performClick()
        compose.waitForText("Mỗi đầu điểm chỉ báo phụ huynh một lần cho mỗi em.", substring = true)
        compose.onNode(hasText("Đóng") and hasClickAction() and !hasContentDescription("Đóng")).performClick()
        compose.waitGone("Xem trước · Điểm mới")

        // Quay về tab Cài đặt: dòng tóm tắt đổi theo.
        compose.onNodeWithContentDescription("Quay lại").performClick()
        compose.waitForText("4/5 loại đang bật · đã tắt: Nhắc nợ")
    }
}
