import Foundation

// Công tắc nhắc nợ của một em, áp cho mọi lớp đang học: dùng chung ở T07 (V05) và T11d (V23).
// Cùng ca kiểm thử với `StudentProfileActionsTest`, `StudentDebtDunningTest` bên Android.

/// Lần bật/tắt vừa gửi. `gone`: lớp trả 409, 404 (em vừa rời lớp). `clean`: mọi lớp đều báo đã lưu.
struct DunningChange: Equatable {
    let on: Bool
    let targets: Set<String>
    var gone: Set<String> = []
    var clean = true
}

enum DunningOutcome: Equatable {
    case done, failed
    /// Còn lớp chưa theo.
    case partial([DebtEnrollmentDTO])
}

/// Kết luận theo trạng thái server sau khi tải lại, không theo từng phản hồi.
func dunningOutcome(_ change: DunningChange, _ d: StudentDebtDTO) -> DunningOutcome {
    let left = d.enrollments.filter { $0.dunningEnabled != change.on && !change.gone.contains($0.enrollmentId) }
    if left.isEmpty { return d.enrollments.isEmpty || d.dunningEnabled == change.on ? .done : .failed }
    return Set(left.map(\.enrollmentId)).isSuperset(of: change.targets.subtracting(change.gone)) ? .failed : .partial(left)
}

/// `busy`: đang gửi hoặc đang tải lại để kết luận.
struct DunningSwitch: Equatable {
    var busy = false
    /// Có lớp lỗi mà tải lại cũng lỗi: khóa công tắc tới khi tải được.
    var unknown = false
    /// Lớp chưa theo lần bật (`on`) hoặc tắt vừa rồi.
    var unsaved: [DebtEnrollmentDTO] = []
    var on = false

    /// Lớp phải gọi để về `on`; rỗng = không gửi được lúc này.
    func targets(_ on: Bool, _ d: StudentDebtDTO?) -> [DebtEnrollmentDTO] {
        busy || unknown ? [] : d?.enrollments.filter { $0.dunningEnabled != on } ?? []
    }

    func started(_ on: Bool) -> DunningSwitch { DunningSwitch(busy: true, unknown: unknown, unsaved: self.on == on ? unsaved : [], on: on) }

    /// Có dữ liệu mới; `change` `nil` = tải lại thường: máy khác vừa đổi nốt lớp còn lại thì banner không còn đúng.
    func concluded(_ change: DunningChange?, _ d: StudentDebtDTO) -> DunningSwitch {
        var next = self
        next.unknown = false
        guard let change else {
            next.unsaved = unsaved.filter { u in d.enrollments.contains { $0.enrollmentId == u.enrollmentId && $0.dunningEnabled != on } }
            return next
        }
        switch dunningOutcome(change, d) {
        case .done: return DunningSwitch()
        case .failed:
            // Thử lại vẫn lỗi hết thì giữ banner nêu lớp.
            next.busy = false
            return next
        case .partial(let classes): return DunningSwitch(unsaved: classes, on: change.on)
        }
    }
}

/// Gọi lần lượt từng ghi danh. Mất kết nối hoặc 429 thì dừng: các lớp sau cũng sẽ lỗi, lần tải lại nói lớp nào còn thiếu.
@MainActor
func sendDunning(_ on: Bool, _ targets: [DebtEnrollmentDTO], put: (String, Bool) async throws -> Void) async -> DunningChange {
    var change = DunningChange(on: on, targets: Set(targets.map(\.enrollmentId)))
    for e in targets {
        do {
            try await put(e.enrollmentId, on)
        } catch {
            let api = error as? APIError
            change.clean = false
            if api?.status == 404 || api?.status == 409 { change.gone.insert(e.enrollmentId) }
            if api?.kind == .offline || api?.kind == .timeout || api?.status == 429 { break }
        }
    }
    return change
}

extension StudentDebtDTO {
    /// Mọi lớp trong `ids` đã báo lưu `on`.
    func withDunning(_ ids: Set<String>, _ on: Bool) -> StudentDebtDTO {
        var d = self
        for i in d.enrollments.indices where ids.contains(d.enrollments[i].enrollmentId) { d.enrollments[i].dunningEnabled = on }
        d.dunningEnabled = d.enrollments.contains(where: \.dunningEnabled)
        return d
    }
}
