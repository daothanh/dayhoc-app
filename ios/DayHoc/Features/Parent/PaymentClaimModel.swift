import Foundation
import ImageIO
import Observation
import UniformTypeIdentifiers

/// Trần ảnh biên lai của backend (`receipt`: 10 MB thập phân).
let receiptMaxBytes = 10_000_000

/// MIME backend nhận cho biên lai.
let receiptMimeTypes: Set<String> = ["image/jpeg", "image/png", "image/heic"]

/// Ảnh không gửi được (Figma H02).
enum ReceiptProblem: Equatable {
    case type
    case tooLarge(Int)
}

func receiptProblem(mimeType: String, size: Int) -> ReceiptProblem? {
    if !receiptMimeTypes.contains(mimeType.lowercased()) || size <= 0 { return .type }
    if size > receiptMaxBytes { return .tooLarge(size) }
    return nil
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

/// Cạnh dài tối đa của ảnh biên lai gửi đi: đủ đọc chữ trên biên lai.
let receiptMaxEdge = 2560

/// Ảnh đã chọn → JPEG luôn nén lại (xoay theo EXIF, cạnh dài ≤ `receiptMaxEdge`), không mang metadata nào
/// (vị trí GPS, máy, giờ chụp) nên không lộ cho giáo viên; HEIC/WebP và ảnh quá lớn cũng thành JPEG gửi được.
/// Không đọc được: tệp rỗng để màn báo "Ảnh không được hỗ trợ" (H02).
func receiptJpeg(from data: Data) -> PickedFile {
    let empty = PickedFile(data: Data(), mimeType: "", fileName: "")
    guard let image = downsampledImage(data, maxPixel: receiptMaxEdge) else { return empty }
    let out = NSMutableData()
    guard let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return empty }
    // Chỉ khai chất lượng nén: ảnh mới không có EXIF/GPS/TIFF của ảnh gốc.
    CGImageDestinationAddImage(dest, image, [kCGImageDestinationLossyCompressionQuality: 0.85] as CFDictionary)
    guard CGImageDestinationFinalize(dest) else { return empty }
    return PickedFile(data: out as Data, mimeType: "image/jpeg", fileName: "bien-lai.jpg")
}

/// "1,2 MB" (MB thập phân như trần 10 MB của backend).
func formatMegabytes(_ bytes: Int) -> String {
    (Double(bytes) / 1_000_000).formatted(.number.precision(.fractionLength(1)).locale(Locale(identifier: "vi_VN"))) + " MB"
}

/// Lỗi gửi hiện trong sheet; ảnh và số tiền giữ nguyên để thử lại.
enum ClaimError: Equatable { case network, rateLimited, invalidPhoto, upload, validation, generic }

/// Kết quả đóng sheet: màn báo một lần rồi tải lại hóa đơn.
enum ClaimNotice: Equatable { case sent, alreadyClaimed, notPayable }

/// [P03] Sheet "Báo đã chuyển khoản" (Figma C08, H01, H02): ảnh biên lai bắt buộc, số tiền điền sẵn số còn nợ, lời nhắn tùy chọn.
/// Gửi: tải ảnh (`FileUploader`) rồi `payment-claims`. Ảnh đã tải giữ lại cho lần thử sau; `Idempotency-Key` của lần báo giữ khi
/// thử lại cùng body sau lỗi có thể đã tới server (mạng, 5xx). Chỉ gửi khi có mạng. Cùng ca kiểm thử với `PaymentClaimViewModel` bên Android.
@Observable @MainActor
final class PaymentClaimModel {
    static let noteMax = 300
    static let amountMax = 100_000_000_000

    var isOpen = false
    private(set) var photo: PickedFile?
    /// Ảnh thu nhỏ của `photo`, giải mã một lần lúc chọn.
    private(set) var thumbnail: CGImage?
    private(set) var problem: ReceiptProblem?
    /// Chữ số trơn; rỗng = server lấy số còn nợ.
    private(set) var amount = ""
    private(set) var note = ""
    private(set) var sending = false
    private(set) var error: ClaimError?
    private(set) var offline = false
    /// Đếm lần đóng sheet có kết quả: màn báo `notice` và tải lại hóa đơn mỗi lần tăng.
    private(set) var noticeCount = 0
    private(set) var notice: ClaimNotice?
    /// 403 `CONSENT_REQUIRED`: màn chi tiết đóng, không gian phụ huynh mở P01a.
    private(set) var consentRequired = false

    private let source: any ParentDataSource
    private let uploader: FileUploader
    private let connectivity: any ConnectivityMonitor
    let invoiceId: String
    /// `fileId` của ảnh đang chọn đã tải xong.
    private var uploaded: (photo: PickedFile, fileId: String)?
    private var key: String?
    private var lastBody: PaymentClaimBody?

