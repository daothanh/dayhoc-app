package vn.dayhoc.app.core.files

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.auth.InMemoryTokenStore
import vn.dayhoc.app.core.auth.Tokens
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.Network

/**
 * #46b: `upload-urls` → PUT → `complete` qua client API thật và OkHttpBlobPutter, máy chủ giả MockWebServer
 * (API và "kho S3" cùng một máy chủ, khác đường dẫn).
 */
class FileUploaderTest {
    private val server = MockWebServer()
    private lateinit var uploader: FileUploader
    private val file = PickedFile(byteArrayOf(1, 2, 3, 4), "image/jpeg", "bien-lai.jpg")

    @Before
    fun setUp() {
        server.start()
        val network = Network(server.url("/v1").toString(), InMemoryTokenStore(Tokens("at", "rt")), "teachhub-app/test (android)", httpLogging = false)
        uploader = FileUploader(network.retrofit.create(FilesApi::class.java), OkHttpBlobPutter())
    }

    @After
    fun tearDown() = server.close()

    private fun json(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun ticket(id: String) = json(
        201,
        """{"fileId":"$id","uploadUrl":"${server.url("/s3/$id?X-Amz-Signature=x")}","method":"PUT",
           "headers":{"Content-Type":"image/jpeg"},"expiresAt":"2027-01-05T09:22:00+07:00"}""",
    )

    private fun stored(code: Int = 200) = server.enqueue(MockResponse.Builder().code(code).build())

    private fun completed(id: String) = json(
        200,
        """{"id":"$id","purpose":"receipt","entityId":"i1","fileName":"bien-lai.jpg","mimeType":"image/jpeg","sizeBytes":4,
           "status":"ready","createdAt":"2027-01-05T09:12:00+07:00"}""",
    )

    @Test
    fun `xin URL, PUT khong kem token, complete theo dung thu tu`() = runBlocking {
        ticket("f1")
        stored()
        completed("f1")

        assertEquals("f1", uploader.upload(FilesApi.PURPOSE_RECEIPT, "i1", file))

        val ask = server.takeRequest()
        assertEquals("/v1/files/upload-urls", ask.url.encodedPath)
        assertEquals("Bearer at", ask.headers["Authorization"])
        assertTrue(ask.headers["Idempotency-Key"]!!.isNotBlank())
        assertEquals(
            """{"purpose":"receipt","entityId":"i1","fileName":"bien-lai.jpg","mimeType":"image/jpeg","sizeBytes":4}""",
            ask.body!!.utf8(),
        )
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("/s3/f1", put.url.encodedPath)
        assertNull(put.headers["Authorization"])
        assertEquals("image/jpeg", put.headers["Content-Type"])
        assertEquals(4, put.body!!.size)
        val done = server.takeRequest()
        assertEquals("POST", done.method)
        assertEquals("/v1/files/f1/complete", done.url.encodedPath)
    }

    @Test
    fun `URL het han thi xin URL moi bang khoa moi`() = runBlocking {
        ticket("f1")
        stored(403)
        ticket("f2")
        stored()
        completed("f2")

        assertEquals("f2", uploader.upload(FilesApi.PURPOSE_RECEIPT, "i1", file))
        val first = server.takeRequest().headers["Idempotency-Key"]
        server.takeRequest()
        val second = server.takeRequest()
        assertEquals("/v1/files/upload-urls", second.url.encodedPath)
        assertNotEquals(first, second.headers["Idempotency-Key"])
    }

    @Test
    fun `complete CONFLICT_STALE thi tai lai mot lan`() = runBlocking {
        ticket("f1")
        stored()
        json(409, """{"code":"CONFLICT_STALE","message":"","requestId":"r"}""")
        ticket("f2")
        stored()
        completed("f2")
        assertEquals("f2", uploader.upload(FilesApi.PURPOSE_RECEIPT, "i1", file))
        assertEquals(6, server.requestCount)
    }

    @Test
    fun `kho tu choi hai lan thi bao loi tai anh`() = runBlocking {
        ticket("f1")
        stored(403)
        ticket("f2")
        stored(403)
        try {
            uploader.upload(FilesApi.PURPOSE_RECEIPT, "i1", file)
            fail()
        } catch (e: StorageRejected) {
            assertEquals(403, e.httpStatus)
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `loi o upload-urls hoac complete nem ApiError, khong PUT`() = runBlocking {
        json(422, """{"code":"FILE_TOO_LARGE","message":"","requestId":"r"}""")
        try {
            uploader.upload(FilesApi.PURPOSE_RECEIPT, "i1", file)
            fail()
        } catch (e: ApiError.Http) {
            assertEquals("FILE_TOO_LARGE", e.code)
        }
        assertEquals(1, server.requestCount)

        ticket("f1")
        stored()
        json(422, """{"code":"FILE_TYPE_NOT_ALLOWED","message":"","requestId":"r"}""")
        try {
            uploader.upload(FilesApi.PURPOSE_RECEIPT, "i1", file)
            fail()
        } catch (e: ApiError.Http) {
            assertEquals(422, e.httpStatus)
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `mat mang khi PUT la loi mang`() = runBlocking {
        val putter = OkHttpBlobPutter()
        val url = server.url("/s3/x").toString()
        server.close()
        try {
            putter.put(url, emptyMap(), byteArrayOf(1))
            fail()
        } catch (e: ApiError) {
            assertEquals(ApiError.Network, e)
        }
    }
}
