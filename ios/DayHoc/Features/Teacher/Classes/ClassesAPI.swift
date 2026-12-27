import Foundation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (tag classes, schedule). Chỉ khai trường màn T06L, T06c dùng.

/// `weekday` theo ISO 8601: 1 = Thứ Hai … 7 = Chủ Nhật; `startTime` là `HH:mm`.
struct ClassRuleDTO: Decodable, Equatable, Sendable {
    let weekday: Int
    let startTime: String
    let durationMin: Int
}

struct ClassListItemDTO: Decodable, Equatable, Sendable {
    let id: String
    let name: String
    let subject: String
    let grade: Int
    /// `offline` | `online`.
    let mode: String
    var capacity: Int?
    var enrolledCount = 0
    var scheduleRules: [ClassRuleDTO] = []
    /// Lớp chỉ đọc vì vượt gói (như `ClassEditDTO.readOnly`).
    var readOnly = false

    enum CodingKeys: String, CodingKey { case id, name, subject, grade, mode, capacity, enrolledCount, scheduleRules, readOnly }

    init(id: String, name: String, subject: String, grade: Int, mode: String, capacity: Int? = nil, enrolledCount: Int = 0, scheduleRules: [ClassRuleDTO] = [], readOnly: Bool = false) {
        self.id = id
        self.name = name
        self.subject = subject
        self.grade = grade
        self.mode = mode
        self.capacity = capacity
        self.enrolledCount = enrolledCount
        self.scheduleRules = scheduleRules
        self.readOnly = readOnly
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        subject = try c.decode(String.self, forKey: .subject)
        grade = try c.decode(Int.self, forKey: .grade)
        mode = try c.decode(String.self, forKey: .mode)
        capacity = try c.decodeIfPresent(Int.self, forKey: .capacity)
        enrolledCount = try c.decodeIfPresent(Int.self, forKey: .enrolledCount) ?? 0
        scheduleRules = try c.decodeIfPresent([ClassRuleDTO].self, forKey: .scheduleRules) ?? []
        readOnly = try c.decodeIfPresent(Bool.self, forKey: .readOnly) ?? false
    }
}

let defaultReminderMinutes = 60
/// Các mốc của sheet [T06h], theo thứ tự hiển thị; `nil` = Tắt.
let reminderOptions: [Int?] = [nil, 15, 30, 60, 120]

/// Bật/tắt 6 loại thông báo cho phụ huynh của lớp (US-6.2). Thiếu khóa coi như bật.
struct NotificationSettingsDTO: Decodable, Equatable, Sendable {
    var absence = true
    var schedule = true
    var homework = true
    var grade = true
    var invoice = true
    var dunning = true

    init() {}

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: ParentNotice.self)
        for n in ParentNotice.allCases {
            self[n] = try c.decodeIfPresent(Bool.self, forKey: n) ?? true
        }
    }

    subscript(n: ParentNotice) -> Bool {
        get {
            switch n {
            case .absence: absence
            case .schedule: schedule
            case .homework: homework
            case .grade: grade
            case .invoice: invoice
            case .dunning: dunning
            }
        }
        set {
            switch n {
            case .absence: absence = newValue
            case .schedule: schedule = newValue
            case .homework: homework = newValue
            case .grade: grade = newValue
            case .invoice: invoice = newValue
            case .dunning: dunning = newValue
            }
        }
    }
}

struct ClassPageDTO: Decodable, Equatable, Sendable {
    let items: [ClassListItemDTO]
    var total = 0
}

struct FeeRulesDTO: Decodable, Equatable, Sendable {
    var chargeExcused = true
    var chargeUnexcused = true
    var deductCancelled = false
    var installments = 1

    init(chargeExcused: Bool = true, chargeUnexcused: Bool = true, deductCancelled: Bool = false, installments: Int = 1) {
        self.chargeExcused = chargeExcused
        self.chargeUnexcused = chargeUnexcused
        self.deductCancelled = deductCancelled
        self.installments = installments
    }

    enum CodingKeys: String, CodingKey { case chargeExcused, chargeUnexcused, deductCancelled, installments }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        chargeExcused = try c.decodeIfPresent(Bool.self, forKey: .chargeExcused) ?? true
        chargeUnexcused = try c.decodeIfPresent(Bool.self, forKey: .chargeUnexcused) ?? true
        deductCancelled = try c.decodeIfPresent(Bool.self, forKey: .deductCancelled) ?? false
        installments = try c.decodeIfPresent(Int.self, forKey: .installments) ?? 1
    }
}

