import Foundation
@testable import DayHoc

/// Fake ghi lại lệnh gọi; `fail` ném lỗi cho lệnh có tên trùng (vd "create", "rules", "fee").
final class FakeClassesAPI: ClassesDataSource, @unchecked Sendable {
    /// `refresh()` gọi `get` và `roster` song song (`async let`): ghi có khóa, không thì mất lệnh khi CI chạy nặng.
    private let lock = NSLock()
    private var _calls: [String] = []
    var calls: [String] { lock.withLock { _calls } }
    private(set) var rulesBodies: [[RuleDTO]] = []
    private(set) var jsonBodies: [JSONBody] = []
    /// Body `PUT schedule-rules` đủ cả cờ `dryRun`.
    private(set) var rulesRequests: [RulesRequest] = []
    /// Idempotency-Key của mỗi lần ghi (`update`, `putRules`); `nil` = không gửi header (chạy thử).
    private(set) var writeKeys: [String?] = []
    /// `feeChange` trả về khi body PATCH có trường học phí (cả chạy thử lẫn thật).
    var feeChange: FeeChangeDTO?
    /// `impact` của `PUT schedule-rules`.
    var impact: ScheduleImpactDTO?
    var fail: (String) -> (any Error)? = { _ in nil }
    /// Chờ trước khi trả lời `list`/`update`/`studentProfile`: giữ lệnh đang chạy để thử ca chồng lệnh.
    var hold: @Sendable (String) async -> Void = { _ in }
    /// Chặn riêng `get(_:)`.
    var holdGet: @Sendable () async -> Void = {}
    var detail: ClassEditDTO?
    var rosterResult = RosterDTO(items: [])
    /// Học sinh và phụ huynh của các lệnh mời đã gọi.
    private(set) var invites: [(studentId: String, guardianId: String)] = []
    /// `Idempotency-Key` của các lệnh mời / gửi lại, theo thứ tự gọi.
    private(set) var inviteKeys: [String] = []
    var profile: StudentProfileDTO?
    var page: (String) -> ClassPageDTO = { _ in ClassPageDTO(items: [], total: 0) }

    private func hit(_ name: String) throws {
        lock.withLock { _calls.append(name) }
        if let e = fail(name) { throw e }
    }

    func list(status: String) async throws -> ClassPageDTO {
        await hold("list:\(status)")
        try hit("list:\(status)")
        return page(status)
    }

    func get(_ id: String) async throws -> ClassEditDTO {
        await holdGet()
        try hit("get")
        guard let detail else { throw URLError(.badServerResponse) }
        return detail
    }

    func create(_ body: JSONBody, key: String) async throws -> ClassEditDTO {
        jsonBodies.append(body)
        try hit("create")
        return detail ?? ClassEditDTO(id: "", name: "", subject: "", grade: 1, mode: "offline", startDate: "2026-12-01")
    }

    private(set) var ackKeys: [String] = []

    func acknowledgeWarning(_ id: String, key: String, body: AcknowledgeRequest) async throws {
        ackKeys.append(key)
        try hit("ack")
        if var d = detail {
            d.warnings = d.warnings.map { var w = $0; if w.code == body.code { w.acknowledged = true }; return w }
            detail = d
        }
    }

    func update(_ id: String, _ body: JSONBody, key: String?) async throws -> ClassEditDTO {
        jsonBodies.append(body)
        writeKeys.append(key)
        let name = if body["feeType"] != nil {
            "fee"
        } else if body["notificationSettings"] != nil {
            "notify"
        } else if body["reminderMinutes"] != nil {
            "reminder"
        } else if body["weeklyDigest"] != nil {
            "digest"
        } else {
            "info"
        }
        await hold(name)
        try hit(body["dryRun"] != nil ? "\(name):dry" : name)
        var d = detail ?? ClassEditDTO(id: id, name: "", subject: "", grade: 1, mode: "offline", startDate: "2026-12-01")
        d.feeChange = body["feeType"] != nil ? feeChange : nil
        return d
    }

