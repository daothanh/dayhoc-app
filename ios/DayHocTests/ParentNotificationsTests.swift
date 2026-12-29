import Foundation
import Testing
@testable import DayHoc

/// #48, cùng ca với `NotificationKindsTest`, `ParentNotificationsTest`, `DhNavItemTest` bên Android.
private let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!

private func item(_ type: String, _ payload: [String: PayloadValue]) -> NotificationItem? {
    notificationItem(NotificationDTO(id: "n1", type: type, createdAt: "2026-11-09T08:05:00+07:00", payload: payload), timeZone: vn)
}

private func s(_ v: String) -> PayloadValue { .string(v) }
private func n(_ v: Double) -> PayloadValue { .number(v) }

struct ParentNotificationKindsTests {
    @Test func absentAndCorrection() throws {
        let a = try #require(item("student_absent", [
            "studentId": s("s"), "studentName": s("Bảo"), "classId": s("c"), "className": s("Toán 9A"),
            "sessionId": s("x"), "sessionStartsAt": s("2026-11-16T17:30:00+07:00"),
        ]))
        #expect(a.title == "Bảo vắng buổi Toán 9A")
        #expect(a.avatarName == "Bảo")
        #expect(try #require(item("student_absent_correction", ["studentName": s("Bảo"), "className": s("Toán")])).title == "Đã điều chỉnh điểm danh Bảo")
    }

    @Test("Có điểm mới mở đúng con, lớp, đầu điểm")
    func gradePosted() throws {
        let full = ["studentId": s("s"), "studentName": s("Nam"), "classId": s("c"), "className": s("Toán 9A"), "gradeItemId": s("g"), "gradeItemName": s("Kiểm tra 15 phút")]
        func with(_ missing: String...) throws -> NotificationItem { try #require(item("grade_posted", full.filter { !missing.contains($0.key) })) }
        let all = try with()
        #expect(all.title == "Nam có điểm mới · Toán 9A")
        #expect(all.subtitle == "Kiểm tra 15 phút · 08:05")
        #expect(all.avatarName == "Nam")
        #expect(all.child == ChildTarget(studentIds: ["s"], name: "Nam", grade: GradeRef(classId: "c", className: "Toán 9A", itemId: "g")))
        // Thiếu mã em hoặc lớp: chỉ mở tab Con. Thiếu mã đầu điểm: mở lớp, không tô dòng nào.
        #expect(try with("studentId").child == ChildTarget(studentIds: [], name: "Nam"))
        #expect(try with("classId").child == ChildTarget(studentIds: ["s"], name: "Nam"))
        #expect(try with("gradeItemId").child?.grade == GradeRef(classId: "c", className: "Toán 9A", itemId: nil))
        #expect(try with("gradeItemName").subtitle == "08:05")
        #expect(item("grade_posted", ["studentId": s("s")]) == nil)
        #expect(notificationRole("grade_posted") == Roles.parent)
    }

    @Test func scheduleChangedByChange() throws {
        let base: [String: PayloadValue] = ["className": s("Toán"), "sessionId": s("x"), "sessionStartsAt": s("2026-11-16T17:30:00+07:00")]
        let r = try #require(item("schedule_changed", base.merging(["change": s("rescheduled")]) { $1 }))
        #expect(r.title == "Lịch lớp Toán đã thay đổi")
        #expect(r.subtitle == "Dời sang T2 16/11 17:30")
        #expect(try #require(item("schedule_changed", base.merging(["change": s("cancelled")]) { $1 })).subtitle == "Hủy buổi T2 16/11 17:30")
        #expect(try #require(item("schedule_changed", base.merging(["change": s("makeup")]) { $1 })).subtitle == "Buổi bù T2 16/11 17:30")
    }

    @Test func scheduleRulesChanged() throws {
        let r = try #require(item("schedule_rules_changed", [
            "classId": s("c"), "className": s("Toán"), "firstAffectedOn": s("2026-12-01"),
            "sessionsChanged": n(3), "sessionsRemoved": n(0), "sessionsAdded": n(1),
        ]))
        #expect(r.title == "Lịch học lớp Toán đổi từ 01/12")
    }

    @Test func invoicePaymentReminder() throws {
        let i = try #require(item("invoice_issued", [
            "invoiceId": s("i"), "studentId": s("s"), "studentName": s("Bảo"), "periodMonth": s("2026-11-01"),
            "totalAmount": n(1_200_000), "dueDate": s("2026-11-20"),
        ]))
        #expect(i.title == "Học phí tháng 11 của Bảo")
        #expect(i.subtitle == "1.200.000 đ · hạn 20/11")

        let base: [String: PayloadValue] = [
            "invoiceId": s("i"), "paymentId": s("p"), "studentId": s("s"), "studentName": s("Bảo"), "amount": n(500_000), "paidOn": s("2026-11-10"),
        ]
        let part = try #require(item("payment_recorded", base.merging(["status": s("partially_paid"), "remainingAmount": n(700_000)]) { $1 }))
        #expect(part.title == "Đã nhận 500.000 đ học phí của Bảo")
        #expect(part.subtitle == "Còn lại 700.000 đ · 08:05")
        let paid = try #require(item("payment_recorded", base.merging(["status": s("paid"), "remainingAmount": n(0)]) { $1 }))
        #expect(paid.subtitle == "Đã thanh toán đủ · 08:05")

        let r = try #require(item("payment_reminder", [
            "invoiceId": s("i"), "studentId": s("s"), "studentName": s("Bảo"), "offsetDays": n(3),
            "remainingAmount": n(700_000), "dueDate": s("2026-11-20"),
        ]))
        #expect(r.title == "Nhắc đóng học phí của Bảo")
        #expect(r.subtitle == "Còn 700.000 đ · hạn 20/11")
    }

    @Test func claimRejectedShowsTeacherReason() throws {
        let r = try #require(item("payment_claim_rejected", ["claimId": s("c"), "invoiceId": s("i"), "reason": s("Chưa thấy tiền về")]))
        #expect(r.title == "Giáo viên chưa xác nhận khoản chuyển của bạn")
        #expect(r.subtitle == "Lý do: Chưa thấy tiền về · 08:05")
        #expect(try #require(item("payment_claim_rejected", ["claimId": s("c"), "invoiceId": s("i")])).subtitle == "08:05")
    }

    @Test func unknownOrIncompleteIsSkipped() {
        #expect(item("homework_due", ["studentName": s("Bảo")]) == nil)
        #expect(item("invoice_issued", ["invoiceId": s("i"), "studentName": s("Bảo"), "periodMonth": s("2026-11-01"), "totalAmount": n(1), "dueDate": s("20/11")]) == nil)
        #expect(item("payment_recorded", ["invoiceId": s("i"), "studentName": s("Bảo"), "amount": n(1), "status": s("refunded"), "remainingAmount": n(0)]) == nil)
        #expect(item("payment_reminder", ["invoiceId": s("i"), "studentName": s("Bảo"), "dueDate": s("2026-11-20")]) == nil)
        #expect(item("payment_claim_rejected", ["invoiceId": s("i"), "reason": s("x")]) == nil)
        #expect(item("schedule_rules_changed", ["className": s("Toán")]) == nil)
        #expect(item("schedule_rules_changed", ["className": s("Toán"), "firstAffectedOn": s("2026-02-30")]) == nil)
    }

    @Test func roleByType() {
        #expect(notificationRole("payment_claim_rejected") == Roles.parent)
        #expect(notificationRole("student_absence_reported") == Roles.teacher)
        #expect(notificationRole("homework_due") == nil)
        #expect(notificationRole(nil) == nil)
    }

    @Test func childTargetsAndScheduleDateUseServerOffset() throws {
        let session: [String: PayloadValue] = ["className": s("Toán"), "sessionId": s("x"), "sessionStartsAt": s("2026-11-16T17:30:00+07:00")]
        #expect(item("student_absent", session.merging(["studentId": s("s"), "studentName": s("An")]) { $1 })?.child == ChildTarget(studentIds: ["s"], name: "An"))
        #expect(item("student_absent_correction", session.merging(["studentId": s("s"), "studentName": s("An")]) { $1 })?.child == ChildTarget(studentIds: ["s"], name: "An"))
        // Đổi, hủy buổi mở đúng tuần có buổi: ngày theo độ lệch server gửi, không theo múi giờ máy; thiếu hoặc hỏng giờ thì tuần này.
        #expect(item("schedule_changed", ["className": s("Toán"), "change": s("rescheduled"), "sessionStartsAt": s("2026-11-16T23:30:00-05:00")])?.child
            == ChildTarget(studentIds: [], name: nil, day: "2026-11-16"))
        #expect(item("schedule_changed", ["className": s("Toán"), "change": s("cancelled")])?.child == ChildTarget(studentIds: [], name: nil))
        #expect(item("schedule_changed", ["className": s("Toán"), "change": s("cancelled"), "sessionStartsAt": s("hong")])?.child == ChildTarget(studentIds: [], name: nil))
        // Server cũ chưa nói em nào; bản sau có studentId hoặc studentIds.
        #expect(item("schedule_changed", session.merging(["change": s("cancelled")]) { $1 })?.child == ChildTarget(studentIds: [], name: nil, day: "2026-11-16"))
        #expect(item("schedule_changed", session.merging(["studentId": s("s"), "studentIds": .array([s("a")])]) { $1 })?.child
            == ChildTarget(studentIds: ["s"], name: nil, day: "2026-11-16"))
        let mixedJSON = #"{"id":"n1","type":"schedule_changed","createdAt":"2026-11-09T08:05:00+07:00","payload":{"className":"Toán","sessionStartsAt":"2026-11-16T17:30:00+07:00","studentIds":["a",3,null,"b",{}]}}"#
        let mixedDTO = try JSONDecoder().decode(NotificationDTO.self, from: Data(mixedJSON.utf8))
        #expect(notificationItem(mixedDTO, timeZone: vn)?.child == ChildTarget(studentIds: ["a", "b"], name: nil, day: "2026-11-16"))
        #expect(item("schedule_rules_changed", ["className": s("Toán"), "firstAffectedOn": s("2026-12-01"), "studentIds": s("a")])?.child
            == ChildTarget(studentIds: [], name: nil))
    }
}

