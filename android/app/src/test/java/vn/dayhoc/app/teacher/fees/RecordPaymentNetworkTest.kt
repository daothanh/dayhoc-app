package vn.dayhoc.app.teacher.fees

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.auth.InMemoryTokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.network.Network

/** Ghi thu qua HTTP thật: mỗi lần bấm là đúng một lần gửi. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordPaymentNetworkTest {
    private val server = MockWebServer()
    private val store = MemoryAttempts()
    private val posts = CopyOnWriteArrayList<RecordedRequest>()
    private val tokens = InMemoryTokenStore(Tokens("cu", "rt"))

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
        Dispatchers.resetMain()
    }

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    /** Mở màn, bấm ghi thu, chờ có kết quả. [reply] trả lời lần POST thứ n (từ 0). */
    private fun record(reply: (Int) -> MockResponse): StudentDebtUiState {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.url.encodedPath.endsWith("/payments") -> {
                    posts += request
                    reply(posts.size - 1)
                }
                request.url.encodedPath.endsWith("/auth/refresh") -> json(200, """{"access_token":"moi","refresh_token":"rt2","expires_in":900}""")
                else -> json(200, Json.encodeToString(debt()))
            }
        }
        val network = Network(server.url("/v1").toString(), tokens, "test", httpLogging = false)
        val vm = debtViewModel(receivablesApi(network), store)
        return runBlocking {
            withTimeout(TimeUnit.SECONDS.toMillis(10)) {
                vm.refresh()
                vm.askRecord(vm.state.first { it.debt != null && !it.loading }.debt!!.invoices.first())
                vm.submitRecord()
                vm.state.first { it.record?.sending != true && !it.loading }
            }
        }
    }

    @Test
    fun `dut sau khi server nhan thi chi mot request, dau con`() {
        val s = record { if (it == 0) MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() else json(201, """{"payment":{"id":"p1"}}""") }
        assertEquals(1, posts.size)
        assertNotNull(s.attemptFor("i1"))
        assertNull(s.notice)
        assertEquals(posts.single().headers["Idempotency-Key"], store.rows.single().second.idempotencyKey)
    }

    @Test
    fun `401 thi lam moi phien roi gui lai dung khoa va noi dung`() {
        val s = record { if (it == 0) json(401, """{"code":"TOKEN_EXPIRED","message":"x","requestId":"r"}""") else json(201, """{"payment":{"id":"p1"}}""") }
        assertEquals(listOf("Bearer cu", "Bearer moi"), posts.map { it.headers["Authorization"] })
        assertEquals(1, posts.map { it.headers["Idempotency-Key"] to it.body?.utf8() }.toSet().size)
        assertEquals(DebtNotice.PaymentRecorded(1_000_000), s.notice)
        assertTrue(store.rows.isEmpty())
    }
}