/// `GET /classes/{id}`: đủ trường để điền form sửa lớp. Tên khác `ClassDTO` của onboarding và `ClassDetailDTO` riêng của điểm danh.
struct ClassEditDTO: Decodable, Equatable, Sendable {
    let id: String
    let name: String
    let subject: String
    let grade: Int
    let mode: String
    var location: String?
    var capacity: Int?
    let startDate: String
    var endDate: String?
    /// `per_session` | `monthly` | `course`; `nil` = lớp chưa có học phí.
    var feeType: String?
    var feeAmount: Int?
    var feeRules: FeeRulesDTO?
    var scheduleRules: [ClassRuleDTO] = []
    var notificationSettings = NotificationSettingsDTO()
    /// Nhắc giáo viên và học sinh trước buổi (US-2.5): 15/30/60/120 phút; `nil` = tắt. Thiếu khóa (server cũ) = 60.
    var reminderMinutes: Int? = defaultReminderMinutes
    /// Bản tin tuần cho phụ huynh lúc 19:00 Chủ nhật (US-6.4).
    var weeklyDigest = true
    /// Ngày buổi sớm nhất đã điểm danh; khác `nil` thì khóa ngày bắt đầu (J02).
    var firstAttendedOn: String?
    /// Lớp chỉ đọc vì vượt giới hạn gói sau khi hết Pro (D35, I22); `readOnlyReason` `plan_limit` | `nil`.
    var readOnly = false
    var readOnlyReason: String?
    /// `active` | `archived`.
    var status = "active"
    var warnings: [ClassWarningDTO] = []
    /// Chỉ có trong phản hồi `PATCH` (`ClassUpdated`) khi body có trường học phí; `nil` ở mọi chỗ khác.
    var feeChange: FeeChangeDTO?

    enum CodingKeys: String, CodingKey {
        case id, name, subject, grade, mode, location, capacity, startDate, endDate, feeType, feeAmount, feeRules, scheduleRules
        case notificationSettings, reminderMinutes, weeklyDigest, firstAttendedOn, readOnly, readOnlyReason, status, warnings, feeChange
    }

    init(
        id: String, name: String, subject: String, grade: Int, mode: String, location: String? = nil, capacity: Int? = nil,
        startDate: String, endDate: String? = nil, feeType: String? = nil, feeAmount: Int? = nil, feeRules: FeeRulesDTO? = nil,
        scheduleRules: [ClassRuleDTO] = [], notificationSettings: NotificationSettingsDTO = NotificationSettingsDTO(),
        firstAttendedOn: String? = nil, readOnly: Bool = false, readOnlyReason: String? = nil,
        status: String = "active", warnings: [ClassWarningDTO] = []
    ) {
        self.id = id
        self.name = name
        self.subject = subject
        self.grade = grade
        self.mode = mode
        self.location = location
        self.capacity = capacity
        self.startDate = startDate
        self.endDate = endDate
        self.feeType = feeType
        self.feeAmount = feeAmount
        self.feeRules = feeRules
        self.scheduleRules = scheduleRules
        self.notificationSettings = notificationSettings
        self.firstAttendedOn = firstAttendedOn
        self.readOnly = readOnly
        self.readOnlyReason = readOnlyReason
        self.status = status
        self.warnings = warnings
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        subject = try c.decode(String.self, forKey: .subject)
        grade = try c.decode(Int.self, forKey: .grade)
        mode = try c.decode(String.self, forKey: .mode)
        location = try c.decodeIfPresent(String.self, forKey: .location)
        capacity = try c.decodeIfPresent(Int.self, forKey: .capacity)
        startDate = try c.decode(String.self, forKey: .startDate)
        endDate = try c.decodeIfPresent(String.self, forKey: .endDate)
        feeType = try c.decodeIfPresent(String.self, forKey: .feeType)
        feeAmount = try c.decodeIfPresent(Int.self, forKey: .feeAmount)
        feeRules = try c.decodeIfPresent(FeeRulesDTO.self, forKey: .feeRules)
        scheduleRules = try c.decodeIfPresent([ClassRuleDTO].self, forKey: .scheduleRules) ?? []
        notificationSettings = try c.decodeIfPresent(NotificationSettingsDTO.self, forKey: .notificationSettings) ?? NotificationSettingsDTO()
        // Có khóa mà `null` = tắt; thiếu khóa = mặc định.
        reminderMinutes = c.contains(.reminderMinutes) ? try c.decodeIfPresent(Int.self, forKey: .reminderMinutes) : defaultReminderMinutes
        weeklyDigest = try c.decodeIfPresent(Bool.self, forKey: .weeklyDigest) ?? true
        firstAttendedOn = try c.decodeIfPresent(String.self, forKey: .firstAttendedOn)
        readOnly = try c.decodeIfPresent(Bool.self, forKey: .readOnly) ?? false
        readOnlyReason = try c.decodeIfPresent(String.self, forKey: .readOnlyReason)
        status = try c.decodeIfPresent(String.self, forKey: .status) ?? "active"
        warnings = try c.decodeIfPresent([ClassWarningDTO].self, forKey: .warnings) ?? []
        feeChange = try c.decodeIfPresent(FeeChangeDTO.self, forKey: .feeChange)
    }
}

