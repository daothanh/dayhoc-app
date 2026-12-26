package vn.dayhoc.app.core.files

import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.core.network.apiCall

// DTO viết tay theo dayhoc-backend/contracts/openapi.json (files_createUploadUrl, files_complete).

interface FilesApi {
    /** URL PUT presigned 2 phút. Cùng [key] trả lại cùng `fileId` và URL (kể cả khi URL đã hết hạn). */
    @POST("files/upload-urls")
    suspend fun uploadUrl(@Header("Idempotency-Key") key: String, @Body body: UploadUrlRequest): UploadUrlDto

    /** 409 `CONFLICT_STALE` khi kho chưa có đối tượng; 422 khi sai kích thước/loại (server đã xóa, xin URL mới). */
    @POST("files/{id}/complete")
    suspend fun complete(@Path("id") id: String): FileRecordDto

    /** URL GET ký sẵn, sống 10 phút. Không ghi URL vào log. */
    @GET("files/{id}/download-url")
    suspend fun downloadUrl(@Path("id") id: String): DownloadUrlDto

    companion object {
        const val PURPOSE_RECEIPT = "receipt"
    }
}

@Serializable
data class UploadUrlRequest(val purpose: String, val entityId: String, val fileName: String, val mimeType: String, val sizeBytes: Long)

@Serializable
data class UploadUrlDto(val fileId: String, val uploadUrl: String, val method: String = "PUT", val headers: Map<String, String> = emptyMap(), val expiresAt: String)

@Serializable
data class FileRecordDto(val id: String, val status: String)

@Serializable
data class DownloadUrlDto(val url: String)

/** Tệp đã đọc vào bộ nhớ, sẵn sàng tải lên. */
class PickedFile(val bytes: ByteArray, val mimeType: String, val fileName: String) {
    val size: Long get() = bytes.size.toLong()
}

/** PUT thẳng lên kho S3. Không qua client API: URL đã ký, gắn `Authorization` thì kho từ chối chữ ký. */
fun interface BlobPutter {
    /** Lỗi HTTP của kho → [StorageRejected]; lỗi mạng → [ApiError.Network] / [ApiError.Timeout]. */
    suspend fun put(url: String, headers: Map<String, String>, bytes: ByteArray)
}

/** Kho S3 trả mã lỗi (403: URL hết hạn hoặc chữ ký không khớp). */
class StorageRejected(val httpStatus: Int) : Exception()

/** [client] là OkHttpClient trơn, không có interceptor gắn token của app. */
class OkHttpBlobPutter(private val client: OkHttpClient = OkHttpClient()) : BlobPutter {
    override suspend fun put(url: String, headers: Map<String, String>, bytes: ByteArray) {
        val type = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
        val request = Request.Builder().url(url).put(bytes.toRequestBody(type?.toMediaTypeOrNull())).apply {
            headers.forEach { (k, v) -> header(k, v) }
        }.build()
        client.fetch(request) {}
    }
}

/** Gọi thẳng kho S3; [read] chạy ở luồng của OkHttp. Hủy coroutine (đóng màn) thì hủy luôn lệnh đang chạy. */
internal suspend fun <T> OkHttpClient.fetch(request: Request, read: (Response) -> T): T {
    val call = newCall(request)
    return suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        Result.success(response.use { if (it.isSuccessful) read(it) else throw StorageRejected(it.code) })
                    } catch (e: Exception) {
                        Result.failure(storageError(e))
                    }
                    cont.resumeWith(result)
                }

                override fun onFailure(call: Call, e: IOException) = cont.resumeWith(Result.failure(storageError(e)))
            },
        )
    }
}

private fun storageError(e: Exception): Exception = when (e) {
    is InterruptedIOException -> ApiError.Timeout
    is IOException -> ApiError.Network
    else -> e
}

/**
 * Tải một tệp: `upload-urls` → PUT → `complete`, trả `fileId` đã `ready`.
 * URL hết hạn (kho trả lỗi) hoặc `complete` báo `CONFLICT_STALE` → xin URL mới bằng khóa mới, một lần.
 * Lỗi khác ném ra nguyên ([ApiError], [StorageRejected]).
 */
class FileUploader(private val api: FilesApi, private val putter: BlobPutter, private val newKey: () -> String = { UUID.randomUUID().toString() }) {
    suspend fun upload(purpose: String, entityId: String, file: PickedFile): String {
        val request = UploadUrlRequest(purpose, entityId, file.fileName, file.mimeType, file.size)
        var attempt = 0
        while (true) {
            attempt++
            // Khóa mới mỗi lần: cùng khóa server trả lại đúng URL cũ, có thể đã hết hạn.
            val ticket = apiCall { api.uploadUrl(newKey(), request) }
            try {
                putter.put(ticket.uploadUrl, ticket.headers, file.bytes)
                return apiCall { api.complete(ticket.fileId) }.id
            } catch (e: StorageRejected) {
                if (attempt >= 2) throw e
            } catch (e: ApiError.Http) {
                if (attempt >= 2 || e.code != ApiError.CONFLICT_STALE) throw e
            }
        }
    }
}
