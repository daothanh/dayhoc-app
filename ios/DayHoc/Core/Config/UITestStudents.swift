#if DEBUG
import Foundation

/// Máy chủ giả của mode `students`: lớp Toán 9A với học sinh "Trần Bình" (hai phụ huynh, học hai lớp). Cùng dữ liệu với
/// `StudentEditFlowTest`, `InviteAllFlowTest` bên Android. Biến thể theo `scenario`:
/// `save-lost` (lần lưu đầu đã ghi nhưng mất phản hồi), `save-conflict` (lần lưu đầu: máy khác vừa gỡ người thứ hai),
/// `dunning-fails` (tắt nhắc nợ của lớp Lý 9 lỗi lần đầu); `invites` (lớp 8 em để mời cả lớp), `invites-fail` (như trên, gửi lại cho Đỗ Hà
/// lỗi lần đầu), `invites-one` (chỉ một em chưa mời), `invites-readonly` (lớp chỉ đọc),
/// `invites-held` (tạo link đầu tiên chờ tín hiệu `release`).
/// `change…` (phần C, D): server đổi được trạng thái học, hôm nay 27/12/2026, muộn nhất 28/12; lưu xong thì đổi ngay. `change-lost` (lần đổi đầu
/// đã ghi nhưng mất phản hồi, chỉ cùng khóa mới trả lại kết quả), `change-conflict` (lần đổi đầu 409), `change-pending` (có lịch nghỉ hẳn 28/12),
/// `change-left` (đã nghỉ, từng học Toán 9A), `change-blocked` (đã nghỉ, 15 lớp, ngày mặc định bị chặn),
/// `change-waiting` (máy còn điểm danh 27/12 của em; gửi được từ lúc màn đổi trạng thái đã hỏi server),
/// `change-transfer…` (chuyển lớp: Toán 9A có giá riêng + 20% + 200k, chuyển được sang Toán 9B đủ 20/20, Lý 9 đang học, Văn 9 chỉ đọc;
/// `-lost` mất phản hồi lần lưu đầu, `-readonly` 402 khi xác nhận, `-empty` không còn lớp ngoài lớp đang học, `-paused` đang tạm nghỉ).
/// Không có `change` = server cũ.
/// Gọi trong `lock` của `UITestBackend`.
struct UITestStudentServer {
    private let scenario = UITestLaunch.scenario ?? ""
    private var students: [[String: Any]]
    private var dunning = ["e1": true, "e2": true]
    /// Số lần gọi theo `METHOD đường-dẫn`.
    private var calls: [String: Int] = [:]
    private var guardianSeq = 0
    /// Phần C, D: trường của hồ sơ thay đổi theo lệnh, và khóa của lệnh đã ghi.
    private var status: [String: Any] = [:]
    private var changeKey: String?

    private var isTransfer: Bool { scenario.hasPrefix("change-transfer") }
    private var isFee: Bool { scenario == "fee" }
    /// Mức riêng đã lưu cho mỗi ghi danh (scenario `fee`).
    private var feeOverrides: [String: [String: Any]] = [:]

    init() {
        students = switch UITestLaunch.scenario ?? "" {
        case let s where s.hasPrefix("invites"): Self.roster(onlyOne: s == "invites-one")
        default: [Self.binh()]
        }
        guard scenario.hasPrefix("change") else { return }
        let left = ["change-left", "change-blocked"].contains(scenario)
        let leave: [String: Any] = ["id": "ch1", "kind": "leave", "effectiveOn": left ? "2026-12-20" : "2026-12-28", "reason": "Bận lịch",
                                    "changedByName": "Cô Thu Mẫu", "createdAt": "2026-12-20T03:00:00Z"]
        let changes = left || scenario == "change-pending" ? [leave] : []
        status = ["changes": changes, "pastEnrollments": [Any]()]
        if scenario == "change-pending" { status["pendingChange"] = leave }
        if scenario == "change-transfer-paused" { status.merge(["status": "paused", "statusEffectiveOn": "2026-12-20"]) { $1 } }
        if left { status.merge(["status": "left", "statusEffectiveOn": "2026-12-20", "leftReason": "Bận lịch", "enrollments": [Any]()]) { $1 } }
        if scenario == "change-left" {
            status["pastEnrollments"] = [["enrollmentId": "e1", "classId": "c1", "className": "Toán 9A", "leftOn": "2026-12-20", "feeOverride": ["feeAmount": 180_000]]]
        }
    }

