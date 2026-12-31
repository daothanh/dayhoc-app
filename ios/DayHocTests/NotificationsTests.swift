import Foundation
import Testing
@testable import DayHoc

private let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!

private func dto(_ type: String, _ payload: [String: PayloadValue] = [:], at: String = "2026-11-09T09:05:00+07:00", read: Bool = false, id: String = "n1") -> NotificationDTO {
    NotificationDTO(id: id, type: type, createdAt: at, readAt: read ? at : nil, payload: payload)
}

private func s(_ v: String) -> PayloadValue { .string(v) }
private func n(_ v: Double) -> PayloadValue { .number(v) }
private let claimPayload = ["claimId": s("c"), "invoiceId": s("i")]

struct NotificationRulesTests {
    @Test func absenceReportedWithReason() throws {
        let item = try #require(notificationItem(dto("student_absence_reported", [
            "studentName": s("Nguyễn An"), "className": s("Toán 9A"), "sessionId": s("sess-1"),
            "sessionStartsAt": s("2026-11-16T17:30:00+07:00"), "reason": s("sick"),
        ]), timeZone: vn))
        #expect(item.title == "Nguyễn An báo vắng T2 16/11")
        #expect(item.subtitle == "Lý do cá nhân · 09:05")
        #expect(item.avatarText == "NA")
        #expect(!item.read)
        #expect(item.attendance == "sess-1")
    }

    @Test(arguments: [("family", "Lý do: Việc gia đình · 09:05"), ("other", "Lý do: Lý do khác · 09:05")])
    func absenceReportedKeepsReasonPrefix(code: String, subtitle: String) throws {
        let item = try #require(notificationItem(dto("student_absence_reported", [
            "studentName": s("Nguyễn An"), "sessionStartsAt": s("2026-11-16T17:30:00+07:00"), "reason": s(code),
        ]), timeZone: vn))
        #expect(item.subtitle == subtitle)
    }

    @Test func absenceReportedWithoutReasonShowsTimeOnly() throws {
        let item = try #require(notificationItem(dto("student_absence_reported", [
            "studentName": s("Đỗ Hà"), "sessionStartsAt": s("2026-11-22T17:30:00+07:00"), "reason": .other,
        ], read: true), timeZone: vn))
        #expect(item.title == "Đỗ Hà báo vắng CN 22/11")
        #expect(item.subtitle == "09:05")
        #expect(item.read)
        #expect(item.attendance == nil)
    }

    @Test func paymentClaim() throws {
        let item = try #require(notificationItem(dto("payment_claim_created", ["claimId": s("c"), "invoiceId": s("i")]), timeZone: vn))
        #expect(item.title == "Phụ huynh báo đã chuyển khoản")
        #expect(item.claim == ClaimTarget(claimId: "c", invoiceId: "i"))
        #expect(item.invoiceId == nil)
        #expect(item.subtitle == "09:05")
        #expect(item.avatarText == "DH")
    }

    @Test func sessionReminderOpensAttendance() throws {
        let item = try #require(notificationItem(dto("session_reminder", [
            "sessionId": s("x"), "classId": s("c"), "className": s("Toán 9A"), "startsAt": s("2026-11-16T10:30:00Z"), "minutesBefore": n(60),
        ]), timeZone: vn))
        #expect(item.title == "Sắp đến giờ học lớp Toán 9A")
        #expect(item.subtitle == "T2 16/11 17:30")
        #expect(item.attendance == "x")
        #expect(notificationItem(dto("session_reminder", ["sessionId": s("x")]), timeZone: vn) == nil)
        #expect(notificationRole("session_reminder") == Roles.teacher)
    }

    @Test func billingReady() throws {
        let item = try #require(notificationItem(dto("billing_ready", [
            "periodMonth": s("2026-11-01"), "draftCount": n(12), "draftTotalAmount": n(2_500_000), "periodId": s("p11"),
        ]), timeZone: vn))
        #expect(item.title == "Học phí tháng 11 đã sẵn sàng")
        #expect(item.subtitle == "12 hóa đơn nháp · 2.500.000 đ")
        #expect(item.period == PeriodTarget(periodId: "p11"))
        let latest = try #require(notificationItem(dto("billing_ready", [
            "periodMonth": s("2026-11-01"), "draftCount": n(12), "draftTotalAmount": n(2_500_000),
        ]), timeZone: vn))
        #expect(latest.period == PeriodTarget(periodId: nil))
    }

    @Test func taxThreshold() throws {
        let a = try #require(notificationItem(dto("tax_threshold_alert", ["fiscalYear": n(2026), "milestone": s("400m")]), timeZone: vn))
        #expect(a.title == "Doanh thu năm 2026 đã vượt mốc 400 triệu")
        #expect(a.tax == 2026)
        let b = try #require(notificationItem(dto("tax_threshold_alert", ["fiscalYear": n(2026), "milestone": s("800m")]), timeZone: vn))
        #expect(b.title == "Doanh thu năm 2026 đã vượt mốc 800 triệu")
        #expect(b.tax == 2026)
        #expect(notificationItem(dto("tax_threshold_alert", ["fiscalYear": n(2026), "milestone": s("1b")]), timeZone: vn) == nil)
    }

    @Test func subscription() throws {
        let e = try #require(notificationItem(dto("subscription_expiring", ["offsetDays": n(7)]), timeZone: vn))
        #expect(e.title == "Gói Pro còn 7 ngày")
        #expect(e.plan)
        let a = try #require(notificationItem(dto("subscription_activated"), timeZone: vn))
        #expect(a.title == "Đã kích hoạt gói Pro")
        #expect(a.plan)
    }

    @Test func absentCorrectionAndSchedule() throws {
        let p: [String: PayloadValue] = ["studentName": s("Lê Bình"), "className": s("Lý 8"), "sessionStartsAt": s("2026-11-09T17:30:00+07:00")]
        let absent = try #require(notificationItem(dto("student_absent", p), timeZone: vn))
        #expect(absent.title == "Lê Bình vắng buổi Lý 8")
        let fix = try #require(notificationItem(dto("student_absent_correction", p), timeZone: vn))
        #expect(fix.title == "Đã điều chỉnh điểm danh Lê Bình")
        let sc = try #require(notificationItem(dto("schedule_changed", ["className": s("Lý 8")]), timeZone: vn))
        #expect(sc.title == "Lịch lớp Lý 8 đã thay đổi")
        #expect(sc.avatarText == "DH")
    }

    @Test func unknownTypeOrMissingFieldIsSkipped() {
        #expect(notificationItem(dto("something_new", ["x": s("y")]), timeZone: vn) == nil)
        #expect(notificationItem(dto("student_absence_reported", ["className": s("Toán")]), timeZone: vn) == nil)
        #expect(notificationItem(dto("billing_ready", ["periodMonth": s("2026-11-01")]), timeZone: vn) == nil)
        #expect(notificationItem(dto("payment_claim_created", claimPayload, at: "không phải ngày"), timeZone: vn) == nil)
        #expect(notificationItem(dto("payment_claim_created", ["claimId": s("c")]), timeZone: vn) == nil)
        #expect(notificationItem(dto("payment_claim_created", ["invoiceId": s("i")]), timeZone: vn) == nil)
    }

    @Test func pageDecodingSkipsBrokenItems() throws {
        let json = """
        {"items":[
          {"id":"a","type":"payment_claim_created","createdAt":"2026-11-09T09:05:00+07:00","readAt":null,"payload":{"claimId":"c"},"urgency":"normal"},
          {"id":"b","createdAt":"2026-11-09T09:05:00+07:00"},
          {"id":"c","type":"schedule_changed","createdAt":"2026-11-09T09:00:00+07:00","readAt":"2026-11-09T09:30:00+07:00","payload":{"className":"Lý 8"},"deepLink":"x"}
        ],"nextCursor":"abc","unreadCount":3}
        """
        let page = try JSONDecoder().decode(NotificationsPageDTO.self, from: Data(json.utf8))
        #expect(page.items.map(\.id) == ["a", "c"])
        #expect(page.nextCursor == "abc")
        #expect(page.unreadCount == 3)
        #expect(page.items[1].readAt != nil)
    }

    private func item(_ id: String, _ at: String) -> NotificationItem {
        NotificationItem(id: id, title: id, subtitle: "", studentName: nil, createdAt: parseInstant(at)!, read: false)
    }

    @Test func groupsByDayWithTodayYesterdayAndDate() {
        let now = parseInstant("2026-11-09T12:00:00+07:00")!
        let days = groupByDay([
            item("a", "2026-11-09T11:00:00+07:00"), item("b", "2026-11-09T08:00:00+07:00"),
            item("c", "2026-11-08T23:30:00+07:00"),
            item("d", "2026-11-03T10:00:00+07:00"), item("e", "2026-11-03T09:00:00+07:00"),
        ], now: now, timeZone: vn)
        #expect(days.map(\.label) == [.today, .yesterday, .date("03/11/2026")])
        #expect(days.map { $0.items.map(\.id) } == [["a", "b"], ["c"], ["d", "e"]])
    }
}

