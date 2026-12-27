import Foundation

// DTO viết tay theo openapi.json (tag subscription). Chỉ khai trường app dùng.
struct PlanUsageDTO: Decodable, Equatable, Sendable {
    let plan: PlanDTO
    let limits: PlanLimitsDTO
    let usage: PlanCountsDTO
    let readOnly: PlanReadOnlyDTO

    init(plan: PlanDTO, limits: PlanLimitsDTO = PlanLimitsDTO(), usage: PlanCountsDTO = PlanCountsDTO(), readOnly: PlanReadOnlyDTO = PlanReadOnlyDTO()) {
        self.plan = plan
        self.limits = limits
        self.usage = usage
        self.readOnly = readOnly
    }

    enum CodingKeys: String, CodingKey { case plan, limits, usage, readOnly }
}

extension PlanUsageDTO {
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            plan: try c.decodeIfPresent(PlanDTO.self, forKey: .plan) ?? PlanDTO(),
            limits: try c.decodeIfPresent(PlanLimitsDTO.self, forKey: .limits) ?? PlanLimitsDTO(),
            usage: try c.decodeIfPresent(PlanCountsDTO.self, forKey: .usage) ?? PlanCountsDTO(),
            readOnly: try c.decodeIfPresent(PlanReadOnlyDTO.self, forKey: .readOnly) ?? PlanReadOnlyDTO()
        )
    }
}

struct PlanDTO: Decodable, Equatable, Sendable {
    /// `free` | `pro`.
    var code = "free"
    /// `free` | `trialing` | `active` | `expired`.
    var status = "free"
    var currentPeriodEnd: String?
    var daysLeft: Int?
    var trialAvailable = false

    enum CodingKeys: String, CodingKey { case code, status, currentPeriodEnd, daysLeft, trialAvailable }
}

extension PlanDTO {
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            code: try c.decodeIfPresent(String.self, forKey: .code) ?? "free",
            status: try c.decodeIfPresent(String.self, forKey: .status) ?? "free",
            currentPeriodEnd: try c.decodeIfPresent(String.self, forKey: .currentPeriodEnd),
            daysLeft: try c.decodeIfPresent(Int.self, forKey: .daysLeft),
            trialAvailable: try c.decodeIfPresent(Bool.self, forKey: .trialAvailable) ?? false
        )
    }
}

/// `nil` = không giới hạn.
struct PlanLimitsDTO: Decodable, Equatable, Sendable {
    var maxActiveClasses: Int?
    var maxActiveStudents: Int?
}

struct PlanCountsDTO: Decodable, Equatable, Sendable {
    var activeClasses = 0
    var activeStudents = 0

    enum CodingKeys: String, CodingKey { case activeClasses, activeStudents }
}

extension PlanCountsDTO {
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            activeClasses: try c.decodeIfPresent(Int.self, forKey: .activeClasses) ?? 0,
            activeStudents: try c.decodeIfPresent(Int.self, forKey: .activeStudents) ?? 0
        )
    }
}

struct PlanReadOnlyDTO: Decodable, Equatable, Sendable {
    var classCount = 0

    enum CodingKeys: String, CodingKey { case classCount }
}

extension PlanReadOnlyDTO {
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(classCount: try c.decodeIfPresent(Int.self, forKey: .classCount) ?? 0)
    }
}
