#if DEBUG
import UIKit

/// Máy chủ giả của mode `fees-claims`: "Học viên Một", hóa đơn `i1` 1.200.000 đ chờ xác nhận lần báo `c1`. Cùng dữ liệu với `ClaimServer` bên Android.
/// Biến thể theo `scenario`: `split` (khai 1.700.000 đ, còn hóa đơn `i2` 500.000 đ), `over` (khai 1.700.000 đ), `elsewhere` (máy khác ghi 700.000 đ trước),
/// `lost` (ghi xong rồi mất phản hồi, lần tải ngay sau đó cũng lỗi), `settled` / `carried` (hóa đơn đã thu đủ / nợ đã sang kỳ sau),
/// `date` (từ chối ngày thu một lần), `many` (thêm bốn lần báo), `failed` (công nợ và lần báo lỗi ở lần tải đầu), `none` (tổng nợ 0), `gone` (như `split`, từ lần tải thứ hai lần báo không còn, trả lời chậm),
/// `push` / `push-other` (chạm push của lần báo / của không gian khác khi mở hóa đơn). Chạm push giữa chừng: tín hiệu `push-claim` của `UITestSignals`.
/// Gọi trong `lock` của `UITestBackend`.
struct UITestClaimServer {
    private let total = 1_200_000
    private let zone = TimeZone(identifier: "Asia/Ho_Chi_Minh")!
    private let scenario = UITestLaunch.scenario ?? ""
    private var status = "pending"
    private var reason: String?
    private var paid = 0
    private var carried = 0
    private var payment: [String: Any]?
    private var rejectDate = false
    private var offlineNext = false
    private var failures: Set<String> = []
    private var pushed = false
    private var claimLoads = 0
    private var read = false

    init() {
        switch scenario {
        case "settled": paid = total
        case "carried": (paid, carried) = (200_000, 1_000_000)
        case "date": rejectDate = true
        case "failed": failures = ["/v1/receivables", "/v1/payment-claims"]
        default: break
        }
    }

    private var claimed: Int { ["split", "over", "gone"].contains(scenario) ? 1_700_000 : total }
    private var left: Int { max(total - paid - carried, 0) }
    private var invoiceStatus: String {
        status == "pending" ? "pending_confirmation" : paid >= total ? "paid" : paid > 0 ? "partially_paid" : "issued"
    }

