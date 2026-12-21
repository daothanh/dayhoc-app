import Foundation

// DTO viết tay theo dayhoc-backend/contracts/openapi.json (consents_status, consents_create, family_students, family_attendance).
// Mọi API `family` trả 403 `CONSENT_REQUIRED` (`details.termsVersion`) tới khi phụ huynh đồng ý điều khoản hiện hành.

struct ConsentStatusDTO: Decodable, Equatable, Sendable {
    let currentTermsVersion: String
    var accepted = false
}

struct ConsentBody: Encodable, Sendable {
    let role: String
    let termsVersion: String
}

struct FamilyClassDTO: Decodable, Equatable, Sendable {
    let id: String
    let name: String
    let teacherName: String
}

struct FamilyStudentDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    let fullName: String
    var classes: [FamilyClassDTO] = []
}

struct FamilyStudentListDTO: Decodable, Sendable {
    let items: [FamilyStudentDTO]
}

/// Đếm theo buổi không hủy; `upcoming` vắng trong ví dụ của contract nên để mặc định 0.
struct FamilySummaryDTO: Decodable, Equatable, Sendable {
    var present = 0
    var late = 0
    var excused = 0
    var unexcused = 0
    var notRecorded = 0
    var upcoming = 0

    init(present: Int = 0, late: Int = 0, excused: Int = 0, unexcused: Int = 0, notRecorded: Int = 0, upcoming: Int = 0) {
        (self.present, self.late, self.excused, self.unexcused, self.notRecorded, self.upcoming) =
            (present, late, excused, unexcused, notRecorded, upcoming)
    }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        func int(_ k: CodingKeys) throws -> Int { try c.decodeIfPresent(Int.self, forKey: k) ?? 0 }
        self.init(
            present: try int(.present), late: try int(.late), excused: try int(.excused),
            unexcused: try int(.unexcused), notRecorded: try int(.notRecorded), upcoming: try int(.upcoming)
        )
    }

    private enum CodingKeys: String, CodingKey { case present, late, excused, unexcused, notRecorded, upcoming }
}

struct FamilySessionDTO: Decodable, Equatable, Sendable {
    let sessionId: String
    let classId: String
    let className: String
    /// ISO 8601 có offset (giờ tenant).
    let startsAt: String
    let endsAt: String
    /// planned | taught | cancelled
    let sessionStatus: String
    var isMakeup = false
    /// present | late | excused | unexcused; `nil` = chưa điểm danh hoặc buổi đã hủy.
    var attendanceStatus: String?
}

struct FamilyWeekDTO: Decodable, Equatable, Sendable {
    let studentId: String
    let weekStart: String
    let weekEnd: String
    let summary: FamilySummaryDTO
    var sessions: [FamilySessionDTO] = []
}

/// Nguồn dữ liệu của không gian phụ huynh; test thay bằng bản giả.
protocol ParentDataSource: Sendable {
    func consentStatus() async throws -> ConsentStatusDTO
    /// `key` = `Idempotency-Key`: giữ nguyên khi thử lại sau lỗi mạng.
    func acceptConsent(termsVersion: String, key: String) async throws
    func students() async throws -> [FamilyStudentDTO]
    /// Tuần hiện tại theo múi giờ tenant.
    func attendance(studentId: String) async throws -> FamilyWeekDTO
}

struct ParentAPI: ParentDataSource {
    static let role = "parent"
    static let consentRequired = "CONSENT_REQUIRED"

    let api: APIClient

    func consentStatus() async throws -> ConsentStatusDTO {
        try await api.request("GET", "consents/status", query: [URLQueryItem(name: "role", value: Self.role)])
    }

    func acceptConsent(termsVersion: String, key: String) async throws {
        try await api.send("POST", "consents", body: ConsentBody(role: Self.role, termsVersion: termsVersion), headers: ["Idempotency-Key": key])
    }

    func students() async throws -> [FamilyStudentDTO] {
        let list: FamilyStudentListDTO = try await api.request("GET", "family/students")
        return list.items
    }

    func attendance(studentId: String) async throws -> FamilyWeekDTO {
        try await api.request("GET", "family/students/\(studentId)/attendance")
    }
}

extension APIError {
    /// 403 `CONSENT_REQUIRED`: `details.termsVersion` (phiên bản điều khoản cần đồng ý), `nil` nếu không phải lỗi này.
    var consentTermsVersion: String?? {
        guard status == 403, code == ParentAPI.consentRequired else { return nil }
        struct Body: Decodable {
            struct Details: Decodable { let termsVersion: String? }
            let details: Details?
        }
        return .some(body.flatMap { try? JSONDecoder().decode(Body.self, from: $0) }?.details?.termsVersion)
    }
}
