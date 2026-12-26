package vn.dayhoc.app.core.files

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.nio.ByteBuffer
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import vn.dayhoc.app.core.network.apiCall

/** Tải ảnh riêng tư theo mã tệp. Ném lỗi bất kỳ khi không tải hoặc không giải mã được. */
fun interface ImageLoader {
    suspend fun load(fileId: String): ImageBitmap
}

/** Trần dung lượng tệp của server. */
const val IMAGE_BYTES_MAX = 10L * 1024 * 1024

/** Đủ nét khi phóng to biên lai chụp màn hình, khoảng 15 MB bộ nhớ. */
private const val IMAGE_PIXELS_MAX = 2560

/** Trên mức này giải mã có thể hết bộ nhớ; ảnh chụp 50 MP vẫn qua. */
private const val SOURCE_PIXELS_MAX = 64_000_000L

class FileTooLarge : Exception()

/** Ảnh chỉ nằm trong bộ nhớ: [client] trơn, không token, không log, không cache đĩa. */
class SignedImages(private val api: FilesApi, private val client: OkHttpClient = OkHttpClient()) : ImageLoader {
    override suspend fun load(fileId: String): ImageBitmap {
        val bytes = download(fileId)
        return withContext(Dispatchers.Default) { decodeScaled(bytes, IMAGE_PIXELS_MAX).asImageBitmap() }
    }

    /** URL hết hạn (kho trả 403) thì xin URL mới, một lần. */
    suspend fun download(fileId: String): ByteArray = try {
        get(fileId)
    } catch (e: StorageRejected) {
        if (e.httpStatus != 403) throw e
        get(fileId)
    }

    private suspend fun get(fileId: String): ByteArray {
        val url = apiCall { api.downloadUrl(fileId) }.url
        return client.fetch(Request.Builder().url(url).build()) { response ->
            val source = response.body.source()
            // Đếm byte thật, không tin Content-Length.
            if (source.request(IMAGE_BYTES_MAX + 1)) throw FileTooLarge()
            source.readByteArray()
        }
    }
}

/** Giải mã, thu nhỏ để cạnh dài không quá [maxPixels]. Ném [Exception] khi ảnh hỏng, quá lớn hoặc máy không đọc được định dạng (HEIC). */
fun decodeScaled(bytes: ByteArray, maxPixels: Int): Bitmap = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        if (info.size.width.toLong() * info.size.height > SOURCE_PIXELS_MAX) throw FileTooLarge()
        val scale = maxPixels.toFloat() / max(info.size.width, info.size.height)
        if (scale < 1f) decoder.setTargetSize(max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()))
    }
} catch (e: OutOfMemoryError) {
    throw FileTooLarge()
}
