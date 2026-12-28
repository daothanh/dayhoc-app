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
import vn.dayhoc.app.core.billing.BankDto
import vn.dayhoc.app.core.billing.payoutBankName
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
        assertNull(list.items.single().classes.single().chargeExcused) // backend cũ chưa trả
        assertEquals("/v1/family/students", server.takeRequest().url.encodedPath)

        enqueue(200, """{"items":[{"id":"s1","fullName":"An","classes":[{"id":"c1","name":"Toán 9A","teacherName":"Cô Lan","chargeExcused":true},{"id":"c2","name":"Lý 8","teacherName":"Cô Lan","chargeExcused":false}]}]}""")
        assertEquals(listOf(true, false), api.students().items.single().classes.map { it.chargeExcused })
        server.takeRequest()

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
    fun `diem cua con, thieu truong moi hay loai la van doc duoc`() = runBlocking {
        enqueue(
            200,
            """{"classes":[{"classId":"c1","className":"Toán 9A","status":"current","average":7.0,"items":[
              {"id":"g1","name":"Kiểm tra 15 phút","kind":"test","date":"2026-11-05","scale":10,"weight":1,"score":8.25,"comment":null},
              {"id":"g2","name":"Bài tập","kind":"quiz_v9","date":"2026-10-26","scale":100,"weight":2,"score":null,"comment":"Thiếu bài 4"}]},
              {"classId":"c2","className":"Lý 9","status":"frozen_v9","average":null,"items":[],"rank":3},
              {"classId":"c3","className":"Hóa 9"}]}""",
        )
        val g = api.grades("s1")
        assertEquals("/v1/family/students/s1/grades", server.takeRequest().url.encodedPath)
        assertEquals(8.25, g.classes[0].items[0].score!!, 0.0)
        assertNull(g.classes[0].items[1].score)
        assertEquals("Thiếu bài 4", g.classes[0].items[1].comment)
        assertNull(g.classes[1].average)
        assertEquals("current", g.classes[2].status)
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

    @Test
    fun `bao vang gui du truong va Idempotency-Key, bo note rong, huy la DELETE`() = runBlocking {
        val created = """{"id":"r1","sessionId":"s1","studentId":"st1","classId":"c1","className":"Toán 9A","sessionStartsAt":"2026-12-15T18:00:00+07:00","reason":"sick","note":null,"reportedAt":"2026-12-15T08:10:00+07:00"}"""
        enqueue(201, created)
        val r = api.reportAbsence("k-2", AbsenceRequestBody("s1", "st1", "sick"))
        assertEquals("r1", r.id)
        var req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/family/absence-requests", req.url.encodedPath)
        assertEquals("k-2", req.headers["Idempotency-Key"])
        assertEquals("""{"sessionId":"s1","studentId":"st1","reason":"sick"}""", req.body!!.utf8())

        enqueue(200, created)
        api.reportAbsence("k-3", AbsenceRequestBody("s1", "st1", "other", "Đi khám"))
        assertTrue(server.takeRequest().body!!.utf8().contains("\"note\":\"Đi khám\""))

        enqueue(200, """{"items":[$created]}""")
        assertEquals("s1", api.absences("st1").items.single().sessionId)
        assertEquals("st1", server.takeRequest().url.queryParameter("studentId"))

        server.enqueue(MockResponse.Builder().code(204).build())
        api.cancelAbsence("r1")
        req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals("/v1/family/absence-requests/r1", req.url.encodedPath)

        enqueue(200, """{"studentId":"st1","weekStart":"2026-12-21","weekEnd":"2026-12-27","summary":{},"sessions":[]}""")
        api.attendance("st1", "2026-12-21")
        assertEquals("2026-12-21", server.takeRequest().url.queryParameter("week"))
    }

    @Test
    fun `nhan loi moi bang ma va link gui dung body, 429 doc retryAfterSec`() = runBlocking {
        val ok = """{"membershipId":"019a8f3e-9b21-7f66-9d2e-3c4d5e6f7a81","studentId":"st1","studentName":"Nguyễn Minh Anh"}"""
        enqueue(200, ok)
        assertEquals("Nguyễn Minh Anh", api.redeemCode("k-4", RedeemCodeRequest("7K3QZ9XM")).studentName)
        var req = server.takeRequest()
        assertEquals("/v1/invites/redeem-code", req.url.encodedPath)
        assertEquals("k-4", req.headers["Idempotency-Key"])
        assertEquals("""{"code":"7K3QZ9XM"}""", req.body!!.utf8())

        enqueue(200, """{"teacherName":"Cô Lan","studentGivenName":"Anh","expiresAt":"2026-12-21T09:00:00+07:00"}""")
        assertEquals("Anh", api.previewInvite(InviteTokenRequest("q3Zp8mT1")).studentGivenName)
        with(server.takeRequest()) {
            assertEquals("/v1/invites/preview", url.encodedPath)
            assertEquals("""{"token":"q3Zp8mT1"}""", body!!.utf8())
        }
        enqueue(200, ok)
        assertEquals("st1", api.acceptInvite("k-5", InviteTokenRequest("q3Zp8mT1")).studentId)
        req = server.takeRequest()
        assertEquals("/v1/invites/accept", req.url.encodedPath)
        assertEquals("""{"token":"q3Zp8mT1"}""", req.body!!.utf8())

        enqueue(429, """{"code":"INVITE_CODE_LOCKED","message":"x","details":{"retryAfterSec":840},"requestId":"r"}""")
        val e = try {
            apiCall { api.redeemCode("k-6", RedeemCodeRequest("7K3QZ9XM")) }
            null
        } catch (e: ApiError.Http) {
            e
        }!!
        assertEquals(ParentApi.INVITE_CODE_LOCKED, e.code)
        assertEquals(840, e.retryAfterSec)
    }

    /** #46: ví dụ contract của familyInvoices_list và familyInvoices_get (tiền Long, `qrPayload`/`payout` null khi hủy). */
    @Test
    fun `hoa don giai ma vi du contract`() = runBlocking {
        enqueue(
            200,
            """{"items":[{"id":"019c0a10-0001-7b30-8c01-000000000001","code":"TH-25K7Q9","status":"issued","studentId":"s1","studentName":"Nguyễn Minh Anh",
              "teacherName":"Cô Lan","periodMonth":"2026-12-01","totalAmount":1200000,"paidAmount":0,"carriedAmount":0,"remainingAmount":1200000,
              "dueDate":"2027-01-10","issuedAt":"2027-01-02T09:00:00+07:00"}],"nextCursor":"c2"}""",
        )
        val page = api.invoices("s1", "c1")
        assertEquals(1_200_000L, page.items.single().totalAmount)
        assertEquals("c2", page.nextCursor)
        val req = server.takeRequest()
        assertEquals("/v1/family/invoices", req.url.encodedPath)
        assertEquals("s1", req.url.queryParameter("studentId"))
        assertEquals("c1", req.url.queryParameter("cursor"))

        enqueue(200, """{"items":[],"nextCursor":null}""")
        assertNull(api.invoices().nextCursor)
        assertNull(server.takeRequest().url.queryParameter("studentId"))

        enqueue(
            200,
            """{"id":"i1","code":"TH-25K7Q9","status":"partially_paid","studentId":"s1","studentName":"An","teacherName":"Cô Lan",
              "periodMonth":"2026-12-01","totalAmount":100000000000,"paidAmount":500000,"carriedAmount":0,"remainingAmount":700000,
              "dueDate":"2027-01-10","issuedAt":"2027-01-02T09:00:00+07:00",
              "lines":[{"kind":"session","className":"Toán 9A","description":"12 buổi","amount":1300000},{"kind":"future_kind","className":null,"description":"Giảm","amount":-100000}],
              "payments":[{"id":"p1","amount":500000,"method":"bank_transfer","paidOn":"2027-01-05","recordedAt":"2027-01-05T09:12:00+07:00","voidedAt":null}],
              "transferNote":"TH 25K7Q9","qrPayload":"000201","qrAmount":700000,"payout":{"bankBin":"970436","bankName":null,"accountNo":"0001","accountName":"NGUYEN VAN A"},"voidedAt":null}""",
        )
        val inv = api.invoice("i1")
        assertEquals(100_000_000_000L, inv.totalAmount)
        assertEquals(700_000L, inv.qrAmount)
        assertEquals(-100_000L, inv.lines[1].amount)
        assertNull(inv.lines[1].className)
        val payout = inv.payout!!
        val banks = listOf(BankDto("970436", "Vietcombank"))
        assertEquals("Vietcombank", payoutBankName(payout, banks))
        assertNull(payoutBankName(payout, null))
        assertNull(payoutBankName(payout.copy(bankBin = "111111"), banks))
        assertEquals("VCB", payoutBankName(payout.copy(bankName = "VCB"), banks))
        assertEquals("/v1/family/invoices/i1", server.takeRequest().url.encodedPath)

        enqueue(
            200,
            """{"id":"i2","code":"TH-25K7Q9","status":"void","studentId":"s1","studentName":"An","teacherName":"Cô Lan","periodMonth":"2026-12-01",
              "totalAmount":1200000,"paidAmount":0,"carriedAmount":0,"remainingAmount":0,"dueDate":"2027-01-10","issuedAt":"2027-01-02T09:00:00+07:00",
              "lines":[],"payments":[],"transferNote":"TH 25K7Q9","qrPayload":null,"payout":null,"voidedAt":"2027-01-03T09:00:00+07:00"}""",
        )
        val void = api.invoice("i2")
        assertNull(void.qrPayload)
        assertNull(void.qrAmount) // server cũ không trả trường này
        assertNull(void.payout)
        assertNull(qrToShow(void))
    }
}
