import Foundation

enum ConsentError: Equatable { case network, stale, generic }

/// `termsVersion` = bản điều khoản mới phải đọc lại; `nil` = giữ bản đang hiện.
struct ConsentFailure: Equatable {
    let error: ConsentError
    var termsVersion: String?
}

/// `termsVersion` `nil` = không hỏi được bản nào đang hiện hành.
struct ConsentNeeded: Equatable {
    let termsVersion: String?
}

/// Gửi đồng ý ở P01a, dùng chung cho không gian phụ huynh và luồng nhận lời mời.
@MainActor
final class ConsentSender {
    private let source: any ParentDataSource
    /// `Idempotency-Key` của lần đồng ý đang dở: giữ qua các lần thử lại sau lỗi mạng.
    private var key: String?

    init(_ source: any ParentDataSource) { self.source = source }

    /// `nil` = đã ghi nhận.
    func send(_ version: String) async -> ConsentFailure? {
        let k = key ?? UUID().uuidString.lowercased()
        key = k
        do {
            try await source.acceptConsent(termsVersion: version, key: k)
            key = nil
            return nil
        } catch {
            let api = error as? APIError
            // Bị hủy giữa chừng cũng chưa rõ server đã ghi chưa: giữ khóa.
            if api?.retryable == false { key = nil }
            // Điều khoản vừa đổi bản: lấy bản mới để phụ huynh đồng ý đúng văn bản hiện hành.
            if api?.code == "CONFLICT_STALE" { return ConsentFailure(error: .stale, termsVersion: await currentTerms()) }
            return ConsentFailure(error: api?.isOffline == true ? .network : .generic)
        }
    }

    /// Bản điều khoản phải đồng ý theo lỗi 403 `CONSENT_REQUIRED` (thiếu thì hỏi `consents/status`); `nil` nếu không phải lỗi này.
    func needed(_ error: APIError) async -> ConsentNeeded? {
        guard let version = error.consentTermsVersion else { return nil }
        if let version { return ConsentNeeded(termsVersion: version) }
        return ConsentNeeded(termsVersion: await currentTerms())
    }

    private func currentTerms() async -> String? { try? await source.consentStatus().currentTermsVersion }
}