    mutating func respond(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        if method == "POST", path == "/v1/payment-claims/c1/resolve" { return resolve(request) }
        if method == "POST", path == "/v1/notifications/read" {
            read = true
            return ok(["updatedCount": 1, "unreadCount": 0])
        }
        guard method == "GET" else { return nil }
        // Hôm nay chỉ lấy một dòng công nợ: không tính là lần tải của mục.
        if request.url?.query?.contains("pageSize=100") == true, failures.remove(path) != nil { return .offline }
        let now = instant(0)
        switch path {
        case "/v1/billing-periods":
            return ok(["items": [["id": "p1", "periodMonth": "2026-11-01", "closeDate": "2026-11-30", "dueDate": day(5), "status": "closed",
                                  "draftCount": 0, "issuedCount": 1, "voidCount": 0, "draftTotalAmount": 0, "issuedTotalAmount": total]],
                       "total": 1, "page": 1, "pageSize": 1])
        case "/v1/billing-periods/p1":
            return ok(["invoices": ["items": [["id": "i1", "code": "TH-GIA1", "status": invoiceStatus, "studentId": "s1", "studentName": "Học viên Một",
                                               "totalAmount": total, "hasOverride": false]], "total": 1, "page": 1, "pageSize": 20]])
        case "/v1/receivables":
            let owed = scenario == "none" ? 0 : 1_200_000
            let rows: [[String: Any]] = owed == 0 || request.url?.query?.contains("overdue=true") == true ? [] : [
                ["studentId": "s1", "studentName": "Học viên Một", "classNames": ["Toán 9A"], "outstandingAmount": owed, "oldestDueDate": day(5), "overdueDays": 0],
            ]
            return ok(["items": rows, "total": rows.count, "page": 1, "pageSize": 100,
                       "summary": ["totalAmount": owed, "buckets": [["agingBucket": "0-30", "studentCount": owed == 0 ? 0 : 1, "totalAmount": owed]], "overdue": ["studentCount": 0, "totalAmount": 0]]])
        case "/v1/payment-claims":
            let mine: [[String: Any]] = status == "pending" ? [pendingRow("c1", "i1", claimed, now, "Học viên Một", "2026-11-01")] : []
            let others = scenario == "many"
                ? (1...4).reversed().map { pendingRow("x\($0)", "ix\($0)", 100_000 * $0, instant(60 * $0), "Học viên Khác \($0)", "2026-10-01") } : []
            return ok(["items": others + mine, "total": others.count + mine.count])
        case "/v1/invoices/i1/payment-claims":
            claimLoads += 1
            if scenario == "gone", claimLoads > 1 {
                var missing = UITestStub.error(404, "NOT_FOUND")
                missing.delay = 6
                return missing
            }
            var claim: [String: Any] = ["id": "c1", "status": status, "amount": claimed, "note": "Lời nhắn giả", "receiptFileId": "f1",
                                        "claimedBy": ["id": "p1", "name": "Phụ huynh Một"], "createdAt": now]
            if status != "pending" {
                claim["resolvedAt"] = now
                claim["resolvedBy"] = ["id": "t1", "name": "Giáo viên Một"]
                claim["rejectReason"] = reason
                if payment != nil { claim["paymentId"] = "pay1" }
            }
            return ok(["items": [claim]])
        case "/v1/invoices/i1/payments":
            return ok(["items": payment.map { [$0] } ?? []])
        case "/v1/invoices/i1":
            if offlineNext {
                offlineNext = false
                return .offline
            }
            if scenario == "push" || scenario == "push-other" { tapPush(scenario == "push" ? "n1" : "khac") }
            return ok(["id": "i1", "periodId": "p1", "periodMonth": "2026-11-01", "code": "TH-GIA1", "status": invoiceStatus, "studentId": "s1",
                       "studentName": "Học viên Một", "totalAmount": total, "paidAmount": paid, "carriedAmount": carried, "remainingAmount": left,
                       "dueDate": day(5), "issuedAt": instant(-5 * 86_400), "lines": [Any](), "clampedAmount": 0, "createdAt": instant(-5 * 86_400)])
        case "/v1/receivables/s1":
            var invoices: [[String: Any]] = [debtRow("i1", "TH-GIA1", "2026-11-01", invoiceStatus, total, paid, left)]
            if ["split", "gone"].contains(scenario) { invoices.append(debtRow("i2", "TH-GIA2", "2026-10-01", "issued", 500_000, 0, 500_000)) }
            let owed = invoices.reduce(0) { $0 + ($1["remainingAmount"] as? Int ?? 0) }
            return ok(["studentId": "s1", "studentName": "Học viên Một", "outstandingAmount": owed, "invoiceOutstandingAmount": owed, "ledgerBalanceAmount": 0,
                       "oldestDueDate": day(5), "overdueDays": 0, "tenantDunningEnabled": true, "dunningEnabled": true,
                       "enrollments": [["enrollmentId": "e1", "classId": "c1", "className": "Toán 9A", "dunningEnabled": true]],
                       "invoices": invoices, "payments": payment.map { [$0] } ?? [], "reminders": [Any]()])
        case "/v1/files/f1/download-url":
            return ok(["url": "https://uitest.dayhoc.local/s3/f1", "expiresAt": instant(600)])
        case "/s3/f1":
            var image = UITestStub(status: 200)
            image.data = UIGraphicsImageRenderer(size: CGSize(width: 40, height: 80)).pngData { context in
                UIColor.gray.setFill()
                context.fill(CGRect(x: 0, y: 0, width: 40, height: 80))
            }
            return image
        case "/v1/notifications":
            if scenario == "notif-targets" {
                let items: [[String: Any]] = [
                    ["id": "n-abs", "type": "student_absence_reported", "createdAt": now,
                     "payload": ["studentName": "Nguyễn An", "className": "Toán 9A", "sessionId": "sess-1", "sessionStartsAt": "2026-11-16T17:30:00+07:00", "reason": "sick"]],
                    ["id": "n-bill", "type": "billing_ready", "createdAt": now,
                     "payload": ["periodMonth": "2026-11-01", "draftCount": 12, "draftTotalAmount": 2_500_000, "periodId": "p1"]],
                ]
                return ok(["items": items, "unreadCount": read ? 0 : 2])
            }
            var item: [String: Any] = ["id": "n1", "type": "payment_claim_created", "createdAt": now, "payload": ["claimId": "c1", "invoiceId": "i1"]]
            if read { item["readAt"] = now }
            return ok(["items": [item], "unreadCount": read ? 0 : 1])
        case "/v1/sessions/sess-1/attendance":
            return ok(["sessionId": "sess-1", "classId": "c1", "className": "Toán 9A", "sessionDate": "2026-11-16",
                       "startsAt": "2026-11-16T17:30:00+07:00", "sessionStatus": "planned", "canEdit": true,
                       "editableUntil": "2026-11-23T17:30:00+07:00", "items": [["studentId": "s1", "fullName": "Nguyễn An"]]])
        default:
            return nil
        }
    }

