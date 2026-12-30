import Foundation

// DTO viết tay theo dayhoc-backend/contracts/openapi.json (consents_status, consents_create, family_students, family_attendance, family_grades,
// familyInvoices_list, familyInvoices_get, paymentClaims_create).
// Mọi API `family` trả 403 `CONSENT_REQUIRED` (`details.termsVersion`) tới khi phụ huynh đồng ý điều khoản hiện hành.

struct ConsentStatusDTO: Decodable, Equatable, Sendable {
    let currentTermsVersion: String
    var accepted = false
}

struct ConsentBody: Encodable, Sendable {
    let role: String
    let termsVersion: String
}

struct FamilyClassDTO: Codable, Equatable, Sendable {
    let id: String
    let name: String
    let teacherName: String
    /// Buổi vắng có phép của con ở lớp này có tính học phí không (US-3.4 AC4); `nil` = backend cũ chưa trả.
    var chargeExcused: Bool?
}

struct FamilyStudentDTO: Codable, Equatable, Sendable, Identifiable {
    let id: String
    let fullName: String
    var classes: [FamilyClassDTO] = []
    /// `active` | `paused` | `left`; server cũ không trả (và không trả em đã nghỉ). Em `left` có `classes` rỗng.
    var status: String?
    var statusEffectiveOn: String?
    var teacherName: String?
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

struct FamilyGradesDTO: Codable, Equatable, Sendable {
    var classes: [FamilyGradeClassDTO]
}

struct FamilyGradeClassDTO: Codable, Equatable, Sendable {
    let classId: String
    let className: String
    /// `current` | `left` | `archived`.
    var status = "current"
    /// Máy chủ tính, thang 10, một số lẻ; `nil` = chưa có điểm nào.
    var average: Double?
    /// Chỉ đầu điểm con có điểm hoặc nhận xét, ngày mới nhất trước.
    var items: [FamilyGradeDTO] = []
}

struct FamilyGradeDTO: Codable, Equatable, Sendable, Identifiable {
    let id: String
    let name: String
    /// `homework` | `test` | `mock_exam`; loại lạ vẫn hiện, chỉ thiếu tên loại.
    let kind: String
    /// `YYYY-MM-DD`.
    let date: String
    let scale: Double
    var weight = 1.0
    /// `nil` = chỉ có nhận xét.
    var score: Double?
    var comment: String?
}

// Trong extension để giữ init thường; trường mới thiếu ở server cũ thì lấy mặc định.
extension FamilyGradeClassDTO {
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            classId: try c.decode(String.self, forKey: .classId), className: try c.decode(String.self, forKey: .className),
            status: try c.decodeIfPresent(String.self, forKey: .status) ?? "current",
            average: try c.decodeIfPresent(Double.self, forKey: .average),
            items: try c.decodeIfPresent([FamilyGradeDTO].self, forKey: .items) ?? []
        )
    }
}

extension FamilyGradeDTO {
    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            id: try c.decode(String.self, forKey: .id), name: try c.decode(String.self, forKey: .name),
            kind: try c.decode(String.self, forKey: .kind), date: try c.decode(String.self, forKey: .date),
            scale: try c.decode(Double.self, forKey: .scale), weight: try c.decodeIfPresent(Double.self, forKey: .weight) ?? 1,
            score: try c.decodeIfPresent(Double.self, forKey: .score), comment: try c.decodeIfPresent(String.self, forKey: .comment)
        )
    }
}

/// Body `CreateAbsenceRequest`; `note` `nil` thì bỏ khỏi JSON (contract nhận chuỗi, không nhận `null`).
struct AbsenceBody: Encodable, Equatable, Sendable {
    let sessionId: String
    let studentId: String
    let reason: String
    var note: String?
}

/// Báo vắng đang hiệu lực. Giờ có offset (backend gửi theo múi giờ tenant); app đổi sang múi giờ máy khi hiển thị.
struct AbsenceDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    let sessionId: String
    let studentId: String
    let classId: String
    let className: String
    let sessionStartsAt: String
    /// sick | family | other
    let reason: String
    var note: String?
    let reportedAt: String
}

struct AbsenceListDTO: Decodable, Sendable {
    let items: [AbsenceDTO]
}

