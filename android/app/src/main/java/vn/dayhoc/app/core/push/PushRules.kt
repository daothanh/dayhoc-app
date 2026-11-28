package vn.dayhoc.app.core.push

/** Kênh thông báo Android, khớp `android.notification.channelId` backend gửi. */
object PushChannels {
    const val ATTENDANCE = "attendance"
    const val BILLING = "billing"
    const val GENERAL = "general"

    /** Id lạ hoặc thiếu thì rơi về [GENERAL]. */
    fun resolve(id: String?): String = if (id == ATTENDANCE || id == BILLING) id else GENERAL
}

const val EXTRA_NOTIFICATION_ID = "notificationId"
const val EXTRA_TYPE = "type"

/** Chạm thông báo (khay hệ thống hoặc thông báo cục bộ) mang `notificationId` trong extras thì mở màn Thông báo. */
fun opensNotifications(extra: (String) -> String?): Boolean = !extra(EXTRA_NOTIFICATION_ID).isNullOrBlank()

/** Xin quyền POST_NOTIFICATIONS (API 33+) đúng một lần mỗi bản cài, không xin lại sau khi đã bị từ chối. */
fun shouldAskNotificationPermission(sdk: Int, granted: Boolean, alreadyAsked: Boolean): Boolean =
    sdk >= 33 && !granted && !alreadyAsked
