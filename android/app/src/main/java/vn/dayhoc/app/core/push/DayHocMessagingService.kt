package vn.dayhoc.app.core.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import vn.dayhoc.app.DayHocApp

/**
 * Tin gửi tới lúc app đang mở (foreground). Lúc ở nền hoặc đã tắt, hệ thống tự hiện thông báo
 * và chạm vào sẽ mở MainActivity kèm data trong extras.
 */
class DayHocMessagingService : FirebaseMessagingService() {
    private val push get() = (application as DayHocApp).container.push

    override fun onNewToken(token: String) = push.onNewToken(token)

    override fun onMessageReceived(message: RemoteMessage) {
        val n = message.notification
        PushNotifier.show(
            this, n?.title, n?.body, n?.channelId,
            message.data[EXTRA_NOTIFICATION_ID], message.data[EXTRA_TYPE],
        )
        push.bellRefresh.tryEmit(Unit)
    }
}
