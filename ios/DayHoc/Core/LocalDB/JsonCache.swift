import Foundation

/// Một bản lưu để mở khi mất mạng. `cachedAt`: mili giây.
struct CachedJson: Equatable, Sendable {
    let json: String
    let cachedAt: Int64
}

/// Bản lưu JSON trong CSDL mã hóa, khóa theo loại, người dùng và tenant (rỗng = không gắn tenant). Không lưu số nợ hay tiền.
/// Chỉ để xem khi mất mạng nên lỗi đọc, ghi CSDL được bỏ qua: đọc lỗi như chưa có.
protocol JsonCache: Sendable {
    /// Người đang đăng nhập; `nil` thì không đọc, không ghi.
    func userId() -> String?
    func cached(kind: String, userId: String, tenantId: String) async -> CachedJson?

    /// Bỏ qua khi `userId` không còn là người đang đăng nhập, hoặc đã sang tenant khác. Xóa luôn bản lưu của người khác.
    func cache(kind: String, userId: String, tenantId: String, json: String) async

    /// Xóa bản lưu của `userId` ở tenant ngoài `tenantIds` (không còn vai trò ở đó); bản không gắn tenant giữ nguyên.
    func keepTenants(userId: String, tenantIds: Set<String>) async
}

extension JsonCache {
    /// Bản lưu đã giải mã kèm lúc lưu; chưa có hoặc hỏng thì `nil`.
    func load<T: Decodable>(_ type: T.Type, kind: String, userId: String, tenantId: String) async -> (value: T, at: Date)? {
        guard let entry = await cached(kind: kind, userId: userId, tenantId: tenantId),
              let value = try? JSONDecoder().decode(type, from: Data(entry.json.utf8)) else { return nil }
        return (value, Date(timeIntervalSince1970: Double(entry.cachedAt) / 1000))
    }

    func save(_ value: some Encodable, kind: String, userId: String, tenantId: String) async {
        guard let data = try? JSONEncoder().encode(value) else { return }
        await cache(kind: kind, userId: userId, tenantId: tenantId, json: String(decoding: data, as: UTF8.self))
    }
}