    mutating func respond(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        calls["\(method) \(path)", default: 0] += 1
        let first = calls["\(method) \(path)"] == 1
        let parts = path.split(separator: "/").map(String.init)
        let body = UITestBackend.body(of: request)
        switch (method, path) {
        case ("GET", "/v1/me/memberships"):
            return .ok(#"{"items":[{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1","timezone":"Asia/Ho_Chi_Minh"}],"lastMembershipId":"m1"}"#)
        case ("GET", "/v1/classes"):
            let archived = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems?.contains { $0.value == "archived" } == true
            let all: [[String: Any]] = if archived {
                []
            } else if isTransfer {
                transferClasses
            } else if scenario == "change-blocked" {
                [detail] + (2...15).map { detail.merging(["id": "c\($0)", "name": "Lớp \($0)"]) { $1 } }
            } else {
                [detail]
            }
            return json(["items": all, "total": all.count])
        // Lớp tiểu học vừa tạo: còn cảnh báo cho tới khi xác nhận.
        case ("POST", "/v1/classes") where scenario == "class-warning":
            createdId = createdId ?? body["id"] as? String
            return json(created)
        case ("GET", let p) where createdId.map { p == "/v1/classes/\($0)" } == true:
            return json(created)
        case ("PATCH", let p) where createdId.map { p == "/v1/classes/\($0)" } == true:
            return json(created)
        case ("PUT", let p) where createdId.map { p == "/v1/classes/\($0)/schedule-rules" } == true:
            return .ok(#"{"impact":null}"#)
        case ("POST", let p) where createdId.map { p == "/v1/classes/\($0)/warning-acknowledgements" } == true:
            return .noContent
        case ("GET", let p) where createdId.map { p == "/v1/classes/\($0)/roster" } == true:
            return json(["items": [Any]()])
        case ("POST", "/v1/classes/c1/warning-acknowledgements"):
            if first { return .error(500, "INTERNAL_ERROR") }
            acknowledged = true
            return .noContent
        case ("GET", "/v1/classes/c1"):
            return json(detail)
        case ("GET", "/v1/classes/c5") where isTransfer:
            return json(transferDetail("c5", "Toán 9B"))
        case ("GET", "/v1/classes/c1/roster"):
            return json(["items": students.map { s in
                ["studentId": s["id"]!, "fullName": s["fullName"]!, "studentStatus": "active", "inviteStatus": Self.status(of: s), "guardians": s["guardians"]!,
                 "feeOverride": NSNull()]
            }])
        case ("GET", let p) where p.hasPrefix("/v1/students/"):
            return index(parts[2]).map { json(profile(students[$0])) } ?? .error(404, "NOT_FOUND")
        case ("PATCH", let p) where p.hasPrefix("/v1/students/"):
            guard let i = index(parts[2]) else { return .error(404, "NOT_FOUND") }
            if scenario == "save-conflict", first {
                students[i]["guardians"] = Array(guardians(i).prefix(1))
                return UITestStub(status: 422, json: #"{"code":"VALIDATION_FAILED","message":"","requestId":"ui-test","errors":{"guardians.1.id":["Sai"]}}"#)
            }
            save(i, body)
            return scenario == "save-lost" && first ? .lost : json(profile(students[i]))
        case ("POST", "/v1/students/s1/changes") where !status.isEmpty:
            return change(body, key: request.value(forHTTPHeaderField: "Idempotency-Key"))
        case ("POST", "/v1/student-changes/ch1/cancel"):
            status["pendingChange"] = nil
            status["changes"] = [Any]()
            return .noContent
        case ("POST", "/v1/attendance/sync"):
            guard calls["POST /v1/students/s1/changes"] != nil else { return .offline }
            let results = (body["mutations"] as? [[String: Any]] ?? []).map {
                ["clientMutationId": $0["clientMutationId"] ?? "", "studentId": $0["studentId"] ?? "", "result": "applied"]
            }
            return json(["sessionId": body["sessionId"] ?? "", "sessionStatus": "taught", "results": results, "parentsToNotify": 0])
        case ("PUT", let p) where p.hasPrefix("/v1/enrollments/") && p.hasSuffix("/dunning"):
            if scenario == "dunning-fails", parts[2] == "e2", first { return .error(500, "INTERNAL_ERROR") }
            dunning[parts[2]] = body["enabled"] as? Bool
            return .ok("{}")
        case ("PUT", let p) where p.hasPrefix("/v1/enrollments/") && p.hasSuffix("/fee-override"):
            if body["dryRun"] as? Bool != true { feeOverrides[parts[2]] = body }
            return json(["refreshedPeriods": ["2026-12"], "appliesFromMonth": "2026-12"])
        case ("POST", let p) where p.hasPrefix("/v1/students/") && p.hasSuffix("/invites"):
            var stub = invited(body["guardianId"] as? String ?? "")
            stub.held = scenario == "invites-held"
            return stub
        case ("POST", let p) where p.hasPrefix("/v1/invites/") && p.hasSuffix("/resend"):
            if scenario == "invites-fail", parts[2] == "i-g4", first { return .error(403, "X") }
            return invited(String(parts[2].dropFirst(2)))
        default:
            return nil
        }
    }

    /// Thông tư 29 (`class-warning`): lần xác nhận đầu lỗi, lần sau được.
    private var acknowledged = false

    private var detail: [String: Any] {
        let readOnly = scenario == "invites-readonly"
        let warning: [String: Any] = ["code": "TT29_PRIMARY_ACADEMIC", "acknowledged": acknowledged]
        let warnings: [[String: Any]] = scenario == "class-warning" ? [warning] : []
        return ["id": "c1", "name": "Toán 9A", "subject": "Toán", "grade": 9, "mode": "offline", "location": "Phòng 201", "startDate": "2026-09-07",
                "feeType": "per_session", "feeAmount": 200_000, "scheduleRules": [["weekday": 1, "startTime": "17:30", "durationMin": 90]],
                "enrolledCount": students.count, "status": "active", "readOnly": readOnly, "readOnlyReason": readOnly ? "plan_limit" as Any : NSNull(),
                "warnings": warnings]
    }

    /// Lớp tạo trong `class-warning`; `id` do app sinh.
    private var createdId: String?
    private var created: [String: Any] {
        let changes: [String: Any] = ["id": createdId ?? "", "name": "Toán 4", "grade": 4, "enrolledCount": 0]
        return detail.merging(changes) { $1 }
    }

    private var transferClasses: [[String: Any]] {
        let items: [(String, String, Bool)] = scenario == "change-transfer-empty"
            ? [("c1", "Toán 9A", false), ("c2", "Lý 9", false)]
            : [("c1", "Toán 9A", false), ("c5", "Toán 9B", false), ("c2", "Lý 9", false), ("c4", "Văn 9", true)]
        return items.map { id, name, readOnly in transferDetail(id, name, readOnly: readOnly) }
    }

    private func transferDetail(_ id: String, _ name: String, readOnly: Bool = false) -> [String: Any] {
        ["id": id, "name": name, "subject": "Toán", "grade": 9, "mode": "offline", "startDate": "2026-09-07",
         "feeType": "per_session", "feeAmount": 200_000, "feeRules": ["chargeExcused": true, "chargeUnexcused": true],
         "scheduleRules": [["weekday": 2, "startTime": "17:30", "durationMin": 90], ["weekday": 4, "startTime": "17:30", "durationMin": 90]],
         "capacity": 20, "enrolledCount": 20, "status": "active", "readOnly": readOnly, "readOnlyReason": readOnly ? "plan_limit" as Any : NSNull()]
    }

    private func index(_ id: String) -> Int? { students.firstIndex { $0["id"] as? String == id } }

    private func guardians(_ i: Int) -> [[String: Any]] { students[i]["guardians"] as? [[String: Any]] ?? [] }

    /// Thay cả danh sách phụ huynh như server: đổi SĐT hoặc email của người đang được mời thì link cũ hết hiệu lực.
    private mutating func save(_ i: Int, _ body: [String: Any]) {
        let old = guardians(i)
        for (key, value) in body where key != "guardians" { students[i][key] = value }
        guard let list = body["guardians"] as? [[String: Any]] else { return }
        students[i]["guardians"] = list.map { g -> [String: Any] in
            guard let before = old.first(where: { $0["id"] as? String == g["id"] as? String }) else {
                guardianSeq += 1
                return g.merging(["id": "g-new\(guardianSeq)", "inviteStatus": "not_invited"]) { $1 }
            }
            var now = before.merging(g) { $1 }
            let moved = ["phone", "email"].contains { before[$0] as? String != g[$0] as? String }
            if moved, before["inviteStatus"] as? String == "invited" {
                now["inviteStatus"] = "not_invited"
                now["latestInvite"] = nil
            }
            return now
        }
    }

    private mutating func invited(_ guardianId: String) -> UITestStub {
        for i in students.indices {
            students[i]["guardians"] = guardians(i).map { g in
                g["id"] as? String == guardianId ? g.merging(["inviteStatus": "invited", "latestInvite": Self.invite(guardianId, daysAgo: 0)]) { $1 } : g
            }
        }
        return .created(#"{"url":"https://dayhoc.app/i/#t=UITEST-\#(guardianId)","shortCode":"UITEST"}"#)
    }

    private mutating func change(_ body: [String: Any], key: String?) -> UITestStub {
        let kind = body["kind"] as? String ?? ""
        let day = body["effectiveOn"] as? String
        if scenario == "change-blocked", day == nil {
            return UITestStub(status: 422, json: #"{"code":"VALIDATION_FAILED","message":"","requestId":"ui-test","errors":{"effectiveOn":["Lớp đã dạy ngày này."]}}"#)
        }
        let transfer = kind == "transfer"
        let on = day ?? (transfer ? "2026-12-28" : "2026-12-27")
        let monthAmount = if transfer {
            body["keepDiscounts"] as? Bool == false ? 2_520_000 : 2_440_000
        } else {
            kind == "return" ? 200_000 : 1_800_000
        }
        let impact: [String: Any] = [
            "effectiveOn": on, "earliestOn": "2026-12-26", "latestOn": "2026-12-28", "outstandingAmount": 1_200_000,
            "months": [["month": "2026-12", "amount": monthAmount]],
            "leavingClasses": kind == "leave" ? [["classId": "c-e1", "className": "Toán 9A"], ["classId": "c-e2", "className": "Lý 9"]] : [],
        ]
        if body["dryRun"] as? Bool == true { return json(["impact": impact]) }
        if let changeKey {
            return changeKey == key ? json(["impact": impact]) : .error(409, "CONFLICT_STALE")
        }
        if scenario == "change-conflict" { return .error(409, "CONFLICT_STALE") }
        if scenario == "change-transfer-readonly" { return .error(402, "READONLY_PLAN_LIMIT") }
        let lost = scenario == "change-lost" || scenario == "change-transfer-lost"
        if lost { changeKey = key }
        status["statusEffectiveOn"] = on
        switch kind {
        case "leave": status.merge(["status": "left", "leftReason": body["reason"] ?? NSNull(), "enrollments": [Any]()]) { $1 }
        case "pause": status["status"] = "paused"
        case "return":
            status.merge(["status": "active", "leftReason": NSNull()]) { $1 }
            status["enrollments"] = nil
        case "transfer":
            let planned: [String: Any] = [
                "id": "ch1", "kind": "transfer", "effectiveOn": on, "changedByName": "Cô Thu Mẫu",
                "createdAt": "2026-12-27T03:00:00Z", "fromClassName": "Toán 9A", "toClassName": "Toán 9B",
            ]
            status["pendingChange"] = planned
            status["changes"] = [planned]
        default: status["leftEnrollment"] = body["enrollmentId"]
        }
        return lost ? .lost : json(["impact": impact])
    }

    private func profile(_ s: [String: Any]) -> [String: Any] {
        let classes = [("e1", "Toán 9A"), ("e2", "Lý 9")].filter { $0.0 != status["leftEnrollment"] as? String }
        return s.merging([
            "status": "active", "statusHistory": [Any](),
            "enrollments": classes.map { id, name -> [String: Any] in
                var row: [String: Any] = [
                    "enrollmentId": id, "classId": isTransfer || isFee ? (id == "e1" ? "c1" : "c2") : "c-\(id)",
                    "className": name, "subject": id == "e1" ? "Toán" : "Vật lý", "mode": "offline", "classStatus": "active",
                    "joinedOn": "2026-12-01", "feeType": id == "e1" ? "per_session" as Any : NSNull(),
                    "classFeeAmount": id == "e1" ? 200_000 as Any : NSNull(),
                ]
                if isTransfer, id == "e1" {
                    row["feeOverrideAmount"] = 150_000
                    row["classFeeRules"] = ["chargeExcused": true, "chargeUnexcused": true]
                    row["feeOverride"] = [
                        "feeAmount": 150_000,
                        "discounts": [
                            ["kind": "percent", "description": "Anh em cùng học", "percent": 20],
                            ["kind": "amount", "description": "Hỗ trợ", "amount": 200_000],
                        ],
                    ] as [String: Any]
                }
                if isFee, id == "e1" {
                    row["classFeeRules"] = ["chargeExcused": true, "chargeUnexcused": true]
                    if let override = feeOverrides["e1"] {
                        row["feeOverride"] = override
                        row["feeOverrideAmount"] = override["feeAmount"] ?? NSNull()
                    }
                }
                return row
            },
            "receivables": [
                "studentId": s["id"]!, "studentName": s["fullName"]!, "outstandingAmount": 1_200_000, "invoiceOutstandingAmount": 1_200_000,
                "ledgerBalanceAmount": 0, "tenantDunningEnabled": true, "dunningEnabled": dunning.values.contains(true),
                "enrollments": classes.map { id, name in ["enrollmentId": id, "classId": isTransfer || isFee ? (id == "e1" ? "c1" : "c2") : "c-\(id)", "className": name, "dunningEnabled": dunning[id]!] as [String: Any] },
            ] as [String: Any],
        ]) { $1 }.merging(status) { $1 }
    }

    // MARK: - Dữ liệu mẫu

    private static func binh() -> [String: Any] {
        ["id": "s1", "fullName": "Trần Bình", "dob": "2012-05-12", "school": "Trường THCS Mẫu", "schoolClass": "Lớp 9", "note": "Cần kèm thêm phần hình học.",
         "guardians": [
             guardian("g1", "Trần Thị Mẫu", "mother", "activated", phone: "0900000003", email: "phuhuynh1@example.com"),
             guardian("g2", "Trần Văn Mẫu", "father", "invited", phone: "0900000004", email: "phuhuynh2@example.com", daysAgo: 2),
         ]]
    }

    private static func roster(onlyOne: Bool) -> [[String: Any]] {
        let all: [[String: Any]] = [
            pupil("s0", "Nguyễn An", guardian("g0", "Nguyễn Thị Mẫu", "mother", "activated")),
            pupil("s1", "Lê Chi", guardian("g1", "Lê Thị Mẫu", "mother", "not_invited")),
            pupil("s2", "Nguyễn Nam", guardian("g2", "Phạm Thị Mẫu", "mother", "expired", daysAgo: 9)),
            pupil("s3", "Vũ Giang", guardian("g3", "Ngô Thị Mẫu", "mother", "not_invited")),
            pupil("s4", "Đỗ Hà", guardian("g4", "Đỗ Văn Mẫu", "father", "expired", daysAgo: 8)),
            pupil("s5", "Hoàng Em", guardian("g5", "Hoàng Văn Mẫu", "guardian", "not_invited")),
            pupil("s6", "Trần Bình", guardian("g6", "Trần Văn Mẫu", "father", "invited", daysAgo: 2)),
            pupil("s7", "Bùi Khánh"),
        ]
        return onlyOne ? Array(all.prefix(2)) : all
    }

    private static func pupil(_ id: String, _ name: String, _ guardians: [String: Any]...) -> [String: Any] { ["id": id, "fullName": name, "guardians": guardians] }

    private static func guardian(_ id: String, _ name: String, _ relation: String, _ status: String, phone: String? = nil, email: String? = nil,
                                 daysAgo: Double = 0) -> [String: Any] {
        var g: [String: Any] = ["id": id, "fullName": name, "relation": relation, "inviteStatus": status]
        g["phone"] = phone
        g["email"] = email
        if status != "not_invited" { g["latestInvite"] = invite(id, daysAgo: daysAgo) }
        return g
    }

    /// Link có hạn 7 ngày.
    private static func invite(_ guardianId: String, daysAgo: Double) -> [String: Any] {
        ["id": "i-\(guardianId)", "expiresAt": Date().addingTimeInterval((7 - daysAgo) * 86_400).ISO8601Format()]
    }

    private static func status(of s: [String: Any]) -> String {
        let all = (s["guardians"] as? [[String: Any]] ?? []).compactMap { $0["inviteStatus"] as? String }
        return ["activated", "invited", "expired"].first(where: all.contains) ?? "not_invited"
    }

    private func json(_ object: Any) -> UITestStub {
        .ok(String(decoding: (try? JSONSerialization.data(withJSONObject: object)) ?? Data("{}".utf8), as: UTF8.self))
    }
}
#endif