/// Xem trước lời mời trên thẻ P05c.
struct InvitePreviewDTO: Decodable, Equatable, Sendable {
    let teacherName: String
    let studentGivenName: String
    let expiresAt: String
}

/// Kết quả `redeem-code` / `accept` (`InviteAccepted`).
struct InviteAcceptedDTO: Decodable, Equatable, Sendable {
    let membershipId: String
    let studentId: String
    let studentName: String
}

/// Hóa đơn ở danh sách P03. Tiền là số nguyên VND; `periodMonth`, `dueDate` là ngày (`YYYY-MM-DD`), không có giờ.
struct FamilyInvoiceSummaryDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    let code: String
    /// issued | pending_confirmation | partially_paid | paid | void
    let status: String
    let studentId: String
    let studentName: String
    let teacherName: String
    let periodMonth: String
    let totalAmount: Int
    var paidAmount = 0
    var carriedAmount = 0
    let remainingAmount: Int
    let dueDate: String
}

struct FamilyInvoiceListDTO: Decodable, Sendable {
    let items: [FamilyInvoiceSummaryDTO]
    var nextCursor: String?
}

/// Dòng hóa đơn; `amount` có dấu (giảm trừ âm), `kind` lạ coi như dòng thường.
struct FamilyInvoiceLineDTO: Decodable, Equatable, Sendable {
    let kind: String
    var className: String?
    let description: String
    let amount: Int
}

/// `method` bank_transfer | cash; `voidedAt` khác `nil` = giáo viên đã hủy thanh toán này.
struct FamilyPaymentDTO: Decodable, Equatable, Sendable, Identifiable {
    let id: String
    let amount: Int
    let method: String
    let paidOn: String
    let recordedAt: String
    var voidedAt: String?
}

/// P03. `qrPayload` `nil` khi hết nợ, đã hủy hoặc không dựng được; `qrAmount` là số tiền trong mã, server cũ không trả. `payout` `nil` khi đã hủy.
struct FamilyInvoiceDTO: Decodable, Equatable, Sendable {
    let id: String
    let code: String
    let status: String
    let studentId: String
    let studentName: String
    let teacherName: String
    let periodMonth: String
    let totalAmount: Int
    var paidAmount = 0
    var carriedAmount = 0
    let remainingAmount: Int
    let dueDate: String
    var lines: [FamilyInvoiceLineDTO] = []
    var payments: [FamilyPaymentDTO] = []
    let transferNote: String
    var qrPayload: String?
    var qrAmount: Int?
    var payout: PayoutDTO?
    var voidedAt: String?
}

/// `amount` `nil` = server lấy số còn nợ; `amount`, `note` `nil` thì bỏ khỏi JSON (contract không nhận `null`).
struct PaymentClaimBody: Encodable, Equatable, Sendable {
    let receiptFileId: String
    var amount: Int?
    var note: String?
}

/// `status` pending | confirmed | rejected.
struct PaymentClaimDTO: Decodable, Equatable, Sendable {
    let id: String
    let invoiceId: String
    let status: String
    let amount: Int
}