/// Học phí trước/sau một lần sửa (J06).
struct FeeSnapshotDTO: Decodable, Equatable, Sendable {
    var feeType: String?
    var feeAmount: Int?
    var feeRules: FeeRulesDTO?
}

/// `appliesFromPeriod` `YYYY-MM`: kỳ đầu chưa tạo bản nháp; `overrideCount` ghi danh đang có giá riêng (đếm trước lần sửa).
struct FeeChangeDTO: Decodable, Equatable, Sendable {
    let before: FeeSnapshotDTO
    let after: FeeSnapshotDTO
    let appliesFromPeriod: String
    var overrideCount = 0

    init(before: FeeSnapshotDTO, after: FeeSnapshotDTO, appliesFromPeriod: String, overrideCount: Int = 0) {
        self.before = before
        self.after = after
        self.appliesFromPeriod = appliesFromPeriod
        self.overrideCount = overrideCount
    }

    enum CodingKeys: String, CodingKey { case before, after, appliesFromPeriod, overrideCount }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        before = try c.decode(FeeSnapshotDTO.self, forKey: .before)
        after = try c.decode(FeeSnapshotDTO.self, forKey: .after)
        appliesFromPeriod = try c.decode(String.self, forKey: .appliesFromPeriod)
        overrideCount = try c.decodeIfPresent(Int.self, forKey: .overrideCount) ?? 0
    }
}

/// Tác động của lần thay lịch (J04). `firstAffectedOn` `nil` = không buổi nào đổi.
struct ScheduleImpactDTO: Decodable, Equatable, Sendable {
    var sessionsChanged = 0
    var sessionsRemoved = 0
    var sessionsAdded = 0
    var sessionsKept = 0
    var firstAffectedOn: String?
    var parentsToNotify = 0

    var changesAnything: Bool { sessionsChanged + sessionsRemoved + sessionsAdded > 0 }

    init(
        sessionsChanged: Int = 0, sessionsRemoved: Int = 0, sessionsAdded: Int = 0, sessionsKept: Int = 0,
        firstAffectedOn: String? = nil, parentsToNotify: Int = 0
    ) {
        self.sessionsChanged = sessionsChanged
        self.sessionsRemoved = sessionsRemoved
        self.sessionsAdded = sessionsAdded
        self.sessionsKept = sessionsKept
        self.firstAffectedOn = firstAffectedOn
        self.parentsToNotify = parentsToNotify
    }

    enum CodingKeys: String, CodingKey { case sessionsChanged, sessionsRemoved, sessionsAdded, sessionsKept, firstAffectedOn, parentsToNotify }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        sessionsChanged = try c.decodeIfPresent(Int.self, forKey: .sessionsChanged) ?? 0
        sessionsRemoved = try c.decodeIfPresent(Int.self, forKey: .sessionsRemoved) ?? 0
        sessionsAdded = try c.decodeIfPresent(Int.self, forKey: .sessionsAdded) ?? 0
        sessionsKept = try c.decodeIfPresent(Int.self, forKey: .sessionsKept) ?? 0
        firstAffectedOn = try c.decodeIfPresent(String.self, forKey: .firstAffectedOn)
        parentsToNotify = try c.decodeIfPresent(Int.self, forKey: .parentsToNotify) ?? 0
    }
}

/// Phản hồi `PUT schedule-rules`; server cũ không có `impact`.
struct ScheduleRulesResultDTO: Decodable, Equatable, Sendable {
    var impact: ScheduleImpactDTO?
}

/// `not_invited` | `invited` | `activated` | `expired` (US-1.6 AC4).
struct LatestInviteDTO: Decodable, Equatable, Sendable {
    let id: String
    let expiresAt: String
}

struct RosterGuardianDTO: Decodable, Equatable, Sendable {
    let id: String
    let fullName: String
    let inviteStatus: String
    var latestInvite: LatestInviteDTO?
    /// `father` | `mother` | `guardian`; server cũ không trả.
    var relation = "guardian"

    enum CodingKeys: String, CodingKey { case id, fullName, inviteStatus, latestInvite, relation }

