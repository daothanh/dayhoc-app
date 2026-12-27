import Foundation

enum PlanKind: Equatable { case free, trial, pro, expired }

/// Gói để hiện ở tab Thêm và T14. Mọi số là của server; giới hạn `nil` = không giới hạn.
struct PlanView: Equatable {
    var kind: PlanKind
    /// Ngày giờ hết hạn; hiển thị theo múi giờ tenant.
    var endsAt: Date?
    var daysLeft: Int?
    var trialAvailable: Bool
    var maxClasses: Int?
    var maxStudents: Int?
    var classes: Int
    var students: Int
    var readOnlyClasses: Int

    var isPro: Bool { kind == .trial || kind == .pro }
    var canTry: Bool { trialAvailable && !isPro }
    var soon: Bool { isPro && daysLeft.map { $0 <= 7 } == true }

    /// Bản không còn quyền dùng thử (tải lại gói thất bại).
    func withoutTrial() -> PlanView {
        var copy = self
        copy.trialAvailable = false
        return copy
    }
}

extension PlanUsageDTO {
    /// Trạng thái lạ của server thì xét theo `code`.
    var isPro: Bool { plan.status == "trialing" || plan.code == "pro" }
    var canTry: Bool { plan.trialAvailable && !isPro }
}

func planView(_ dto: PlanUsageDTO) -> PlanView {
    let kind: PlanKind
    if dto.plan.status == "trialing" {
        kind = .trial
    } else if dto.isPro {
        kind = .pro
    } else if dto.plan.status == "expired" {
        kind = .expired
    } else {
        kind = .free
    }
    return PlanView(
        kind: kind,
        endsAt: dto.plan.currentPeriodEnd.flatMap(parseInstant),
        daysLeft: dto.plan.daysLeft,
        trialAvailable: dto.plan.trialAvailable,
        maxClasses: dto.limits.maxActiveClasses,
        maxStudents: dto.limits.maxActiveStudents,
        classes: dto.usage.activeClasses,
        students: dto.usage.activeStudents,
        readOnlyClasses: dto.readOnly.classCount
    )
}

/// "dd/MM/yyyy" theo múi giờ tenant.
func planDay(_ date: Date, _ tz: TimeZone) -> String {
    let d = dayString(date, tz).split(separator: "-")
    return "\(d[2])/\(d[1])/\(d[0])"
}

enum TrialProblem: Equatable {
    /// Lệnh có thể đã vào server; bấm lại thì gửi cùng khóa.
    case unsure
    /// Chưa gửi được.
    case offline
    /// Server đang xử lý lần gửi trước, app đang tự chờ.
    case inProgress
    /// Gói vừa đổi ở nơi khác mà không phải Pro.
    case changed
    case rateLimited
    case failed
}

enum PlanLoadError: Equatable { case offline, other }

// MARK: - Hộp thoại chạm giới hạn gói

/// Lệnh gặp giới hạn gói. `returnPreview`: 402 ngay lúc xem trước, chưa có gì để tự lưu.
enum LimitKind: Equatable { case `class`, student, returnPreview, `return`, `import` }

/// `over` = số vượt; `count` = số em của lệnh (em chưa lưu, hoặc em mới trong file).
struct PlanLimit: Equatable {
    let kind: LimitKind
    let limit: Int
    let current: Int
    let over: Int
    var count = 1
}

func isPlanLimit(_ e: APIError) -> Bool { e.kind == .http && e.code == "PLAN_LIMIT_EXCEEDED" }

/// Số của hộp thoại, từ chi tiết 402. `unsaved`: thêm nhiều em lưu từng em nên server chỉ biết em đang gửi.
func planLimit(_ e: APIError, kind: LimitKind, unsaved: Int = 1) -> PlanLimit {
    let limit = e.detailInt("limit") ?? 0
    let current = e.detailInt("current") ?? 0
    let adding = max(e.detailInt("attempted") ?? 1, unsaved)
    return PlanLimit(kind: kind, limit: limit, current: current, over: current + adding - limit, count: adding)
}

/// `archive`: kèm phần hướng dẫn lưu trữ lớp.
struct LimitText: Equatable {
    let title: String
    let body: [String]
    var archive = false
}

/// Chữ của hộp thoại chạm giới hạn; `usage` `nil` = chưa kiểm tra được quyền dùng thử, chỉ có tiêu đề và tình trạng.
func limitText(_ l: PlanLimit, _ usage: PlanUsageDTO?) -> LimitText {
    let expired = usage?.plan.status == "expired"
    let used = usage != nil && !(usage?.canTry ?? false)
    if l.kind == .class {
        return LimitText(
            title: String(localized: expired ? "plan.limitClassTitleExpired \(l.limit)" : "plan.limitClassTitle \(l.limit)"),
            body: used
                ? [String(localized: "plan.limitClassUsed \(l.current) \(l.over)")]
                : [String(localized: "plan.limitClassNow \(l.current) \(l.over)")] + (usage == nil ? [] : [String(localized: "plan.limitClassTry")]),
            archive: used
        )
    }
    let many = l.kind == .student && l.count > 1
    let now: String = switch l.kind {
    case .import: String(localized: "plan.limitImportNow \(l.current) \(l.count) \(l.over)")
    case .student where many: String(localized: "plan.limitStudentsNow \(l.current) \(l.count) \(l.over)")
    case .student: String(localized: "plan.limitStudentNow \(l.current) \(l.over)")
    default: String(localized: "plan.limitReturnNow \(l.current) \(l.over)")
    }
    let next: String?
    if usage == nil {
        next = nil
    } else if used {
        next = String(localized: l.kind == .import ? "plan.limitImportUsed \(l.over)" : "plan.limitStudentUsed \(l.over)")
    } else {
        var parts = [String(localized: "plan.limitStudentTry")]
        switch l.kind {
        case .student where many: parts.append(String(localized: "plan.limitAutoStudents \(l.count)"))
        case .student: parts.append(String(localized: "plan.limitAutoStudent"))
        case .return: parts.append(String(localized: "plan.limitAutoReturn"))
        case .import: parts.append(String(localized: "plan.limitAutoImport"))
        default: break
        }
        next = parts.joined(separator: " ")
    }
    return LimitText(
        title: String(localized: expired ? "plan.limitStudentTitleExpired \(l.limit)" : "plan.limitStudentTitle \(l.limit)"),
        body: [now] + (next.map { [$0] } ?? [])
    )
}

/// Dòng báo trên nút lưu, sau khi hộp thoại đóng.
enum SaveNote: Equatable {
    case later
    /// Để sau khi chưa rõ đã bật dùng thử chưa.
    case laterUnsure
    case saving
    /// Pro đã bật, server không nhận nội dung.
    case rejected(String)
    /// Lớp đã có trên server, lịch hoặc học phí bị từ chối.
    case classPartly(String)
    /// Lệnh lưu mất phản hồi.
    case unsure
    /// Thêm nhiều em, dừng giữa chừng khi Pro đã bật.
    case partly
}
