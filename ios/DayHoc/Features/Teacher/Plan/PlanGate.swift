import Foundation
import Observation

/// `usage` `nil` = chưa kiểm tra được quyền dùng thử.
struct PlanDialogState: Equatable {
    let limit: PlanLimit
    var usage: PlanUsageDTO?
    var busy = false
    var problem: TrialProblem?

    var canTry: Bool { usage?.canTry == true }
}

/// Hộp thoại chạm giới hạn gói và dòng báo trên nút lưu, dùng chung cho mọi form gặp 402.
/// Bật được Pro thì gọi lại lệnh lưu của form qua `resume`.
@Observable @MainActor
final class PlanGate {
    var dialog: PlanDialogState?
    var note: SaveNote?
    /// Đang tải gói để mở hộp thoại: nút của form vẫn quay.
    var opening = false
    /// Lệnh lưu gần nhất mất phản hồi: rời form thì nói có thể đã được lưu.
    var lost = false
    /// Pro vừa bật từ hộp thoại này mà nội dung chưa lưu xong.
    private(set) var autoSaving = false

    private let client: PlanClient
    @ObservationIgnored private var resume: () async -> Void = {}

    init(client: PlanClient) {
        self.client = client
    }

    /// `true` = gói đã là Pro (vừa bật ở nơi khác): nơi gọi lưu lại ngay, không mở hộp thoại.
    @discardableResult
    func open(_ limit: PlanLimit, resume: @escaping () async -> Void) async -> Bool {
        self.resume = resume
        note = nil
        opening = true
        let usage = try? await client.usage()
        opening = false
        // Vừa tự lưu xong mà vẫn vượt thì hỏi, không lặp mãi.
        if usage?.isPro == true, !autoSaving {
            proOn(limit)
            return true
        }
        autoSaving = false
        dialog = PlanDialogState(limit: limit, usage: usage)
        return false
    }

    /// Lệnh lưu của form: server còn xử lý lần trước thì đợi rồi gửi lại cùng khóa.
    func waiting<T: Sendable>(_ call: () async throws -> T) async throws -> T { try await client.waitInProgress(call: call) }

    /// Nút chính của hộp thoại.
    func primary() async {
        guard let d = dialog else { return }
        if d.busy { return }
        if d.usage == nil { await recheck(d) }
        else if d.canTry { await start(d) }
        else { dismiss() }
    }

    private func recheck(_ start: PlanDialogState) async {
        var d = busy(start)
        d.usage = try? await client.usage()
        if d.usage?.isPro == true { await proOnThenSave(d.limit) } else { dialog = d }
    }

    private func start(_ start: PlanDialogState) async {
        var d = busy(start)
        switch await client.startTrial(onWait: { [weak self] in self?.dialog?.problem = .inProgress }) {
        case .active:
            await proOnThenSave(d.limit)
            return
        case .used(let usage):
            if let usage { d.usage = usage } else { d.usage?.plan.trialAvailable = false }
        case .stale(let usage):
            d.usage = usage
            d.problem = usage == nil ? nil : .changed
        case .failed(let problem):
            d.problem = problem
        }
        dialog = d
    }

    /// Khóa hộp thoại và xóa lỗi cũ; trả về bản không khóa để hiện khi có kết quả.
    private func busy(_ d: PlanDialogState) -> PlanDialogState {
        var next = d
        next.problem = nil
        dialog = next
        dialog?.busy = true
        return next
    }

    /// "Để sau", "Đã hiểu", Back, chạm ngoài. Đang bật thì khóa.
    func dismiss() {
        if dialog?.busy != false { return }
        dialog = nil
        note = client.unsure ? .laterUnsure : .later
    }

    /// Giáo viên sửa nội dung: dòng báo cũ hết đúng.
    func edited() {
        if let note, note != .saving { self.note = nil }
    }

    /// Lưu lỗi. `false` = không phải lần lưu sau khi bật Pro, form tự báo như thường. `partly`: lớp đã tạo xong.
    @discardableResult
    func failed(_ e: APIError, reason: String, partly: Bool = false) -> Bool {
        guard autoSaving else { return false }
        // 401 và 429 bị chặn trước khi tới lệnh: chắc chắn chưa lưu.
        let status = e.kind == .http ? e.status : nil
        let lost = e.retryable && status != 401 && status != 429
        let why = status == 429 ? String(localized: "invite.rateLimited") : reason
        note = lost ? .unsure : partly ? .classPartly(why) : .rejected(why)
        self.lost = lost
        return true
    }

    /// Đang tự lưu thì dừng lại chờ giáo viên (trùng tên, chọn ngày…): `note` thay dòng "Đang lưu".
    func paused(note: SaveNote? = nil) {
        if self.note == .saving { self.note = note }
    }

    /// Đã lưu xong. `true` = báo kèm "Đã bật Pro".
    func saved() async -> Bool {
        var pro = autoSaving
        if !pro, client.unsure { pro = (try? await client.usage())?.isPro == true }
        autoSaving = false
        dialog = nil
        note = nil
        opening = false
        lost = false
        return pro
    }

    private func proOn(_ limit: PlanLimit) {
        autoSaving = limit.kind != .returnPreview
        dialog = nil
        note = autoSaving ? .saving : nil
    }

    private func proOnThenSave(_ limit: PlanLimit) async {
        proOn(limit)
        await resume()
    }
}
