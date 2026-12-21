package vn.dayhoc.app.parent

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.session.ActiveMembershipRequest
import vn.dayhoc.app.core.session.AddRoleRequest
import vn.dayhoc.app.core.session.AppConfig
import vn.dayhoc.app.core.session.CenterWaitlistRequest
import vn.dayhoc.app.core.session.MembershipDto
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.MembershipsResponse
import vn.dayhoc.app.core.session.Roles
import vn.dayhoc.app.core.session.SessionApi

private const val TIMEOUT_MS = 10_000L

/**
 * E2E vào không gian phụ huynh (NA-11a) như AppRoot: chưa đồng ý → P01a → tick + "Đồng ý & tiếp tục" → tab Con
 * có tên con, lớp, thẻ "Tuần này"; ba tab còn lại khóa. AppRoot cần AppContainer thật nên dựng ParentSpace trực tiếp.
 */
class ParentSpaceFlowTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun dong_y_dieu_khoan_roi_vao_tab_Con_co_mot_con() {
        val api = FlowParentApi()
        val parent = MembershipDto("m1", Roles.PARENT, "Phụ huynh của Nam")
        val store = MembershipStore(FakeSessionApi(MembershipsResponse(listOf(parent), "m1")), MemoryDataStore(), CoroutineScope(Dispatchers.IO))
        runBlocking { store.load() }
        compose.setContent {
            TeachHubTheme {
                ParentSpace(
                    vm = viewModel { ParentViewModel(api, MutableStateFlow(null), zone = ZoneId.of("Asia/Ho_Chi_Minh")) },
                    store = store,
                    onSwitched = {},
                    onAddRole = {},
                    onLogout = {},
                )
            }
        }

        compose.waitForText("Một bước nữa")
        val accept = compose.onNode(hasText("Đồng ý & tiếp tục") and hasClickAction())
        accept.assertIsNotEnabled()
        compose.onNode(isToggleable()).performClick()
        accept.assertIsEnabled().performClick()

        compose.waitForText("Nguyễn Nam")
        compose.onNodeWithText("Toán 9A · Cô Minh Hạnh").assertExists()
        compose.waitForText("Tuần này")
        compose.waitForText("Có mặt 1/1")
        compose.onNode(hasContentDescription("T2 14/12: có mặt")).assertExists()
        compose.onNode(hasText("Lịch") and hasClickAction()).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf("students", "accept", "students", "attendance"), api.calls) }
    }
}

private fun ComposeContentTestRule.waitForText(text: String) =
    waitUntil(TIMEOUT_MS) { onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

private class FlowParentApi : ParentApi {
    val calls = mutableListOf<String>()
    private var consented = false

    override suspend fun consentStatus(role: String) = ConsentStatusDto("2026-12-01").also { calls += "status" }

    override suspend fun acceptConsent(key: String, body: ConsentRequest): ConsentDto {
        calls += "accept"
        consented = true
        return ConsentDto("c1", body.termsVersion)
    }

    override suspend fun students(): FamilyStudentListDto {
        calls += "students"
        if (!consented) {
            throw ApiError.Http(ParentApi.CONSENT_REQUIRED, 403, JsonObject(mapOf("termsVersion" to JsonPrimitive("2026-12-01"))))
        }
        return FamilyStudentListDto(listOf(FamilyStudentDto("s1", "Nguyễn Nam", listOf(FamilyClassDto("c1", "Toán 9A", "Cô Minh Hạnh")))))
    }

    override suspend fun attendance(studentId: String, week: String?): FamilyWeekDto {
        calls += "attendance"
        return FamilyWeekDto(
            studentId, "2026-12-14", "2026-12-20", FamilySummaryDto(present = 1),
            listOf(
                FamilySessionDto("x", "c1", "Toán 9A", "2026-12-14T11:00:00Z", "2026-12-14T12:30:00Z", "taught", false, "present"),
            ),
        )
    }
}

private class FakeSessionApi(private val response: MembershipsResponse) : SessionApi {
    override suspend fun memberships() = response
    override suspend fun setActive(body: ActiveMembershipRequest) = Unit
    override suspend fun createWorkspace(key: String, body: JsonObject) = Unit
    override suspend fun addRole(key: String, body: AddRoleRequest) = Unit
    override suspend fun appConfig() = AppConfig(AppConfig.MinVersion("1.0.0", "1.0.0"))
    override suspend fun joinCenterWaitlist(key: String, body: CenterWaitlistRequest) = Unit
}

private class MemoryDataStore : DataStore<Preferences> {
    override val data = MutableStateFlow(emptyPreferences())

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        transform(data.value).also { data.value = it }
}
