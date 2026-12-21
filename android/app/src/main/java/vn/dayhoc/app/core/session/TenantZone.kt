package vn.dayhoc.app.core.session

import androidx.compose.runtime.staticCompositionLocalOf
import java.time.ZoneId

/** Múi giờ tenant của vai trò đang mở ([zone]); AppRoot cung cấp, mặc định múi giờ máy. */
val LocalTenantZone = staticCompositionLocalOf<ZoneId> { ZoneId.systemDefault() }
