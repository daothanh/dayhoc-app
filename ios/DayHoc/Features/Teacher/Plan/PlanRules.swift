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
