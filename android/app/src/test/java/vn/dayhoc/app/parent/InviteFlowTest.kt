package vn.dayhoc.app.parent

import java.io.IOException
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.session.FakeSessionApi
import vn.dayhoc.app.core.session.MembershipDto
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.MembershipsResponse
import vn.dayhoc.app.core.session.MemoryDataStore
import vn.dayhoc.app.core.session.Roles

private const val LINK = "https://dayhoc.app/i/#t=tok1"
private val TEACHER = MembershipDto("m1", Roles.TEACHER, "Giáo viên · Cô Lan", tenantId = "t1")
private val PARENT = MembershipDto("m2", Roles.PARENT, "Phụ huynh của Nam")

/** APP-5 (E1–E6): link mời → thẻ → Kết nối → đồng ý nếu cần → nhận → mở vai trò Phụ huynh. */
@OptIn(ExperimentalCoroutinesApi::class)
class InviteFlowTest {
    private val api = FakeParentApi()
    private val session = FakeSessionApi().apply { memberships = MembershipsResponse(listOf(TEACHER), "m1") }
    private val selected = MutableStateFlow<String?>(null)
    private lateinit var store: MembershipStore

    private suspend fun TestScope.flow(): InviteFlow {
        store = MembershipStore(session, MemoryDataStore(), backgroundScope)
        store.load()
        api.redeem = { accept() }
        return InviteFlow(api, store, selected, backgroundScope)
    }

    /** Như server: nhận xong mới có vai trò Phụ huynh. */
    private fun accept(): InviteAcceptedDto {
        session.memberships = MembershipsResponse(listOf(TEACHER, PARENT), "m1")
        return InviteAcceptedDto("m2", "st1", "Nguyễn Nam")
    }

    private val InviteFlow.now get() = state.value!!

    private suspend fun TestScope.card(): InviteFlow = flow().also {
        it.open(LINK)
        it.load()
        runCurrent()
        assertEquals(InvitePhase.Card, it.now.phase)
    }

    private fun InviteFlow.tapConnect(scope: TestScope) {
        connect()
        scope.runCurrent()
    }

    private val roles get() = store.state.value.items.map { it.role }

    @Test
    fun `link la bi bo qua, link dung doi man mo the moi goi server`() = runTest {
        val f = flow()
        f.open("https://evil.app/i/#t=tok1")
        f.open(null)
        assertNull(f.state.value)

        f.open(LINK)
        runCurrent()
        // Chưa đăng nhập: chỉ giữ lời mời.
        assertEquals(InvitePhase.Loading, f.now.phase)
        assertEquals(emptyList<String>(), api.calls)

        f.load()
        runCurrent()
        assertEquals("Cô Minh Hạnh", f.now.preview?.teacherName)
        assertEquals(listOf("preview:tok1"), api.calls)
        assertEquals(TEACHER, store.state.value.active)
    }

    @Test
    fun `Ket noi thanh cong mo vai tro Phu huynh va chon con moi`() = runTest {
        val f = card()
        f.connect()
        assertTrue(f.now.connecting)
        f.connect()
        runCurrent()
        assertEquals("bấm hai lần chỉ gửi một", 1, api.inviteKeys.size)
        assertEquals("Nguyễn Nam", f.now.connected)
        assertEquals("st1", selected.value)
        assertEquals(PARENT, store.state.value.active)
        f.close()
        assertNull(f.state.value)
    }

    @Test
    fun `link mat ma, 410, 422 deu bao khong dung duoc va khong co vai tro moi`() = runTest {
        val f = flow()
        f.open("https://dayhoc.app/i/")
        assertEquals(InvitePhase.Invalid, f.now.phase)
        f.load()
        runCurrent()
        assertEquals(emptyList<String>(), api.calls)

        for (e in listOf(ApiError.Http(ParentApi.INVITE_INVALID, 410), ApiError.Http(ApiError.VALIDATION_FAILED, 422))) {
            f.close()
            api.preview = { throw e }
            f.open(LINK)
            f.load()
            runCurrent()
            assertEquals(InvitePhase.Invalid, f.now.phase)
        }
        assertEquals(listOf(Roles.TEACHER), roles)
        assertEquals(TEACHER, store.state.value.active)
    }

    @Test
    fun `het han luc bam Ket noi`() = runTest {
        val f = card()
        api.redeem = { throw ApiError.Http(ParentApi.INVITE_INVALID, 410) }
        f.tapConnect(this)
        assertEquals(InvitePhase.Invalid, f.now.phase)
        assertEquals(listOf(Roles.TEACHER), roles)
    }

