package vn.dayhoc.app.parent

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.auth.InMemoryTokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.Network
import vn.dayhoc.app.core.network.apiCall

/** Giải mã đúng ví dụ của contract (dayhoc-backend/contracts/openapi.json) và lỗi 403 CONSENT_REQUIRED. */
class ParentApiTest {
    private val server = MockWebServer()
    private lateinit var api: ParentApi

    @Before
    fun setUp() {
        server.start()
        api = Network(server.url("/v1").toString(), InMemoryTokenStore(Tokens("at", "rt")), "teachhub-app/test (android)", httpLogging = false)
            .retrofit.create(ParentApi::class.java)
    }

    @After
    fun tearDown() = server.close()

    private fun enqueue(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    @Test
    fun `students va attendance giai ma vi du contract`() = runBlocking {
        enqueue(200, """{"items":[{"id":"s1","fullName":"Nguyễn Minh Anh","classes":[{"id":"c1","name":"Toán 9A","teacherName":"Cô Lan"}]}]}""")
        val list = api.students()
        assertEquals("Cô Lan", list.items.single().classes.single().teacherName)
        assertEquals("/v1/family/students", server.takeRequest().url.encodedPath)

        // Ví dụ contract thiếu `upcoming`: mặc định 0.
        enqueue(
            200,
            """{"studentId":"s1","weekStart":"2026-12-14","weekEnd":"2026-12-20",
              "summary":{"present":1,"late":0,"excused":0,"unexcused":1,"notRecorded":0},
              "sessions":[{"sessionId":"x","classId":"c1","className":"Toán 9A","startsAt":"2026-12-15T18:00:00+07:00",
              "endsAt":"2026-12-15T19:30:00+07:00","sessionStatus":"taught","isMakeup":false,"attendanceStatus":"present"},
              {"sessionId":"y","classId":"c1","className":"Toán 9A","startsAt":"2026-12-17T18:00:00+07:00",
              "endsAt":"2026-12-17T19:30:00+07:00","sessionStatus":"cancelled","isMakeup":true,"attendanceStatus":null}]}""",
        )
        val w = api.attendance("s1")
        assertEquals(0, w.summary.upcoming)
        assertNull(w.sessions[1].attendanceStatus)
        assertTrue(w.sessions[1].isMakeup)
        val req = server.takeRequest()
        assertEquals("/v1/family/students/s1/attendance", req.url.encodedPath)
        assertNull(req.url.queryParameter("week"))
    }

    @Test
    fun `consent status va gui dong y kem Idempotency-Key`() = runBlocking {
        enqueue(200, """{"role":"parent","currentTermsVersion":"2026-12-01","accepted":false,"acceptedAt":null,"acceptedTermsVersion":null}""")
        val st = api.consentStatus()
        assertEquals("2026-12-01", st.currentTermsVersion)
        assertFalse(st.accepted)
        assertEquals("parent", server.takeRequest().url.queryParameter("role"))

        enqueue(201, """{"id":"c1","role":"parent","termsVersion":"2026-12-01","acceptedAt":"2026-12-15T10:30:00+07:00"}""")
        api.acceptConsent("k-1", ConsentRequest(ParentApi.ROLE, "2026-12-01"))
        val req = server.takeRequest()
        assertEquals("k-1", req.headers["Idempotency-Key"])
        val body = req.body!!.utf8()
        assertTrue(body, body.contains("\"termsVersion\":\"2026-12-01\"") && body.contains("\"role\":\"parent\""))
    }

    @Test
    fun `403 CONSENT_REQUIRED doc duoc termsVersion`() = runBlocking {
        enqueue(403, """{"code":"CONSENT_REQUIRED","message":"x","details":{"termsVersion":"2026-12-01"},"requestId":"r"}""")
        val e = try {
            apiCall { api.students() }
            null
        } catch (e: ApiError.Http) {
            e
        }!!
        assertEquals(ParentApi.CONSENT_REQUIRED, e.code)
        assertEquals(403, e.httpStatus)
        assertEquals("2026-12-01", e.detailString("termsVersion"))
    }
}
