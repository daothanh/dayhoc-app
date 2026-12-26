package vn.dayhoc.app.core.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.dayhoc.app.core.localdb.MemoryJsonCache
import vn.dayhoc.app.core.network.ApiError

/** D1, D5, D6: vào app bằng vai trò đã lưu, chỉ khi được phép, và thay ngay khi có bản mới. */
@OptIn(ExperimentalCoroutinesApi::class)
class MembershipCacheTest {
    private val teacher = MembershipDto("m1", Roles.TEACHER, "Giáo viên · Cô Lan", tenantId = "t1", timezone = "Asia/Ho_Chi_Minh")
    private val parent = MembershipDto("m2", Roles.PARENT, "Phụ huynh của Nam")
    private val cache = MemoryJsonCache()
    private val prefs = MemoryDataStore()
    private var signedIn = true
    private var unauthorized = 0
    private var respond: suspend () -> MembershipsResponse = { MembershipsResponse(listOf(teacher, parent), "m1") }
    private val api = object : SessionApi by FakeSessionApi() {
        override suspend fun memberships() = respond()
    }

    /** Tiến trình mới: bộ nhớ rỗng, máy còn bản lưu. */
    private fun TestScope.newStore() = MembershipStore(api, prefs, backgroundScope, cache, { signedIn }) { unauthorized++ }

    private suspend fun TestScope.seeded(): MembershipStore {
        newStore().apply { open() }.select(parent)
        return newStore()
    }

    @Test
    fun `mat mang, 5xx, access token het han ma khong lam moi duoc thi vao dung vai tro dung gan nhat`() = runTest {
        listOf(ApiError.Network, ApiError.Timeout, ApiError.Http("", 503), ApiError.Http(ApiError.TOKEN_EXPIRED, 401)).forEach { error ->
            respond = { MembershipsResponse(listOf(teacher, parent), "m1") }
            val store = seeded()
            respond = { throw error }
            val s = store.open()
            assertEquals("$error", "m2", s.active?.id)
            assertTrue(s.stale)
            assertEquals(s, store.state.value)
            assertEquals(teacher, s.items.first())
        }
    }

    @Test
    fun `401 thi khong dung ban luu`() = runTest {
        val store = seeded()
        respond = { throw ApiError.Http(ApiError.UNAUTHENTICATED, 401) }
        assertTrue(runCatching { store.open() }.exceptionOrNull() is ApiError.Http)
        assertFalse(store.state.value.loaded)
        assertEquals(1, unauthorized)

        // Phiên bị từ chối lúc làm mới token: lời gọi vẫn trả TOKEN_EXPIRED.
        signedIn = false
        respond = { throw ApiError.Http(ApiError.TOKEN_EXPIRED, 401) }
        assertTrue(runCatching { store.open() }.isFailure)
        assertFalse(store.state.value.loaded)
    }

    @Test
    fun `loi 4xx khac hoac chua co ban luu thi bao loi`() = runTest {
        respond = { throw ApiError.Network }
        assertEquals(ApiError.Network, runCatching { newStore().open() }.exceptionOrNull())
        respond = { MembershipsResponse(listOf(teacher)) }
        val store = seeded()
        respond = { throw ApiError.Http("FORBIDDEN", 403) }
        assertTrue(runCatching { store.open() }.exceptionOrNull() is ApiError.Http)
    }

    @Test
    fun `server im lang thi vao sau 5 giay, ban moi ve sau tu thay`() = runTest {
        val store = seeded()
        val late = CompletableDeferred<MembershipsResponse>()
        respond = { late.await() }
        val before = currentTime
        assertTrue(store.open().stale)
        assertEquals(5_000L, currentTime - before)

        late.complete(MembershipsResponse(listOf(teacher), "m1"))
        runCurrent()
        assertEquals(MembershipStore.State(listOf(teacher), teacher, loaded = true), store.state.value)
        assertEquals(parent, store.removed.value)
    }

    @Test
    fun `server im lang roi tra 401 thi bao het phien`() = runTest {
        val store = seeded()
        val late = CompletableDeferred<Unit>()
        respond = { late.await(); throw ApiError.Http(ApiError.UNAUTHENTICATED, 401) }
        store.open()
        assertEquals(0, unauthorized)
        late.complete(Unit)
        runCurrent()
        assertEquals(1, unauthorized)
    }

    @Test
    fun `chua co ban luu thi cho mang, khong cat sau 5 giay`() = runTest {
        val late = CompletableDeferred<MembershipsResponse>()
        respond = { late.await() }
        backgroundScope.launch {
            kotlinx.coroutines.delay(12_000)
            late.complete(MembershipsResponse(listOf(teacher)))
        }
        assertFalse(newStore().open().stale)
    }

