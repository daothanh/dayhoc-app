package vn.dayhoc.app.shell

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso.pressBack
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** V16: tạo lớp tiểu học môn văn hóa qua điều hướng thật của app. */
class ClassWarningFlowTest : AppFlowHarness() {
    private val acks = CopyOnWriteArrayList<String?>()
    private val cls =
        """{"id":"c1","name":"Toán 4","subject":"Toán","grade":4,"mode":"offline","startDate":"2026-12-01","warnings":[{"code":"TT29_PRIMARY_ACADEMIC","message":"m","acknowledged":false}]}"""

    @Volatile private var withTrial = false
    @Volatile private var pro = false

    @Before
    fun answers() {
        api.extra = ::answer
    }

    private fun answer(r: RecordedRequest): String? {
        val path = r.url.encodedPath.removePrefix("/v1/")
        return when {
            withTrial && path == "plan-usage" -> if (pro) trialPlan else freePlan
            withTrial && path == "subscription/trial" -> trialPlan.also { pro = true }
            path == "classes" && r.method == "POST" -> cls
            path.endsWith("/warning-acknowledgements") -> "{}".also { acks += r.headers["Idempotency-Key"] }
            path.endsWith("/roster") -> """{"items":[]}"""
            path.startsWith("classes/") -> cls
            else -> null
        }
    }

    private fun create() {
        launch()
        waitTeacher()
        tap("Lớp")
        waitForText("Chưa có lớp nào")
        tap("Tạo lớp")
        waitForText("Tạo lớp mới")
        compose.onNode(hasSetTextAction() and hasText("VD: Toán 9A")).performTextInput("Toán 4")
        press("Chọn môn")
        pick("Toán")
        press("Chọn khối")
        pick("4")
        compose.onNode(hasContentDescription("Xóa", substring = true) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        press("Tạo lớp")
        if (withTrial) {
            waitForText("Gói Miễn phí mở tối đa 3 lớp")
            press("Dùng thử Pro 14 ngày")
        }
        waitForText("Lớp tiểu học môn văn hóa bị hạn chế")
        waitForText("Đã tạo lớp Toán 4.")
    }

    private fun pick(option: String) {
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText(option) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        press(option)
    }

    @Test
    fun da_hieu_thi_ghi_nhan_roi_vao_lop_vua_tao() {
        create()
        press("Tôi đã hiểu")
        waitForText("Đã tạo lớp")
        waitGone("bị hạn chế")
        compose.onNodeWithText("Toán 4").assertExists()
        assertEquals(1, acks.size)
        assertTrue(!acks.single().isNullOrBlank())
    }

    @Test
    fun de_sau_bang_Back_thi_vao_lop_khong_ghi_nhan_khong_hoi_lai_ngay() {
        create()
        pressBack()
        waitForText("Đã tạo lớp")
        waitGone("bị hạn chế")
        assertTrue(acks.isEmpty())
    }

    @Test
    fun sua_lop_thi_mo_man_sua_khong_ghi_nhan() {
        create()
        press("Sửa lớp")
        waitForText("Lưu thay đổi")
        assertFalse(shown("Đã bật Pro"))
        assertTrue(acks.isEmpty())
    }

    @Test
    fun bat_pro_tao_lop_gap_thong_tu_29_roi_sua_lop_thi_bao_da_bat_pro() {
        withTrial = true
        api.extraResponse = { r ->
            if (!pro && r.method == "POST" && r.url.encodedPath == "/v1/classes") {
                MockResponse.Builder().code(402).setHeader("Content-Type", "application/json")
                    .body("""{"code":"PLAN_LIMIT_EXCEEDED","details":{"limit":3,"current":3,"attempted":1}}""").build()
            } else null
        }
        create()
        press("Sửa lớp")
        waitForText("Sửa thông tin")
        waitForText("Đã bật Pro và đã lưu lớp")
        assertTrue(acks.isEmpty())
        assertEquals(1, api.calls.count { it == "subscription/trial" })
    }

    private companion object {
        const val freePlan = """{"plan":{"trialAvailable":true},"limits":{"maxActiveClasses":3},"usage":{"activeClasses":3}}"""
        const val trialPlan = """{"plan":{"code":"pro","status":"trialing","daysLeft":14}}"""
    }
}
