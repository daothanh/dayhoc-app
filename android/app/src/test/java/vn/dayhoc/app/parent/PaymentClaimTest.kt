package vn.dayhoc.app.parent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.files.BlobPutter
import vn.dayhoc.app.core.files.FileRecordDto
import vn.dayhoc.app.core.files.FileUploader
import vn.dayhoc.app.core.files.FilesApi
import vn.dayhoc.app.core.files.PickedFile
import vn.dayhoc.app.core.files.StorageRejected
import vn.dayhoc.app.core.files.UploadUrlDto
import vn.dayhoc.app.core.files.UploadUrlRequest
import vn.dayhoc.app.core.network.ApiError

/** #46b: "Tôi đã chuyển khoản" — kiểm ảnh, tải ảnh rồi `payment-claims`, khóa idempotency, lỗi 409/422/429/403, ngoại tuyến. */
@OptIn(ExperimentalCoroutinesApi::class)
class PaymentClaimTest {
    private val api = FakeParentApi()
    private val calls = mutableListOf<String>()
    private var putFails = 0
    private var uploadError: ApiError? = null
    private var completeError: ApiError? = null
    private val files = object : FilesApi {
        var n = 0
        override suspend fun uploadUrl(key: String, body: UploadUrlRequest): UploadUrlDto {
            calls += "upload-url"
            uploadError?.let { throw it }
            n++
            return UploadUrlDto("f$n", "https://s3.example.invalid/f$n", "PUT", mapOf("Content-Type" to body.mimeType), "2027-01-05T09:22:00+07:00")
        }

        override suspend fun complete(id: String): FileRecordDto {
            calls += "complete:$id"
            completeError?.let { throw it }
            return FileRecordDto(id, "ready")
        }

        override suspend fun downloadUrl(id: String) = error("không dùng")
    }
    private val putter = BlobPutter { url, _, _ ->
        calls += "put:${url.substringAfterLast('/')}"
        if (putFails > 0) {
            putFails--
            throw StorageRejected(403)
        }
    }
    private val online = FakeOnline()
    private val errors = mutableListOf<ApiError>()
    private val jpeg = PickedFile(ByteArray(1_000), "image/jpeg", "IMG_0612.jpg")

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = PaymentClaimViewModel(api, FileUploader(files, putter), "i1", online) { errors += it }

    private fun http(status: Int, code: String) = ApiError.Http(code, status)

    private val receiptFieldError = Json.parseToJsonElement("""{"receiptFileId":["Tệp biên lai đã thay đổi"]}""") as JsonObject
    private val amountFieldError = Json.parseToJsonElement("""{"amount":["Phải ≥ 1"]}""") as JsonObject

    @Test
    fun `kiem anh theo loai va 10 MB`() {
        assertNull(receiptProblem("image/jpeg", 10_000_000))
        assertNull(receiptProblem("image/png", 1))
        assertNull(receiptProblem("image/HEIC", 500))
        assertEquals(ReceiptProblem.TooLarge(10_000_001), receiptProblem("image/jpeg", 10_000_001))
        assertEquals(ReceiptProblem.Type, receiptProblem("image/webp", 100))
        assertEquals(ReceiptProblem.Type, receiptProblem("application/pdf", 100))
        // Ảnh không đọc được (tệp rỗng).
        assertEquals(ReceiptProblem.Type, receiptProblem("image/jpeg", 0))
        assertEquals("14,2 MB", formatMegabytes(14_200_000))
    }

