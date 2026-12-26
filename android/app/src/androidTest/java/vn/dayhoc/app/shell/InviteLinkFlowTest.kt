package vn.dayhoc.app.shell

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import vn.dayhoc.app.AppContainer
import vn.dayhoc.app.DayHocApp
import vn.dayhoc.app.InviteLinkActivity
import vn.dayhoc.app.MainActivity
import vn.dayhoc.app.core.UnsavedChanges
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.core.localdb.LocalStore
import vn.dayhoc.app.core.scrollAndClick

private const val TIMEOUT_MS = 20_000L
private const val PREFIX = "invite_link_test_"
private const val SECRET = "biMat-invite_token-9f3k2"
private const val LINK = "https://dayhoc.app/i/#t=$SECRET"

/** APP-5 ở mức app: [AppRoot] với [AppContainer], Retrofit thật; server giả trong máy, dữ liệu riêng của test. */
class InviteLinkFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val context = object : ContextWrapper(target) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = super.getDatabasePath(PREFIX + File(name).name.removePrefix(PREFIX))
        override fun deleteDatabase(name: String) = super.deleteDatabase(PREFIX + name)
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences(PREFIX + name, mode)
    }
    private val api = InviteServer()

    private class MemoryTokens(override var tokens: Tokens?) : TokenStore {
        override suspend fun load() = tokens
        override suspend fun save(tokens: Tokens) { this.tokens = tokens }
        override suspend fun clear() { tokens = null }
    }

    private lateinit var container: AppContainer

    /** Giả một form bên dưới đang gửi. */
    private var formSaving by mutableStateOf(false)

    @Before
    fun setUp() {
        LocalStore(context, PREFIX + "key").rememberUser("u1")
    }

    @After
    fun clean() {
        api.close()
        runBlocking { LocalStore(context, PREFIX + "key").wipe("u1") }
    }

    private fun launch(signedIn: Boolean = true) {
        container = AppContainer(context, api.url, MemoryTokens(if (signedIn) Tokens("a", "r") else null), LocalStore(context, PREFIX + "key"), MemoryDataStore())
        runBlocking { container.push.markPermissionAsked() }
        compose.setContent {
            UnsavedChanges.Report(unsaved = formSaving, saving = formSaving)
            TeachHubTheme { AppRoot(container) }
        }
    }

    private fun openLink(link: String = LINK) = InstrumentationRegistry.getInstrumentation().runOnMainSync { container.invites.open(link) }

    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun waitForText(text: String) = compose.waitUntil(TIMEOUT_MS) { shown(text) }
    private fun waitGone(text: String) = compose.waitUntil(TIMEOUT_MS) { !shown(text) }
    private fun tap(text: String) = compose.onNode(hasText(text) and hasClickAction()).performClick()
    /** Bấm qua semantics vì bàn phím có thể đang đẩy bố cục. */
    private fun press(text: String) = compose.onNode(hasText(text) and hasClickAction()).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    private fun waitTeacher() = compose.waitUntil(TIMEOUT_MS) { teacherChip() }
    private fun teacherChip() = compose.onAllNodes(hasContentDescription("Vai trò Giáo viên")).fetchSemanticsNodes().isNotEmpty()

    /** Mã mời không nằm trong file nào của app (kể cả CSDL và prefs), cũng không trong log của tiến trình. */
    private fun assertSecretNotStored() {
        val secret = SECRET.toByteArray().toString(Charsets.ISO_8859_1)
        val leaked = target.dataDir.walkTopDown().onEnter { it.name != "code_cache" }.filter { it.isFile && it.canRead() }
            .filter { it.readBytes().toString(Charsets.ISO_8859_1).contains(secret) }.map { it.path }.toList()
        assertEquals(emptyList<String>(), leaked)
        val log = ProcessBuilder("logcat", "-d", "--pid=${android.os.Process.myPid()}").redirectErrorStream(true).start()
            .inputStream.bufferedReader().readText()
        assertTrue("đọc được log", log.isNotBlank())
        assertFalse(log.contains(SECRET))
    }

    @Test
    fun D1_18_link_luc_chua_dang_nhap_dang_nhap_xong_hien_the_Ket_noi_thi_thay_con() {
        api.roles = emptyList()
        launch(signedIn = false)
        waitForText("Gửi mã đăng nhập")
        openLink()
        waitForText("Đăng nhập để xem lời mời")
        assertEquals("chưa đăng nhập thì chưa gọi server", 0, api.previews.size)

        compose.onNode(hasSetTextAction()).performTextInput("ph@example.com")
        compose.onNode(hasText("Gửi mã đăng nhập") and hasClickAction()).scrollAndClick()
        compose.waitUntil(TIMEOUT_MS) { api.calls.contains("auth/otp/send") && !shown("Gửi mã đăng nhập") }
        compose.onNode(hasSetTextAction()).performTextInput("123456")

        waitForText("Cô Minh Hạnh")
        compose.onNodeWithText("mời anh/chị theo dõi việc học của Nam.").assertIsDisplayed()
        compose.onNodeWithText("17:30, 16/11/2099").assertExists()
        waitForText("ph@example.com")
        tap("Kết nối")

        waitForText("Nguyễn Nam ▾")
        waitForText("Đã thêm Nguyễn Nam")
        compose.runOnIdle { assertNull(container.invites.state.value) }
        assertEquals(listOf(SECRET), api.accepts.map { it.second })
        assertSecretNotStored()
    }

    @Test
    fun D1_19_giao_vien_dang_dien_form_khong_doi_vai_tro_khong_mat_noi_dung_toi_khi_nhan_xong() {
        launch()
        waitTeacher()
        compose.onNode(hasText("Lớp") and hasClickAction()).performClick()
        waitForText("Chưa có lớp nào")
        tap("Tạo lớp")
        waitForText("Tạo lớp mới")
        compose.onNode(hasSetTextAction() and hasText("VD: Toán 9A")).performTextInput("Hóa 10 nâng cao")

        openLink()
        waitForText("Cô Minh Hạnh")
        assertEquals("m1", container.membershipStore.state.value.active?.id)

        // Ở lại: về form, chưa nhận.
        tap("Kết nối")
        waitForText("Bỏ thay đổi?")
        tap("Tiếp tục sửa")
        waitGone("Lời mời từ")
        compose.onNodeWithText("Hóa 10 nâng cao").assertExists()
        assertEquals(0, api.accepts.size)

        // Chọn bỏ mà mất phản hồi: chưa bỏ gì, đóng thẻ thì form còn nguyên.
        openLink()
        waitForText("Cô Minh Hạnh")
        api.dropAcceptResponse = true
        tap("Kết nối")
        waitForText("Bỏ thay đổi?")
        tap("Bỏ thay đổi")
        waitForText("Chưa rõ đã kết nối chưa")
        compose.onNodeWithText("Hóa 10 nâng cao").assertExists()
        assertEquals("m1", container.membershipStore.state.value.active?.id)

        api.dropAcceptResponse = false
        tap("Kết nối")
        waitForText("Nguyễn Nam ▾")
        assertFalse(shown("Hóa 10 nâng cao"))
        assertEquals("gửi lại cùng khóa", 1, api.accepts.map { it.first }.distinct().size)
    }

    @Test
    fun D1_20_link_het_han_bao_ro_khong_co_vai_tro_moi() {
        api.previewCode = 410
        launch()
        waitTeacher()
        openLink()
        waitForText("Link mời không dùng được")
        compose.onNodeWithText("Nhờ giáo viên gửi link mới", substring = true).assertIsDisplayed()
        tap("Đóng")
        waitGone("Link mời không dùng được")
        assertTrue(teacherChip())
        assertEquals(0, api.accepts.size)
        assertEquals(listOf("tenant_owner"), container.membershipStore.state.value.items.map { it.role })
    }

    @Test
    fun D1_29_37_tu_choi_dong_y_giu_vai_tro_cu_dong_y_thi_nhan() {
        api.consented = false
        launch()
        waitTeacher()
        openLink()
        waitForText("Cô Minh Hạnh")
        tap("Kết nối")
        waitForText("Một bước nữa")
        compose.onNode(hasText("Đồng ý & tiếp tục") and hasClickAction()).assertIsNotEnabled()
        compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()
        waitForText("Lời mời từ")
        assertFalse(shown("Chưa kết nối được"))
        assertEquals("m1", container.membershipStore.state.value.active?.id)
        assertEquals(1, api.roles.size)

        tap("Kết nối")
        waitForText("Một bước nữa")
        compose.onNode(isToggleable()).performClick()
        tap("Đồng ý & tiếp tục")
        waitForText("Nguyễn Nam ▾")
        assertEquals(1, api.accepts.map { it.first }.distinct().size)
        assertSecretNotStored()
    }

    @Test
    fun mat_mang_khi_xem_truoc_giu_loi_moi_va_thu_lai() {
        launch()
        waitTeacher()
        api.dropPreview = true
        openLink()
        waitForText("Chưa mở được lời mời")
        api.dropPreview = false
        tap("Thử lại")
        waitForText("Cô Minh Hạnh")
        tap("Để sau")
        waitGone("Cô Minh Hạnh")
        assertTrue(teacherChip())
    }

    /** E2: dán link ở P05a đi qua cùng thẻ, sheet dán link đóng lại. */
    @Test
    fun dan_link_o_khong_gian_phu_huynh_di_qua_the() {
        api.roles = listOf(InviteServer.PARENT)
        launch()
        waitForText("Chưa kết nối với lớp nào")
        tap("Dán link hoặc nhập mã mời")
        waitForText("Nhập mã mời hoặc dán link")
        compose.onNode(hasSetTextAction()).performTextInput("Mời anh/chị: $LINK\nHoặc nhập mã 7K3QZ9XM")
        compose.onNode(hasText("Tiếp tục") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitForText("Cô Minh Hạnh")
        waitGone("Nhập mã mời hoặc dán link")
        assertEquals(0, api.accepts.size)
        tap("Kết nối")
        waitForText("Nguyễn Nam ▾")
        // Màn phụ huynh cũ (sắp hủy) không được nuốt lời báo của màn mới.
        waitForText("Đã thêm Nguyễn Nam")
        assertSecretNotStored()
    }

    /** Máy dùng chung: chưa biết đang đăng nhập bằng tài khoản nào thì chưa cho kết nối. */
    @Test
    fun chua_tai_duoc_tai_khoan_thi_khoa_Ket_noi_va_cho_thu_lai() {
        api.meCode = 500
        launch()
        waitTeacher()
        openLink()
        waitForText("Chưa tải được tài khoản")
        compose.onNode(hasText("Kết nối") and hasClickAction()).assertIsNotEnabled()
        api.meCode = 200
        tap("Thử lại")
        waitForText("ph@example.com")
        tap("Kết nối")
        waitForText("Nguyễn Nam ▾")
        assertEquals(1, api.accepts.size)
    }

    @Test
    fun form_ben_duoi_dang_gui_thi_cho_xong_moi_cho_ket_noi() {
        launch()
        waitTeacher()
        formSaving = true
        openLink()
        waitForText("ph@example.com")
        compose.onNode(hasText("Chờ lưu xong…") and hasClickAction()).assertIsNotEnabled()
        assertFalse(shown("Bỏ thay đổi?"))
        formSaving = false
        waitForText("Kết nối")
        tap("Kết nối")
        waitForText("Nguyễn Nam ▾")
    }

    /** Push mở màn Thông báo chồng lên form: form không còn trên màn hình nhưng vẫn mất nếu nhận lời mời. */
    @Test
    fun form_bi_man_thong_bao_che_van_hoi_truoc_khi_bo() {
        launch()
        waitTeacher()
        compose.onNode(hasText("Lớp") and hasClickAction()).performClick()
        waitForText("Chưa có lớp nào")
        tap("Tạo lớp")
        waitForText("Tạo lớp mới")
        compose.onNode(hasSetTextAction() and hasText("VD: Toán 9A")).performTextInput("Hóa 10 nâng cao")
        container.push.openNotifications.value = true
        waitGone("Hóa 10 nâng cao")

        openLink()
        waitForText("ph@example.com")
        tap("Kết nối")
        waitForText("Bỏ thay đổi?")
        tap("Tiếp tục sửa")
        waitGone("Lời mời từ")
        assertEquals(0, api.accepts.size)
        compose.onNode(hasContentDescription("Quay lại") and hasClickAction()).performClick()
        waitForText("Hóa 10 nâng cao")
    }

    /** M18: form thêm tài khoản mở từ lúc chốt bị chặn. Ở lại thì nhập tiếp và thêm xong vẫn về màn chốt. */
    @Test
    fun form_them_tai_khoan_tu_loi_tat_o_lai_thi_them_xong_ve_man_chot() {
        launch()
        waitTeacher()
        compose.onNode(hasText("Học phí") and hasClickAction()).performClick()
        waitForText("Chốt & gửi 1 hóa đơn")
        press("Chốt & gửi 1 hóa đơn")
        waitForText("Chốt & gửi 1 hóa đơn?")
        press("Chốt & gửi")
        waitForText("Chưa có tài khoản nhận tiền")
        press("Thêm tài khoản")
        waitForText("Đây sẽ là tài khoản nhận tiền chính.")
        compose.onNode(hasContentDescription("Ngân hàng")).scrollAndClick()
        waitForText("Vietcombank")
        press("Vietcombank")
        waitGone("Tìm theo tên ngân hàng")
        compose.onNode(hasContentDescription("Số tài khoản")).performTextInput("0123456789")

        openLink()
        waitForText("ph@example.com")
        tap("Kết nối")
        waitForText("Bỏ nội dung đang nhập?")
        tap("Ở lại")
        waitGone("Lời mời từ")
        assertEquals(0, api.accepts.size)
        assertEquals("m1", container.membershipStore.state.value.active?.id)

        compose.onNodeWithText("0123456789").assertExists()
        compose.onNode(hasContentDescription("Tên chủ tài khoản")).performTextInput("Nguyen Thi Lan")
        press("Xem lại")
        waitForText("Đúng rồi, gửi mã")
        press("Đúng rồi, gửi mã")
        waitForText("Mã 6 số đã gửi tới")
        compose.onNode(hasContentDescription("Mã 6 số")).performTextInput("123456")
        press("Thêm tài khoản")
        waitForText("Đã thêm tài khoản nhận tiền. Bấm Chốt & gửi để gửi hóa đơn.")
        waitForText("Chốt & gửi 1 hóa đơn")
        compose.runOnIdle { assertNull(UnsavedChanges.prompt) }
    }

    /** Lỗi lúc mở app đã qua: có lời mời thì tự tải lại tài khoản. */
    @Test
    fun co_loi_moi_thi_tu_tai_lai_tai_khoan() {
        api.meCode = 500
        launch()
        waitTeacher()
        compose.waitUntil(TIMEOUT_MS) { "auth/me" in api.calls }
        compose.waitForIdle()
        api.meCode = 200
        openLink()
        waitForText("ph@example.com")
        compose.onNode(hasText("Kết nối") and hasClickAction()).assertIsEnabled()
    }

    @Test
    fun he_thong_chi_dua_dung_link_moi_vao_app() {
        fun handler(link: String) = target.packageManager
            .queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(target.packageName), 0)
            .map { it.activityInfo.name }
        assertEquals(listOf(InviteLinkActivity::class.java.name), handler(LINK))
        for (other in listOf("https://dayhoc.app/i#t=x", "https://dayhoc.app/terms", "http://dayhoc.app/i/#t=x", "https://evil.app/i/#t=x")) {
            assertEquals(other, emptyList<String>(), handler(other))
        }
    }

    /** Intent thật tới [InviteLinkActivity]: mã vào bộ nhớ, [MainActivity] mở bằng intent sạch nên mở lại từ gần đây không dùng lại link. */
    @Test
    fun link_that_mo_app_ma_khong_nam_trong_intent_cua_man_chinh() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val invites = (target.applicationContext as DayHocApp).container.invites
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        try {
            target.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(LINK)).setComponent(ComponentName(target, InviteLinkActivity::class.java)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            val main = instrumentation.waitForMonitorWithTimeout(monitor, TIMEOUT_MS)
            assertNotNull(main)
            instrumentation.runOnMainSync {
                assertNotNull(invites.state.value)
                assertNull(main.intent.data)
                main.finish()
            }
            assertSecretNotStored()
        } finally {
            instrumentation.removeMonitor(monitor)
            instrumentation.runOnMainSync(invites::close)
        }
    }
}

/** Trả lời theo đường dẫn; đường khác 404. */
private class InviteServer {
    @Volatile var roles = listOf(TEACHER)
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
        return when (path) {
            "auth/otp/send" -> MockResponse.Builder().code(204).build()
            "auth/login" -> json(200, """{"access_token":"a","refresh_token":"r","expires_in":900,"user":$USER}""")
            "auth/me" -> if (meCode == 200) json(200, USER) else json(meCode, """{"code":"INTERNAL_ERROR"}""")
            "me/memberships" -> json(200, """{"items":[${roles.joinToString(",")}],"lastMembershipId":null}""")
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
            else -> MockResponse.Builder().code(404).build()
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
