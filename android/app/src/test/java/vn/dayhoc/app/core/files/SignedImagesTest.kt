package vn.dayhoc.app.core.files

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.auth.InMemoryTokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.Network

/** Biên lai: xin URL qua API rồi tải thẳng từ "kho S3" (cùng máy chủ giả, khác đường dẫn). */
class SignedImagesTest {
    private val server = MockWebServer()
    private lateinit var images: SignedImages

    @Before
    fun setUp() {
        server.start()
        val network = Network(server.url("/v1").toString(), InMemoryTokenStore(Tokens("at", "rt")), "test", httpLogging = false)
        images = SignedImages(network.retrofit.create(FilesApi::class.java))
    }

    @After
    fun tearDown() = server.close()

    private fun url(n: Int) = server.enqueue(
        MockResponse.Builder().addHeader("Content-Type", "application/json")
            .body("""{"url":"${server.url("/s3/$n?X-Amz-Signature=x")}","expiresAt":"2026-12-07T09:10:00+07:00"}""").build(),
    )

    private fun stored(code: Int = 200, bytes: ByteArray = byteArrayOf()) = server.enqueue(MockResponse.Builder().code(code).body(Buffer().write(bytes)).build())

    private fun download(): Result<ByteArray> = runBlocking { runCatching { images.download("f1") } }

    @Test
    fun `tai anh, khong gui token toi kho`() {
        url(1)
        stored(bytes = byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), download().getOrThrow())
        val ask = server.takeRequest()
        assertEquals("/v1/files/f1/download-url", ask.url.encodedPath)
        assertEquals("Bearer at", ask.headers["Authorization"])
        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `URL het han thi xin lai dung mot lan`() {
        url(1)
        stored(403)
        url(2)
        stored(bytes = byteArrayOf(9))
        assertArrayEquals(byteArrayOf(9), download().getOrThrow())
        assertEquals(4, server.requestCount)

        repeat(2) {
            url(3)
            stored(403)
        }
        assertEquals(403, (download().exceptionOrNull() as StorageRejected).httpStatus)
        assertEquals(8, server.requestCount)
    }

    @Test
    fun `kho 404, API tu choi hoac mat mang thi bao loi, khong xin lai`() {
        url(1)
        stored(404)
        assertTrue(download().exceptionOrNull() is StorageRejected)
        assertEquals(2, server.requestCount)

        server.enqueue(MockResponse.Builder().code(404).addHeader("Content-Type", "application/json").body("""{"code":"NOT_FOUND","message":"","requestId":"r"}""").build())
        assertEquals("NOT_FOUND", (download().exceptionOrNull() as ApiError.Http).code)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `qua 10 MB thi dung`() {
        url(1)
        stored(bytes = ByteArray(IMAGE_BYTES_MAX.toInt()))
        assertEquals(IMAGE_BYTES_MAX.toInt(), download().getOrThrow().size)
        url(2)
        stored(bytes = ByteArray(IMAGE_BYTES_MAX.toInt() + 1))
        assertTrue(download().exceptionOrNull() is FileTooLarge)
    }
}