    private mutating func resolve(_ request: URLRequest) -> UITestStub {
        let body = UITestBackend.body(of: request)
        if rejectDate {
            rejectDate = false
            return UITestStub(status: 422, json: #"{"code":"VALIDATION_FAILED","message":"","requestId":"ui-test","errors":{"paidOn":["sai"]}}"#)
        }
        if scenario == "elsewhere", status == "pending" { confirm(700_000, day(0)) }
        guard status == "pending" else { return .error(409, "CONFLICT_STALE") }
        if body["decision"] as? String == "confirm" {
            confirm(body["amount"] as? Int ?? 0, body["paidOn"] as? String ?? "")
        } else {
            status = "rejected"
            reason = body["reason"] as? String
        }
        if scenario == "lost" {
            offlineNext = true
            return .lost
        }
        return ok(["claim": ["id": "c1", "status": status]])
    }

    private mutating func confirm(_ amount: Int, _ paidOn: String) {
        status = "confirmed"
        paid += amount
        payment = ["id": "pay1", "invoiceId": "i1", "amount": amount, "method": "bank_transfer", "paidOn": paidOn, "recordedAt": instant(0), "invoiceCode": "TH-GIA1"]
    }

    /// Một lần, sau khi màn vừa hiện.
    private mutating func tapPush(_ id: String) {
        if pushed { return }
        pushed = true
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(2))
            PushController.shared.tapped(opensNotifications: true, type: "payment_claim_created", notificationId: id)
        }
    }

    private func pendingRow(_ id: String, _ invoiceId: String, _ amount: Int, _ at: String, _ name: String, _ month: String) -> [String: Any] {
        ["id": id, "invoiceId": invoiceId, "amount": amount, "createdAt": at, "periodMonth": month, "studentName": name]
    }

    private func debtRow(_ id: String, _ code: String, _ month: String, _ status: String, _ total: Int, _ paid: Int, _ left: Int) -> [String: Any] {
        ["id": id, "code": code, "periodMonth": month, "status": status, "totalAmount": total, "paidAmount": paid, "remainingAmount": left,
         "dueDate": day(5), "carriedAmount": id == "i1" ? carried : 0, "issuedAt": instant(-5 * 86_400)]
    }

    private func ok(_ object: Any) -> UITestStub { .ok(String(decoding: (try? JSONSerialization.data(withJSONObject: object)) ?? Data(), as: UTF8.self)) }

    private func instant(_ seconds: Int) -> String { Date().addingTimeInterval(TimeInterval(seconds)).ISO8601Format() }

    private func day(_ offset: Int) -> String { dayString(Date().addingTimeInterval(Double(offset) * 86_400), zone) }
}
#endif