    init(id: String, fullName: String, inviteStatus: String, latestInvite: LatestInviteDTO? = nil, relation: String = "guardian") {
        self.id = id
        self.fullName = fullName
        self.inviteStatus = inviteStatus
        self.latestInvite = latestInvite
        self.relation = relation
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        fullName = try c.decode(String.self, forKey: .fullName)
        inviteStatus = try c.decode(String.self, forKey: .inviteStatus)
        latestInvite = try c.decodeIfPresent(LatestInviteDTO.self, forKey: .latestInvite)
        relation = try c.decodeIfPresent(String.self, forKey: .relation) ?? "guardian"
    }
}

struct RosterItemDTO: Decodable, Equatable, Sendable {
    let studentId: String
    let fullName: String
    /// `active` | `paused`.
    let studentStatus: String
    /// Gộp theo phụ huynh: activated > invited > expired > not_invited.
    let inviteStatus: String
    var guardians: [RosterGuardianDTO] = []
    /// `feeOverride` khác null = học sinh có giá riêng (US-1.3 AC2). Chỉ cần biết có hay không.
    var customFee = false

    enum CodingKeys: String, CodingKey { case studentId, fullName, studentStatus, inviteStatus, guardians, feeOverride }

    init(
        studentId: String, fullName: String, studentStatus: String, inviteStatus: String,
        guardians: [RosterGuardianDTO] = [], customFee: Bool = false
    ) {
        self.studentId = studentId
        self.fullName = fullName
        self.studentStatus = studentStatus
        self.inviteStatus = inviteStatus
        self.guardians = guardians
        self.customFee = customFee
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        studentId = try c.decode(String.self, forKey: .studentId)
        fullName = try c.decode(String.self, forKey: .fullName)
        studentStatus = try c.decode(String.self, forKey: .studentStatus)
        inviteStatus = try c.decode(String.self, forKey: .inviteStatus)
        guardians = try c.decodeIfPresent([RosterGuardianDTO].self, forKey: .guardians) ?? []
        customFee = try c.contains(.feeOverride) && !c.decodeNil(forKey: .feeOverride)
    }
}

struct RosterDTO: Decodable, Equatable, Sendable {
    let items: [RosterItemDTO]
}

/// Phản hồi duy nhất có `url` và `shortCode` của lời mời.
struct InviteCreatedDTO: Decodable, Equatable, Sendable {
    let url: String
    let shortCode: String
}

private struct CreateInviteRequest: Encodable, Sendable { let guardianId: String }

/// [T07] Hồ sơ học sinh tổng hợp (US-1.4, US-1.7). Chỉ khai trường màn hồ sơ dùng.
struct StudentProfileDTO: Decodable, Equatable, Sendable {
    let id: String
    let fullName: String
    /// Ngày sinh `yyyy-MM-dd`.
    var dob: String?
    var school: String?
    var schoolClass: String?
    var note: String?
    /// `active` | `paused` | `left`.
    let status: String
    var guardians: [GuardianDTO] = []
    /// Ghi danh hiện tại và đã qua; mới nhất trước.
    var enrollments: [StudentProfileEnrollmentDTO] = []
    /// Lịch sử đổi trạng thái; mới nhất trước.
    var statusHistory: [StudentStatusChangeDTO] = []
    /// Cùng khối với `GET /receivables/{studentId}`.
    var receivables: StudentDebtDTO
    var statusEffectiveOn: String?
    var leftReason: String?
    /// Lịch đổi trạng thái chưa tới ngày.
    var pendingChange: StudentChangeDTO?
    /// Mọi lần đổi, gồm lịch chờ và đã hủy; mới nhất trước. `nil` = server cũ, chưa đổi được trạng thái.
    var changes: [StudentChangeDTO]?
    /// Lớp đã rời; `nil` ở server cũ.
    var pastEnrollments: [PastEnrollmentDTO]?
}

/// `kind` theo `ChangeKind`; `effectiveOn` của nghỉ, rời là ngày đầu tiên KHÔNG học.
struct StudentChangeDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    let kind: String
    let effectiveOn: String
    var reason: String?
    var changedByName: String?
    var createdAt: String?
    var cancelledAt: String?
    var cancelledByName: String?
    var fromClassName: String?
    var toClassName: String?
}

/// Lớp đã rời; vào lại thì dùng `feeOverride` cũ.
struct PastEnrollmentDTO: Decodable, Equatable, Sendable {
    let enrollmentId: String
    let classId: String
    let className: String
    var leftOn: String?
    var feeOverride: FeeOverrideDTO?
}

/// Mức riêng của một ghi danh; trường `nil` = theo lớp.
struct FeeOverrideDTO: Decodable, Equatable, Sendable {
    var feeAmount: Int?
    var chargeExcused: Bool?
    var chargeUnexcused: Bool?
    var deductCancelled: Bool?
    var installments: Int?
    var discounts: [FeeDiscountDTO]?

