package vn.dayhoc.app.core.push

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "DayHocPush"
private val PERMISSION_ASKED = booleanPreferencesKey("push_permission_asked")

/**
 * Điểm vào của push: token FCM, quyền thông báo, tín hiệu làm mới chuông, yêu cầu mở màn Thông báo.
 * Không có `google-services.json` (CI) thì FirebaseApp không khởi tạo: bỏ qua im lặng, một dòng log.
 */
class PushManager(
    private val context: Context,
    api: PushApi,
    userId: () -> String?,
    private val prefs: DataStore<Preferences>,
    private val scope: CoroutineScope,
) {
    /** Có thông báo đến lúc app đang mở: màn Hôm nay tải lại để chấm đỏ của chuông đúng. */
    val bellRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Chạm thông báo khi đã đăng nhập: gốc điều hướng mở màn Thông báo rồi đặt lại `false`. */
    val openNotifications = MutableStateFlow(false)

    /** `type` của push vừa chạm (đặt trước [openNotifications]); `null` = không rõ. */
    val openNotificationsType = MutableStateFlow<String?>(null)

    /** `notificationId` của push vừa chạm (đặt trước [openNotifications]); màn Thông báo tìm tin rồi đặt lại `null`. */
    val openNotificationId = MutableStateFlow<String?>(null)

    private var loggedSkip = false

    private val registrar = PushRegistrar(api, userId, ::fetchToken, ::deleteToken) { Log.w(TAG, it) }

    private fun firebaseReady(): Boolean {
        if (FirebaseApp.getApps(context).isNotEmpty()) return true
        if (!loggedSkip) {
            loggedSkip = true
            Log.i(TAG, "Firebase chưa cấu hình (thiếu google-services.json): bỏ qua push")
        }
        return false
    }

    private suspend fun fetchToken(): String? {
        if (!firebaseReady()) return null
        return suspendCancellableCoroutine { cont ->
            FirebaseMessaging.getInstance().token.addOnCompleteListener { t ->
                if (!cont.isActive) return@addOnCompleteListener
                if (t.isSuccessful) cont.resume(t.result) else cont.resumeWithException(t.exception ?: IllegalStateException("no token"))
            }
        }
    }

    private suspend fun deleteToken() {
        if (!firebaseReady()) return
        suspendCancellableCoroutine { cont ->
            FirebaseMessaging.getInstance().deleteToken().addOnCompleteListener { t ->
                if (cont.isActive) if (t.isSuccessful) cont.resume(Unit) else cont.resumeWithException(t.exception ?: IllegalStateException("delete"))
            }
        }
    }

    suspend fun register() = registrar.register()

    /** FirebaseMessagingService.onNewToken: chỉ đăng ký khi đang đăng nhập (registrar tự bỏ qua nếu chưa có người dùng). */
    fun onNewToken(token: String) {
        scope.launch { registrar.register(token) }
    }

    /** Trước khi đăng xuất: tối đa 4 giây, không bao giờ ném lỗi để không chặn đăng xuất. */
    suspend fun unregister() {
        withTimeoutOrNull(4_000) { registrar.unregister() }
    }

    /**
     * Mất phiên (hết hạn hoặc đăng xuất): xóa token FCM trên máy để push của người dùng cũ không tới nữa,
     * kể cả khi không gọi được /push/unregister. Token mới chỉ được đăng ký sau lần đăng nhập kế tiếp.
     */
    suspend fun forgetToken() {
        withTimeoutOrNull(4_000) { runCatching { deleteToken() }.onFailure { Log.w(TAG, "deleteToken: ${it.javaClass.simpleName}") } }
    }

    suspend fun permissionAsked(): Boolean = prefs.data.first()[PERMISSION_ASKED] == true

    suspend fun markPermissionAsked() {
        prefs.edit { it[PERMISSION_ASKED] = true }
    }
}