@MainActor
struct ParentNotificationsModelTests {
    private func invoice(_ id: String) -> NotificationDTO {
        NotificationDTO(id: id, type: "invoice_issued", createdAt: "2026-11-09T08:05:00+07:00", payload: [
            "invoiceId": s("i"), "studentId": s("s"), "studentName": s("Bảo"), "periodMonth": s("2026-11-01"),
            "totalAmount": n(1_200_000), "dueDate": s("2026-11-20"),
        ])
    }

    @Test func loadsListAndUnreadForBadge() async {
        let source = ParentFakeNotifications()
        source.page = NotificationsPageDTO(items: [invoice("1"), invoice("2")], unreadCount: 2)
        let m = NotificationsModel(source: source, timeZone: vn)
        await m.refresh()
        #expect(m.items.map(\.id) == ["1", "2"])
        #expect(m.unreadCount == 2)
    }

    @Test func emptyList() async {
        let m = NotificationsModel(source: ParentFakeNotifications(), timeZone: vn)
        await m.refresh()
        #expect(m.items.isEmpty)
        #expect(!m.failed && !m.loading)
        #expect(m.unreadCount == 0)
    }

    @Test func offlineFirstLoadFailsThenRetries() async {
        let source = ParentFakeNotifications()
        source.error = APIError(kind: .offline)
        let m = NotificationsModel(source: source, timeZone: vn)
        await m.refresh()
        #expect(m.failed && m.offline)
        source.error = nil
        await m.refresh()
        #expect(!m.failed && !m.offline)
    }