    /// Có gì khác lớp không.
    var custom: Bool {
        feeAmount != nil || chargeExcused != nil || chargeUnexcused != nil || deductCancelled != nil || installments != nil || discounts?.isEmpty == false
    }
}

/// `kind` `percent` có `percent`; `amount` có `amount` (đồng, mỗi tháng hoặc mỗi đợt).
struct FeeDiscountDTO: Decodable, Equatable, Sendable {
    var kind: String?
    var description: String?
    var percent: Int?
    var amount: Int?
}

/// Body `PUT enrollments/{id}/fee-override`: thay CẢ mức riêng; trường `nil` bỏ (= như lớp), `dryRun` chỉ xem trước.
struct FeeOverrideBody: Encodable, Equatable, Sendable {
    var feeAmount: Int?
    var chargeExcused: Bool?
    var chargeUnexcused: Bool?
    var deductCancelled: Bool?
    var installments: Int?
    var discounts: [Discount] = []
    var dryRun: Bool?

    struct Discount: Encodable, Equatable, Sendable {
        let kind: String
        let description: String
        var percent: Int?
        var amount: Int?
    }
}

/// Phản hồi `PUT …/fee-override`: `refreshedPeriods` các kỳ `YYYY-MM` có nháp vừa tính lại; `appliesFromMonth` tháng sớm
/// nhất chưa chốt mà mức mới áp vào, trống = server cũ.
struct FeeOverrideResultDTO: Decodable, Equatable, Sendable {
    var refreshedPeriods: [String]
    var appliesFromMonth: String

    enum CodingKeys: String, CodingKey { case refreshedPeriods, appliesFromMonth }

    init(refreshedPeriods: [String] = [], appliesFromMonth: String = "") {
        self.refreshedPeriods = refreshedPeriods
        self.appliesFromMonth = appliesFromMonth
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        refreshedPeriods = try c.decodeIfPresent([String].self, forKey: .refreshedPeriods) ?? []
        appliesFromMonth = try c.decodeIfPresent(String.self, forKey: .appliesFromMonth) ?? ""
    }
}

struct StudentChangeRequest: Encodable, Equatable, Sendable {
    let kind: ChangeKind
    var effectiveOn: String?
    var reason: String?
    /// Lớp muốn rời, khi rời lớp hoặc chuyển lớp.
    var enrollmentId: String?
    /// Lớp học lại, khi đã nghỉ hẳn.
    var classId: String?
    /// Lớp chuyển tới.
    var toClassId: String?
    /// Chỉ khi chuyển lớp; `nil` = không có gì để hỏi.
    var keepDiscounts: Bool?
    var dryRun = false
}

struct StudentChangeResultDTO: Decodable, Equatable, Sendable {
    let impact: StudentChangeImpactDTO
}

/// `earliestOn` `nil` = không gì chặn, sau `latestOn` = chưa chọn được ngày nào; `latestOn` = ngày mai theo giờ của giáo viên.
struct StudentChangeImpactDTO: Decodable, Equatable, Sendable {
    var effectiveOn: String
    var earliestOn: String?
    var latestOn: String
    var outstandingAmount = 0
    var creditAmount = 0
    var months: [ImpactMonthDTO] = []
    var leavingClasses: [LeavingClassDTO] = []
}

extension StudentChangeImpactDTO {
    private enum CodingKeys: String, CodingKey { case effectiveOn, earliestOn, latestOn, outstandingAmount, creditAmount, months, leavingClasses }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        effectiveOn = try c.decode(String.self, forKey: .effectiveOn)
        earliestOn = try c.decodeIfPresent(String.self, forKey: .earliestOn)
        latestOn = try c.decode(String.self, forKey: .latestOn)
        outstandingAmount = try c.decodeIfPresent(Int.self, forKey: .outstandingAmount) ?? 0
        creditAmount = try c.decodeIfPresent(Int.self, forKey: .creditAmount) ?? 0
        months = try c.decodeIfPresent([ImpactMonthDTO].self, forKey: .months) ?? []
        leavingClasses = try c.decodeIfPresent([LeavingClassDTO].self, forKey: .leavingClasses) ?? []
    }
}

/// Số của tháng `YYYY-MM` chưa chốt; `state` `draft` (đã có hóa đơn nháp) | `projected`.
struct ImpactMonthDTO: Decodable, Equatable, Sendable {
    let month: String
    let amount: Int
    var state: String?
}

struct LeavingClassDTO: Decodable, Equatable, Sendable {
    let classId: String
    let className: String
}