    @Test
    fun `mat mang khi xem truoc thi giu loi moi va thu lai duoc`() = runTest {
        val f = flow()
        api.preview = { throw ApiError.Network }
        f.open(LINK)
        f.load()
        runCurrent()
        assertEquals(InvitePhase.Failed, f.now.phase)
        assertEquals(PreviewError.Offline, f.now.previewError)

        api.preview = { throw ApiError.Http(ApiError.RATE_LIMITED, 429) }
        f.load()
        assertTrue(f.now.loading)
        assertEquals("giữ màn khi thử lại", InvitePhase.Failed, f.now.phase)
        runCurrent()
        assertEquals(PreviewError.RateLimited, f.now.previewError)

        api.preview = { InvitePreviewDto("Cô Lan", "Nam", "2026-12-30T10:30:00Z") }
        f.load()
        runCurrent()
        assertEquals(InvitePhase.Card, f.now.phase)
        assertFalse(f.now.loading)
    }

    @Test
    fun `chua gui duoc thi bao chua ket noi, mat phan hoi thi bao chua ro, gui lai cung khoa`() = runTest {
        val f = card()
        api.redeem = { throw UnknownHostException() }
        f.tapConnect(this)
        assertEquals(ConnectError.NotConnected, f.now.error)

        api.redeem = { accept(); throw IOException("đứt giữa chừng") }
        f.tapConnect(this)
        assertEquals(ConnectError.Unsure, f.now.error)
        assertEquals(InvitePhase.Card, f.now.phase)

        // Lần sau chắc chắn chưa đi, nhưng lần trước vẫn có thể đã xong.
        api.redeem = { throw UnknownHostException() }
        f.tapConnect(this)
        assertEquals(ConnectError.Unsure, f.now.error)

        api.redeem = { accept() }
        f.tapConnect(this)
        assertEquals("Nguyễn Nam", f.now.connected)
        assertEquals(4, api.inviteKeys.size)
        assertEquals(1, api.inviteKeys.distinct().size)
    }

    @Test
    fun `5xx va dang xu ly la chua ro, 429 thi khong`() = runTest {
        val f = card()
        api.redeem = { throw ApiError.Http(ApiError.RATE_LIMITED, 429) }
        f.tapConnect(this)
        assertEquals(ConnectError.RateLimited, f.now.error)
        api.redeem = { throw UnknownHostException() }
        f.tapConnect(this)
        assertEquals(ConnectError.NotConnected, f.now.error)
        api.redeem = { throw ApiError.Http(ApiError.IDEMPOTENCY_IN_PROGRESS, 409) }
        f.tapConnect(this)
        assertEquals(ConnectError.Unsure, f.now.error)
    }

    @Test
    fun `gui lai qua 10 phut server tra CONFLICT_STALE nghia la da nhan tu truoc`() = runTest {
        val f = card()
        api.redeem = { accept(); throw IOException() }
        f.tapConnect(this)
        api.redeem = { throw ApiError.Http(ApiError.CONFLICT_STALE, 409) }
        f.tapConnect(this)
        assertEquals("Nam", f.now.connected)
        assertEquals(PARENT, store.state.value.active)
    }

    @Test
    fun `da nhan nhung chua tai duoc vai tro thi khong nhan lai, chi mo lai`() = runTest {
        val f = card()
        session.membershipsError = ApiError.Network
        f.tapConnect(this)
        assertEquals(ConnectError.NotOpened, f.now.error)
        assertNull(f.now.connected)
        assertEquals(TEACHER, store.state.value.active)

        session.membershipsError = null
        f.tapConnect(this)
        assertEquals("Nguyễn Nam", f.now.connected)
        assertEquals(1, api.inviteKeys.size)
    }

    @Test
    fun `da co vai tro Phu huynh thi mo luon du chua tai lai duoc`() = runTest {
        session.memberships = MembershipsResponse(listOf(TEACHER, PARENT), "m1")
        val f = card()
        session.membershipsError = ApiError.Network
        f.tapConnect(this)
        assertEquals("Nguyễn Nam", f.now.connected)
        assertEquals(PARENT, store.state.value.active)
    }

    @Test
    fun `can dong y thi qua P01a roi tu nhan cung khoa`() = runTest {
        val f = card()
        api.redeem = { throw consentRequired("v1") }
        f.tapConnect(this)
        assertEquals(InvitePhase.Consent, f.now.phase)
        assertEquals("v1", f.now.termsVersion)
        assertFalse(f.now.connecting)

        api.redeem = { accept() }
        f.agree()
        f.agree()
        runCurrent()
        assertEquals("Nguyễn Nam", f.now.connected)
        assertEquals(1, api.consentKeys.size)
        assertEquals(1, api.inviteKeys.distinct().size)
    }

    @Test
    fun `tu choi dong y thi ve the, khong loi, khong co vai tro moi`() = runTest {
        val f = card()
        api.redeem = { throw consentRequired() }
        f.tapConnect(this)
        f.declineConsent()
        assertEquals(InvitePhase.Card, f.now.phase)
        assertNull(f.now.error)
        assertEquals(0, api.consentKeys.size)
        assertEquals(listOf(Roles.TEACHER), roles)
        f.close()
        runCurrent()
        assertEquals(TEACHER, store.state.value.active)
    }

