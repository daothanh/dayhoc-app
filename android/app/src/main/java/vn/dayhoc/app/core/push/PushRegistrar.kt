package vn.dayhoc.app.core.push

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.POST
import vn.dayhoc.app.core.network.apiCall

// Theo backend: POST /v1/push/register, /v1/push/unregister (204).
interface PushApi {
    @POST("push/register")
    suspend fun register(@Body body: PushRegisterRequest)

    @POST("push/unregister")
    suspend fun unregister(@Body body: PushUnregisterRequest)
}

@Serializable
data class PushRegisterRequest(val userId: String, val deviceToken: String, val platform: String)

@Serializable
data class PushUnregisterRequest(val userId: String, val deviceToken: String)

/**
 * Đăng ký token FCM với server. Lỗi luôn im lặng (lần mở sau thử lại); cùng người + cùng token
 * thì không gọi lại trong một lần chạy app.
 */
class PushRegistrar(
    private val api: PushApi,
    private val userId: () -> String?,
    /** Token FCM hiện tại; `null` khi Firebase chưa sẵn sàng hoặc không lấy được. */
    private val fetchToken: suspend () -> String?,
    private val deleteToken: suspend () -> Unit,
    private val log: (String) -> Unit = {},
) {
    private val mutex = Mutex()
    private var last: Pair<String, String>? = null

    /** [token] có sẵn (từ onNewToken) thì dùng, không thì tự lấy. */
    suspend fun register(token: String? = null) = mutex.withLock {
        val uid = userId() ?: return@withLock
        val t = silently("lấy token") { token ?: fetchToken() } ?: return@withLock
        if (last == uid to t) return@withLock
        silently("register") {
            apiCall { api.register(PushRegisterRequest(uid, t, "android")) }
            last = uid to t
        }
    }

    /** Gọi trước khi thu hồi phiên (cần access token còn hiệu lực). Mỗi bước lỗi riêng, không bước nào chặn bước sau. */
    suspend fun unregister() = mutex.withLock {
        val uid = userId()
        val t = last?.second ?: silently("lấy token") { fetchToken() }
        if (uid != null && t != null) silently("unregister") { apiCall { api.unregister(PushUnregisterRequest(uid, t)) } }
        silently("deleteToken") { deleteToken() }
        last = null
    }

    private suspend fun <T> silently(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("push $what lỗi: ${e.javaClass.simpleName}")
        null
    }
}
