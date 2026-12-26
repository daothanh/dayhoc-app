package vn.dayhoc.app.shell

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.AppContainer
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.localdb.LocalStore
import vn.dayhoc.app.teacher.attendance.OutboxOwner

private const val TIMEOUT_MS = 20_000L
private const val PREFIX = "offline_start_test_"
private val OWNER = OutboxOwner("u1", "t1")
private val ZONE = ZoneId.of("Asia/Ho_Chi_Minh")
private val ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME

/**
 * APP-4 ở mức app: [AppRoot] với [AppContainer], Retrofit, SQLCipher và Keystore thật; server giả trong máy, CSDL, prefs, token riêng
 * nên không đụng dữ liệu của app trên máy. "Tắt hẳn app" = container mới trên cùng dữ liệu; "mất mạng" = server ngừng nghe.
 */
class OfflineStartTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = super.getDatabasePath(PREFIX + File(name).name.removePrefix(PREFIX))
        override fun deleteDatabase(name: String) = super.deleteDatabase(PREFIX + name)
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences(PREFIX + name, mode)
    }
    private val prefs = MemoryDataStore()
    private val api = FakeServer()

    @Volatile
    private var savedTokens: Tokens? = Tokens("a", "r")

    /** Token trên "đĩa"; bộ nhớ rỗng tới khi `load`. */
    private inner class DiskTokens : TokenStore {
        @Volatile
        override var tokens: Tokens? = null
        override suspend fun load() = savedTokens.also { tokens = it }
        override suspend fun save(tokens: Tokens) { savedTokens = tokens; this.tokens = tokens }
        override suspend fun clear() { savedTokens = null; tokens = null }
    }

    private fun newProcess() = AppContainer(context, api.url, DiskTokens(), LocalStore(context, PREFIX + "key"), prefs)

    @Before
    fun setUp() {
        api.start()
        LocalStore(context, PREFIX + "key").rememberUser(OWNER.userId)
    }

    @After
    fun clean() {
        api.stop()
        runBlocking { LocalStore(context, PREFIX + "key").wipe(OWNER.userId) }
    }

    private fun waitForText(text: String) =
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    /** Mở app khi có mạng, chờ tải trước xong danh sách của buổi hôm nay. */
    private fun waitSaved(container: AppContainer) {
        runBlocking { container.push.markPermissionAsked() }
        waitForText("Toán 9A")
        compose.waitUntil(TIMEOUT_MS) {
            runBlocking { container.localStore.get("s1", OWNER) != null && container.localStore.cached("memberships", OWNER.userId) != null }
        }
    }

    private fun openAttendance() {
        compose.onNode(hasText("Điểm danh") and hasClickAction()).performClick()
        waitForText("Nguyễn Văn An")
    }

    @Test
    fun D1_15_tat_han_app_mat_mang_mo_lai_diem_danh_buoi_chua_mo_roi_dong_bo_dung_mot_lan() {
        var container by mutableStateOf(newProcess())
        compose.setContent { TeachHubTheme { key(container) { AppRoot(container) } } }
        waitSaved(container)

        api.stop()
        container = newProcess()
        waitForText("Đang ngoại tuyến")
        compose.onNodeWithText("Cập nhật lúc", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Vai trò Giáo viên").assertIsDisplayed()
        // D1-17: không còn số nợ của lần có mạng.
        compose.onNodeWithText("Học sinh quá hạn").assertDoesNotExist()

        openAttendance()
        compose.onNode(hasText("Lưu", substring = true) and hasClickAction()).performClick()
        compose.waitUntil(TIMEOUT_MS) { runBlocking { container.localStore.all().size == 1 } }
        assertEquals(0, api.syncKeys.size)

        api.start()
        container.requestSync()
        compose.waitUntil(TIMEOUT_MS) { runBlocking { container.localStore.all().isEmpty() } }
        container.requestSync()
        compose.waitForIdle()
        assertEquals(1, api.syncKeys.size)
    }

    @Test
    fun he_thong_tat_app_o_diem_danh_khi_mat_mang_mo_lai_van_o_do_va_con_chip() {
        lateinit var container: AppContainer
        val tester = StateRestorationTester(compose)
        tester.setContent {
            container = remember { newProcess() }
            TeachHubTheme { AppRoot(container) }
        }
        waitSaved(container)
        openAttendance()
        api.stop()

        tester.emulateSavedInstanceStateRestore()

        waitForText("Nguyễn Văn An")
        compose.runOnIdle {
            assertNotNull(container.tokenStore.tokens)
            assertEquals("m1", container.membershipStore.state.value.active?.id)
        }
        compose.onNodeWithContentDescription("Quay lại").performClick()
        compose.waitUntil(TIMEOUT_MS) {
            compose.onAllNodes(hasContentDescription("Vai trò Giáo viên")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun D1_16_nguoi_khac_dang_nhap_khi_mat_mang_khong_vao_duoc_bang_du_lieu_cu() {
        var container by mutableStateOf(newProcess())
        compose.setContent { TeachHubTheme { key(container) { AppRoot(container) } } }
        waitSaved(container)

        api.stop()
        container.localStore.unbindOwner()
        container.localStore.rememberUser("u2")
        container = newProcess()

        waitForText("Không tải được vai trò của bạn.")
        compose.onNodeWithText("Toán 9A").assertDoesNotExist()
        runBlocking { container.localStore.wipe("u2") }
    }
}

/** Trả lời theo đường dẫn; đường khác 404 (các phần không bắt buộc tự ẩn). */
private class FakeServer {
    val syncKeys = CopyOnWriteArrayList<String?>()
    private var server: MockWebServer? = null
    private var port = 0
    val url get() = "http://localhost:$port/v1"

    fun start() {
        server = MockWebServer().also {
            it.dispatcher = dispatcher
            it.start(port)
            port = it.port
        }
    }

    fun stop() {
        server?.close()
        server = null
    }

    private val now = ZonedDateTime.now(ZONE).withNano(0)

    /** Bắt đầu 30 phút trước nhưng luôn trong hôm nay, kết thúc sau hiện tại: đang dạy. */
    private val start = maxOf(now.minusMinutes(30), now.toLocalDate().atStartOfDay(ZONE))

    private fun session(id: String, name: String, at: ZonedDateTime) =
        """{"id":"$id","classId":"c1","className":"$name","startsAt":"${ISO.format(at)}","endsAt":"${ISO.format(at.plusMinutes(90))}","status":"planned"}"""

    private val dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = when (request.url.encodedPath.removePrefix("/v1/")) {
                "me/memberships" -> """{"items":[{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1","timezone":"$ZONE"}],"lastMembershipId":"m1"}"""
                "sessions" -> {
                    val days = LocalDate.parse(request.url.queryParameter("from"))..LocalDate.parse(request.url.queryParameter("to"))
                    listOf("s1" to start, "s2" to start.plusDays(1)).filter { it.second.toLocalDate() in days }
                        .joinToString(",", """{"items":[""", "]}") { (id, at) -> session(id, if (id == "s1") "Toán 9A" else "Lý 8", at) }
                }
                "classes" -> """{"items":[{"id":"c1","name":"Toán 9A","enrolledCount":1}]}"""
                "receivables" -> """{"summary":{"totalAmount":500000,"overdue":{"studentCount":1,"totalAmount":500000}},"items":[],"total":0}"""
                "sessions/s1/attendance", "sessions/s2/attendance" -> {
                    val id = request.url.pathSegments[2]
                    """{"sessionId":"$id","classId":"c1","className":"Toán 9A","sessionDate":"${start.toLocalDate()}","startsAt":"${ISO.format(start)}",""" +
                        """"sessionStatus":"planned","canEdit":true,"items":[{"studentId":"st1","fullName":"Nguyễn Văn An"}]}"""
                }
                "attendance/sync" -> {
                    syncKeys += request.headers["Idempotency-Key"]
                    """{"sessionId":"s1","sessionStatus":"taught","results":[]}"""
                }
                else -> return MockResponse.Builder().code(404).build()
            }
            return MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(body).build()
        }
    }
}
