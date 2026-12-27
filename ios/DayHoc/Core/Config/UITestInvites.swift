#if DEBUG
import Foundation

/// Máy chủ giả của mode `invite`: link mời của "Cô Minh Hạnh" cho "Nam". Cùng dữ liệu với `InviteServer` bên Android.
/// Biến thể theo `scenario`: `login` (chưa đăng nhập), `parent` (đang ở vai trò Phụ huynh, chưa có con), `consent` (chưa đồng ý điều khoản),
/// `expired` (410), `offline` (xem trước lỗi mạng lần đầu), `lost` (lần nhận đầu mất phản hồi), `account` (tài khoản chưa tải được tới 3 giây sau khi mở thẻ),
/// `account-start` (tài khoản chỉ lỗi lúc mở app), `saving` (chưa có vai trò, gửi danh sách chờ trung tâm chờ tín hiệu `release`).
/// Gọi trong `lock` của `UITestBackend`.
struct UITestInviteServer {
    private static let teacher = #"{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1","timezone":"Asia/Ho_Chi_Minh"}"#
    private static let parent = #"{"id":"m2","role":"parent","label":"Phụ huynh của Nam","timezone":"Asia/Ho_Chi_Minh"}"#
    private let scenario = UITestLaunch.scenario ?? ""
    private var roles: [String]
    private var consented: Bool
    private var linked = false
    private var previews = 0
    private var acceptKeys: [String] = []
    private var accountLoads = 0
    private var firstPreview: Date?

    init() {
        roles = switch scenario {
        case "login", "saving": []
        case "parent": [Self.parent]
        default: [Self.teacher]
        }
        consented = scenario != "consent"
    }

    mutating func respond(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        switch (method, path) {
        case ("GET", "/v1/me/memberships"):
            return .ok(#"{"items":[\#(roles.joined(separator: ","))],"lastMembershipId":null}"#)
        case ("GET", "/v1/auth/me"):
            accountLoads += 1
            // Lúc mở app: một lần để hiện email, một lần để gắn chủ điểm danh.
            if scenario == "account-start", accountLoads <= 2 { return .error(500, "INTERNAL_ERROR") }
            // Email chỉ về khi lời mời mở: màn chọn vai trò vẽ lại bên dưới form đang gửi.
            if scenario == "saving", accountLoads == 1 { return .error(500, "INTERNAL_ERROR") }
            if scenario == "account", firstPreview.map({ $0.timeIntervalSinceNow > -3 }) ?? true { return .error(500, "INTERNAL_ERROR") }
            return .ok(#"{"id":"u1","email":"ph@example.com","displayName":null,"permissions":[]}"#)
        case ("GET", "/v1/classes"):
            return .ok(#"{"items":[],"total":0}"#)
        case ("POST", "/v1/center-waitlist"):
            var sent = UITestStub.created("{}")
            sent.held = true
            return sent
        case ("POST", "/v1/invites/preview"):
            previews += 1
            if firstPreview == nil { firstPreview = Date() }
            if scenario == "expired" { return .error(410, "INVITE_INVALID") }
            if scenario == "offline", previews == 1 { return .offline }
            return .ok(#"{"teacherName":"Cô Minh Hạnh","studentGivenName":"Nam","expiresAt":"2099-11-16T10:30:00Z"}"#)
        case ("POST", "/v1/invites/accept"):
            guard consented else {
                return UITestStub(status: 403, json: #"{"code":"CONSENT_REQUIRED","message":"","requestId":"ui-test","details":{"termsVersion":"2026-12-01"}}"#)
            }
            acceptKeys.append(request.value(forHTTPHeaderField: "Idempotency-Key") ?? "")
            // Gửi lại phải cùng khóa.
            if Set(acceptKeys).count > 1 { return .error(410, "INVITE_INVALID") }
            linked = true
            if !roles.contains(Self.parent) { roles.append(Self.parent) }
            if scenario == "lost", acceptKeys.count == 1 { return .lost }
            return .ok(#"{"membershipId":"m2","studentId":"s1","studentName":"Nguyễn Nam"}"#)
        case ("GET", "/v1/consents/status"):
            return .ok(#"{"role":"parent","currentTermsVersion":"2026-12-01","accepted":\#(consented),"acceptedAt":null,"acceptedTermsVersion":null}"#)
        case ("POST", "/v1/consents"):
            consented = true
            return .created(#"{"id":"c1","role":"parent","termsVersion":"2026-12-01","acceptedAt":"2026-12-15T10:30:00+07:00"}"#)
        case ("GET", "/v1/family/students"):
            return .ok(linked
                ? #"{"items":[{"id":"s1","fullName":"Nguyễn Nam","classes":[{"id":"c1","name":"Toán 9A","teacherName":"Cô Minh Hạnh"}]}]}"#
                : #"{"items":[]}"#)
        case ("GET", let p) where p.hasPrefix("/v1/family/"):
            return .ok(#"{"items":[]}"#)
        default:
            return nil
        }
    }
}
#endif
