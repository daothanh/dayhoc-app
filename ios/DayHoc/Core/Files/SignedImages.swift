import CoreGraphics
import Foundation
import ImageIO

/// Tải ảnh riêng tư theo mã tệp. Ném lỗi bất kỳ khi không tải hoặc không giải mã được.
protocol ImageLoading: Sendable {
    func load(fileId: String) async throws -> CGImage
}

/// Trần dung lượng tệp của server.
let imageBytesMax = 10 * 1024 * 1024

/// Đủ nét khi phóng to biên lai chụp màn hình, khoảng 15 MB bộ nhớ.
private let imagePixelsMax = 2560

/// Trên mức này giải mã có thể hết bộ nhớ; ảnh chụp 50 MP vẫn qua.
private let sourcePixelsMax = 64_000_000

struct FileTooLarge: Error {}

/// Tệp hỏng hoặc không phải ảnh.
struct UnreadableImage: Error {}

private struct DownloadUrlDTO: Decodable { let url: String }

/// Ảnh chỉ nằm trong bộ nhớ: không ghi đĩa, không log URL, không gửi token tới kho. Cùng luồng với `SignedImages` bên Android.
struct SignedImages: ImageLoading {
    let api: APIClient

    func load(fileId: String) async throws -> CGImage {
        let data = try await download(fileId: fileId)
        return try await Task.detached { try decodeScaled(data, maxPixel: imagePixelsMax) }.value
    }

    /// URL hết hạn (kho trả 403) thì xin URL mới, một lần.
    func download(fileId: String) async throws -> Data {
        do {
            return try await get(fileId)
        } catch let e as StorageRejected where e.status == 403 {
            return try await get(fileId)
        }
    }

    private func get(_ fileId: String) async throws -> Data {
        let signed: DownloadUrlDTO = try await api.request("GET", "files/\(fileId)/download-url")
        guard let url = URL(string: signed.url) else { throw APIError(kind: .invalidResponse) }
        return try await api.getBlob(url: url, maxBytes: imageBytesMax)
    }
}

/// Giải mã, thu nhỏ để cạnh dài không quá `maxPixel`. Ném lỗi khi ảnh hỏng hoặc quá lớn.
func decodeScaled(_ data: Data, maxPixel: Int) throws -> CGImage {
    guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
          let info = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
          let width = info[kCGImagePropertyPixelWidth] as? Int, let height = info[kCGImagePropertyPixelHeight] as? Int
    else { throw UnreadableImage() }
    if width * height > sourcePixelsMax { throw FileTooLarge() }
    guard let image = downsampledImage(data, maxPixel: maxPixel) else { throw UnreadableImage() }
    return image
}

/// Ảnh thu nhỏ (cạnh dài ≤ `maxPixel`), đã xoay theo EXIF; không giải mã cả ảnh gốc.
func downsampledImage(_ data: Data, maxPixel: Int) -> CGImage? {
    guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else { return nil }
    let options: [CFString: Any] = [
        kCGImageSourceCreateThumbnailFromImageAlways: true,
        kCGImageSourceCreateThumbnailWithTransform: true,
        kCGImageSourceShouldCacheImmediately: true,
        kCGImageSourceThumbnailMaxPixelSize: maxPixel,
    ]
    return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
}
