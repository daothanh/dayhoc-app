package vn.dayhoc.app.teacher.fees

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.auth.InMemoryTokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.network.Network

/** Xử lý lần báo qua HTTP thật. */
class TransferClaimNetworkTest {
    private val server = MockWebServer()
    private lateinit var api: TransferClaimApi

    @Before
    fun setUp() {
        server.start()
        api = transferClaimApi(Network(server.url("/v1").toString(), InMemoryTokenStore(Tokens("at", "rt")), "test", httpLogging = false))
    }

    @After
    fun tearDown() = server.close()

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    @Test
    fun `body dung contract, phan hoi thua truong van doc duoc`() = runBlocking {
        server.enqueue(json("""{"claim":{"id":"c1","status":"confirmed","la":1},"result":{"payment":{"id":"p1"}}}"""))
        server.enqueue(json("""{"claim":{"id":"c1","status":"rejected"},"result":null}"""))
        assertEquals("confirmed", api.resolve("c1", "k1", ResolveClaimRequest("confirm", amount = 1_000, paidOn = "2026-12-06")).claim.status)
        assertEquals("rejected", api.resolve("c1", "k2", ResolveClaimRequest("reject", reason = "Lý do")).claim.status)
        val first = server.takeRequest()
        assertEquals("/v1/payment-claims/c1/resolve", first.url.encodedPath)
        assertEquals("k1", first.headers["Idempotency-Key"])
        assertEquals("""{"decision":"confirm","amount":1000,"paidOn":"2026-12-06"}""", first.body?.utf8())
        assertEquals("""{"decision":"reject","reason":"Lý do"}""", server.takeRequest().body?.utf8())
    }

    @Test
    fun `dut sau khi server nhan thi khong tu gui lai`() = runBlocking {
        // Kết nối dùng lại là lúc OkHttp hay tự gửi lại.
        server.enqueue(json("""{"items":[]}"""))
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        server.enqueue(json("""{"claim":{"status":"confirmed"}}"""))
        api.claims("i0")
        assertTrue(runCatching { api.resolve("c1", "k1", ResolveClaimRequest("reject", reason = "x")) }.isFailure)
        assertEquals(2, server.requestCount)
    }
}