@MainActor
struct NotificationsModelTests {
    private func pageDTO(_ ids: [String], next: String?, unread: Int) -> NotificationsPageDTO {
        NotificationsPageDTO(items: ids.map { dto("schedule_changed", ["className": s($0)], id: $0) }, nextCursor: next, unreadCount: unread)
    }

    @Test func pagesMarksReadAndReportsUnread() async {
        let source = FakeNotifications(pages: [nil: pageDTO(["a", "b"], next: "p2", unread: 3), "p2": pageDTO(["c"], next: nil, unread: 3)])
        let model = NotificationsModel(source: source, timeZone: vn)
        var reported: [Int] = []
        model.onUnreadChange = { reported.append($0) }
        await model.refresh()
        #expect(model.items.map(\.id) == ["a", "b"])
        await model.loadMoreIfLast("a") // không phải dòng cuối: không tải
        #expect(model.items.count == 2)
        await model.loadMoreIfLast("b")
        #expect(model.items.map(\.id) == ["a", "b", "c"])
        await model.markRead("b")
        #expect(model.items[1].read)
        #expect(model.unreadCount == 2)
        await model.markAllRead()
        let allRead = model.items.allSatisfy { $0.read }
        #expect(allRead)
        #expect(source.marked == [["b"], ["a", "c"]])
        #expect(reported.last == 0)
    }

