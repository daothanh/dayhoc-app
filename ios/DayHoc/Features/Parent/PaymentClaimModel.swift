import Foundation
import Observation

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

/// "1,2 MB" (MB thập phân như trần 10 MB của backend).
func formatMegabytes(_ bytes: Int) -> String {
    (Double(bytes) / 1_000_000).formatted(.number.precision(.fractionLength(1)).locale(Locale(identifier: "vi_VN"))) + " MB"
}

/// Lỗi gửi hiện trong sheet; ảnh và số tiền giữ nguyên để thử lại.
enum ClaimError: Equatable { case network, rateLimited, invalidPhoto, upload, generic }

/// Kết quả đóng sheet: màn báo một lần rồi tải lại hóa đơn.
enum ClaimNotice: Equatable { case sent, alreadyClaimed, notPayable }

/// [P03] Sheet "Báo đã chuyển khoản" (Figma C08, H01, H02): ảnh biên lai bắt buộc, số tiền điền sẵn số còn nợ, lời nhắn tùy chọn.
/// Gửi: tải ảnh (`FileUploader`) rồi `payment-claims`. Ảnh đã tải giữ lại cho lần thử sau; `Idempotency-Key` của lần báo giữ khi
/// thử lại cùng body sau lỗi có thể đã tới server (mạng, 5xx). Chỉ gửi khi có mạng. Cùng ca kiểm thử với `PaymentClaimViewModel` bên Android.
@Observable @MainActor
final class PaymentClaimModel {
    static let noteMax = 300

    var isOpen = false
    private(set) var photo: PickedFile?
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
        problem = receiptProblem(mimeType: file.mimeType, size: file.size)
        error = nil
    }

    func setAmount(_ text: String) {
        let digits = text.filter { $0.isASCII && $0.isNumber }.drop { $0 == "0" }
        amount = String(digits.prefix(11))
        error = nil
    }

    func setNote(_ text: String) {
        note = String(text.prefix(Self.noteMax))
        error = nil
    }

    func send() async {
        guard canSend, let photo else { return }
        sending = true
        error = nil
        defer { sending = false }
        do {
            let fileId: String
            if let uploaded, uploaded.photo == photo {
                fileId = uploaded.fileId
            } else {
                fileId = try await uploader.upload(purpose: FilesAPI.purposeReceipt, entityId: invoiceId, file: photo)
                uploaded = (photo, fileId)
            }
            let trimmed = note.trimmingCharacters(in: .whitespacesAndNewlines)
            let body = PaymentClaimBody(receiptFileId: fileId, amount: Int(amount), note: trimmed.isEmpty ? nil : trimmed)
            let k = (body == lastBody ? key : nil) ?? UUID().uuidString.lowercased()
            key = k
            lastBody = body
            _ = try await source.paymentClaim(invoiceId: invoiceId, body, key: k)
            key = nil
            close(.sent)
        } catch is StorageRejected {
            error = .upload
        } catch let e as APIError {
            if !e.retryable { key = nil }
            fail(e)
        } catch {
            self.error = .generic
        }
    }

    private func fail(_ e: APIError) {
        if e.consentTermsVersion != nil {
            consentRequired = true
            isOpen = false
            return
        }
        switch (e.status, e.code) {
        case (409, ParentAPI.invoiceNotPayable): close(.notPayable)
        case (409, "CONFLICT_STALE"): close(.alreadyClaimed)
        default:
            if e.kind == .offline || e.kind == .timeout {
                error = .network
            } else if e.status == 429 {
                error = .rateLimited
            } else if e.status == 422 {
                // 422 ở upload-urls/complete (loại, cỡ) hoặc ở biên lai của lần báo: tải lại từ đầu, hoặc chọn ảnh khác.
                uploaded = nil
                error = .invalidPhoto
            } else {
                error = .generic
            }
        }
    }

    private func close(_ n: ClaimNotice) {
        notice = n
        noticeCount += 1
        isOpen = false
    }
}