/// Nguồn dữ liệu của không gian phụ huynh; test thay bằng bản giả.
protocol ParentDataSource: Sendable {
    func consentStatus() async throws -> ConsentStatusDTO
    /// `key` = `Idempotency-Key`: giữ nguyên khi thử lại sau lỗi mạng.
    func acceptConsent(termsVersion: String, key: String) async throws
    func students() async throws -> [FamilyStudentDTO]
    /// `week` = một ngày bất kỳ trong tuần (`YYYY-MM-DD`); `nil` = tuần hiện tại theo múi giờ tenant.
    func attendance(studentId: String, week: String?) async throws -> FamilyWeekDTO
    /// Lớp con đang học (kể cả chưa có điểm) và lớp cũ con có điểm hoặc nhận xét. 404 khi không còn được xem con này.
    func grades(studentId: String) async throws -> FamilyGradesDTO
    /// Báo vắng đang hiệu lực của con cho các buổi chưa bắt đầu, buổi gần nhất trước.
    func absences(studentId: String) async throws -> [AbsenceDTO]
    /// 201 tạo mới, 200 đã có báo vắng cho buổi đó: cả hai trả bản đang hiệu lực. `key` giữ nguyên khi thử lại.
    func reportAbsence(_ body: AbsenceBody, key: String) async throws -> AbsenceDTO
    /// 204, gọi lại trên báo vắng đã hủy vẫn 204.
    func cancelAbsence(id: String) async throws
    /// Nhận lời mời bằng mã ngắn 8 hoặc 10 ký tự. `key` giữ khi thử lại cùng mã sau lỗi mạng/5xx.
    func redeemCode(_ code: String, key: String) async throws -> InviteAcceptedDTO
    func previewInvite(token: String) async throws -> InvitePreviewDTO
    /// Nhận lời mời bằng token của link. Không tự gửi lại: phải phân biệt được chưa gửi với mất phản hồi.
    func acceptInvite(token: String, key: String) async throws -> InviteAcceptedDTO
    /// Hóa đơn đã phát hành (hoặc đã hủy) của các con, mới phát hành trước. `studentId` `nil` = mọi con.
    func invoices(studentId: String?, cursor: String?) async throws -> FamilyInvoiceListDTO
    /// 404 `NOT_FOUND` khi không phải hóa đơn của con đã liên kết (hoặc nháp, không tồn tại).
    func invoice(id: String) async throws -> FamilyInvoiceDTO
    /// "Tôi đã chuyển khoản" kèm biên lai đã tải. 409 `INVOICE_NOT_PAYABLE` (đã hủy, đã thu đủ), 409 `CONFLICT_STALE`
    /// (đã có lần báo chờ xử lý), 422 biên lai không hợp lệ, 429. `key` giữ nguyên khi thử lại cùng body.
    func paymentClaim(invoiceId: String, _ body: PaymentClaimBody, key: String) async throws -> PaymentClaimDTO
}

struct ParentAPI: ParentDataSource {
    static let role = "parent"
    static let consentRequired = "CONSENT_REQUIRED"
    static let inviteCodeLocked = "INVITE_CODE_LOCKED"
    static let invoiceNotPayable = "INVOICE_NOT_PAYABLE"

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

    func attendance(studentId: String, week: String?) async throws -> FamilyWeekDTO {
        try await api.request("GET", "family/students/\(studentId)/attendance", query: week.map { [URLQueryItem(name: "week", value: $0)] } ?? [])
    }

    func grades(studentId: String) async throws -> FamilyGradesDTO {
        try await api.request("GET", "family/students/\(studentId)/grades")
    }

    func absences(studentId: String) async throws -> [AbsenceDTO] {
        let list: AbsenceListDTO = try await api.request("GET", "family/absence-requests", query: [URLQueryItem(name: "studentId", value: studentId)])
        return list.items
    }

    func reportAbsence(_ body: AbsenceBody, key: String) async throws -> AbsenceDTO {
        try await api.request("POST", "family/absence-requests", body: body, headers: ["Idempotency-Key": key])
    }

    func cancelAbsence(id: String) async throws {
        try await api.send("DELETE", "family/absence-requests/\(id)")
    }

    func redeemCode(_ code: String, key: String) async throws -> InviteAcceptedDTO {
        try await api.request("POST", "invites/redeem-code", body: ["code": code], headers: ["Idempotency-Key": key])
    }

    func previewInvite(token: String) async throws -> InvitePreviewDTO {
        try await api.request("POST", "invites/preview", body: ["token": token])
    }

    func acceptInvite(token: String, key: String) async throws -> InviteAcceptedDTO {
        try await api.postMoney("invites/accept", payload: JSONEncoder().encode(["token": token]), key: key)
    }

    func invoices(studentId: String?, cursor: String?) async throws -> FamilyInvoiceListDTO {
        let query = [studentId.map { URLQueryItem(name: "studentId", value: $0) }, cursor.map { URLQueryItem(name: "cursor", value: $0) }]
        return try await api.request("GET", "family/invoices", query: query.compactMap { $0 })
    }

    func invoice(id: String) async throws -> FamilyInvoiceDTO {
        try await api.request("GET", "family/invoices/\(id)")
    }

    func paymentClaim(invoiceId: String, _ body: PaymentClaimBody, key: String) async throws -> PaymentClaimDTO {
        try await api.request("POST", "family/invoices/\(invoiceId)/payment-claims", body: body, headers: ["Idempotency-Key": key])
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
