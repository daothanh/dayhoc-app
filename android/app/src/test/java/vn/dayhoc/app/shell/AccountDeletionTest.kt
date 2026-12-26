package vn.dayhoc.app.shell

import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import vn.dayhoc.app.core.auth.InMemoryTokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.network.Network

internal fun httpError(status: Int, code: String, details: String = "{}") = HttpException(
    Response.error<Unit>(status, """{"code":"$code","message":"x","requestId":"r","details":$details}""".toResponseBody("application/json".toMediaType())),
)

/** Trả lời lần lượt theo [replies]; phần tử là lỗi để ném, `null` = 204. Hết kịch bản thì hỏng test. */
internal class FakeAccountApi(vararg replies: Exception?) : AccountApi {
    val replies = replies.toMutableList()
    data class Call(val bearer: String, val key: String, val otp: String)
    val calls = mutableListOf<Call>()
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun delete(bearer: String, key: String, body: DeleteAccountRequest): Response<Unit> {
        calls += Call(bearer, key, body.otp)
        gate?.await()
        check(replies.isNotEmpty()) { "gửi thừa một lần DELETE" }
        replies.removeAt(0)?.let { throw it }
        return Response.success(204, Unit)
    }
}

/** A9, D1-10, D1-22: chỉ báo đã xóa khi chắc chắn. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountDeletionTest {
    private val tokens = InMemoryTokenStore(Tokens("at", "rt"))
    private val cleaned = mutableListOf<String?>()
    private var user: String? = "u1"
    private var refreshed: suspend () -> Tokens? = { error("không được làm mới phiên") }
    private var keys = 0

    private fun deletion(api: AccountApi, scope: CoroutineScope) = AccountDeletion(
        api, tokens, { refreshed() }, scope, { user }, { cleaned += it }, { "key-${++keys}" },
    )

    private val lost = IOException("đứt giữa chừng")
    private val unauthenticated get() = httpError(401, "UNAUTHENTICATED")

    private fun case(vararg replies: Exception?, block: suspend TestScope.(FakeAccountApi, AccountDeletion) -> Unit) = runTest {
        val api = FakeAccountApi(*replies)
        block(api, deletion(api, this))
    }

    @Test
    fun `204 thi don may cua dung nguoi va bao da xoa`() = case(null) { api, d ->
        assertEquals(DeletionResult.Deleted, d.start("123456"))
        assertEquals(listOf(FakeAccountApi.Call("Bearer at", "key-1", "123456")), api.calls)
        assertEquals(listOf<String?>("u1"), cleaned)
        assertTrue(d.completed.value)
        assertFalse(d.pending.value)
    }

    @Test
    fun `mat phan hoi thi gui lai cung khoa, nhan 204`() = case(lost, null) { api, d ->
        assertEquals(DeletionResult.Deleted, d.start("123456"))
        assertEquals(2, api.calls.size)
        assertEquals(1, api.calls.toSet().size)
    }

    @Test
    fun `mat phan hoi, gui lai nhan 401 UNAUTHENTICATED thi da xoa`() = case(lost, unauthenticated) { _, d ->
        assertEquals(DeletionResult.Deleted, d.start("123456"))
        assertEquals(1, cleaned.size)
    }

    @Test
    fun `lan gui dau da 401 thi chua ro, khong don may`() = case(unauthenticated) { _, d ->
        assertEquals(DeletionResult.Unconfirmed(signedIn = false), d.start("123456"))
        assertTrue(cleaned.isEmpty())
        assertFalse(d.completed.value)
    }

    @Test
    fun `lan dau chac chan chua roi may thi 401 sau do khong tinh la da xoa`() = case(UnknownHostException("api"), unauthenticated) { _, d ->
        assertEquals(DeletionResult.Unconfirmed(signedIn = false), d.start("123456"))
        assertTrue(cleaned.isEmpty())
    }

    @Test
    fun `mat mang ca hai lan thi chua ro va giu khoa, kiem tra lai dung lenh cu`() = case(lost, lost, null) { api, d ->
        assertEquals(DeletionResult.Unconfirmed(signedIn = true), d.start("123456"))
        assertTrue(d.pending.value)
        assertTrue(cleaned.isEmpty())

        assertEquals(DeletionResult.Deleted, d.resend())
        assertEquals(1, api.calls.toSet().size)
    }

    @Test
    fun `loi may chu 500 cung la chua ro`() = case(httpError(500, "INTERNAL"), httpError(503, "SERVICE_UNAVAILABLE")) { _, d ->
        assertEquals(DeletionResult.Unconfirmed(signedIn = true), d.start("123456"))
    }

    @Test
    fun `dang xu ly cung khoa thi khong bao that bai`() =
        case(lost, httpError(409, "IDEMPOTENCY_IN_PROGRESS"), unauthenticated) { _, d ->
            assertEquals(DeletionResult.Unconfirmed(signedIn = true), d.start("123456"))
            assertEquals(DeletionResult.Deleted, d.resend())
        }

    @Test
    fun `may khong con token thi khong gui lai`() = case(lost, lost) { api, d ->
        d.start("123456")
        tokens.clear()
        assertEquals(DeletionResult.Unconfirmed(signedIn = false), d.resend())
        assertEquals(2, api.calls.size)
        assertTrue(cleaned.isEmpty())
    }

    @Test
    fun `token het han thi lam moi phien roi gui lai cung khoa`() = case(httpError(401, "TOKEN_EXPIRED"), null) { api, d ->
        refreshed = { Tokens("at2", "rt2").also { tokens.save(it) } }
        assertEquals(DeletionResult.Deleted, d.start("123456"))
        assertEquals(listOf("Bearer at", "Bearer at2"), api.calls.map { it.bearer })
        assertEquals(1, api.calls.map { it.key }.toSet().size)
    }

    @Test
    fun `token het han, phan hoi lam moi bi rot thi chua ro, con phien`() = case(httpError(401, "TOKEN_EXPIRED")) { _, d ->
        refreshed = { null }
        assertEquals(DeletionResult.Unconfirmed(signedIn = true), d.start("123456"))
        assertTrue(cleaned.isEmpty())
    }

    @Test
    fun `mat phan hoi, token het han, lam moi bi tu choi thi chua ro, het phien`() = case(lost, httpError(401, "TOKEN_EXPIRED")) { _, d ->
        refreshed = { tokens.clear(); null }
        assertEquals(DeletionResult.Unconfirmed(signedIn = false), d.start("123456"))
        assertTrue(cleaned.isEmpty())
        assertTrue(d.pending.value)
    }

    @Test
    fun `sai ma thi bo khoa cu, lan sau khoa moi`() =
        case(httpError(401, "OTP_INVALID", """{"attemptsLeft":3}"""), httpError(401, "OTP_INVALID"), null) { api, d ->
            assertEquals(DeletionResult.WrongCode(3), d.start("111111"))
            assertFalse(d.pending.value)
            assertEquals(DeletionResult.WrongCode(null), d.start("222222"))
            assertEquals(DeletionResult.Deleted, d.start("333333"))
            assertEquals(listOf("key-1", "key-2", "key-3"), api.calls.map { it.key })
        }

    @Test
    fun `mat phan hoi roi gui lai bi bao sai ma nghia la chua xoa`() = case(lost, httpError(401, "OTP_INVALID")) { _, d ->
        assertEquals(DeletionResult.WrongCode(null), d.start("123456"))
        assertTrue(cleaned.isEmpty())
        assertFalse(d.pending.value)
    }

    @Test
    fun `khoa ma, con lop, con nhan su, tu choi khac`() = case(
        httpError(429, "OTP_LOCKED", """{"retryAfterSec":900}"""),
        httpError(409, "CONFLICT_STALE", """{"reason":"TENANT_HAS_ACTIVE_CLASSES"}"""),
        httpError(409, "CONFLICT_STALE", """{"reason":"OWNER_HAS_STAFF"}"""),
        httpError(422, "VALIDATION_FAILED"),
        httpError(429, "RATE_LIMITED"),
    ) { _, d ->
        assertEquals(DeletionResult.Locked(900), d.start("1"))
        assertEquals(DeletionResult.Blocked(DeletionBlock.Classes), d.start("1"))
        assertEquals(DeletionResult.Blocked(DeletionBlock.Staff), d.start("1"))
        assertEquals(DeletionResult.Rejected, d.start("1"))
        assertEquals(DeletionResult.Rejected, d.start("1"))
        assertFalse(d.pending.value)
        assertTrue(cleaned.isEmpty())
    }

    @Test
    fun `mat phan hoi roi bi chan 429 thi van chua ro`() = case(lost, httpError(429, "RATE_LIMITED")) { _, d ->
        assertEquals(DeletionResult.Unconfirmed(signedIn = true), d.start("123456"))
        assertTrue(d.pending.value)
    }

    @Test
    fun `dang xuat hoac doi nguoi trong luc cho thi khong don may cua nguoi moi`() = case(null) { api, d ->
        val gate = CompletableDeferred<Unit>().also { api.gate = it }
        var result: DeletionResult? = null
        launch { result = d.start("123456") }
        advanceUntilIdle()
        d.reset()
        user = "u2"
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(DeletionResult.Unconfirmed(signedIn = true), result)
        assertTrue(cleaned.isEmpty())
        assertFalse(d.completed.value)
    }

    @Test
    fun `man dong giua chung thi lenh van chay het va may van duoc don`() = case(null) { api, d ->
        val gate = CompletableDeferred<Unit>().also { api.gate = it }
        val screen = launch { d.start("123456") }
        advanceUntilIdle()
        screen.cancel()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf<String?>("u1"), cleaned)
        assertTrue(d.completed.value)
    }

    @Test
    fun `mat phan hoi roi nhan ma loi la hoac rong thi van chua ro`() {
        listOf(httpError(404, ""), httpError(403, "FORBIDDEN"), httpError(409, "IDEMPOTENCY_KEY_REUSED"), httpError(409, "CONFLICT_STALE")).forEach { odd ->
            case(lost, odd) { _, d ->
                assertEquals(DeletionResult.Unconfirmed(signedIn = true), d.start("123456"))
                assertTrue(d.pending.value)
            }
        }
        // Mã rõ ràng là chưa xóa thì báo đúng lỗi đó.
        case(lost, httpError(422, "VALIDATION_FAILED")) { _, d -> assertEquals(DeletionResult.Rejected, d.start("123456")) }
    }

    /** Trang chặn mạng, proxy: 200 hay chuyển hướng không phải là đã xóa. */
    @Test
    fun `200 va chuyen huong khong tinh la da xoa, khong di theo`() {
        fun redirect(code: Int) = MockResponse.Builder().code(code).addHeader("Location", "/v1/other").build()
        listOf(MockResponse.Builder().code(200).body("<html>").build(), redirect(302), redirect(307)).forEach { odd ->
            MockWebServer().use { server ->
                server.start()
                repeat(2) { server.enqueue(odd) }
                repeat(2) { server.enqueue(MockResponse.Builder().code(204).build()) }
                val network = Network(server.url("/v1").toString(), tokens, "test", httpLogging = false)
                runBlocking {
                    val d = AccountDeletion(
                        network.manualRetrofit.create(AccountApi::class.java), tokens, network.authenticator::refresh, this, { "u1" }, { cleaned += it }, { "k" },
                    )
                    assertEquals(DeletionResult.Unconfirmed(signedIn = true), d.start("123456"))
                }
                repeat(server.requestCount) { assertEquals("/v1/me", server.takeRequest().url.encodedPath) }
                assertTrue(cleaned.isEmpty())
            }
        }
    }

    /** Qua mạng thật (server giả): 401 `OTP_INVALID` không kéo theo làm mới phiên và gửi lại, vì mỗi lần gửi tốn một lượt nhập. */
    @Test
    fun `sai ma chi gui dung mot DELETE, kem token, khoa va ma`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(401).body("""{"code":"OTP_INVALID","message":"x","requestId":"r","details":{"attemptsLeft":4}}""").build())
            val network = Network(server.url("/v1").toString(), tokens, "test", httpLogging = false)
            runBlocking {
                val d = AccountDeletion(
                    network.manualRetrofit.create(AccountApi::class.java), tokens, network.authenticator::refresh, this, { "u1" }, { cleaned += it }, { "k" },
                )
                assertEquals(DeletionResult.WrongCode(4), d.start("123456"))
            }
            assertEquals(1, server.requestCount)
            val sent = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("DELETE", sent.method)
            assertEquals("/v1/me", sent.url.encodedPath)
            assertEquals("Bearer at", sent.headers["Authorization"])
            assertEquals("k", sent.headers["Idempotency-Key"])
            assertEquals("""{"otp":"123456"}""", sent.body?.utf8())
            assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
        }
    }

    @Test
    fun `204 va 401 qua mang that, refresh bi tu choi thi khong bao da xoa`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(401).body("""{"code":"TOKEN_EXPIRED","message":"x","requestId":"r"}""").build())
            server.enqueue(MockResponse.Builder().code(401).body("""{"code":"UNAUTHENTICATED","message":"x","requestId":"r"}""").build())
            val network = Network(server.url("/v1").toString(), tokens, "test", httpLogging = false)
            runBlocking {
                val d = AccountDeletion(
                    network.manualRetrofit.create(AccountApi::class.java), tokens, network.authenticator::refresh, this, { "u1" }, { cleaned += it }, { "k" },
                )
                assertEquals(DeletionResult.Unconfirmed(signedIn = false), d.start("123456"))
            }
            assertTrue(cleaned.isEmpty())
            assertTrue(network.authenticator.sessionExpired.value)

            tokens.let { runBlocking { it.save(Tokens("at", "rt")) } }
            server.enqueue(MockResponse.Builder().code(204).build())
            runBlocking {
                val d = AccountDeletion(
                    network.manualRetrofit.create(AccountApi::class.java), tokens, network.authenticator::refresh, this, { "u1" }, { cleaned += it }, { "k" },
                )
                assertEquals(DeletionResult.Deleted, d.start("123456"))
            }
        }
    }
}
