package vn.dayhoc.app.teacher.payout

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.dayhoc.app.core.auth.InMemoryTokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.billing.BankCatalog
import vn.dayhoc.app.core.billing.BanksApi
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.Network

/** Qua Retrofit thật, server giả. */
class PayoutWireTest {
    private val tokens = InMemoryTokenStore(Tokens("at", "rt"))

    private fun serve(vararg replies: MockResponse, block: suspend (Network, MockWebServer) -> Unit) = MockWebServer().use { server ->
        server.start()
        replies.forEach(server::enqueue)
        runBlocking { block(Network(server.url("/v1").toString(), tokens, "test", httpLogging = false), server) }
    }

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).body(body).build()

    private fun sender(n: Network) = PayoutSender(tokens, n.authenticator::refresh)

    @Test
    fun `sai ma chi gui dung mot lan, khong lam moi phien`() =
        serve(json(401, """{"code":"OTP_INVALID","message":"x","requestId":"r","details":{"attemptsLeft":4}}""")) { n, server ->
            val api = n.manualRetrofit.create(PayoutWriteApi::class.java)
            val r = sender(n).send(PayoutCommand(PayoutOp.Add("i"), 201) { b, k -> api.create(b, k, CreatePayoutRequest("i", "970436", "0123456", "LAN", "123456")) })
            assertEquals(4, (r as SendResult.Refused).error.detailInt("attemptsLeft"))
            assertEquals(1, server.requestCount)
            val sent = server.takeRequest()
            assertEquals("/v1/payout-accounts", sent.url.encodedPath)
            assertEquals("Bearer at", sent.headers["Authorization"])
            assertTrue(sent.headers["Idempotency-Key"]!!.length == 36)
            assertEquals("""{"id":"i","bankBin":"970436","accountNo":"0123456","accountName":"LAN","otpCode":"123456"}""", sent.body?.utf8())
        }

    @Test
    fun `chi gui truong doi, xoa khong ma gui body rong`() = serve(json(200, """{"id":"a"}"""), json(204, "")) { n, server ->
        val api = n.manualRetrofit.create(PayoutWriteApi::class.java)
        assertEquals(SendResult.Done, sender(n).send(PayoutCommand(PayoutOp.Edit(PRIMARY), 200) { b, k -> api.update(b, k, "a1", UpdatePayoutRequest(accountName = "LAN")) }))
        assertEquals(SendResult.Done, sender(n).send(PayoutCommand(PayoutOp.Delete(SECOND, null, false), 204) { b, k -> api.delete(b, k, "a2", DeletePayoutRequest()) }))
        assertEquals("""{"accountName":"LAN"}""", server.takeRequest().body?.utf8())
        val delete = server.takeRequest()
        assertEquals("DELETE /v1/payout-accounts/a2 {}", "${delete.method} ${delete.url.encodedPath} ${delete.body?.utf8()}")
    }

    /** Trang chặn mạng trả 200 không phải là đã lưu. */
    @Test
    fun `ma thanh cong khac 201 thi chua ro`() = serve(json(200, "<html>")) { n, _ ->
        val api = n.manualRetrofit.create(PayoutWriteApi::class.java)
        val c = PayoutCommand(PayoutOp.Add("i"), 201) { b, k -> api.create(b, k, CreatePayoutRequest("i", "970436", "0123456", "LAN", "123456")) }
        assertEquals(SendResult.Unknown, sender(n).send(c))
    }

    @Test
    fun `doc danh sach va danh muc, truong moi va truong thieu khong lam hong, danh muc chi tai mot lan`() = serve(
        json(200, """{"items":[{"id":"a","bankBin":"970436","accountNoMasked":"******6789","accountName":"LAN","isPrimary":true,"createdAt":"2026-12-20T10:00:00Z","moi":1}]}"""),
        json(500, "{}"),
        json(200, """{"items":[{"bin":"970436","shortName":"Vietcombank","name":"N","transferSupported":true,"moi":1},{"bin":"1"}]}"""),
    ) { n, server ->
        assertEquals(listOf(PayoutAccountDto("a", "970436", "******6789", "LAN", true)), n.retrofit.create(PayoutApi::class.java).list().items)
        val catalog = BankCatalog(n.retrofit.create(BanksApi::class.java))
        val failed = try {
            catalog.get()
            false
        } catch (e: ApiError) {
            true
        }
        assertTrue(failed)
        assertEquals(2, catalog.get().size)
        assertFalse(catalog.get()[1].transferSupported)
        assertEquals(3, server.requestCount)
    }
}
