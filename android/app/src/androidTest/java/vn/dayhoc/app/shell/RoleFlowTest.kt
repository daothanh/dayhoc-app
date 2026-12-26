package vn.dayhoc.app.shell

import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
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
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import vn.dayhoc.app.core.localdb.CachedJson
import vn.dayhoc.app.core.localdb.JsonCache
import vn.dayhoc.app.core.network.ApiError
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

    @Volatile
    private var serverError: ApiError? = null

    /**
     * Như AppRoot. [newProcess]: lần khôi phục có [store] và token rỗng (hệ điều hành đã tắt app), máy còn bản lưu; `false` = xoay màn.
     * Mỗi màn ghi lại nếu dựng khi chưa có token và vai trò.
     */
    private fun launchRestorable(vararg items: MembershipDto, newProcess: Boolean = true): Pair<StateRestorationTester, () -> NavHostController> {
        val api = object : SessionApi by FakeSessionApi(MembershipsResponse(items.toList(), items.firstOrNull()?.id)) {
            override suspend fun memberships() = serverError?.let { throw it } ?: MembershipsResponse(current ?: items.toList(), items.firstOrNull()?.id)
        }
        val cache = MemoryCache()
        val prefs = MemoryDataStore()
        fun newStore() = MembershipStore(api, prefs, CoroutineScope(SupervisorJob() + Dispatchers.IO), cache)
        val kept = newStore()
        val keptTokens = DiskTokens()
        val tester = StateRestorationTester(compose)
        lateinit var nav: NavHostController
        tester.setContent {
            store = remember { if (newProcess) newStore() else kept }
            val tokens = remember { if (newProcess) DiskTokens() else keptTokens }
            val start = { SplashViewModel(tokens, store) }
            TeachHubTheme {
                SessionGate(store, start) { controller ->
                    nav = controller
                    NavHost(nav, startDestination = SplashRoute) {
                        composable<SplashRoute> {
                            SplashScreen(viewModel { start() }) { dest ->
                                nav.navigate(spaceRoute((dest as SplashDest.Space).role)) { popUpTo(nav.graph.id) { inclusive = true } }
                            }
                        }
                        composable<StudentDebtRoute> {
                            val early = remember { tokens.tokens == null || !store.state.value.loaded }
                            SideEffect { if (early) tooEarly = true }
                            Text("Công nợ của học sinh")
                        }
                        listOf(TeacherRoute::class, ParentRoute::class, StudentRoute::class).forEach { route ->
                            composable(route) {
                                RoleSpaceScaffold(store, onSwitched = {}, onAddRole = { nav.navigate(RolePickerRoute(adding = true)) }) {
                                    Text("Không gian")
                                }
                            }
                        }
                        composable<RolePickerRoute> {
                            RolePickerScreen(viewModel { RolePickerViewModel(store) }, {}, {}, onBack = { nav.popBackStack() }, onLogout = {}, onDeleteAccount = {})
                        }
                    }
                }
            }
        }
        return tester to { nav }
    }

    @Volatile
    private var tooEarly = false

    /** Vai trò trên server sau khi đổi; `null` = như lúc đầu. */
    @Volatile
    private var current: List<MembershipDto>? = null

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
    fun tien_trinh_bi_tat_o_Them_vai_tro_mo_lai_van_thay_vai_tro_da_co() {
        val (tester, _) = launchRestorable(TEACHER, STUDENT)
        openAddRole()

        tester.emulateSavedInstanceStateRestore()

        waitForText("Bạn là…?")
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

    private fun openDebt(nav: () -> NavHostController) {
        waitForText("Không gian")
        compose.runOnIdle { nav().navigate(StudentDebtRoute("s1", "An")) }
        waitForText("Công nợ của học sinh")
    }

    @Test
    fun tien_trinh_bi_tat_o_man_sau_mo_lai_dung_man_sau_khi_nap_phien_ca_khi_mat_mang() {
        val (tester, nav) = launchRestorable(TEACHER)
        openDebt(nav)
        serverError = ApiError.Network

        tester.emulateSavedInstanceStateRestore()

        waitForText("Công nợ của học sinh")
        assertFalse("Màn sâu dựng trước khi có token và vai trò", tooEarly)
        compose.runOnIdle {
            assertTrue(store.state.value.stale)
            nav().popBackStack()
        }
        waitForChip("Vai trò Giáo viên")
    }

    private fun waitForChip(description: String) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().isNotEmpty() }

    private fun restoredSpaceKeepsChip(role: MembershipDto, chip: String) {
        val (tester, _) = launchRestorable(role)
        waitForChip(chip)
        serverError = ApiError.Network
        tester.emulateSavedInstanceStateRestore()
        waitForChip(chip)
        compose.onNodeWithContentDescription(chip).assertHasClickAction()
    }

    @Test
    fun khoi_phuc_khong_gian_giao_vien_con_chip() = restoredSpaceKeepsChip(TEACHER, "Vai trò Giáo viên")

    @Test
    fun khoi_phuc_khong_gian_phu_huynh_con_chip() = restoredSpaceKeepsChip(PARENT, "Vai trò Phụ huynh")

    @Test
    fun khoi_phuc_khong_gian_hoc_sinh_con_chip() = restoredSpaceKeepsChip(STUDENT, "Vai trò Học sinh")

    @Test
    fun vai_tro_bi_go_khi_app_dang_tat_thi_khong_ve_man_cu() {
        val (tester, nav) = launchRestorable(TEACHER, PARENT)
        openDebt(nav)
        current = listOf(PARENT)

        tester.emulateSavedInstanceStateRestore()

        waitForChip("Vai trò Phụ huynh")
        compose.onNodeWithText("Công nợ của học sinh").assertDoesNotExist()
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

/** Token chỉ có trong bộ nhớ sau khi `load`, như bản thật. */
private class DiskTokens : TokenStore {
    @Volatile
    override var tokens: Tokens? = null
    override suspend fun load() = Tokens("a", "r").also { tokens = it }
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

private class MemoryCache : JsonCache {
    override suspend fun keepTenants(userId: String, tenantIds: Set<String>) = Unit
    private val entries = ConcurrentHashMap<String, CachedJson>()
    override fun userId() = "u1"
    override suspend fun cached(kind: String, userId: String, tenantId: String) = entries["$kind/$userId/$tenantId"]
    override suspend fun cache(kind: String, userId: String, tenantId: String, json: String) {
        entries["$kind/$userId/$tenantId"] = CachedJson(json, 1)
    }
}

internal class MemoryDataStore : DataStore<Preferences> {
    override val data = MutableStateFlow(emptyPreferences())

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        transform(data.value).also { data.value = it }
}