    func putRules(_ id: String, _ body: RulesRequest, key: String?) async throws -> ScheduleRulesResultDTO {
        rulesBodies.append(body.rules)
        rulesRequests.append(body)
        writeKeys.append(key)
        try hit(body.dryRun == true ? "rules:dry" : "rules")
        return ScheduleRulesResultDTO(impact: impact)
    }

    func archive(_ id: String, key: String) async throws { try hit("archive") }

    func roster(_ classId: String) async throws -> RosterDTO {
        try hit("roster")
        return rosterResult
    }

    func studentProfile(_ studentId: String) async throws -> StudentProfileDTO {
        await hold("profile:\(studentId)")
        try hit("profile:\(studentId)")
        guard let profile else { throw URLError(.badServerResponse) }
        return profile
    }

    private(set) var changeBodies: [StudentChangeRequest] = []
    private(set) var changeKeys: [String?] = []
    private(set) var cancelKeys: [String] = []
    var changeResult: @Sendable (StudentChangeRequest) async throws -> StudentChangeImpactDTO = { _ in throw URLError(.badServerResponse) }

    func changeStudent(_ studentId: String, _ body: StudentChangeRequest, key: String?) async throws -> StudentChangeResultDTO {
        changeBodies.append(body)
        changeKeys.append(key)
        let name = body.dryRun ? "change:dry" : "change"
        try hit(name)
        let impact = try await changeResult(body)
        if let e = failAfter(name) { throw e }
        return StudentChangeResultDTO(impact: impact)
    }

    func cancelStudentChange(_ changeId: String, key: String) async throws {
        cancelKeys.append(key)
        try hit("cancel:\(changeId)")
        profile?.pendingChange = nil
    }

    /// Lệnh đã vào server rồi mới mất phản hồi.
    var failAfter: (String) -> (any Error)? = { _ in nil }
    private(set) var studentKeys: [String] = []
    private(set) var studentBodies: [JSONBody] = []

    /// Như server: thay cả danh sách phụ huynh khi body có `guardians`; đổi SĐT, email thì người đang chờ thành chưa mời.
    func updateStudent(_ studentId: String, _ body: JSONBody, key: String) async throws {
        studentKeys.append(key)
        studentBodies.append(body)
        try hit("student")
        func text(_ v: JSONValue?) -> String? { if case .string(let s)? = v { s } else { nil } }
        if var p = profile {
            p = StudentProfileDTO(
                id: p.id, fullName: text(body["fullName"])!, dob: text(body["dob"]), school: text(body["school"]), schoolClass: text(body["schoolClass"]),
                note: text(body["note"]), status: p.status, guardians: p.guardians, enrollments: p.enrollments, statusHistory: p.statusHistory,
                receivables: p.receivables
            )
            if case .array(let list)? = body["guardians"] {
                p.guardians = list.enumerated().map { i, item in
                    guard case .object(let o) = item else { fatalError() }
                    let old = p.guardians.first { $0.id == text(o["id"]) }
                    let (phone, email) = (text(o["phone"]), text(o["email"]))
                    let lost = old?.inviteStatus == "invited" && (old?.phone != phone || old?.email != email)
                    return GuardianDTO(
                        id: old?.id ?? "new\(i)", fullName: text(o["fullName"])!, relation: text(o["relation"])!, phone: phone, email: email,
                        inviteStatus: lost ? "not_invited" : old?.inviteStatus ?? "not_invited", latestInvite: old?.latestInvite
                    )
                }
            }
            profile = p
        }
        if let e = failAfter("student") { throw e }
    }

    func setDunning(_ enrollmentId: String, _ enabled: Bool) async throws {
        let name = "dunning:\(enrollmentId):\(enabled)"
        try hit(name)
        if let d = profile?.receivables { profile?.receivables = d.withDunning([enrollmentId], enabled) }
        if let e = failAfter(name) { throw e }
    }

    /// Tháng server trả cho học phí riêng; xem trước và lưu thật có thể khác nhau.
    var feeResult: @Sendable (Bool) -> FeeOverrideResultDTO = { _ in FeeOverrideResultDTO(refreshedPeriods: ["2026-12"], appliesFromMonth: "2026-12") }
    private(set) var feeKeys: [String?] = []
    private(set) var feeBodies: [FeeOverrideBody] = []