    @Test
    fun `dong y loi mang giu khoa, het han sau khi dong y thi bao khong dung duoc`() = runTest {
        val f = card()
        api.redeem = { throw consentRequired() }
        f.tapConnect(this)
        api.accept = { throw ApiError.Network }
        f.agree()
        runCurrent()
        assertEquals(ConsentError.Network, f.now.consentError)
        assertEquals(InvitePhase.Consent, f.now.phase)

        api.accept = { ConsentDto("c1", it.termsVersion) }
        api.redeem = { throw ApiError.Http(ParentApi.INVITE_INVALID, 410) }
        f.agree()
        runCurrent()
        assertEquals(InvitePhase.Invalid, f.now.phase)
        assertEquals(1, api.consentKeys.distinct().size)
        assertEquals(listOf(Roles.TEACHER), roles)
    }

    @Test
    fun `dieu khoan vua doi ban thi doc ban moi roi dong y lai`() = runTest {
        val f = card()
        api.redeem = { throw consentRequired("v1") }
        f.tapConnect(this)
        api.accept = { throw ApiError.Http(ApiError.CONFLICT_STALE, 409) }
        api.status = { ConsentStatusDto("v2") }
        f.agree()
        runCurrent()
        assertEquals(ConsentError.Stale, f.now.consentError)
        assertEquals("v2", f.now.termsVersion)
    }

    @Test
    fun `het phien thi giu loi moi va khoa, bo loi cu`() = runTest {
        val f = card()
        api.redeem = { throw IOException() }
        f.tapConnect(this)
        f.sessionEnded()
        runCurrent()
        assertEquals(InvitePhase.Card, f.now.phase)
        assertNull(f.now.error)
        api.redeem = { accept() }
        f.tapConnect(this)
        assertEquals("Nguyễn Nam", f.now.connected)
        assertEquals(1, api.inviteKeys.distinct().size)
    }

    @Test
    fun `da nhan roi het phien thi bo loi moi, nguoi dang nhap sau khong mo nham`() = runTest {
        val f = card()
        session.membershipsError = ApiError.Network
        f.tapConnect(this)
        f.sessionEnded()
        runCurrent()
        assertNull(f.state.value)
    }

    @Test
    fun `cham lai cung link giu nguyen the, link khac thay the va doi khoa`() = runTest {
        val f = card()
        api.redeem = { throw ApiError.Network }
        f.tapConnect(this)
        f.open(LINK)
        assertEquals(InvitePhase.Card, f.now.phase)
        f.tapConnect(this)

        val before = f.now.id
        f.open("https://dayhoc.app/i/#t=tok2")
        assertEquals(InvitePhase.Loading, f.now.phase)
        assertNotEquals("màn tải thẻ mới theo id", before, f.now.id)
        f.load()
        runCurrent()
        f.tapConnect(this)
        assertEquals("acceptInvite:tok2", api.calls.last())
        assertEquals(api.inviteKeys[0], api.inviteKeys[1])
        assertNotEquals(api.inviteKeys[0], api.inviteKeys[2])
    }

    @Test
    fun `ket qua xem truoc ve muon khong ghi de link moi`() = runTest {
        val f = flow()
        val slow = CompletableDeferred<Unit>()
        api.preview = {
            if (it == "tok1") slow.await()
            InvitePreviewDto("Cô $it", "Nam", "2026-12-30T10:30:00Z")
        }
        f.open(LINK)
        f.load()
        runCurrent()
        f.open("https://dayhoc.app/i/#t=tok2")
        f.load()
        slow.complete(Unit)
        runCurrent()
        assertEquals("Cô tok2", f.now.preview?.teacherName)
    }

    @Test
    fun `link khac den luc dang ket noi thi cho xong moi hien`() = runTest {
        val f = card()
        f.connect()
        f.open("https://dayhoc.app/i/#t=tok2")
        // Đang kết nối thì chưa đóng được: chưa biết kết quả.
        f.close()
        runCurrent()
        assertEquals("Nguyễn Nam", f.now.connected)
        f.close()
        assertEquals(InvitePhase.Loading, f.now.phase)
        f.load()
        runCurrent()
        assertEquals("preview:tok2", api.calls.last())
    }

    @Test
    fun `dong khi chua ro ket qua thi tai lai vai tro nhung khong doi vai tro dang mo`() = runTest {
        val f = card()
        api.redeem = { accept(); throw IOException() }
        f.tapConnect(this)
        f.close()
        runCurrent()
        assertNull(f.state.value)
        assertEquals(listOf(Roles.TEACHER, Roles.PARENT), roles)
        assertEquals(TEACHER, store.state.value.active)
    }

    @Test
    fun `trang thai khong chua ma moi`() = runTest {
        val f = flow()
        f.open("https://dayhoc.app/i/#t=bimat")
        assertFalse(f.now.toString().contains("bimat"))
        f.load()
        runCurrent()
        assertFalse(f.now.toString().contains("bimat"))
    }
}