    @Test func twoDevicesTwoRolesEachSeesItsOwnItemsAndCount() async {
        let server = TwoRoles()
        let teacher = NotificationsModel(source: server, timeZone: vn, membershipId: "gv")
        let parent = NotificationsModel(source: server, timeZone: vn, membershipId: "ph")
        await teacher.refresh()
        await parent.refresh()
        #expect(teacher.items.map(\.id) == ["gv1"])
        #expect(parent.items.map(\.id) == ["ph1"])
        await teacher.loadMoreIfLast("gv1")
        await parent.loadMoreIfLast("ph1")
        #expect(teacher.items.map(\.id) == ["gv1", "gv2"])
        #expect(parent.items.map(\.id) == ["ph1", "ph2"])
        await teacher.markRead("gv1")
        await parent.markAllRead()
        #expect(teacher.unreadCount == 1)
        #expect(parent.unreadCount == 0)
        #expect(server.read == ["gv1", "ph1", "ph2"])
        // Chạm push cũng tìm trong đúng vai trò.
        await teacher.openPushed("gv2")
        #expect(teacher.unreadCount == 0)
        #expect(server.asked == ["gv", "ph"])
    }

    @Test func revokedRoleReports404ToOnError() async {
        var errors: [APIError] = []
        let source = FakeNotifications(pages: [:])
        let err = APIError(kind: .http, status: 404, code: "NOT_FOUND")
        source.error = err
        let model = NotificationsModel(source: source, timeZone: vn, membershipId: "ph")
        model.onError = { errors.append($0) }
        await model.refresh()
        #expect(errors == [err])
    }

