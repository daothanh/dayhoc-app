package vn.dayhoc.app.core.notifications

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.ZoneId
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme

/** Phụ đề tin báo vắng của giáo viên theo từng lý do; tin từ chối chuyển khoản vẫn có "Lý do: ". */
class AbsenceReasonTextTest {
    @get:Rule
    val compose = createComposeRule()

    private object Api : NotificationsApi {
        private fun dto(type: String, payload: String, minute: String) =
            NotificationDto("n$minute", type, payload = Json.parseToJsonElement(payload), createdAt = "2026-11-09T09:$minute:00+07:00")

        private fun absence(reason: String, minute: String) =
            dto("student_absence_reported", """{"studentName":"An","className":"Toán 9A","sessionStartsAt":"2026-11-16T17:30:00+07:00","reason":"$reason"}""", minute)

        override suspend fun list(membershipId: String?, cursor: String?, limit: Int) = NotificationPageDto(
            listOf(
                absence("sick", "05"), absence("family", "04"), absence("other", "03"),
                dto("payment_claim_rejected", """{"claimId":"c1","invoiceId":"i1","reason":"Sai số tiền"}""", "02"),
            ),
        )

        override suspend fun markRead(key: String, body: MarkReadRequest) = MarkReadResult(body.ids.size, 0)
    }

    @Test
    fun phu_de_theo_tung_ly_do() {
        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        compose.setContent {
            TeachHubTheme {
                val vm = viewModel { NotificationsViewModel(Api, zone) }
                LaunchedEffect(Unit) { vm.refresh() }
                NotificationsList(vm, zone)
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Lý do cá nhân · 09:05")).fetchSemanticsNodes().isNotEmpty() }
        for (text in listOf("Lý do: Việc gia đình · 09:04", "Lý do: Lý do khác · 09:03", "Lý do: Sai số tiền · 09:02")) compose.onNodeWithText(text).assertExists()
    }
}