/// `relation`: `father` | `mother` | `guardian`; `inviteStatus`: `not_invited` | `invited` | `activated` | `expired`.
struct GuardianDTO: Decodable, Equatable, Sendable {
    let id: String
    let fullName: String
    let relation: String
    var phone: String?
    var email: String?
    let inviteStatus: String
    var latestInvite: LatestInviteDTO?
}

/// Ghi danh kèm học phí của lớp và mức riêng.
struct StudentProfileEnrollmentDTO: Decodable, Equatable, Sendable {
    let enrollmentId: String
    let className: String
    let subject: String
    /// `active` | `archived`; `nil` khi server cũ.
    var classStatus: String?
    /// Ngày rời lớp; `nil` = đang học.
    var leftOn: String?
    /// `per_session` | `monthly` | `course`; `nil` = lớp chưa đặt học phí.
    var feeType: String?
    var classFeeAmount: Int?
    var feeOverrideAmount: Int?
    var classId: String?
    var joinedOn: String?
    /// `nil` = lớp chưa có học phí, hoặc server cũ chưa trả (khi đó `feeOverride` cũng thiếu).
    var classFeeRules: FeeRulesDTO?
    /// Mức riêng đầy đủ; `nil` = như lớp.
    var feeOverride: FeeOverrideDTO?
}

struct StudentStatusChangeDTO: Decodable, Equatable, Sendable {
    let fromStatus: String
    let toStatus: String
    let changedAt: String
}

/// Bật hoặc tắt nhắc nợ của một ghi danh.
struct DunningRequest: Encodable, Equatable, Sendable { let enabled: Bool }

/// Giá trị JSON để dựng body PATCH: phải gửi được `null` để xóa trường (Encodable tự sinh bỏ trường `nil`).
enum JSONValue: Encodable, Equatable, Sendable {
    case null
    case string(String)
    case int(Int)
    case bool(Bool)
    case object([String: JSONValue])
    case array([JSONValue])

    func encode(to encoder: any Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .null: try c.encodeNil()
        case .string(let v): try c.encode(v)
        case .int(let v): try c.encode(v)
        case .bool(let v): try c.encode(v)
        case .object(let v): try c.encode(v)
        case .array(let v): try c.encode(v)
        }
    }
}

/// Body JSON dạng object. `description` sắp theo khóa ở mọi tầng: `IdempotencyKeys` so chữ ký giữa các lần thử lại.
struct JSONBody: Encodable, Equatable, Sendable, CustomStringConvertible {
    var fields: [String: JSONValue]

    init(_ fields: [String: JSONValue] = [:]) { self.fields = fields }

    subscript(key: String) -> JSONValue? { fields[key] }
    var keys: Set<String> { Set(fields.keys) }
    var description: String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return (try? encoder.encode(fields)).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }

    func encode(to encoder: any Encoder) throws { try fields.encode(to: encoder) }
}

