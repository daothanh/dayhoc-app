package vn.dayhoc.app.core.localdb

/** Một bản lưu để mở khi mất mạng. [cachedAt]: mili giây. */
data class CachedJson(val json: String, val cachedAt: Long)

/**
 * Bản lưu JSON trong CSDL mã hóa, khóa theo loại, người dùng và tenant (rỗng = không gắn tenant). Không lưu số nợ hay tiền, trừ câu báo
 * lệch học phí sau khi điểm danh (`FollowUpStore`): đó là việc đã xảy ra, không phải số dư có thể cũ.
 * Chỉ để xem khi mất mạng nên lỗi đọc, ghi CSDL được bỏ qua: đọc lỗi như chưa có.
 */
interface JsonCache {
    /** Người đang đăng nhập; `null` thì không đọc, không ghi. */
    fun userId(): String?
    suspend fun cached(kind: String, userId: String, tenantId: String = ""): CachedJson?

    /** Bỏ qua khi [userId] không còn là người đang đăng nhập. Xóa luôn bản lưu và danh sách học sinh đã tải của người khác. */
    suspend fun cache(kind: String, userId: String, tenantId: String, json: String)

    /** Xóa bản lưu và danh sách học sinh đã tải của [userId] ở tenant ngoài [tenantIds] (không còn vai trò ở đó); bản không gắn tenant giữ nguyên. */
    suspend fun keepTenants(userId: String, tenantIds: Set<String>)
}
