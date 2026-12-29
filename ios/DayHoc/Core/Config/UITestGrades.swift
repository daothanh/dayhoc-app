#if DEBUG
import Foundation

/// Máy chủ giả của sổ điểm: mode `classes` với scenario `grades`, ghép biến thể bằng `+`. Mất mạng (`-uiTestOffline`, tín hiệu `offline`)
/// thì không trả lời gì. Cùng dữ liệu với `GradeItemsFlowTest` bên Android. Mặc định chưa có đầu điểm.
/// `one` (một đầu điểm chưa ai có điểm), `graded` (như trên, 19 em có điểm gồm 1 em đã rời lớp), `many` (danh sách của Figma G01);
/// lần ghi đầu: `lost` (đã ghi nhưng mất phản hồi, cùng khóa và nội dung mới trả lại kết quả), `race` (máy khác vừa nhập điểm cho 3 em),
/// `gone` (máy khác vừa xóa), `down` (503 mãi), `held` (chưa trả lời tới tín hiệu `release`).
/// `bill` (Thông báo có tin học phí sẵn sàng của kỳ 11/2026), `push` (chạm push ngay khi mở lại app bằng `-uiTestKeepData`).
/// Danh sách và khóa đã nhận sống qua lần mở lại có `-uiTestKeepData`. Gọi trong `lock` của `UITestBackend`.
struct UITestGradeServer {
    static let on = UITestLaunch.variants.contains("grades")
    static let archivedClass = "c-archived"

    private struct Saved: Codable {
        var items: [GradeItemDTO]
        /// Khóa → nội dung đã nhận; body rỗng cho lệnh xóa.
        var taken: [String: String] = [:]
        var writes = 0
    }

    private var saved: Saved {
        get {
            UserDefaults.standard.data(forKey: "uitest.grades").flatMap { try? JSONDecoder().decode(Saved.self, from: $0) } ?? Saved(items: Self.seed())
        }
        nonmutating set { UserDefaults.standard.set(try? JSONEncoder().encode(newValue), forKey: "uitest.grades") }
    }

