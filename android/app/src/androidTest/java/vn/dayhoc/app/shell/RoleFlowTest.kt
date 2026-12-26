package vn.dayhoc.app.shell

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.session.ActiveMembershipRequest
import vn.dayhoc.app.core.session.AddRoleRequest
import vn.dayhoc.app.core.session.AppConfig
import vn.dayhoc.app.core.session.CenterWaitlistRequest
import vn.dayhoc.app.core.session.MembershipDto
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.MembershipsResponse
import vn.dayhoc.app.core.session.RoleSpaceScaffold
import vn.dayhoc.app.core.session.Roles
import vn.dayhoc.app.core.session.SessionApi

private const val TIMEOUT_MS = 10_000L
private val TEACHER = MembershipDto("m1", Roles.TEACHER, "Giáo viên · Cô Lan")
private val STUDENT = MembershipDto("m3", Roles.STUDENT, "Học sinh")

/** D1-13, D1-14: chip vai trò (C20) → T00 → "Thêm vai trò" (T01c), nối như AppRoot vì AppRoot cần AppContainer thật. */
class RoleFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var store: MembershipStore

    private fun launch(start: String, vararg items: MembershipDto) {
        store = MembershipStore(
            FakeSessionApi(MembershipsResponse(items.toList(), items.firstOrNull()?.id)),
            MemoryDataStore(),
            CoroutineScope(Dispatchers.IO),
        )
        runBlocking { store.load() }
        compose.setContent {
            TeachHubTheme {
                val nav = rememberNavController()
                NavHost(nav, startDestination = start) {
                    composable("space") {
                        RoleSpaceScaffold(store, onSwitched = {}, onAddRole = { nav.navigate("picker") }) { Text("Không gian") }
                    }
                    composable("picker") {
                        RolePickerScreen(
                            viewModel = viewModel { RolePickerViewModel(store) },
                            onOpened = { nav.navigate("space") },
                            onCenterOwner = {},
                            onBack = null,
                        )
                    }
                }
            }
        }
    }

    private fun waitForText(text: String) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun mot_vai_tro_cham_chip_toi_duoc_Them_vai_tro_va_khong_thay_Hoc_sinh() {
        launch("space", TEACHER)

        compose.onNodeWithContentDescription("Vai trò Giáo viên").assertHasClickAction().performClick()
        waitForText("Chuyển vai trò")
        compose.onNodeWithText("Cô Lan").assertIsDisplayed()
        compose.onNodeWithText("Thêm vai trò").performClick()

        waitForText("Bạn là…?")
        compose.onNodeWithText("Đang có").assertExists()
        compose.onNodeWithText("Phụ huynh").assertExists()
        compose.onNodeWithText("Học sinh").assertDoesNotExist()
    }

    @Test
    fun nguoi_moi_khong_thay_Hoc_sinh() {
        launch("picker")

        waitForText("Bạn là…?")
        compose.onNodeWithText("Giáo viên").assertExists()
        compose.onNodeWithText("Phụ huynh").assertExists()
        compose.onNodeWithText("Chủ trung tâm").assertExists()
        compose.onNodeWithText("Học sinh").assertDoesNotExist()
    }

    @Test
    fun da_co_Hoc_sinh_van_thay_o_T00_va_chuyen_duoc() {
        launch("space", TEACHER, STUDENT)

        compose.onNodeWithContentDescription("Vai trò Giáo viên").performClick()
        waitForText("Chuyển vai trò")
        compose.onNode(hasText("Học sinh") and hasClickAction()).performClick()

        compose.waitUntil(TIMEOUT_MS) { store.state.value.active?.id == STUDENT.id }
        compose.onNodeWithContentDescription("Vai trò Học sinh").assertHasClickAction()
    }

    @Test
    fun da_co_Hoc_sinh_van_thay_o_Them_vai_tro_va_mo_duoc() {
        launch("picker", TEACHER, STUDENT)

        waitForText("Bạn là…?")
        compose.onNode(hasText("Học sinh") and hasText("Đang có")).performScrollTo().performClick()
        compose.onNodeWithText("Tiếp tục").performClick()

        waitForText("Không gian")
        compose.runOnIdle { assertEquals(STUDENT.id, store.state.value.active?.id) }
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
