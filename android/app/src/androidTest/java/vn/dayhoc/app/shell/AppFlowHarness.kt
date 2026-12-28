package vn.dayhoc.app.shell

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Before
import org.junit.Rule
import vn.dayhoc.app.AppContainer
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.localdb.LocalStore

private const val PREFIX = "app_flow_test_"

/** Dựng [AppRoot] với [AppContainer], Retrofit thật; server giả trong máy, dữ liệu riêng của test. */
abstract class AppFlowHarness {
    protected val TIMEOUT_MS = 20_000L

    @get:Rule
    val compose = createComposeRule()

    protected val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val context = object : ContextWrapper(target) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = super.getDatabasePath(PREFIX + File(name).name.removePrefix(PREFIX))
        override fun deleteDatabase(name: String) = super.deleteDatabase(PREFIX + name)
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences(PREFIX + name, mode)
    }
    internal val api = AppServer()

    private class MemoryTokens(override var tokens: Tokens?) : TokenStore {
        override suspend fun load() = tokens
        override suspend fun save(tokens: Tokens) { this.tokens = tokens }
        override suspend fun clear() { tokens = null }
    }

    protected lateinit var container: AppContainer
        private set

    /** Giả một form bên dưới đang gửi. */
    protected var formSaving by mutableStateOf(false)

    @Before
    fun setUp() {
        LocalStore(context, PREFIX + "key").rememberUser("u1")
    }

    @After
    fun clean() {
        api.close()
        runBlocking { LocalStore(context, PREFIX + "key").wipe("u1") }
    }

    protected fun launch(signedIn: Boolean = true) {
        container = newContainer(signedIn)
        runBlocking { container.push.markPermissionAsked() }
        compose.setContent {
            UnsavedChanges.Report(unsaved = formSaving, saving = formSaving)
            TeachHubTheme { AppRoot(container) }
        }
    }

    private val prefs = MemoryDataStore()

    private fun newContainer(signedIn: Boolean = true) =
        AppContainer(context, api.url, MemoryTokens(if (signedIn) Tokens("a", "r") else null), LocalStore(context, PREFIX + "key"), prefs)

    /**
     * Như [launch], nhưng `emulateSavedInstanceStateRestore` là hệ thống dừng app rồi mở lại: container và ViewModel đều mới, chỉ còn
     * trạng thái đã lưu và dữ liệu trên máy.
     */
    protected fun launchRestorable(): StateRestorationTester {
        var first: AppContainer? = newContainer()
        runBlocking { first!!.push.markPermissionAsked() }
        val tester = StateRestorationTester(compose)
        tester.setContent {
            val app = remember { (first ?: newContainer()).also { first = null; container = it } }
            // Kho ViewModel của Activity sống qua lần khôi phục giả, nên mỗi lần dựng dùng kho riêng.
            val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
            DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { TeachHubTheme { AppRoot(app) } }
        }
        return tester
    }

    protected fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    protected fun waitForText(text: String) = compose.waitUntil(TIMEOUT_MS) { shown(text) }
    protected fun waitGone(text: String) = compose.waitUntil(TIMEOUT_MS) { !shown(text) }
    protected fun tap(text: String) = compose.onNode(hasText(text) and hasClickAction()).performClick()
    /** Bấm qua semantics vì bàn phím có thể đang đẩy bố cục. */
    protected fun press(text: String) = compose.onNode(hasText(text) and hasClickAction()).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    protected fun waitTeacher() = compose.waitUntil(TIMEOUT_MS) { teacherChip() }
    protected fun teacherChip() = compose.onAllNodes(hasContentDescription("Vai trò Giáo viên")).fetchSemanticsNodes().isNotEmpty()
}

/** Trả lời theo đường dẫn; đường khác 404. */
internal class AppServer {
    /** Trả lời riêng của từng ca, trước các đường có sẵn. */
    @Volatile var extra: (RecordedRequest) -> String? = { null }
    @Volatile var extraResponse: (RecordedRequest) -> MockResponse? = { null }

    @Volatile var roles = listOf(TEACHER)
    @Volatile var lastMembership: String? = null
    @Volatile var consented = true
    @Volatile var previewCode = 200
    @Volatile var meCode = 200
    @Volatile var dropPreview = false

    /** Nhận xong rồi đứt kết nối trước khi trả lời. */
    @Volatile var dropAcceptResponse = false

    val calls = CopyOnWriteArrayList<String>()
    val previews = CopyOnWriteArrayList<String>()

    /** (Idempotency-Key, mã). */
    val accepts = CopyOnWriteArrayList<Pair<String?, String>>()

