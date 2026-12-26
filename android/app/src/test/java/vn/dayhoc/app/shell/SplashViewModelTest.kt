package vn.dayhoc.app.shell

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.auth.TokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.localdb.MemoryJsonCache
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.session.FakeSessionApi
import vn.dayhoc.app.core.session.MembershipDto
import vn.dayhoc.app.core.session.MembershipStore
import vn.dayhoc.app.core.session.MembershipsResponse
import vn.dayhoc.app.core.session.MemoryDataStore
import vn.dayhoc.app.core.session.Roles
import vn.dayhoc.app.core.session.SessionApi

/** D1: mở app lạnh, dùng chung cho Splash và khôi phục từ Recents. */
@OptIn(ExperimentalCoroutinesApi::class)
class SplashViewModelTest {
    /** Token chỉ có trong bộ nhớ sau khi `load`, như bản thật. */
    private class DiskTokens(var disk: Tokens?) : TokenStore {
        override var tokens: Tokens? = null
        override suspend fun load() = disk.also { tokens = it }
        override suspend fun save(tokens: Tokens) { disk = tokens; this.tokens = tokens }
        override suspend fun clear() { disk = null; tokens = null }
    }

    private val tokens = DiskTokens(Tokens("a", "r"))
    private val cache = MemoryJsonCache()
    private val prefs = MemoryDataStore()
    private var respond: suspend () -> MembershipsResponse = { MembershipsResponse(listOf(MembershipDto("m1", Roles.TEACHER, "Giáo viên"))) }
    private val api = object : SessionApi by FakeSessionApi() {
        override suspend fun memberships(): MembershipsResponse {
            assertTrue("gọi API khi chưa nạp token", tokens.tokens != null)
            return respond()
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = SplashViewModel(
        tokens, MembershipStore(api, prefs, CoroutineScope(SupervisorJob() + Dispatchers.Main), cache, { tokens.tokens != null }),
    )

    @Test
    fun `chua dang nhap thi ve Dang nhap, khong goi API`() = runTest {
        tokens.disk = null
        val vm = vm()
        advanceUntilIdle()
        assertEquals(SplashDest.Login, vm.dest.value)
    }

    @Test
    fun `mat mang da co ban luu thi vao khong gian, khong ket`() = runTest {
        vm()
        advanceUntilIdle()
        respond = { throw ApiError.Network }
        val vm = vm()
        advanceUntilIdle()
        assertEquals(SplashDest.Space(Roles.TEACHER), vm.dest.value)
        assertFalse(vm.failed.value)
    }

    @Test
    fun `mat mang chua co ban luu thi bao loi, Thu lai vao duoc`() = runTest {
        val ok = respond
        respond = { throw ApiError.Network }
        val vm = vm()
        advanceUntilIdle()
        assertNull(vm.dest.value)
        assertTrue(vm.failed.value)
        respond = ok
        vm.start()
        advanceUntilIdle()
        assertEquals(SplashDest.Space(Roles.TEACHER), vm.dest.value)
    }

    @Test
    fun `401 ve Dang nhap du co ban luu`() = runTest {
        vm()
        advanceUntilIdle()
        respond = { throw ApiError.Http(ApiError.UNAUTHENTICATED, 401) }
        val rejected = vm()
        advanceUntilIdle()
        assertEquals(SplashDest.Login, rejected.dest.value)

        // Refresh token bị từ chối: TokenAuthenticator đã xóa token.
        respond = { tokens.clear(); throw ApiError.Http(ApiError.TOKEN_EXPIRED, 401) }
        val expired = vm()
        advanceUntilIdle()
        assertEquals(SplashDest.Login, expired.dest.value)
    }
}
