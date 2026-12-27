import SwiftUI

/// Lớp khối 1–5 dạy môn văn hóa (Thông tư 29). Server biết thêm mã khác thì app này chưa có chữ để hỏi: bỏ qua.
let tt29 = "TT29_PRIMARY_ACADEMIC"

/// Cảnh báo không chặn của lớp. [acknowledged] `nil` = server cũ, chưa biết đã xác nhận chưa.
struct ClassWarningDTO: Codable, Equatable, Sendable {
    var code = ""
    var acknowledged: Bool?

    enum CodingKeys: String, CodingKey { case code, acknowledged }

    init(code: String = "", acknowledged: Bool? = nil) {
        self.code = code
        self.acknowledged = acknowledged
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        code = try c.decodeIfPresent(String.self, forKey: .code) ?? ""
        acknowledged = try c.decodeIfPresent(Bool.self, forKey: .acknowledged)
    }
}

struct AcknowledgeRequest: Encodable, Equatable, Sendable { let code: String }

func needsAcknowledge(_ warnings: [ClassWarningDTO]) -> Bool {
    warnings.contains { $0.code == tt29 && $0.acknowledged == false }
}

/// Hộp thoại đang mở. [created]: vừa tạo lớp xong, câu chữ khác khi mở lại lớp.
struct WarningPrompt: Equatable, Sendable {
    let classId: String
    let className: String
    let created: Bool
    var saving = false
    var failed = false
}

enum WarningAnswer: Sendable { case acknowledged, edit, later }

/// Hỏi và ghi xác nhận Thông tư 29; dùng chung ở tạo lớp, chi tiết lớp và onboarding.
@Observable @MainActor
final class WarningAsk {
    private(set) var prompt: WarningPrompt?

    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private let send: (String, String, AcknowledgeRequest) async throws -> Void
    @ObservationIgnored private var onAnswer: (WarningAnswer) -> Void = { _ in }

    init(send: @escaping (String, String, AcknowledgeRequest) async throws -> Void) {
        self.send = send
    }

    func ask(_ prompt: WarningPrompt, onAnswer: @escaping (WarningAnswer) -> Void) {
        self.onAnswer = onAnswer
        self.prompt = prompt
    }

    /// "Tôi đã hiểu".
    func acknowledge() {
        guard let p = prompt, !p.saving else { return }
        prompt = WarningPrompt(classId: p.classId, className: p.className, created: p.created, saving: true)
        Task { [weak self] in
            guard let self else { return }
            do {
                try await self.keys.run("warning:\(p.classId)", tt29) { key in
                    try await self.send(p.classId, key, AcknowledgeRequest(code: tt29))
                }
                self.close(.acknowledged)
            } catch let e {
                // 422: lớp vừa được sửa ở máy khác nên không còn cảnh báo này.
                if (e as? APIError)?.status == 422 {
                    self.close(.acknowledged)
                } else {
                    var updated = p
                    updated.saving = false
                    updated.failed = true
                    self.prompt = updated
                }
            }
        }
    }

    /// "Sửa lớp" hoặc để sau (Back, chạm ngoài): không ghi xác nhận. Đang gửi thì khóa.
    func answer(_ answer: WarningAnswer) {
        if prompt?.saving == false { close(answer) }
    }

    private func close(_ answer: WarningAnswer) {
        prompt = nil
        onAnswer(answer)
    }
}

/// V16, W21.
struct WarningDialog: View {
    let ask: WarningAsk

    @Environment(\.dhColors) private var colors

    var body: some View {
        if let p = ask.prompt {
            DhDialog(onDismiss: { ask.answer(.later) }, buttons: {
                DhDialogButtons(
                    dismissTitle: "classWarning.edit",
                    onDismiss: { ask.answer(.edit) },
                    confirmTitle: "classWarning.confirm",
                    onConfirm: { ask.acknowledge() },
                    loading: p.saving,
                    loadingTitle: "payout.saving",
                    dismissIdentifier: "classWarning.edit",
                    confirmIdentifier: "classWarning.confirm"
                )
            }) {
                Text("classWarning.title").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface).accessibilityAddTraits(.isHeader)
                Text(p.created ? "classWarning.created \(p.className)" : "classWarning.open \(p.className)")
                    .dhText(TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
                if p.failed {
                    Text("classWarning.failed").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.error)
                        .announced(String(localized: "classWarning.failed"))
                }
            }
        }
    }
}