    @Test
    fun `co mang lai thi tai ngay, vai tro bi go thi bao, het thi thoi tai`() = runTest {
        val store = seeded()
        var calls = 0
        respond = { calls++; throw ApiError.Network }
        store.open()
        val online = MutableStateFlow(false)
        backgroundScope.launch { store.keepFresh(online) }
        runCurrent()
        assertTrue(store.state.value.stale)

        respond = { calls++; MembershipsResponse(listOf(teacher)) }
        online.value = true
        runCurrent()
        assertFalse(store.state.value.stale)
        assertEquals("m1", store.state.value.active?.id)
        assertEquals(parent, store.removed.value)
        // Bản lưu cũng đã thay: mất mạng lần nữa không thấy vai trò cũ.
        val done = calls
        advanceTimeBy(120_000)
        assertEquals(done, calls)
        respond = { throw ApiError.Network }
        assertEquals(listOf(teacher), newStore().open().items)
    }

    @Test
    fun `server het loi thi tu thay du mang khong doi`() = runTest {
        val store = seeded()
        respond = { throw ApiError.Http("", 503) }
        store.open()
        backgroundScope.launch { store.keepFresh(MutableStateFlow(true)) }
        runCurrent()
        respond = { MembershipsResponse(listOf(teacher, parent)) }
        advanceTimeBy(30_001)
        assertFalse(store.state.value.stale)
        assertNull(store.removed.value)
    }

    @Test
    fun `nguoi khac dang nhap khong thay vai tro cua nguoi truoc`() = runTest {
        seeded()
        cache.user = "u2"
        respond = { throw ApiError.Network }
        assertEquals(ApiError.Network, runCatching { newStore().open() }.exceptionOrNull())

        respond = { MembershipsResponse(listOf(parent)) }
        newStore().open()
        assertEquals(listOf("u2"), cache.entries.keys.map { it.second })
    }

    @Test
    fun `dang xuat giua luc tai thi ket qua muon khong hien lai va khong luu`() = runTest {
        val store = newStore()
        val late = CompletableDeferred<MembershipsResponse>()
        respond = { late.await() }
        backgroundScope.launch { store.open() }
        runCurrent()
        cache.user = null
        store.clear()
        late.complete(MembershipsResponse(listOf(teacher)))
        runCurrent()
        assertEquals(MembershipStore.State(), store.state.value)
        assertTrue(cache.entries.isEmpty())
    }

    @Test
    fun `lan tai cu ve muon khong ghi de lan tai sau`() = runTest {
        val store = newStore()
        val old = CompletableDeferred<MembershipsResponse>()
        respond = { old.await() }
        backgroundScope.launch { store.load() }
        runCurrent()
        respond = { MembershipsResponse(listOf(teacher, parent), "m1") }
        store.load()
        old.complete(MembershipsResponse(listOf(teacher)))
        runCurrent()
        assertEquals(2, store.state.value.items.size)
        assertNull(store.removed.value)
    }

    @Test
    fun `het vai tro o tenant nao thi xoa ban luu cua tenant do`() = runTest {
        newStore().open()
        cache.cache("schedule", "u1", "t1", "{}")
        cache.cache("schedule", "u1", "t2", "{}")
        newStore().open()
        assertEquals(setOf("" to "memberships", "t1" to "schedule"), cache.entries.keys.map { it.third to it.first }.toSet())
        respond = { MembershipsResponse(listOf(parent)) }
        newStore().open()
        assertEquals(listOf("memberships"), cache.entries.keys.map { it.first })
    }

    @Test
    fun `ban moi thay ban luu thi bao tai lai mot lan, dang xuat thi khong`() = runTest {
        val store = seeded()
        var count = 0
        backgroundScope.launch { store.refreshed.collect { count++ } }
        respond = { throw ApiError.Network }
        store.open()
        runCurrent()
        assertEquals(0, count)
        respond = { MembershipsResponse(listOf(teacher, parent)) }
        store.load()
        runCurrent()
        store.load()
        runCurrent()
        assertEquals(1, count)

        respond = { throw ApiError.Network }
        store.clear()
        store.open()
        runCurrent()
        store.clear()
        runCurrent()
        assertEquals(1, count)
    }

    @Test
    fun `ban luu hong thi nhu chua co`() = runTest {
        cache.cache("memberships", "u1", "", "{hỏng")
        respond = { throw ApiError.Network }
        assertEquals(ApiError.Network, runCatching { newStore().open() }.exceptionOrNull())
        respond = { awaitCancellation() }
    }
}
