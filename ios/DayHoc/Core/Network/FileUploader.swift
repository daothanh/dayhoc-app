import Foundation

// DTO viết tay theo dayhoc-backend/contracts/openapi.json (files_createUploadUrl, files_complete). Cùng luồng với `FileUploader` bên Android.

struct UploadUrlBody: Encodable, Equatable, Sendable {
    let purpose: String
    let entityId: String
    let fileName: String
    let mimeType: String
    let sizeBytes: Int
}

struct UploadUrlDTO: Decodable, Equatable, Sendable {
    let fileId: String
    let uploadUrl: String
    var method = "PUT"
    var headers: [String: String] = [:]
    let expiresAt: String
}

struct FileRecordDTO: Decodable, Equatable, Sendable {
    let id: String
    let status: String
}

/// Tệp đã đọc vào bộ nhớ, sẵn sàng tải lên.
struct PickedFile: Equatable, Sendable {
    let data: Data
    let mimeType: String
    let fileName: String
    var size: Int { data.count }
}

/// `upload-urls` và `complete`; test thay bằng bản giả.
protocol FilesDataSource: Sendable {
    /// URL PUT presigned 2 phút. Cùng `key` trả lại cùng `fileId` và URL (kể cả khi URL đã hết hạn).
    func uploadUrl(_ body: UploadUrlBody, key: String) async throws -> UploadUrlDTO
    /// 409 `CONFLICT_STALE` khi kho chưa có đối tượng; 422 khi sai kích thước/loại (server đã xóa, xin URL mới).
    func complete(fileId: String) async throws -> FileRecordDTO
    /// PUT thẳng lên kho S3, không kèm token của app. Kho trả lỗi → `StorageRejected`; mất mạng → `APIError`.
    func put(url: URL, headers: [String: String], data: Data) async throws
}

/// Kho S3 trả mã lỗi (403: URL hết hạn hoặc chữ ký không khớp).
struct StorageRejected: Error, Equatable {
    let status: Int
}

struct FilesAPI: FilesDataSource {
    static let purposeReceipt = "receipt"

    let api: APIClient

    func uploadUrl(_ body: UploadUrlBody, key: String) async throws -> UploadUrlDTO {
        try await api.request("POST", "files/upload-urls", body: body, headers: ["Idempotency-Key": key])
    }

    func complete(fileId: String) async throws -> FileRecordDTO {
        try await api.request("POST", "files/\(fileId)/complete")
    }

    func put(url: URL, headers: [String: String], data: Data) async throws {
        let status = try await api.putBlob(url: url, headers: headers, data: data)
        guard (200..<300).contains(status) else { throw StorageRejected(status: status) }
    }
}

/// Tải một tệp: `upload-urls` → PUT → `complete`, trả `fileId` đã `ready`.
/// URL hết hạn (kho trả lỗi) hoặc `complete` báo `CONFLICT_STALE` → xin URL mới bằng khóa mới, một lần. Lỗi khác ném ra nguyên.
struct FileUploader: Sendable {
    let source: any FilesDataSource
    var newKey: @Sendable () -> String = { UUID().uuidString.lowercased() }

    func upload(purpose: String, entityId: String, file: PickedFile) async throws -> String {
        let body = UploadUrlBody(purpose: purpose, entityId: entityId, fileName: file.fileName, mimeType: file.mimeType, sizeBytes: file.size)
        var attempt = 0
        while true {
            attempt += 1
            // Khóa mới mỗi lần: cùng khóa server trả lại đúng URL cũ, có thể đã hết hạn.
            let ticket = try await source.uploadUrl(body, key: newKey())
            guard let url = URL(string: ticket.uploadUrl) else { throw APIError(kind: .invalidResponse) }
            do {
                try await source.put(url: url, headers: ticket.headers, data: file.data)
                return try await source.complete(fileId: ticket.fileId).id
            } catch let e as StorageRejected {
                if attempt >= 2 { throw e }
            } catch let e as APIError {
                if attempt >= 2 || e.code != "CONFLICT_STALE" { throw e }
            }
        }
    }
}