    @Test
    fun `mo sheet dien san so con no, chua co anh thi khong gui duoc, anh loi H02 cung vay`() = runTest {
        val vm = vm()
        vm.open(2_500_000)
        val s = vm.state.value
        assertTrue(s.open)
        assertEquals("2500000", s.amount)
        assertFalse(s.canSend)
        vm.pick(PickedFile(ByteArray(10), "image/gif", "a.gif"))
        assertEquals(ReceiptProblem.Type, vm.state.value.problem)
        assertFalse(vm.state.value.canSend)
        vm.pick(null) // hủy bộ chọn: giữ ảnh cũ
        assertEquals("a.gif", vm.state.value.photo?.fileName)
        vm.pick(jpeg)
        assertNull(vm.state.value.problem)
        assertTrue(vm.state.value.canSend)
        vm.setAmount("0")
        assertEquals("", vm.state.value.amount) // bỏ số 0 đầu: rỗng = server lấy số còn nợ
        vm.setAmount("1.200.000đ")
        assertEquals("1200000", vm.state.value.amount)
        vm.setAmount("500.000,00")
        assertEquals("500000", vm.state.value.amount)
        listOf("100000000001", "9".repeat(30)).forEach {
            vm.setAmount(it) // quá trần: không nhận, không cắt
            assertEquals("500000", vm.state.value.amount)
        }
        vm.setAmount("100000000000")
        assertEquals("100000000000", vm.state.value.amount)
        vm.setNote("x".repeat(400))
        assertEquals(PaymentClaimViewModel.NOTE_MAX, vm.state.value.note.length)
    }

    @Test
    fun `gui, tai anh roi bao, dong sheet va bao Sent`() = runTest {
        val vm = vm()
        vm.open(2_500_000)
        vm.pick(jpeg)
        vm.setNote("  Chuyển lúc 9h  ")
        vm.send()
        assertTrue(vm.state.value.sending)
        advanceUntilIdle()
        assertEquals(listOf("upload-url", "put:f1", "complete:f1"), calls)
        assertEquals(listOf("claim:i1"), api.calls)
        assertEquals(PaymentClaimBody("f1", 2_500_000, "Chuyển lúc 9h"), api.claimBodies.single())
        val s = vm.state.value
        assertFalse(s.open)
        assertFalse(s.sending)
        assertEquals(ClaimNotice.Sent, s.notice)
        vm.noticeShown()
        assertNull(vm.state.value.notice)
    }

    @Test
    fun `so tien rong va loi nhan rong thi bo khoi body`() = runTest {
        val vm = vm()
        vm.open(0)
        vm.pick(jpeg)
        vm.send()
        advanceUntilIdle()
        assertEquals(PaymentClaimBody("f1"), api.claimBodies.single())
    }

    @Test
    fun `mat mang khi bao, thu lai giu khoa va khong tai lai anh, doi so tien thi khoa moi`() = runTest {
        val vm = vm()
        vm.open(2_500_000)
        vm.pick(jpeg)
        api.claim = { throw ApiError.Network }
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimError.Network, vm.state.value.error)
        assertTrue(vm.state.value.open)
        vm.send()
        advanceUntilIdle()
        assertEquals(1, calls.count { it == "upload-url" })
        assertEquals(api.claimKeys[0], api.claimKeys[1])