    @Test func markReadUpdatesBadgeFromServer() async {
        let source = ParentFakeNotifications()
        source.page = NotificationsPageDTO(items: [invoice("1"), invoice("2")], unreadCount: 5)
        source.unreadAfterRead = 3
        let m = NotificationsModel(source: source, timeZone: vn)
        await m.refresh()
        await m.markRead("1")
        #expect(source.marked == [["1"]])
        #expect(m.unreadCount == 3)
        #expect(m.items[0].read)
    }

    @Test("Chạm push có điểm mới thì mở điểm; tin vắng học vẫn dừng ở danh sách", arguments: [true, false])
    func pushedGradeOpens(grade: Bool) async {
        let source = ParentFakeNotifications()
        source.page = NotificationsPageDTO(items: [NotificationDTO(
            id: "n1", type: grade ? "grade_posted" : "student_absent", createdAt: "2026-11-09T08:05:00+07:00",
            payload: ["studentId": s("s"), "studentName": s("Nam"), "classId": s("c"), "className": s("Toán 9A"), "gradeItemId": s("g")]
        )])
        let m = NotificationsModel(source: source, timeZone: vn)
        await m.openPushed("n1")
        #expect(m.open?.child?.grade?.itemId == (grade ? "g" : nil))
        #expect((m.open == nil) != grade)
    }

    /// Tin `n1` có điểm mới, đã tải một lần; chạm push của nó lúc mất mạng.
    private func pushedOffline(_ source: ParentFakeNotifications) async -> NotificationsModel {
        source.page = NotificationsPageDTO(items: [NotificationDTO(
            id: "n1", type: "grade_posted", createdAt: "2026-11-09T08:05:00+07:00",
            payload: ["studentId": s("s"), "studentName": s("Nam"), "classId": s("c"), "className": s("Toán 9A")]
        )])
        let m = NotificationsModel(source: source, timeZone: vn)
        await m.refresh()
        source.error = APIError(kind: .offline)
        await m.openPushed("n1")
        return m
    }

