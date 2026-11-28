import Foundation
@testable import DayHoc

/// Fake ghi lại lệnh gọi; `fail` ném lỗi cho lệnh có tên trùng (vd "create", "rules", "fee").
final class FakeClassesAPI: ClassesDataSource, @unchecked Sendable {
    private(set) var calls: [String] = []
    private(set) var rulesBodies: [[RuleDTO]] = []
    private(set) var jsonBodies: [JSONBody] = []
    var fail: (String) -> (any Error)? = { _ in nil }
    var detail: ClassEditDTO?
    var rosterResult = RosterDTO(items: [])
    /// Học sinh và phụ huynh của các lệnh mời đã gọi.
    private(set) var invites: [(studentId: String, guardianId: String)] = []
    var page: (String) -> ClassPageDTO = { _ in ClassPageDTO(items: [], total: 0) }

    private func hit(_ name: String) throws {
        calls.append(name)
        if let e = fail(name) { throw e }
    }

    func list(status: String) async throws -> ClassPageDTO {
        try hit("list:\(status)")
        return page(status)
    }

    func get(_ id: String) async throws -> ClassEditDTO {
        try hit("get")
        guard let detail else { throw URLError(.badServerResponse) }
        return detail
    }

    func create(_ body: JSONBody, key: String) async throws {
        jsonBodies.append(body)
        try hit("create")
    }

    func update(_ id: String, _ body: JSONBody, key: String) async throws {
        jsonBodies.append(body)
        try hit(body["feeType"] != nil ? "fee" : "info")
    }

    func putRules(_ id: String, _ rules: [RuleDTO], key: String) async throws {
        rulesBodies.append(rules)
        try hit("rules")
    }

    func archive(_ id: String, key: String) async throws { try hit("archive") }

    func roster(_ classId: String) async throws -> RosterDTO {
        try hit("roster")
        return rosterResult
    }

    func createInvite(studentId: String, guardianId: String, key: String) async throws -> InviteCreatedDTO {
        invites.append((studentId, guardianId))
        try hit("invite:\(studentId)")
        return InviteCreatedDTO(url: "https://dayhoc.app/i#t=abc", shortCode: "7K3QZ9XM")
    }

    func resendInvite(_ inviteId: String, key: String) async throws -> InviteCreatedDTO {
        try hit("resend:\(inviteId)")
        return InviteCreatedDTO(url: "https://dayhoc.app/i#t=def", shortCode: "8M4RZ2XN")
    }
}
