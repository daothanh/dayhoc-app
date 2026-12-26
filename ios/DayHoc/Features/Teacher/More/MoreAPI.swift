import Foundation

// DTO viết tay theo openapi.json (tag subscription). Chỉ khai trường tab Thêm dùng.
struct PlanUsageDTO: Decodable, Sendable { let plan: PlanDTO }

struct PlanDTO: Decodable, Equatable, Sendable {
    /// `free` | `pro`.
    var code = "free"
    /// `free` | `trialing` | `active` | `expired`.
    var status = "free"
    var currentPeriodEnd: String?
    var daysLeft: Int?

    enum CodingKeys: String, CodingKey { case code, status, currentPeriodEnd, daysLeft }
}

extension PlanDTO {
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            code: try c.decodeIfPresent(String.self, forKey: .code) ?? "free",
            status: try c.decodeIfPresent(String.self, forKey: .status) ?? "free",
            currentPeriodEnd: try c.decodeIfPresent(String.self, forKey: .currentPeriodEnd),
            daysLeft: try c.decodeIfPresent(Int.self, forKey: .daysLeft)
        )
    }
}

enum PlanKind { case free, pro, trial }

/// Gói Miễn phí không có hạn: `until`, `daysLeft` luôn `nil`.
struct PlanView: Equatable {
    let kind: PlanKind
    /// `dd/MM/yyyy` theo múi giờ tenant.
    var until: String?
    var daysLeft: Int?
}

/// Trạng thái lạ của server thì xét theo `code`.
func planView(_ plan: PlanDTO, _ tz: TimeZone) -> PlanView {
    let kind: PlanKind
    if plan.status == "trialing" {
        kind = .trial
    } else if plan.code == "pro" {
        kind = .pro
    } else {
        return PlanView(kind: .free)
    }
    return PlanView(kind: kind, until: plan.currentPeriodEnd.flatMap(parseInstant).map { dayString($0, tz).split(separator: "-").reversed().joined(separator: "/") }, daysLeft: plan.daysLeft)
}