    @Test func notificationsAPISendsMembershipIdInQueryAndReadBody() async throws {
        struct ReadPayload: Decodable {
            let ids: [String]
            let membershipId: String?
        }
        let store = InMemoryTokenStore(Tokens(accessToken: "a", refreshToken: "r"))
        let server = MockServer { request in
            if request.url?.path == "/v1/notifications/read" {
                return Stub(json: #"{"updated":1,"unreadCount":0}"#)
            }
            return Stub(json: #"{"items":[],"nextCursor":null,"unreadCount":2}"#)
        }
        let api = NotificationsAPI(api: server.makeClient(tokenStore: store))
        _ = try await api.page(membershipId: "m2", cursor: "c1", limit: 30)
        _ = try await api.markRead(ids: ["n1"], membershipId: "m2")

        let pageURL = try #require(server.requests(to: "notifications").first?.url)
        let items = URLComponents(url: pageURL, resolvingAgainstBaseURL: false)?.queryItems ?? []
        #expect(items.first { $0.name == "membershipId" }?.value == "m2")
        #expect(items.first { $0.name == "cursor" }?.value == "c1")
        let readData = try #require(server.requests(to: "notifications/read").first?.bodyData)
        let readBody = try JSONDecoder().decode(ReadPayload.self, from: readData)
        #expect(readBody.membershipId == "m2")
        #expect(readBody.ids == ["n1"])
    }

    @Test func readAllAlsoSendsHiddenUnreadItems() async {
        let page = NotificationsPageDTO(items: [
            dto("schedule_changed", ["className": s("Lý 8")], read: true, id: "a"),
            dto("brand_new_type", [:], id: "x"),
        ], nextCursor: nil, unreadCount: 1)
        let source = FakeNotifications(pages: [nil: page])
        let model = NotificationsModel(source: source, timeZone: vn)
        await model.refresh()
        let ids = model.items.map { $0.id }
        #expect(ids == ["a"])
        #expect(model.hasUnread)
        await model.markAllRead()
        #expect(source.marked == [["x"]])
        #expect(model.unreadCount == 0)
        #expect(!model.hasUnread)
    }

    private func page(_ items: [NotificationDTO]) -> NotificationsPageDTO { NotificationsPageDTO(items: items, nextCursor: nil, unreadCount: items.count) }

    @Test func tappedClaimPushOpensItemOnFirstPageAndMarksRead() async {
        let source = FakeNotifications(pages: [nil: page([dto("subscription_activated", id: "1"), dto("payment_claim_created", claimPayload, id: "2")])])
        let model = NotificationsModel(source: source, timeZone: vn)
        // Lượt tải của màn đang chạy không được nuốt lần chạm push.
        async let screen: Void = model.refresh()
        async let push: Void = model.openPushed("2")
        _ = await (screen, push)
        #expect(model.open?.claim?.claimId == "c")
        #expect(source.marked == [["2"]])
        // Lượt tải khác xong trước khi màn kịp mở: không được làm mất.
        await model.refresh()
        #expect(model.open?.claim?.claimId == "c")
        model.opened()
        await model.refresh()
        #expect(model.open == nil)
    }

    @Test func pushNotFoundOrOfAnotherTypeStaysOnTheList() async {
        let source = FakeNotifications(pages: [nil: page([dto("payment_claim_rejected", claimPayload, id: "1")])])
        let model = NotificationsModel(source: source, timeZone: vn)
        for id in ["1", "cua-khong-gian-khac"] {
            await model.openPushed(id)
            #expect(model.open == nil)
        }
        // Tin tới trang đầu sau đó cũng không tự mở.
        source.pages = [nil: page([dto("payment_claim_created", claimPayload, id: "cua-khong-gian-khac")])]
        await model.refresh()
        #expect(model.open == nil)
        #expect(source.marked.isEmpty)
    }

    @Test func pushedAttendanceAndPeriodOpenTheirTargets() async {
        let source = FakeNotifications(pages: [nil: page([
            dto("student_absence_reported", ["studentName": s("An"), "sessionStartsAt": s("2026-11-16T17:30:00+07:00"), "sessionId": s("sess-1")], id: "a"),
            dto("billing_ready", ["periodMonth": s("2026-11-01"), "draftCount": n(1), "draftTotalAmount": n(0)], id: "b"),
        ])])
        let model = NotificationsModel(source: source, timeZone: vn)
        await model.openPushed("a")
        #expect(model.open?.attendance == "sess-1")
        model.opened()
        await model.openPushed("b")
        #expect(model.open?.period == PeriodTarget(periodId: nil))
    }

    @Test func pushWhileOfflineOpensAfterRetry() async {
        let source = FakeNotifications(pages: [:])
        let model = NotificationsModel(source: source, timeZone: vn)
        await model.openPushed("2")
        #expect(model.failed)
        source.pages = [nil: page([dto("payment_claim_created", claimPayload, id: "2")])]
        await model.refresh()
        #expect(model.open?.id == "2")
    }

    @Test func markAllChunksBy100() async {
        let ids = (0..<250).map { "i\($0)" }
        let source = FakeNotifications(pages: [nil: pageDTO(ids, next: nil, unread: 250)])
        let model = NotificationsModel(source: source, timeZone: vn)
        await model.refresh()
        await model.markAllRead()
        #expect(source.marked.map(\.count) == [100, 100, 50])
    }

    @Test func failedMarkRevertsRow() async {
        let source = FakeNotifications(pages: [nil: pageDTO(["a"], next: nil, unread: 1)])
        source.markFails = true
        let model = NotificationsModel(source: source, timeZone: vn)
        await model.refresh()
        await model.markRead("a")
        #expect(!model.items[0].read)
        #expect(model.unreadCount == 1)
        #expect(model.errorCount == 0, "Chạm một dòng: không báo gì, như Android")
        await model.markAllRead()
        #expect(model.errorCount == 1)
    }

    @Test func firstLoadFailureShowsFailed() async {
        let source = FakeNotifications(pages: [:])
        let model = NotificationsModel(source: source, timeZone: vn)
        await model.refresh()
        #expect(model.failed)
        #expect(!model.loading)
    }
}

/// Mỗi vai trò hai tin ở hai trang. Không gửi vai trò thì trả của `gv` (vai trò server lưu).
private final class TwoRoles: NotificationsDataSource, @unchecked Sendable {
    var read: Set<String> = []
    var asked: Set<String?> = []

    private func unread(_ m: String) -> Int { ["\(m)1", "\(m)2"].filter { !read.contains($0) }.count }

    func page(membershipId: String?, cursor: String?, limit: Int) async throws -> NotificationsPageDTO {
        asked.insert(membershipId)
        let m = membershipId ?? "gv"
        let id = cursor == nil ? "\(m)1" : "\(m)2"
        let item = m == "gv"
            ? dto("payment_claim_created", claimPayload, read: read.contains(id), id: id)
            : dto("schedule_changed", ["className": s("Toán")], read: read.contains(id), id: id)
        return NotificationsPageDTO(items: [item], nextCursor: cursor == nil ? "c2" : nil, unreadCount: unread(m))
    }

    func markRead(ids: [String], membershipId: String?) async throws -> Int {
        asked.insert(membershipId)
        let m = membershipId ?? "gv"
        let mine = ids.filter { $0.hasPrefix(m) }
        read.formUnion(mine)
        return unread(m)
    }
}

private final class FakeNotifications: NotificationsDataSource, @unchecked Sendable {
    var pages: [String?: NotificationsPageDTO]
    var error: APIError?
    var marked: [[String]] = []
    var markFails = false
    private var unread = 0

    init(pages: [String?: NotificationsPageDTO]) {
        self.pages = pages
        unread = pages[nil]?.unreadCount ?? 0
    }

    func page(membershipId: String?, cursor: String?, limit: Int) async throws -> NotificationsPageDTO {
        if let error { throw error }
        guard let page = pages[cursor] else { throw APIError(kind: .timeout) }
        return page
    }

    func markRead(ids: [String], membershipId: String?) async throws -> Int {
        if markFails { throw APIError(kind: .timeout) }
        marked.append(ids)
        unread = max(0, unread - ids.count)
        return unread
    }
}
