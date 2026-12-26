package vn.dayhoc.app.core.session

import androidx.compose.runtime.compositionLocalOf

/** Email đang đăng nhập, chỉ để hiện; `null` khi chưa tải được thì ẩn dòng đó. */
val LocalAccountEmail = compositionLocalOf<String?> { null }
