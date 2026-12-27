package vn.dayhoc.app.core.crash

import android.content.Context
import com.google.firebase.FirebaseApp
import vn.dayhoc.app.BuildConfig

/**
 * Crashlytics tự bắt lỗi làm sập app và gửi cả thông điệp của lỗi. Thông điệp của thư viện có thể chứa dữ liệu người dùng
 * (`For input string: "09…"`, đoạn JSON giải mã hỏng, tham số route), nên chỉ để lại tên lỗi và vị trí trong mã.
 */
object CrashReports {
    /** Gọi trong `Application.onCreate`: FirebaseInitProvider đã chạy, Crashlytics đã đặt handler của nó. */
    fun install(context: Context) {
        if (BuildConfig.DEBUG || FirebaseApp.getApps(context).isEmpty()) return
        val next = Thread.getDefaultUncaughtExceptionHandler() ?: return
        Thread.setDefaultUncaughtExceptionHandler { thread, e -> next.uncaughtException(thread, withoutMessages(e)) }
    }
}

/** Bản thay thế không có thông điệp gốc; [type] là tên lớp của lỗi gốc (đã qua R8, tra bằng mapping). */
internal class ScrubbedException(type: String, cause: Throwable?) : Exception(type, cause)

/** Giữ tên lớp, stack trace và chuỗi nguyên nhân; bỏ mọi thông điệp. [depth] chặn chuỗi nguyên nhân vòng. */
internal fun withoutMessages(e: Throwable, depth: Int = 8): Throwable =
    ScrubbedException(e.javaClass.name, e.cause?.takeIf { depth > 1 }?.let { withoutMessages(it, depth - 1) })
        .apply { stackTrace = e.stackTrace }