    @Volatile private var linked = false
    private val server = MockWebServer()
    val url get() = "http://localhost:${server.port}/v1"

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
        server.start()
    }

    fun close() = server.close()

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build()
    private fun drop() = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
    private fun token(r: RecordedRequest) = Regex("\"token\":\"([^\"]*)\"").find(r.body!!.utf8())!!.groupValues[1]

    private fun answer(r: RecordedRequest): MockResponse {
        val path = r.url.encodedPath.removePrefix("/v1/")
        calls += path
        extraResponse(r)?.let { return it }
        extra(r)?.let { return json(200, it) }
        return when (path) {
            "auth/otp/send" -> MockResponse.Builder().code(204).build()
            "auth/login" -> json(200, """{"access_token":"a","refresh_token":"r","expires_in":900,"user":$USER}""")
            "auth/me" -> if (meCode == 200) json(200, USER) else json(meCode, """{"code":"INTERNAL_ERROR"}""")
            "me/memberships" -> json(200, """{"items":[${roles.joinToString(",")}],"lastMembershipId":${lastMembership?.let { "\"$it\"" }}}""")
            // Hôm nay tải được để bên dưới thẻ không có nút "Thử lại" thứ hai.
            "sessions" -> json(200, """{"items":[]}""")
            "classes" -> json(200, """{"items":[],"total":0}""")
            "billing-periods" -> json(200, """{"items":[$PERIOD],"total":1}""")
            "billing-periods/p1" -> json(
                200,
                PERIOD.dropLast(1) + ""","invoices":{"items":[{"id":"i1","status":"draft","studentId":"s9","studentName":"Học viên Một","totalAmount":1000000}],"total":1,"page":1}}""",
            )
            "billing-periods/p1/issue" -> json(422, """{"code":"PAYOUT_ACCOUNT_MISSING"}""")
            "banks" -> json(200, """{"items":[{"bin":"970436","shortName":"Vietcombank","name":"Ngân hàng giả","transferSupported":true}]}""")
            "payout-accounts" -> if (r.method == "POST") json(201, "{}") else json(200, """{"items":[]}""")
            "invites/preview" -> {
                previews += token(r)
                when {
                    dropPreview -> drop()
                    previewCode != 200 -> json(previewCode, """{"code":"INVITE_INVALID"}""")
                    else -> json(200, """{"teacherName":"Cô Minh Hạnh","studentGivenName":"Nam","expiresAt":"${EXPIRES}"}""")
                }
            }
            "invites/accept" -> when {
                !consented -> json(403, """{"code":"CONSENT_REQUIRED","details":{"termsVersion":"2026-12-01"}}""").also { accepts += r.headers["Idempotency-Key"] to token(r) }
                else -> {
                    accepts += r.headers["Idempotency-Key"] to token(r)
                    linked = true
                    if (PARENT !in roles) roles = roles + PARENT
                    if (dropAcceptResponse) drop() else json(200, """{"membershipId":"m2","studentId":"s1","studentName":"Nguyễn Nam"}""")
                }
            }
            "consents" -> {
                consented = true
                json(201, """{"id":"c1","termsVersion":"2026-12-01"}""")
            }
            "family/students" -> json(
                200,
                if (linked) """{"items":[{"id":"s1","fullName":"Nguyễn Nam","classes":[{"id":"c1","name":"Toán 9A","teacherName":"Cô Minh Hạnh"}]}]}""" else """{"items":[]}""",
            )
            else -> if (Regex("family/students/[^/]+/grades").matches(path)) json(200, """{"classes":[]}""") else MockResponse.Builder().code(404).build()
        }
    }

    companion object {
        const val TEACHER = """{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1","timezone":"Asia/Ho_Chi_Minh"}"""
        const val PARENT = """{"id":"m2","role":"parent","label":"Phụ huynh của Nam"}"""
        private const val PERIOD =
            """{"id":"p1","periodMonth":"2099-12-01","closeDate":"2099-12-31","dueDate":"2099-12-31","status":"drafting","draftCount":1,"issuedCount":0,"draftTotalAmount":1000000,"issuedTotalAmount":0}"""
        private const val USER = """{"id":"u1","email":"ph@example.com","displayName":null,"permissions":[]}"""

        /** 17:30 ngày 16/11/2099 theo múi giờ của máy chạy test. */
        private val EXPIRES = java.time.LocalDateTime.of(2099, 11, 16, 17, 30).atZone(java.time.ZoneId.systemDefault()).toInstant().toString()
    }
}