    func respond(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        if UITestLaunch.variants.contains("bill"), let stub = Self.billing(method, path) { return stub }
        let parts = path.split(separator: "/").map(String.init)
        guard parts.contains("grade-items") else { return nil }
        if method == "GET" {
            return .ok(Self.json(GradeItemListDTO(items: parts[2] == Self.archivedClass ? Self.archived : saved.items)))
        }
        if UITestLaunch.variants.contains("down") { return .error(503, "SERVICE_UNAVAILABLE") }
        let key = request.value(forHTTPHeaderField: "Idempotency-Key") ?? ""
        let body = UITestBackend.body(of: request)
        let sent = (try? JSONSerialization.data(withJSONObject: body, options: .sortedKeys)).map { String(decoding: $0, as: UTF8.self) } ?? ""
        var now = saved
        defer { saved = now }
        now.writes += 1
        let first = now.writes == 1
        if let taken = now.taken[key] {
            guard taken == sent else { return .error(422, "IDEMPOTENCY_KEY_REUSED") }
            return method == "DELETE" ? .noContent : UITestStub(status: method == "POST" ? 201 : 200, json: Self.json(now.items[0]))
        }
        if first, UITestLaunch.variants.contains("race"), !now.items.isEmpty {
            (now.items[0].gradedCount, now.items[0].commentCount, now.items[0].scaleLocked) = (3, 1, true)
        }
        if first, UITestLaunch.variants.contains("gone") {
            now.items = []
            return .error(404, "NOT_FOUND")
        }
        let id = parts.last ?? ""
        let index = method == "POST" ? nil : now.items.firstIndex { $0.id == id }
        if method != "POST", index == nil { return .error(404, "NOT_FOUND") }
        if let index, now.items[index].gradedCount > 0, method == "DELETE" ? request.url?.query != "force=true" : body["scale"] != nil {
            let d = now.items[index]
            return UITestStub(status: 409, json: #"{"code":"GRADE_ITEM_HAS_GRADES","message":"","requestId":"ui-test","details":{"gradedCount":\#(d.gradedCount),"gradedLeftCount":\#(d.gradedLeftCount),"commentCount":\#(d.commentCount)}}"#)
        }
        now.taken[key] = sent
        var answer: UITestStub
        if method == "DELETE", let index {
            now.items.remove(at: index)
            answer = .noContent
        } else {
            var d = index.map { now.items[$0] } ?? GradeItemDTO(id: "g\(now.writes)-new", name: "", kind: "test", date: "", scale: 0, weight: 0)
            d.name = body["name"] as? String ?? d.name
            d.kind = body["kind"] as? String ?? d.kind
            d.date = body["date"] as? String ?? d.date
            d.scale = (body["scale"] as? NSNumber)?.doubleValue ?? d.scale
            d.weight = (body["weight"] as? NSNumber)?.doubleValue ?? d.weight
            if let index { now.items[index] = d } else { now.items.insert(d, at: 0) }
            answer = UITestStub(status: index == nil ? 201 : 200, json: Self.json(d))
        }
        answer.held = UITestLaunch.variants.contains("held")
        return first && UITestLaunch.variants.contains("lost") ? .lost : answer
    }

    private static func billing(_ method: String, _ path: String) -> UITestStub? {
        let period = #""id":"p1","periodMonth":"2026-11-01","closeDate":"2026-11-30","dueDate":"2026-12-05","status":"closed","draftCount":0,"issuedCount":0,"voidCount":0,"draftTotalAmount":0,"issuedTotalAmount":0"#
        return switch (method, path) {
        case ("GET", "/v1/notifications"):
            .ok(#"{"items":[{"id":"n-bill","type":"billing_ready","createdAt":"2026-11-30T03:00:00Z","payload":{"periodMonth":"2026-11-01","draftCount":12,"draftTotalAmount":2500000,"periodId":"p1"}}],"unreadCount":1}"#)
        case ("GET", "/v1/billing-periods"): .ok(#"{"items":[{\#(period)}],"total":1,"page":1,"pageSize":1}"#)
        case ("GET", "/v1/billing-periods/p1"): .ok(#"{"invoices":{"items":[],"total":0,"page":1,"pageSize":20}}"#)
        default: nil
        }
    }

    private static func json(_ value: some Encodable) -> String { (try? JSONEncoder().encode(value)).map { String(decoding: $0, as: UTF8.self) } ?? "{}" }

    private static func item(_ id: String, _ name: String, _ kind: String, _ date: String, scale: Double = 10, weight: Double = 1, graded: Int = 0, left: Int = 0) -> GradeItemDTO {
        GradeItemDTO(id: id, name: name, kind: kind, date: date, scale: scale, weight: weight, gradedCount: graded, gradedLeftCount: left, scaleLocked: graded > 0)
    }

    private static func seed() -> [GradeItemDTO] {
        let v = UITestLaunch.variants
        if v.contains("many") {
            return [
                item("g1", "Kiểm tra 1 tiết chương 2", "test", "2026-11-12", weight: 2),
                item("g2", "Kiểm tra 15 phút số 1", "test", "2026-11-05", graded: 19, left: 1),
                item("g3", "Thi thử tháng 10 – đề chung của các lớp ôn thi vào 10", "mock_exam", "2026-10-31", scale: 100, weight: 2, graded: 17),
                item("g4", "Bài tập tuần 9", "homework", "2026-10-26", graded: 15),
            ]
        }
        if v.contains("graded") { return [item("g1", "Kiểm tra 15 phút", "test", "2026-11-05", graded: 19, left: 1)] }
        return v.contains("one") ? [item("g1", "Kiểm tra 15 phút", "test", "2026-11-05")] : []
    }

    private static let archived = [
        item("a1", "Thi thử cuối kỳ", "mock_exam", "2026-09-05", weight: 3, graded: 12),
        item("a2", "Kiểm tra 1 tiết chương 1", "test", "2026-08-20", weight: 2, graded: 14),
    ]
}
#endif