/// Nguồn dữ liệu của tab Lớp và form lớp; test thay bằng bản giả.
protocol ClassesDataSource: Sendable {
    /// `status` = `active` | `archived`.
    func list(status: String) async throws -> ClassPageDTO
    func get(_ id: String) async throws -> ClassEditDTO
    /// Body có `id` do app sinh: gửi lại sau khi mất mạng không tạo lớp thứ hai. Trả lớp vừa tạo (đọc `warnings`).
    func create(_ body: JSONBody, key: String) async throws -> ClassEditDTO
    /// Body có `dryRun: true` thì server chạy thử rồi rollback (J06); `key` `nil` = không gửi header (chỉ khi chạy thử).
    @discardableResult
    func update(_ id: String, _ body: JSONBody, key: String?) async throws -> ClassEditDTO
    /// `RulesRequest.dryRun` = xem trước tác động (J04), không ghi gì; `key` `nil` = không gửi header (chỉ khi chạy thử).
    @discardableResult
    func putRules(_ id: String, _ body: RulesRequest, key: String?) async throws -> ScheduleRulesResultDTO
    /// Gửi lại an toàn; 422 khi lớp không còn cảnh báo này.
    func acknowledgeWarning(_ id: String, key: String, body: AcknowledgeRequest) async throws
    func archive(_ id: String, key: String) async throws
    /// Học viên đang ghi danh (active, paused) kèm trạng thái mời phụ huynh. Không phân trang.
    func roster(_ classId: String) async throws -> RosterDTO
    /// [T07] Hồ sơ học sinh: thông tin + phụ huynh, ghi danh và học phí riêng, lịch sử trạng thái, công nợ.
    func studentProfile(_ studentId: String) async throws -> StudentProfileDTO
    /// [T07f] Chỉ đổi trường có trong body; `guardians` là thay cả danh sách. Không đọc phản hồi: T07 tải lại.
    func updateStudent(_ studentId: String, _ body: JSONBody, key: String) async throws
    /// Bật hoặc tắt nhắc nợ của một ghi danh; đặt lại đúng giá trị cũ cũng 200 nên không cần khóa.
    func setDunning(_ enrollmentId: String, _ enabled: Bool) async throws
    /// [T07e] Thay CẢ mức riêng của một ghi danh: trường thiếu là như lớp. Body có `dryRun` thì chỉ xem trước; `key` `nil` = không gửi header (chỉ khi xem trước).
    func putFeeOverride(_ enrollmentId: String, _ body: FeeOverrideBody, key: String?) async throws -> FeeOverrideResultDTO
    /// [T07h] Nghỉ, học lại, rời lớp. `dryRun` = chỉ tính trước; `key` `nil` = không gửi header (chỉ khi chạy thử).
    func changeStudent(_ studentId: String, _ body: StudentChangeRequest, key: String?) async throws -> StudentChangeResultDTO
    /// Hủy lịch chưa tới ngày.
    func cancelStudentChange(_ changeId: String, key: String) async throws
    /// Mời phụ huynh lần đầu (hoặc sau khi thu hồi). 409 `CONFLICT_STALE`: đã kích hoạt, hoặc `familyAccessEnded`.
    func createInvite(studentId: String, guardianId: String, key: String) async throws -> InviteCreatedDTO
    /// Gửi lại lời mời hết hạn: cấp link và mã mới.
    func resendInvite(_ inviteId: String, key: String) async throws -> InviteCreatedDTO
    /// [T07c] Nhập học sinh từ file (US-1.5). `commit = false` chỉ kiểm tra và trả bản xem trước (không ghi gì);
    /// `commit = true` tạo + ghi danh trong một giao dịch (còn dòng lỗi → 422, vượt gói → 402).
    func importStudents(_ classId: String, _ body: StudentImportRequest, key: String) async throws -> StudentImportResultDTO
}

struct ClassesAPI: ClassesDataSource {
    let api: APIClient

    /// Số lớp đang hoạt động (xóa tài khoản bị chặn khi còn).
    func activeCount() async throws -> Int {
        let page: ClassPageDTO = try await api.request("GET", "classes", query: [
            URLQueryItem(name: "status", value: "active"), URLQueryItem(name: "pageSize", value: "1"),
        ])
        return page.total
    }

    func list(status: String) async throws -> ClassPageDTO {
        // shortcut: chỉ tải trang đầu 100 lớp (tối đa của API); thêm phân trang khi có giáo viên vượt mức này.
        try await api.request("GET", "classes", query: [
            URLQueryItem(name: "status", value: status), URLQueryItem(name: "pageSize", value: "100"),
        ])
    }

    func get(_ id: String) async throws -> ClassEditDTO { try await api.request("GET", "classes/\(id)") }

    func create(_ body: JSONBody, key: String) async throws -> ClassEditDTO {
        try await api.request("POST", "classes", body: body, headers: ["Idempotency-Key": key])
    }

    func update(_ id: String, _ body: JSONBody, key: String?) async throws -> ClassEditDTO {
        try await api.request("PATCH", "classes/\(id)", body: body, headers: idempotency(key))
    }

    func putRules(_ id: String, _ body: RulesRequest, key: String?) async throws -> ScheduleRulesResultDTO {
        try await api.request("PUT", "classes/\(id)/schedule-rules", body: body, headers: idempotency(key))
    }

    func acknowledgeWarning(_ id: String, key: String, body: AcknowledgeRequest) async throws {
        try await api.send("POST", "classes/\(id)/warning-acknowledgements", body: body, headers: ["Idempotency-Key": key])
    }

    private func idempotency(_ key: String?) -> [String: String] { key.map { ["Idempotency-Key": $0] } ?? [:] }

    func archive(_ id: String, key: String) async throws {
        try await api.send("POST", "classes/\(id)/archive", headers: ["Idempotency-Key": key])
    }

    func roster(_ classId: String) async throws -> RosterDTO { try await api.request("GET", "classes/\(classId)/roster") }

    func studentProfile(_ studentId: String) async throws -> StudentProfileDTO { try await api.request("GET", "students/\(studentId)") }

    func updateStudent(_ studentId: String, _ body: JSONBody, key: String) async throws {
        try await api.send("PATCH", "students/\(studentId)", body: body, headers: ["Idempotency-Key": key])
    }

    func setDunning(_ enrollmentId: String, _ enabled: Bool) async throws {
        try await api.send("PUT", "enrollments/\(enrollmentId)/dunning", body: DunningRequest(enabled: enabled))
    }