    /// Như server: thay cả mức riêng, `dryRun` thì không ghi.
    func putFeeOverride(_ enrollmentId: String, _ body: FeeOverrideBody, key: String?) async throws -> FeeOverrideResultDTO {
        let dry = body.dryRun == true
        let name = dry ? "override:dry" : "override"
        lock.withLock {
            feeKeys.append(key)
            feeBodies.append(body)
        }
        try hit(name)
        if !dry {
            let o = FeeOverrideDTO(
                feeAmount: body.feeAmount, chargeExcused: body.chargeExcused, chargeUnexcused: body.chargeUnexcused,
                deductCancelled: body.deductCancelled, installments: body.installments,
                discounts: body.discounts.map { FeeDiscountDTO(kind: $0.kind, description: $0.description, percent: $0.percent, amount: $0.amount) }
            )
            if var p = profile {
                p.enrollments = p.enrollments.map { e in
                    guard e.enrollmentId == enrollmentId else { return e }
                    var copy = e
                    copy.feeOverride = o.custom ? o : nil
                    copy.feeOverrideAmount = o.feeAmount
                    return copy
                }
                profile = p
            }
        }
        if let e = failAfter(name) { throw e }
        return feeResult(dry)
    }

    func clearCalls() { lock.withLock { _calls = [] } }

    /// 409 khi tạo hoặc gửi lại lời mời.
    func conflict(_ reason: String) -> APIError {
        APIError(status: 409, body: Data(#"{"code":"CONFLICT_STALE","details":{"reason":"\#(reason)"}}"#.utf8), retryAfterHeader: nil)
    }

    func createInvite(studentId: String, guardianId: String, key: String) async throws -> InviteCreatedDTO {
        invites.append((studentId, guardianId))
        inviteKeys.append(key)
        try hit("invite:\(studentId)")
        return InviteCreatedDTO(url: "https://dayhoc.app/i#t=abc", shortCode: "7K3QZ9XM")
    }

    func resendInvite(_ inviteId: String, key: String) async throws -> InviteCreatedDTO {
        inviteKeys.append(key)
        try hit("resend:\(inviteId)")
        return InviteCreatedDTO(url: "https://dayhoc.app/i#t=def", shortCode: "8M4RZ2XN")
    }

    /// Trả lời của `importStudents`; mặc định mọi dòng có tên là `new`, dòng thiếu tên là `invalid`.
    var importResult: @Sendable (StudentImportRequest) -> StudentImportResultDTO = { req in
        let rows = req.rows.map {
            $0.fullName.isEmpty
                ? ImportRowResultDTO(row: $0.row, status: "invalid", errors: [ImportRowErrorDTO(field: "fullName", code: "REQUIRED", message: "Thiếu họ tên")])
                : ImportRowResultDTO(row: $0.row, status: "new")
        }
        let valid = rows.filter { $0.status != "invalid" }.count
        return StudentImportResultDTO(
            committed: req.commit, total: rows.count, valid: valid, invalid: rows.count - valid, rows: rows,
            plan: ImportPlanDTO(limit: nil, current: 0, adding: valid, exceeds: false),
            created: req.commit ? valid : 0, enrolled: req.commit ? valid : 0
        )
    }
    private(set) var importKeys: [String] = []
    private(set) var importBodies: [StudentImportRequest] = []

    func importStudents(_ classId: String, _ body: StudentImportRequest, key: String) async throws -> StudentImportResultDTO {
        importKeys.append(key)
        importBodies.append(body)
        try hit(body.commit ? "import:commit" : "import:preview")
        return importResult(body)
    }
}

/// Chặn các lệnh đang chờ tới khi `open()`.
actor Gate {
    private var opened = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    func wait() async {
        if opened { return }
        await withCheckedContinuation { waiters.append($0) }
    }

    /// Chờ tới khi có `n` lệnh đang bị chặn.
    func arrived(_ n: Int) async {
        while waiters.count < n { await Task.yield() }
    }

    func open() {
        opened = true
        waiters.forEach { $0.resume() }
        waiters = []
    }
}