    @Test("Tự chạm một dòng thì thôi mở tin của push; đánh dấu lỗi thì không báo gì")
    func tappingForgetsPushed() async {
        let source = ParentFakeNotifications()
        let m = await pushedOffline(source)
        let errors = m.errorCount
        await m.markRead("n1")
        #expect(m.errorCount == errors)
        #expect(!m.items[0].read, "Lỗi thì về chưa đọc")
        source.error = nil
        await m.refresh()
        #expect(m.open == nil)
    }

    @Test("Rời tab Thông báo thì thôi mở tin của push")
    func leavingForgetsPushed() async {
        let source = ParentFakeNotifications()
        let m = await pushedOffline(source)
        m.forgetPushed()
        source.error = nil
        await m.refresh()
        #expect(m.open == nil)
    }

    @Test func consentRequiredGoesToConsent() async {
        let parent = ParentModel(source: FakeParentSource(), remembered: { nil }, remember: { _ in }, timeZone: vn)
        await parent.load()
        #expect(parent.phase == .ready)
        let source = ParentFakeNotifications()
        source.error = consentRequired("2026-12-01")
        let m = NotificationsModel(source: source, timeZone: vn)
        m.onError = { await parent.handleAPIError($0) }
        await m.refresh()
        #expect(parent.phase == .consent)
        #expect(parent.termsVersion == "2026-12-01")
    }

    @Test func otherErrorKeepsParentState() async {
        let parent = ParentModel(source: FakeParentSource(), remembered: { nil }, remember: { _ in }, timeZone: vn)
        await parent.load()
        let source = ParentFakeNotifications()
        source.error = APIError(kind: .offline)
        let m = NotificationsModel(source: source, timeZone: vn)
        m.onError = { await parent.handleAPIError($0) }
        await m.refresh()
        #expect(parent.phase == .ready)
    }

    @Test func pushTapSwitchesToNotificationsTabOnce() {
        let push = PushController()
        push.isLoggedIn = { true }
        #expect(parentTab(afterPush: push, current: 0) == 0)
        push.tapped(opensNotifications: true)
        #expect(parentTab(afterPush: push, current: 0) == parentNotificationsTab)
        #expect(parentTab(afterPush: push, current: 0) == 0)
        push.tapped(opensNotifications: true, type: "invoice_issued")
        #expect(parentTab(afterPush: push, current: 0) == parentNotificationsTab)
    }

    @Test func teacherPushDoesNotSwitchOrConsume() {
        let push = PushController()
        push.isLoggedIn = { true }
        push.tapped(opensNotifications: true, type: "billing_ready")
        #expect(parentTab(afterPush: push, current: 0) == 0)
        #expect(push.openNotificationsRequested)
    }

    @Test func pushWaitsForItsOwnRole() {
        let push = PushController()
        push.isLoggedIn = { true }
        push.tapped(opensNotifications: true, type: "student_absent")
        #expect(!push.openRequested(for: Roles.teacher))
        #expect(push.openRequested(for: Roles.parent))
        // Push mới của giáo viên tới khi push cũ còn chờ thì vẫn mở.
        push.tapped(opensNotifications: true, type: "billing_ready")
        #expect(push.openRequested(for: Roles.teacher))
        #expect(!push.openRequested(for: Roles.parent))
        push.tapped(opensNotifications: true)
        #expect(push.openRequested(for: Roles.teacher))
        #expect(push.openRequested(for: Roles.parent))
    }

    @Test func navBadgeDefaultsToNone() {
        let item = DhNavItem(id: 0, label: "nav.child", icon: "person")
        #expect(item.badge == nil)
        #expect(navBadgeText(item.badge) == nil)
        #expect(navBadgeText(0) == nil)
        #expect(navBadgeText(3) == "3")
        #expect(navBadgeText(100) == "99+")
    }
}

private final class ParentFakeNotifications: NotificationsDataSource, @unchecked Sendable {
    var page = NotificationsPageDTO(items: [])
    var error: APIError?
    var unreadAfterRead = 0
    var marked: [[String]] = []

    func page(membershipId: String?, cursor: String?, limit: Int) async throws -> NotificationsPageDTO {
        if let error { throw error }
        return page
    }

    func markRead(ids: [String], membershipId: String?) async throws -> Int {
        marked.append(ids)
        if let error { throw error }
        return unreadAfterRead
    }
}