        vm.setAmount("2000000")
        api.claim = { PaymentClaimDto("pc1", "i1", "pending", 2_000_000) }
        vm.send()
        advanceUntilIdle()
        assertTrue(api.claimKeys[2] != api.claimKeys[1])
        assertEquals(ClaimNotice.Sent, vm.state.value.notice)
    }

    @Test
    fun `doi anh sau khi da tai thi tai anh moi`() = runTest {
        val vm = vm()
        vm.open(1)
        vm.pick(jpeg)
        api.claim = { throw ApiError.Timeout }
        vm.send()
        advanceUntilIdle()
        vm.pick(PickedFile(ByteArray(5), "image/png", "b.png"))
        vm.send()
        advanceUntilIdle()
        assertEquals(2, calls.count { it == "upload-url" })
        assertEquals("f2", api.claimBodies.last().receiptFileId)
    }

    @Test
    fun `URL het han thi xin URL moi, kho tu choi hai lan thi loi tai anh`() = runTest {
        putFails = 1
        val vm = vm()
        vm.open(1)
        vm.pick(jpeg)
        vm.send()
        advanceUntilIdle()
        assertEquals(listOf("upload-url", "put:f1", "upload-url", "put:f2", "complete:f2"), calls)
        assertEquals("f2", api.claimBodies.single().receiptFileId)

        calls.clear()
        putFails = 2
        val vm2 = vm()
        vm2.open(1)
        vm2.pick(jpeg)
        vm2.send()
        advanceUntilIdle()
        assertEquals(ClaimError.Upload, vm2.state.value.error)
        assertEquals(1, api.claimBodies.size)
    }

    @Test
    fun `loi o buoc xin URL`() = runTest {
        uploadError = http(429, ApiError.RATE_LIMITED)
        val vm = vm()
        vm.open(1)
        vm.pick(jpeg)
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimError.RateLimited, vm.state.value.error)
        assertEquals(listOf("upload-url"), calls)
        assertTrue(api.claimBodies.isEmpty())

        uploadError = http(422, "FILE_TOO_LARGE")
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimError.InvalidPhoto, vm.state.value.error)

        uploadError = ApiError.Network
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimError.Network, vm.state.value.error)
    }

    @Test
    fun `409 dong sheet va bao, 422 tai lai anh o lan sau, 429`() = runTest {
        val vm = vm()
        vm.open(1)
        vm.pick(jpeg)
        api.claim = { throw http(409, ParentApi.INVOICE_NOT_PAYABLE) }
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimNotice.NotPayable, vm.state.value.notice)
        assertFalse(vm.state.value.open)

        vm.open(1)
        vm.pick(jpeg)
        api.claim = { throw http(409, ApiError.CONFLICT_STALE) }
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimNotice.AlreadyClaimed, vm.state.value.notice)

        vm.open(1)
        vm.pick(jpeg)
        // 422 về biên lai: bỏ tệp đã tải, lần sau tải lại.
        api.claim = { throw ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = receiptFieldError) }
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimError.InvalidPhoto, vm.state.value.error)
        val uploads = calls.count { it == "upload-url" }
        api.claim = { throw http(429, ApiError.RATE_LIMITED) }
        vm.send()
        advanceUntilIdle()
        assertEquals(uploads + 1, calls.count { it == "upload-url" })
        assertEquals(ClaimError.RateLimited, vm.state.value.error)
        // 422 khác (số tiền, lời nhắn): giữ tệp đã tải.
        api.claim = { throw ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = amountFieldError) }
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimError.Validation, vm.state.value.error)
        vm.send()
        advanceUntilIdle()
        assertEquals(uploads + 1, calls.count { it == "upload-url" })
        // Lỗi bị từ chối hẳn: lần gửi sau khóa mới. Riêng sau 429 (lần 4) thì giữ khóa.
        val k = api.claimKeys
        assertEquals(6, k.size)
        assertEquals(k[3], k[4])
        assertEquals(5, k.toSet().size)
    }

    @Test
    fun `loi o buoc tai anh khong bao nham la da bao`() = runTest {
        val vm = vm()
        vm.open(1)
        vm.pick(jpeg)
        // `complete` báo CONFLICT_STALE hai lần (kho chưa có tệp): lỗi tải ảnh, không đóng sheet.
        completeError = http(409, ApiError.CONFLICT_STALE)
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimError.Upload, vm.state.value.error)
        assertNull(vm.state.value.notice)
        assertTrue(vm.state.value.open)
        completeError = null
        uploadError = http(409, ParentApi.INVOICE_NOT_PAYABLE)
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimError.Upload, vm.state.value.error)
        assertNull(vm.state.value.notice)
        uploadError = http(422, "FILE_TYPE_NOT_ALLOWED")
        vm.send()
        advanceUntilIdle()
        assertEquals(ClaimError.InvalidPhoto, vm.state.value.error)
        assertTrue(api.claimBodies.isEmpty())
    }

    @Test
    fun `403 CONSENT_REQUIRED bao khong gian phu huynh va dong man`() = runTest {
        val vm = vm()
        vm.open(1)
        vm.pick(jpeg)
        api.claim = { throw consentRequired() }
        vm.send()
        advanceUntilIdle()
        assertTrue(vm.state.value.consentRequired)
        assertEquals(1, errors.size)
    }

    @Test
    fun `ngoai tuyen thi khong gui`() = runTest {
        val vm = vm()
        vm.open(1)
        vm.pick(jpeg)
        online.online.value = false
        advanceUntilIdle()
        assertTrue(vm.state.value.offline)
        assertFalse(vm.state.value.canSend)
        vm.send()
        advanceUntilIdle()
        assertTrue(calls.isEmpty())
        online.online.value = true
        advanceUntilIdle()
        assertTrue(vm.state.value.canSend)
    }
}
