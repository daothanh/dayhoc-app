package vn.dayhoc.app.core.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import vn.dayhoc.app.MainActivity
import vn.dayhoc.app.R

object PushNotifier {
    /** Gọi mỗi lần khởi động app: tạo lại kênh đã có là no-op. */
    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(PushChannels.ATTENDANCE, context.getString(R.string.push_channel_attendance), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(PushChannels.BILLING, context.getString(R.string.push_channel_billing), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(PushChannels.GENERAL, context.getString(R.string.push_channel_general), NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
    }

    /** Thông báo cục bộ cho tin đến lúc app đang mở (hệ thống không tự hiện). Chạm → MainActivity với cùng extras. */
    fun show(context: Context, title: String?, body: String?, channelId: String?, notificationId: String?, type: String?) {
        if (title == null && body == null) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val key = notificationId ?: System.currentTimeMillis().toString()
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            .putExtra(EXTRA_TYPE, type)
        val tap = PendingIntent.getActivity(context, key.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, PushChannels.resolve(channelId))
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setColor(ContextCompat.getColor(context, R.color.brand_logo))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        NotificationManagerCompat.from(context).notify(key.hashCode(), n)
    }
}
