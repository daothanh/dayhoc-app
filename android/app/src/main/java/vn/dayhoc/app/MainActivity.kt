package vn.dayhoc.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import vn.dayhoc.app.core.push.EXTRA_NOTIFICATION_ID
import vn.dayhoc.app.core.push.EXTRA_TYPE
import vn.dayhoc.app.core.push.opensNotifications
import vn.dayhoc.app.core.designsystem.TeachHubTheme
import vn.dayhoc.app.shell.AppRoot

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Cửa sổ mở với Theme.DayHoc.Launch (nền lime + ký hiệu D). Đổi ngay về Theme.DayHoc
        // để Compose vẽ nền theo token thay vì giữ launch background.
        setTheme(R.style.Theme_DayHoc)
        enableEdgeToEdge()
        val container = (application as DayHocApp).container
        if (savedInstanceState == null) {
            handleDeepLink(intent)
            handlePushTap(intent)
        }
        setContent {
            TeachHubTheme {
                AppRoot(container)
            }
        }
    }

    /** Mở app hoặc quay lại: gửi outbox điểm danh còn chờ (US-3.5). */
    override fun onStart() {
        super.onStart()
        (application as DayHocApp).container.requestSync()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
        handlePushTap(intent)
    }

    /** Chạm thông báo push (khay hệ thống: data nằm trong extras): đã đăng nhập thì mở màn Thông báo, chưa thì mở app như thường. */
    private fun handlePushTap(intent: Intent) {
        if (!opensNotifications(intent::getStringExtra)) return
        // Mở lại từ danh sách ứng dụng gần đây: hệ thống đưa lại intent cũ, không phải lần chạm mới.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val type = intent.getStringExtra(EXTRA_TYPE)
        val id = intent.getStringExtra(EXTRA_NOTIFICATION_ID)
        intent.removeExtra(EXTRA_NOTIFICATION_ID)
        val container = (application as DayHocApp).container
        lifecycleScope.launch {
            if (container.tokenStore.tokens != null || container.tokenStore.load() != null) {
                container.push.openNotificationsType.value = type
                container.push.openNotificationId.value = id
                container.push.openNotifications.value = true
            }
        }
    }

    private fun handleDeepLink(intent: Intent) {
        val uri = intent.data ?: return
        if (uri.scheme != "dayhoc" || uri.host != "auth" || uri.path != "/apple/callback") return
        val code = uri.getQueryParameter("code") ?: return
        (application as DayHocApp).container.appleCallbackCode.value = code
    }
}
