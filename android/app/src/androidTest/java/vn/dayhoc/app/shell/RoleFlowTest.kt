package vn.dayhoc.app.shell

import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.auth.Tokens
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
private val PARENT = MembershipDto("m2", Roles.PARENT, "Phụ huynh")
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
                            onBack = if (start == "space") ({ nav.popBackStack() }) else null,
                            onLogout = {},
                            onDeleteAccount = {},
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
        compose.onNodeWithText("Xóa tài khoản").assertDoesNotExist()
        compose.onNodeWithText("Phụ huynh").assertExists()
        compose.onNodeWithText("Học sinh").assertDoesNotExist()
    }

    @Test
    fun phu_huynh_cham_chip_toi_duoc_Them_vai_tro() {
        launch("space", PARENT)

        compose.onNodeWithContentDescription("Vai trò Phụ huynh").assertHasClickAction().performClick()
        waitForText("Chuyển vai trò")
        compose.onNodeWithText("Thêm vai trò").performClick()

        waitForText("Bạn là…?")
        compose.onNode(hasText("Phụ huynh") and hasText("Đang có")).assertExists()
        compose.onNodeWithText("Giáo viên").assertExists()
        compose.onNodeWithText("Học sinh").assertDoesNotExist()
    }

    @Test
    fun tu_Them_vai_tro_quay_lai_thay_lai_chip() {
        launch("space", TEACHER)

        compose.onNodeWithContentDescription("Vai trò Giáo viên").performClick()
        waitForText("Thêm vai trò")
        compose.onNodeWithText("Thêm vai trò").performClick()
        waitForText("Bạn là…?")
        compose.onNodeWithContentDescription("Quay lại").performClick()

        waitForText("Không gian")
        compose.onNodeWithContentDescription("Vai trò Giáo viên").assertIsDisplayed().assertHasClickAction()
    }

    /** Như AppRoot. [newProcess]: lần khôi phục có [store] rỗng (hệ điều hành đã tắt app); `false` = xoay màn, giữ [store]. */
    private fun launchRestorable(vararg items: MembershipDto, newProcess: Boolean = true): Pair<StateRestorationTester, () -> NavHostController> {
        fun newStore() = MembershipStore(
            FakeSessionApi(MembershipsResponse(items.toList(), items.firstOrNull()?.id)),
            MemoryDataStore(),
            CoroutineScope(Dispatchers.IO),
        )
        val kept = newStore()
        val tester = StateRestorationTester(compose)
        lateinit var nav: NavHostController
        tester.setContent {
            store = remember { if (newProcess) newStore() else kept }
            nav = rememberSessionNavController(store)
            TeachHubTheme {
                NavHost(nav, startDestination = SplashRoute) {
                    composable<SplashRoute> {
                        SplashScreen(viewModel { SplashViewModel(SignedIn, store) }) { dest ->
                            nav.navigate(spaceRoute((dest as SplashDest.Space).role)) { popUpTo(nav.graph.id) { inclusive = true } }
                        }
                    }
                    composable<AttendanceRoute> { Text("Điểm danh") }
                    composable<TeacherRoute> {
                        RoleSpaceScaffold(store, onSwitched = {}, onAddRole = { nav.navigate(RolePickerRoute(adding = true)) }) {
                            Text("Không gian")
                        }
                    }
                    composable<RolePickerRoute> {
                        RolePickerScreen(viewModel { RolePickerViewModel(store) }, {}, {}, onBack = { nav.popBackStack() }, onLogout = {}, onDeleteAccount = {})
                    }
                }
            }
        }
        return tester to { nav }
    }

    private fun openAddRole() {
        compose.waitUntil(TIMEOUT_MS) {
            compose.onAllNodes(hasContentDescription("Vai trò Giáo viên")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Vai trò Giáo viên").performClick()
        waitForText("Thêm vai trò")
        compose.onNodeWithText("Thêm vai trò").performClick()
        waitForText("Bạn là…?")
    }

    @Test
    fun tien_trinh_bi_tat_o_Them_vai_tro_mo_lai_van_co_chip_va_the_Hoc_sinh() {
        val (tester, _) = launchRestorable(TEACHER, STUDENT)
        openAddRole()

        tester.emulateSavedInstanceStateRestore()

        openAddRole()
        compose.onNode(hasText("Học sinh") and hasText("Đang có")).assertExists()
    }

    @Test
    fun xoay_man_o_Them_vai_tro_thi_o_nguyen() {
        val (tester, nav) = launchRestorable(TEACHER, newProcess = false)
        openAddRole()

        tester.emulateSavedInstanceStateRestore()

        compose.runOnIdle { assertTrue(nav().currentDestination!!.hasRoute<RolePickerRoute>()) }
        compose.onNodeWithText("Bạn là…?").assertIsDisplayed()
    }

    @Test
    fun tien_trinh_bi_tat_o_diem_danh_mo_lai_van_o_diem_danh() {
        val (tester, nav) = launchRestorable(TEACHER)
        waitForText("Không gian")
        compose.runOnIdle { nav().navigate(AttendanceRoute("s1", "2026-12-26T19:00:00+07:00")) }
        waitForText("Điểm danh")

        tester.emulateSavedInstanceStateRestore()

        compose.runOnIdle {
            assertFalse(store.state.value.loaded)
            assertTrue(nav().currentDestination!!.hasRoute<AttendanceRoute>())
        }
        compose.onNodeWithText("Điểm danh").assertIsDisplayed()
    }

    @Test
    fun nguoi_moi_khong_thay_Hoc_sinh() {
        launch("picker")

        waitForText("Bạn là…?")
        compose.onNodeWithText("Giáo viên").assertExists()
        compose.onNodeWithText("Phụ huynh").assertExists()
        compose.onNodeWithText("Chủ trung tâm").assertExists()
        compose.onNodeWithText("Học sinh").assertDoesNotExist()
        // Hai nút dưới thẻ cuối và cuộn tới được, kể cả khi màn thấp.
        val card = compose.onNode(hasText("Chủ trung tâm") and hasClickAction()).fetchSemanticsNode()
        val logout = compose.onNodeWithText("Đăng xuất").fetchSemanticsNode()
        assertTrue(logout.positionInRoot.y >= card.positionInRoot.y + card.size.height)
        compose.onNodeWithText("Xóa tài khoản").performScrollTo().assertIsDisplayed()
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

private object SignedIn : TokenStore {
    override val tokens = Tokens("a", "r")
    override suspend fun load() = tokens
    override suspend fun save(tokens: Tokens) = Unit
    override suspend fun clear() = Unit
}

internal class FakeSessionApi(private val response: MembershipsResponse) : SessionApi {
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