    func putFeeOverride(_ enrollmentId: String, _ body: FeeOverrideBody, key: String?) async throws -> FeeOverrideResultDTO {
        try await api.request("PUT", "enrollments/\(enrollmentId)/fee-override", body: body, headers: idempotency(key))
    }

    func changeStudent(_ studentId: String, _ body: StudentChangeRequest, key: String?) async throws -> StudentChangeResultDTO {
        try await api.request("POST", "students/\(studentId)/changes", body: body, headers: idempotency(key))
    }

    func cancelStudentChange(_ changeId: String, key: String) async throws {
        try await api.send("POST", "student-changes/\(changeId)/cancel", headers: ["Idempotency-Key": key])
    }

    func createInvite(studentId: String, guardianId: String, key: String) async throws -> InviteCreatedDTO {
        try await api.request("POST", "students/\(studentId)/invites", body: CreateInviteRequest(guardianId: guardianId), headers: ["Idempotency-Key": key])
    }

    func resendInvite(_ inviteId: String, key: String) async throws -> InviteCreatedDTO {
        try await api.request("POST", "invites/\(inviteId)/resend", headers: ["Idempotency-Key": key])
    }

    func importStudents(_ classId: String, _ body: StudentImportRequest, key: String) async throws -> StudentImportResultDTO {
        try await api.request("POST", "classes/\(classId)/student-imports", body: body, headers: ["Idempotency-Key": key])
    }
}

struct StudentImportRequest: Encodable, Equatable, Sendable {
    let commit: Bool
    let rows: [ImportRow]
}

/// `status`: `new` | `existing` (dùng lại hồ sơ có sẵn) | `already_enrolled` (bỏ qua) | `invalid`.
struct ImportRowResultDTO: Decodable, Equatable, Sendable {
    let row: Int
    let status: String
    var errors: [ImportRowErrorDTO] = []
    var studentId: String?
    /// Em đã nghỉ học lại bằng hồ sơ cũ; `nil` = không phải, hoặc server cũ.
    var returning: ImportReturningDTO?

    init(row: Int, status: String, errors: [ImportRowErrorDTO] = [], studentId: String? = nil, returning: ImportReturningDTO? = nil) {
        self.row = row
        self.status = status
        self.errors = errors
        self.studentId = studentId
        self.returning = returning
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        row = try c.decode(Int.self, forKey: .row)
        status = try c.decode(String.self, forKey: .status)
        errors = try c.decodeIfPresent([ImportRowErrorDTO].self, forKey: .errors) ?? []
        studentId = try c.decodeIfPresent(String.self, forKey: .studentId)
        returning = try c.decodeIfPresent(ImportReturningDTO.self, forKey: .returning)
    }

    enum CodingKeys: String, CodingKey { case row, status, errors, studentId, returning }
}

/// `leftOn`: ngày nghỉ gần nhất.
struct ImportReturningDTO: Decodable, Equatable, Sendable { var leftOn: String? }

struct ImportRowErrorDTO: Decodable, Equatable, Sendable {
    let field: String
    let code: String
    let message: String
}

struct ImportPlanDTO: Decodable, Equatable, Sendable {
    var limit: Int?
    let current: Int
    let adding: Int
    let exceeds: Bool
}

struct StudentImportResultDTO: Decodable, Equatable, Sendable {
    let committed: Bool
    let total: Int
    let valid: Int
    let invalid: Int
    let rows: [ImportRowResultDTO]
    let plan: ImportPlanDTO
    var created = 0
    var enrolled = 0

    init(committed: Bool, total: Int, valid: Int, invalid: Int, rows: [ImportRowResultDTO], plan: ImportPlanDTO, created: Int = 0, enrolled: Int = 0) {
        self.committed = committed
        self.total = total
        self.valid = valid
        self.invalid = invalid
        self.rows = rows
        self.plan = plan
        self.created = created
        self.enrolled = enrolled
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        committed = try c.decode(Bool.self, forKey: .committed)
        total = try c.decode(Int.self, forKey: .total)
        valid = try c.decode(Int.self, forKey: .valid)
        invalid = try c.decode(Int.self, forKey: .invalid)
        rows = try c.decode([ImportRowResultDTO].self, forKey: .rows)
        plan = try c.decode(ImportPlanDTO.self, forKey: .plan)
        created = try c.decodeIfPresent(Int.self, forKey: .created) ?? 0
        enrolled = try c.decodeIfPresent(Int.self, forKey: .enrolled) ?? 0
    }

    enum CodingKeys: String, CodingKey { case committed, total, valid, invalid, rows, plan, created, enrolled }
}
