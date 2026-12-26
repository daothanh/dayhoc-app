package vn.dayhoc.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Nhận link mời `https://dayhoc.app/i/#t=…`, giữ mã trong bộ nhớ rồi mở app như chạm icon. Tách khỏi [MainActivity] để mã không nằm trong
 * intent gốc của tác vụ: hệ thống ghi intent đó xuống đĩa và đưa lại khi mở từ danh sách gần đây.
 */
class InviteLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == Intent.ACTION_VIEW) (application as DayHocApp).container.invites.open(intent.dataString)
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        finish()
    }
}
