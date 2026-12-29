#if DEBUG
import Foundation

/// Máy chủ giả của điểm phía phụ huynh: mode `parent-consented` với scenario `family-grades`, ghép biến thể bằng `+`. Hai con, cùng dữ liệu với
/// `FamilyGradesFlowTest` bên Android. Mất mạng (`-uiTestOffline`, tín hiệu `offline`) thì không trả lời gì. Chạm push của tin `p1`…`p5`: tín hiệu
/// `push-grade-p1`…; `as-teacher`: đang ở vai trò giáo viên.
/// Tới khi có tín hiệu `release`: `down` (điểm và tuần lỗi 500), `held` (điểm chưa trả lời). `session`: có buổi ngày mai để báo vắng. Từ khi có tín hiệu đó: `removed` (con đầu bị gỡ).
enum UITestFamilyGrades {
    static let on = UITestLaunch.variants.contains("family-grades")
    static let asTeacher = on && UITestLaunch.variants.contains("as-teacher")
    static let pushes = ["p1", "p2", "p3", "p4", "p5"]

    static func respond(_ method: String, _ path: String, query: String?, released: Bool) -> UITestStub? {
        let removed = released && UITestLaunch.variants.contains("removed")
        let down = !released && UITestLaunch.variants.contains("down")
        let parts = path.split(separator: "/").map(String.init)
        switch (method, path) {
        case ("GET", "/v1/notifications"): return .ok(json(["items": notices, "nextCursor": NSNull(), "unreadCount": notices.count]))
        case ("GET", "/v1/family/students"): return .ok(json(["items": removed ? [kids[1]] : kids]))
        case ("GET", _) where parts.count == 5 && parts[1] == "family" && down: return .error(500, "INTERNAL")
        case ("GET", _) where parts.count == 5 && parts[4] == "attendance":
            return .ok(json(["studentId": parts[3], "weekStart": "2026-12-21", "weekEnd": "2026-12-27", "summary": [String: Int](),
                             "sessions": UITestLaunch.variants.contains("session") && query == nil ? [session] : []]))
        case ("GET", _) where parts.count == 5 && parts[4] == "grades":
            guard let classes = grades[parts[3]], !(removed && parts[3] == "s1") else { return .error(404, "NOT_FOUND") }
            var stub = UITestStub.ok(json(["classes": classes]))
            stub.held = UITestLaunch.variants.contains("held")
            return stub
        default: return nil
        }
    }

    private static func json(_ value: [String: Any]) -> String {
        (try? JSONSerialization.data(withJSONObject: value)).map { String(decoding: $0, as: UTF8.self) } ?? "{}"
    }

    private static var session: [String: Any] {
        let start = Date().addingTimeInterval(86400)
        return ["sessionId": "ses", "classId": "c-s1", "className": "Toán 9A", "startsAt": start.formatted(.iso8601),
                "endsAt": start.addingTimeInterval(5400).formatted(.iso8601), "sessionStatus": "planned", "isMakeup": false, "attendanceStatus": NSNull()]
    }

    private static var kids: [[String: Any]] { [("s1", "Trần Bình", "Toán 9A"), ("s2", "Trần An", "Văn 6")].map {
        ["id": $0.0, "fullName": $0.1, "classes": [["id": "c-\($0.0)", "name": $0.2, "teacherName": "Cô Mẫu"]]]
    } }

    private static func grade(_ id: String, _ name: String, _ score: Double?, date: String = "2026-11-05", kind: String = "test", scale: Double = 10, weight: Double = 1, comment: String? = nil) -> [String: Any] {
        ["id": id, "name": name, "kind": kind, "date": date, "scale": scale, "weight": weight, "score": score ?? NSNull(), "comment": comment ?? NSNull()]
    }

    private static func classOf(_ id: String, _ name: String, _ average: Double?, status: String = "current", _ items: [[String: Any]] = []) -> [String: Any] {
        ["classId": id, "className": name, "status": status, "average": average ?? NSNull(), "items": items]
    }

    /// Bài mới nhất của Toán 9A chỉ có nhận xét.
    private static var grades: [String: [[String: Any]]] { [
        "s1": [
            classOf("c1", "Toán 9A", 7, [
                grade("g3", "Bài tập tuần 9", nil, date: "2026-11-08", kind: "homework", comment: "Chưa nộp bài 4"),
                grade("g1", "Kiểm tra số 1", 8, comment: "Trình bày rõ"),
                grade("g2", "Thi thử tháng 10, đề chung của các lớp ôn thi vào 10", 65, date: "2026-10-31", kind: "mock_exam", scale: 100, weight: 2),
            ]),
            classOf("c9", "Lý 9", nil),
            classOf("c8", "Toán 8 · HK1", 8.3, status: "archived", [grade("h1", "Thi thử cuối kỳ", 8.25, date: "2026-06-05", kind: "mock_exam", weight: 3)]),
        ],
        "s2": [
            classOf("c2", "Văn 6", 9.5, (0..<14).map { grade("v\($0)", "Bài văn \($0)", 9.5) }),
            classOf("c5", "Sử 6", nil, [grade("n1", "Bài tập bản đồ", nil, kind: "homework", comment: "Vẽ đẹp, còn thiếu chú giải")]),
            classOf("c6", "Hóa 8", 6.5, status: "left", [grade("h2", "Kiểm tra 15 phút", 6.5, date: "2026-09-15")]),
        ],
    ] }

    private static var notices: [[String: Any]] { [
        ("p1", "s2", "Trần An", "c2", "Văn 6", "v13"), ("p2", "s1", "Trần Bình", "c1", "Toán 9A", "da-xoa"), ("p3", "s1", "Trần Bình", "c9", "Lý 9", "da-xoa"),
        ("p4", "s9", "Lê Khôi", "c1", "Toán 9A", "g1"), ("p5", "s1", "Trần Bình", "c1", "Toán 9A", "g1"),
    ].map { id, student, name, classId, className, item in
        ["id": id, "type": "grade_posted", "createdAt": "2026-12-27T0\(id.last!):00:00Z", "readAt": NSNull(), "payload": [
            "studentId": student, "studentName": name, "classId": classId, "className": className, "gradeItemId": item, "gradeItemName": "Bài mới",
        ]]
    } }
}
#endif