    init(source: any ParentDataSource, uploader: FileUploader, invoiceId: String, connectivity: any ConnectivityMonitor) {
        self.source = source
        self.uploader = uploader
        self.invoiceId = invoiceId
        self.connectivity = connectivity
        offline = !connectivity.isOnline
    }

    var canSend: Bool { photo != nil && problem == nil && !sending && !offline && (amount.isEmpty || (Int(amount) ?? 0) >= 1) }

    func watchConnectivity() async {
        for await online in connectivity.updates() { offline = !online }
    }

    /// "Tôi đã chuyển khoản": sheet sạch, số tiền điền sẵn số còn nợ.
    func open(remaining: Int) {
        uploaded = nil
        key = nil
        lastBody = nil
        photo = nil
        thumbnail = nil
        problem = nil
        amount = remaining > 0 ? String(remaining) : ""
        note = ""
        error = nil
        isOpen = true
    }

    func dismiss() {
        guard !sending else { return }
        isOpen = false
    }

    /// Ảnh từ bộ chọn (`nil` = không chọn gì: giữ ảnh cũ).
    func pick(_ file: PickedFile?) {
        guard let file else { return }
        photo = file
        thumbnail = downsampledImage(file.data, maxPixel: 168)
        problem = receiptProblem(mimeType: file.mimeType, size: file.size)
        error = nil
    }

    func setAmount(_ text: String) {
        amount = String(amountInput(text, old: amount, max: Self.amountMax).drop { $0 == "0" })
        error = nil
    }

    /// Trần 300 tính theo UTF-16 như server; cắt theo ký tự trọn vẹn.
    func setNote(_ text: String) {
        var units = 0
        note = String(text.prefix { units += $0.utf16.count; return units <= Self.noteMax })
        error = nil
    }

    func send() async {
        guard canSend, let photo else { return }
        sending = true
        error = nil
        defer { sending = false }
        let fileId: String
        if let uploaded, uploaded.photo == photo {
            fileId = uploaded.fileId
        } else {
            do {
                fileId = try await uploader.upload(purpose: FilesAPI.purposeReceipt, entityId: invoiceId, file: photo)
                uploaded = (photo, fileId)
            } catch is CancellationError {
                return
            } catch is StorageRejected {
                error = .upload
                return
            } catch let e as APIError {
                // Lỗi ở `upload-urls`/`complete`: 422 (loại, cỡ) là ảnh không hợp lệ; còn lại (kể cả 409 của `complete`) là lỗi tải ảnh.
                if !failCommon(e) { error = e.status == 422 ? .invalidPhoto : .upload }
                return
            } catch {
                self.error = .upload
                return
            }
        }
        let trimmed = note.trimmingCharacters(in: .whitespacesAndNewlines)
        let body = PaymentClaimBody(receiptFileId: fileId, amount: Int(amount), note: trimmed.isEmpty ? nil : trimmed)
        let k = (body == lastBody ? key : nil) ?? UUID().uuidString.lowercased()
        key = k
        lastBody = body
        do {
            _ = try await source.paymentClaim(invoiceId: invoiceId, body, key: k)
            key = nil
            close(.sent)
        } catch is CancellationError {
            return
        } catch let e as APIError {
            if !e.retryable { key = nil }
            failClaim(e)
        } catch {
            self.error = .generic
        }
    }

    /// `true` khi đã xử lý (403 điều khoản, mạng, 429).
    private func failCommon(_ e: APIError) -> Bool {
        if e.consentTermsVersion != nil {
            consentRequired = true
            isOpen = false
        } else if e.kind == .offline || e.kind == .timeout {
            error = .network
        } else if e.status == 429 {
            error = .rateLimited
        } else {
            return false
        }
        return true
    }

    /// Lỗi ở `payment-claims`.
    private func failClaim(_ e: APIError) {
        if failCommon(e) { return }
        switch (e.status, e.code) {
        case (409, ParentAPI.invoiceNotPayable): close(.notPayable)
        case (409, "CONFLICT_STALE"): close(.alreadyClaimed)
        case (422, _) where e.fieldErrors["receiptFileId"] != nil:
            // Biên lai bị từ chối (đổi sau khi tải, đã dùng): bỏ tệp đã tải, lần sau tải lại hoặc chọn ảnh khác.
            uploaded = nil
            error = .invalidPhoto
        case (422, _): error = .validation
        default: error = .generic
        }
    }

    private func close(_ n: ClaimNotice) {
        notice = n
        noticeCount += 1
        isOpen = false
    }
}
