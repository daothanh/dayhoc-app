package vn.dayhoc.app.core.designsystem

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.withTimeoutOrNull

/** Thời gian toast có nút "Hoàn tác" (Figma A08). */
const val UNDO_TIMEOUT_MS = 5_000L

/**
 * Toast có nút hành động, tự ẩn sau [timeoutMs] (Material chỉ có 4 s, 10 s hoặc không tự ẩn khi có nút).
 * `null` = hết giờ, nút không còn.
 */
suspend fun SnackbarHostState.showWithAction(message: String, action: String, timeoutMs: Long = UNDO_TIMEOUT_MS): SnackbarResult? =
    withTimeoutOrNull(timeoutMs) { showSnackbar(message, action, duration = SnackbarDuration.Indefinite) }
