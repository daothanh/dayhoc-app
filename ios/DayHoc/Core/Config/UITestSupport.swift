import Foundation
import os
import UIKit

/// Hook tối thiểu cho UI test hermetic: đọc launch argument `-uiTestMode <mode>` để app khởi động
/// với máy chủ giả chạy trong tiến trình và token trong bộ nhớ, không gọi backend thật, không chạm Keychain.
/// Không có launch argument thì mọi thứ trả về `nil` và app chạy như bình thường.
enum UITestLaunch {
    enum Mode: String {
        case login
        case otpInvalid = "otp-invalid"
        case otpLocked = "otp-locked"
        /// Đã đăng nhập, chưa có vai trò nào.
        case rolePicker = "role-picker"
        /// Đã có hai vai trò Giáo viên (đang mở, xong onboarding) và Học sinh.
        case roleStudent = "role-student"
        case onboarding
        case onboardingStudents = "onboarding-students"
        case onboardingSchedule = "onboarding-schedule"
        /// Đã đăng nhập, xong onboarding, có sẵn ba lớp (thường, đã điểm danh, chỉ đọc) để kiểm thử quản lý lớp.
        case classes
        /// Đã đăng nhập, lớp Hóa 10 có buổi đang dạy hôm nay; máy chủ từ chối lô điểm danh `READONLY_PLAN_LIMIT`
        /// (lớp vừa thành chỉ đọc). `attendanceFailed`: cùng dữ liệu, máy chủ từ chối lô bằng lỗi khác (422).
        case attendanceReadOnly = "attendance-readonly"
        case attendanceFailed = "attendance-failed"
        /// Ghi chú từng học sinh (#18): máy chủ nhận lô và lưu ghi chú như máy chủ thật (mở lại T04 thấy đúng giá trị đã gửi).
        /// `attendanceLong`: lớp 40 học sinh tên dài, học sinh đầu có ghi chú dài.
        case attendanceNote = "attendance-note"
        case attendanceLong = "attendance-long"
        /// "Hoàn tác" (#17): cùng dữ liệu `attendanceNote` nhưng gửi lô luôn mất mạng, nên lô nằm lại outbox (lưu trên máy).
        case attendanceOffline = "attendance-offline"
        /// Như `attendanceOffline` nhưng đã gửi một lô thì danh sách học sinh lỗi 403: mở lại T04 (sau "Hoàn tác") không tải được.
        case attendanceUndoLoadFail = "attendance-undo-loadfail"
        /// Đã đăng nhập, vai trò Phụ huynh, chưa đồng ý điều khoản (mọi API `family` trả 403 `CONSENT_REQUIRED`); một con.
        case parent
        /// Như `parent` nhưng đã đồng ý điều khoản; có một buổi ngày mai để báo vắng (#22).
        case parentConsented = "parent-consented"
        /// Như `parentConsented` nhưng chưa có con tới khi nhập mã mời (`POST /invites/redeem-code`, #45).
        case parentInvite = "parent-invite"
        /// Giáo viên đã xong onboarding; kỳ 11/2026 đang soạn ba bản nháp, "Chốt & gửi" thành công (T10, T10b).
        case fees
        /// Như `fees` nhưng chưa có kỳ học phí nào (A30).
        case feesEmpty = "fees-empty"
        /// Chi tiết hóa đơn (T10a): "Học viên Một" bản nháp 7 buổi (giảm trừ được), "Học viên Hai" đã gửi chưa thu (hủy được).
        case feesInvoice = "fees-invoice"
        /// Hủy kèm hóa đơn thay thế (backend#239): kỳ 12/2026 có một hóa đơn 830.000 đ (phụ thu 30.000 đ) đã gửi; hủy có cờ sinh bản nháp 700.000 đ.
        /// Biến thể theo `scenario`.
        case feesReplacement = "fees-replacement"
        /// Hóa đơn thay thế trên T10: kỳ 12/2026 (hóa đơn 1.000.000 đ) và 11/2026; hóa đơn thay thế 50.000 đ của "Học viên Chi" còn nháp.
        /// Biến thể theo `scenario`.
        case feesReplacementList = "fees-replacement-list"
        /// Công nợ (T11, T11d): "Học viên Một" quá hạn 2 ngày với hóa đơn `i1` trả một phần, "Học viên Hai" chưa tới hạn. Biến thể theo `scenario`.
        case feesDebts = "fees-debts"
        /// Chốt từng hóa đơn và thiếu tài khoản nhận tiền (M18): kỳ 12/2026 đang soạn, 30 bản nháp 1.000.000 đ "Học viên 00"…"Học viên 29".
        /// Máy chủ so `expectedTotalAmount` với tổng hiện tại. Biến thể theo `scenario`.
        case feesIssue = "fees-issue"
        /// Báo chuyển khoản (T11c, T11b): xem `UITestClaims.swift`.
        case feesClaims = "fees-claims"
        /// Tổng quan thu chi (T12) và Khoản thu của tháng (T12b): xem `OverviewUITests`.
        case feesOverview = "fees-overview"
        /// Tuân thủ & thuế (T13) và Sổ doanh thu (T13b): xem `ComplianceUITests`.
        case compliance
        /// Tab Thêm và xóa tài khoản (APP-2). Mã `111111` sai (còn 4 lần), `999999` mất phản hồi hai lần rồi gửi lại cùng khóa thì xóa,
        /// `888888` mất phản hồi rồi hết phiên, mã khác xóa ngay. Biến thể theo `scenario`.
        /// Tài khoản nhận tiền (T17): mã `111111` sai (còn 4 lần), `999999` mất phản hồi lần đầu rồi gửi lại cùng khóa thì lưu.
        case account
        /// Link mời phụ huynh (APP-5): xem `UITestInvites.swift`.
        case invite
        /// Sửa hồ sơ học sinh, nhắc nợ từng em, mời phụ huynh cả lớp (Đợt 2 phần A): xem `UITestStudents.swift`.
        case students
    }

    /// `-uiTestScenario <tên>`: biến thể dữ liệu của một mode.
    /// `feesReplacement`: `refused` (đã có kỳ mới hơn), `draft` / `overdue` (dựng sẵn hóa đơn thay thế, hạn còn / đã qua),
    /// `blocked` (0 đ, không phát sinh), `covered` (0 đ, số dư trả đủ). `parentConsented`: `paid-zero`, `void`, `no-bank-name`, `partial` (hóa đơn P03; `partial`: mở lần đầu chưa trả, từ lần hai đã trả 500.000 đ), `children-<n>` (n con).
    /// `parentConsented`: `away` (hai con: một đã nghỉ, một tạm nghỉ). `feesInvoice`: `unresolved` (bản nháp có chênh lệch chưa tính được).
    /// `attendanceNote`: `follow-up-hand` / `follow-up-later` (An lệch 200.000 đ: hết kỳ sau / trừ tháng 12), `follow-up-gone` (Bình không còn trong lớp),
    /// `parent-reported` (phụ huynh của An báo vắng lý do `sick`, có ghi chú), `follow-up-card` (Hôm nay có sẵn thẻ của lô gửi nền). `classes`: `import-returning` (dòng đầu của tệp là em đã nghỉ), `grades…` (sổ điểm, xem `UITestGrades.swift`).
    /// `offline-start` (`attendanceNote`, `parentConsented`): máy chủ giả không trả lời khi mất mạng (`-uiTestOffline`, tín hiệu `offline`), chỉ nhận một lô điểm danh.
    /// `parentConsented`: `family-grades…` (điểm của con, xem `UITestFamilyGrades.swift`).
    /// `feesReplacementList`: mặc định hóa đơn thay thế ở kỳ 11, `failed` (như trên, tải bản nháp kỳ 11 lỗi), `closed` (ở kỳ 12 đã chốt),
    /// `all` / `overdue` (ở kỳ 12 đang soạn, hạn còn / đã qua).
    /// `feesDebts`: `none` (không ai nợ), `flaky` (danh sách và công nợ học sinh mất mạng ở lần tải đầu), `refresh-failed` (danh sách mất mạng ở lần tải thứ hai).
    /// `feesIssue`, ghép bằng `+`, chỉ đổi "Học viên 00": `covered` (0 đ, số dư trả đủ), `adjusted` (0 đ, điều chỉnh kỳ trước, server cho chốt),
    /// `zero` (0 đ, không phát sinh), `replacement` (là hóa đơn thay thế), `overdue` (hạn đã qua), `changed` / `changed-zero` (số đổi thành 900.000 đ / 0 đ ngay trước lần chốt đầu),
    /// `new-total-failed` (kèm `changed`: tải số mới lỗi một lần), `lost` (lần chốt đầu mất phản hồi), `slow` (chốt mất 6 giây);
    /// chung cho cả kỳ: `no-payout` (chưa có tài khoản nhận tiền, thêm xong thì chốt được), `offline` (máy mất mạng).
    /// `feesDebts`, ghi thu: `record-lost` (lần ghi đầu vào sổ rồi mất phản hồi), `record-hang` (vào sổ rồi không bao giờ trả lời),
    /// `record-unsaved` (lần ghi đầu mất mà chưa vào sổ), `record-stale` (máy khác vừa thu 300.000 đ trước lần ghi đầu).
    /// `record-claim`: hóa đơn i1 chuyển sang chờ xác nhận khi test phát tín hiệu push.
    /// `dunning-fails` ("Học viên Một" học hai lớp, tắt nhắc nợ của lớp Lý 9 lỗi lần đầu).
    /// `account`: `classes` (còn 3 lớp), `classes-parent` (như trên, đang ở vai trò Phụ huynh), `new` (chưa có vai trò), `student`,
    /// `attendance-refused` / `attendance-cancelled` / `attendance-stalled` (một buổi chưa gửi: server từ chối / buổi đã hủy / đã hết lượt thử),
    /// `payout-two` (có hai tài khoản nhận tiền), `payout-push` (chạm push đúng lúc lệnh lưu mất phản hồi), `payout-failed` (danh sách tài khoản nhận tiền mất mạng ở hai lần tải đầu).
    static let scenario = argument("-uiTestScenario")

    /// Các biến thể ghép bằng `+` trong `scenario`.
    static var variants: Set<String> { Set((scenario ?? "").split(separator: "+").map(String.init)) }
    /// `-uiTestKeepData 1`: giữ CSDL và sổ của máy chủ giả từ lần chạy trước, để thử app bị tắt rồi mở lại.
    static let keepData = argument("-uiTestKeepData") != nil
    /// `-uiTestOffline 1`: mở app lúc mất mạng.
    static let startsOffline = argument("-uiTestOffline") != nil

    /// `nil` khi chạy app thật; bản Release không biên dịch máy chủ giả nên luôn `nil`.
    #if DEBUG
    static let mode: Mode? = parse()
    #else
    static let mode: Mode? = nil
    #endif

    private static func parse() -> Mode? {
        argument("-uiTestMode").flatMap(Mode.init)
    }

    private static func argument(_ name: String) -> String? {
        let args = ProcessInfo.processInfo.arguments
        guard let index = args.firstIndex(of: name), index + 1 < args.count else { return nil }
        return args[index + 1]
    }

    /// Ảnh biên lai giả thay PhotosPicker khi chạy UI test (#46b); `nil` ở app thật.
    @MainActor static var receipt: PickedFile? {
        #if DEBUG
        guard mode != nil else { return nil }
        let jpeg = UIGraphicsImageRenderer(size: CGSize(width: 8, height: 8)).jpegData(withCompressionQuality: 0.8) { _ in }
        return PickedFile(data: jpeg, mimeType: "image/jpeg", fileName: "IMG_0612.jpg")
        #else
        return nil
        #endif
    }

    /// Danh sách học sinh giả thay hộp chọn tệp (mode `classes`, scenario `import-returning`); `nil` ở app thật.
    static var studentFile: Data? {
        #if DEBUG
        mode == .classes && scenario == "import-returning" ? Data("Họ tên\nLê Chi\nTrần Bình".utf8) : nil
        #else
        nil
        #endif
    }

    /// Danh sách liên hệ giả thay bộ chọn danh bạ (mode `classes`, scenario `contacts`); `nil` ở app thật.
    static var contacts: [PickedContact]? {
        #if DEBUG
        guard mode == .classes, scenario == "contacts" else { return nil }
        return [
            PickedContact(name: "Lê Chi", phones: ["0912345678", "0987654321"]),
            PickedContact(name: "Trần Bình", phones: ["123"]),
            PickedContact(name: "Phạm Dũng", phones: []),
        ]
        #else
        nil
        #endif
    }

    /// Xóa trạng thái đã lưu trên máy (vai trò đang mở, học phí Trọn khóa đang chờ) để mỗi bài UI test
    /// khởi động sạch, không phụ thuộc bài chạy trước.
    static func resetPersistedState() {
        guard !keepData, let domain = Bundle.main.bundleIdentifier else { return }
        UserDefaults.standard.removePersistentDomain(forName: domain)
    }
}

#if DEBUG
/// Token trong bộ nhớ cho UI test: thay Keychain, an toàn về luồng.
final class UITestTokenStore: TokenStore, @unchecked Sendable {
    private let lock = NSLock()
    private var tokens: Tokens?

    init(_ tokens: Tokens? = nil) { self.tokens = tokens }

    func load() -> Tokens? { lock.withLock { tokens } }
    func save(_ tokens: Tokens) throws { lock.withLock { self.tokens = tokens } }
    func clear() { lock.withLock { tokens = nil } }
}

private struct UITestOffline: ConnectivityMonitor {
    let isOnline = false
    func updates() -> AsyncStream<Bool> { AsyncStream { $0.yield(false) } }
}

extension AppEnvironment {
    /// Môi trường cho UI test: `URLSession` dùng `UITestMockURLProtocol`, token trong bộ nhớ.
    /// Có phiên sẵn cho các màn cần đi qua cửa đăng nhập (chọn vai trò, onboarding).
    static func uiTest(mode: UITestLaunch.Mode) -> AppEnvironment {
        UITestBackend.shared.configure(for: mode)
        // Outbox điểm danh (CSDL của `LocalStore`) sạch mỗi lần chạy, như UserDefaults.
        for suffix in UITestLaunch.keepData ? [] : ["", "-wal", "-shm", "-journal"] {
            try? FileManager.default.removeItem(at: URL.applicationSupportDirectory.appending(path: "dayhoc_local.db" + suffix))
        }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [UITestMockURLProtocol.self]
        let tokenStore = UITestTokenStore()
        switch mode {
        case .rolePicker, .roleStudent, .onboarding, .onboardingStudents, .onboardingSchedule, .classes, .attendanceReadOnly, .attendanceFailed,
             .attendanceNote, .attendanceLong, .attendanceOffline, .attendanceUndoLoadFail, .parent, .parentConsented,
             .parentInvite, .fees, .feesEmpty, .feesInvoice, .feesReplacement, .feesReplacementList, .feesDebts, .feesIssue, .feesClaims, .feesOverview, .compliance, .account, .students:
            try? tokenStore.save(Tokens(accessToken: "ui-test-access", refreshToken: "ui-test-refresh"))
        case .invite where UITestLaunch.scenario != "login":
            try? tokenStore.save(Tokens(accessToken: "ui-test-access", refreshToken: "ui-test-refresh"))
        case .login, .otpInvalid, .otpLocked, .invite:
            break
        }
        let api = APIClient(
            baseURL: URL(string: "https://uitest.dayhoc.local/v1")!,
            session: URLSession(configuration: configuration),
            tokenStore: tokenStore,
            clientInfo: "teachhub-app/uitest (ios)"
        )
        let offline = mode == .feesIssue && UITestLaunch.variants.contains("offline")
        let env = AppEnvironment(api: api, tokenStore: tokenStore, connectivity: offline ? UITestOffline() : UITestConnectivity.shared)
        if UITestLaunch.scenario == "offline-start" { UITestConnectivity.shared.onReconnect { env.attendance.requestSync() } }
        if mode == .account, let kind = UITestLaunch.scenario, kind.hasPrefix("attendance-") {
            let stalled = kind == "attendance-stalled"
            let batch = OutboxBatch(
                idempotencyKey: "ui-test-batch", sessionId: "s1", owner: OutboxOwner(userId: "u1", tenantId: "t1"), deviceId: "d",
                deviceTime: "2026-12-01T17:45:00.000+07:00", mutations: [], markSessionTaught: true, createdAt: 1,
                attempts: stalled ? maxAttempts : 0, state: stalled ? .failed : .pending, errorCode: stalled ? "MAX_ATTEMPTS" : nil
            )
            Task { try? await env.attendance.store.enqueue(batch) }
        }
        let owner = OutboxOwner(userId: "u1", tenantId: "t1")
        if mode == .students, UITestLaunch.scenario == "change-waiting" {
            let batch = OutboxBatch(
                idempotencyKey: "ui-test-batch", sessionId: "x", owner: owner, deviceId: "d", deviceTime: "2026-12-27T17:45:00.000+07:00",
                mutations: [OutboxMutation(clientMutationId: "m1", studentId: "s1", status: "present", note: nil, clientUpdatedAt: "2026-12-27T17:45:00.000+07:00")],
                markSessionTaught: true, createdAt: 1, attempts: 0, state: .pending, errorCode: nil
            )
            let roster = SessionAttendanceDTO(sessionId: "x", classId: "c1", className: "Toán 9A", sessionDate: "2026-12-27", startsAt: "2026-12-27T17:30:00+07:00",
                                              sessionStatus: "planned", canEdit: true, items: [])
            Task {
                await env.attendance.store.put(roster, owner: owner)
                try? await env.attendance.store.enqueue(batch)
            }
        }
        if mode == .attendanceNote, UITestLaunch.scenario == "follow-up-card" {
            let item = AttendanceFollowUp(sessionId: "x", sessionDate: "2026-11-30", shifts: [
                FeeShift(studentId: "s1", name: "Lê Chi", amount: -200_000), FeeShift(studentId: "s2", name: "Trần Bình", amount: 150_000, month: "2026-12"),
            ])
            Task { _ = try? await env.attendance.followUps.add(owner, key: "ui-test-batch", item) }
        }
        return env
    }
}

/// Bài test phát thông báo Darwin đúng lúc cần: `vn.dayhoc.uitest.push` = chạm một push mở Thông báo, `vn.dayhoc.uitest.link` = link mời
/// tới lúc app đang mở (`XCUIApplication.open(_:)` khởi động lại app nên chỉ thử được lúc mở nguội).
@MainActor
enum UITestSignals {
    private static var openLink: (String) -> Void = { _ in }

    static func observe(openLink: @escaping (String) -> Void) {
        self.openLink = openLink
        if UITestGradeServer.on, UITestLaunch.keepData, UITestLaunch.variants.contains("push") {
            PushController.shared.tapped(opensNotifications: true, type: "payment_claim_created", notificationId: "khac")
        }
        let center = CFNotificationCenterGetDarwinNotifyCenter()
        CFNotificationCenterAddObserver(center, nil, { _, _, _, _, _ in
            Task { @MainActor in
                if UITestLaunch.scenario == "record-claim" { UITestBackend.shared.receiveDebtClaim() }
                PushController.shared.tapped(opensNotifications: true, type: "payment_claim_created", notificationId: "khac")
            }
        }, "vn.dayhoc.uitest.push" as CFString, nil, .deliverImmediately)
        CFNotificationCenterAddObserver(center, nil, { _, _, _, _, _ in
            Task { @MainActor in PushController.shared.tapped(opensNotifications: true, type: "payment_claim_created", notificationId: "n1") }
        }, "vn.dayhoc.uitest.push-claim" as CFString, nil, .deliverImmediately)
        CFNotificationCenterAddObserver(center, nil, { _, _, _, _, _ in
            Task { @MainActor in PushController.shared.tapped(opensNotifications: true, type: "student_absent", notificationId: "khac") }
        }, "vn.dayhoc.uitest.push-parent" as CFString, nil, .deliverImmediately)
        for id in UITestFamilyGrades.pushes {
            CFNotificationCenterAddObserver(center, nil, { _, _, name, _, _ in
                let id = (name?.rawValue as String?)?.split(separator: "-").last.map(String.init)
                Task { @MainActor in PushController.shared.tapped(opensNotifications: true, type: "grade_posted", notificationId: id) }
            }, "vn.dayhoc.uitest.push-grade-\(id)" as CFString, nil, .deliverImmediately)
        }
        CFNotificationCenterAddObserver(center, nil, { _, _, _, _, _ in
            Task { @MainActor in UITestSignals.openLink("https://dayhoc.app/i/#t=UITEST-ma-gia-khong-dung-duoc") }
        }, "vn.dayhoc.uitest.link" as CFString, nil, .deliverImmediately)
        CFNotificationCenterAddObserver(center, nil, { _, _, _, _, _ in
            UITestBackend.shared.releaseHeld()
        }, "vn.dayhoc.uitest.release" as CFString, nil, .deliverImmediately)
        CFNotificationCenterAddObserver(center, nil, { _, _, _, _, _ in
            UITestBackend.shared.expireSession()
        }, "vn.dayhoc.uitest.expire" as CFString, nil, .deliverImmediately)
        CFNotificationCenterAddObserver(center, nil, { _, _, _, _, _ in
            UITestConnectivity.shared.set(false)
        }, "vn.dayhoc.uitest.offline" as CFString, nil, .deliverImmediately)
        CFNotificationCenterAddObserver(center, nil, { _, _, _, _, _ in
            UITestConnectivity.shared.set(true)
        }, "vn.dayhoc.uitest.online" as CFString, nil, .deliverImmediately)
    }
}

/// Mạng của máy theo tín hiệu `offline` / `online`: chỉ đổi điều app biết về mạng, máy chủ giả vẫn trả lời.
final class UITestConnectivity: ConnectivityMonitor {
    static let shared = UITestConnectivity()
    private let changes = Broadcaster<Bool>(replayLast: true, buffer: 1)
    private let online = OSAllocatedUnfairLock(initialState: !UITestLaunch.startsOffline)
    private let reconnected = OSAllocatedUnfairLock<@Sendable () -> Void>(initialState: {})

    init() { changes.send(isOnline) }

    func onReconnect(_ action: @escaping @Sendable () -> Void) { reconnected.withLock { $0 = action } }

    var isOnline: Bool { online.withLock { $0 } }
    func updates() -> AsyncStream<Bool> { changes.stream() }
    func set(_ on: Bool) {
        online.withLock { $0 = on }
        changes.send(on)
        if on { reconnected.withLock { $0 }() }
    }
}

/// Chặn mọi request của app khi chạy UI test và trả phản hồi giả từ `UITestBackend`.
final class UITestMockURLProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    private var stub = UITestStub.noContent

    override func stopLoading() { NSObject.cancelPreviousPerformRequests(withTarget: self) }

    override func startLoading() {
        stub = UITestBackend.shared.respond(to: request, mode: UITestLaunch.mode ?? .login)
        if stub.delay > 0 { perform(#selector(deliver), with: nil, afterDelay: stub.delay) } else { deliver() }
    }

    @objc private func deliver() {
        if stub.held, !UITestBackend.shared.released { return perform(#selector(deliver), with: nil, afterDelay: 0.1) }
        if stub.status == UITestStub.offline.status {
            client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
            return
        }
        if stub.status == UITestStub.lost.status {
            client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost))
            return
        }
        let url = request.url ?? URL(string: "https://uitest.dayhoc.local")!
        let response = HTTPURLResponse(url: url, statusCode: stub.status, httpVersion: nil, headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: stub.data ?? Data(stub.json.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

/// Phản hồi giả.
struct UITestStub: Sendable {
    var status: Int
    var json = ""
    /// Thay `json` khi phản hồi là tệp.
    var data: Data?
    /// Giây chờ trước khi trả lời, không chặn request khác.
    var delay: TimeInterval = 0
    /// Chưa trả lời tới khi có tín hiệu `release` (`UITestSignals`).
    var held = false

    static let noContent = UITestStub(status: 204)
    /// Mất mạng: request lỗi `URLError.notConnectedToInternet`, không có phản hồi.
    static let offline = UITestStub(status: -1)
    /// Đứt giữa chừng: server có thể đã nhận lệnh.
    static let lost = UITestStub(status: -2)

    static func ok(_ json: String) -> UITestStub { UITestStub(status: 200, json: json) }

    static func created(_ json: String) -> UITestStub { UITestStub(status: 201, json: json) }

    static func error(_ status: Int, _ code: String, retryAfterSec: Int? = nil, attemptsLeft: Int? = nil) -> UITestStub {
        let details = retryAfterSec.map { #","details":{"retryAfterSec":\#($0)}"# }
            ?? attemptsLeft.map { #","details":{"attemptsLeft":\#($0)}"# } ?? ""
        return UITestStub(status: status, json: #"{"code":"\#(code)","message":"","requestId":"ui-test"\#(details)}"#)
    }
}

/// Máy chủ giả trong tiến trình app cho UI test. Trạng thái onboarding tiến theo từng bước
/// giống backend thật để một bài test có thể đi hết 3 bước. Mode `classes` giữ ba lớp đủ trường (chi tiết, roster)
/// và áp dụng thật các lệnh sửa, đổi lịch, lưu trữ để màn hiện đúng kết quả sau khi lưu.
final class UITestBackend: @unchecked Sendable {
    static let shared = UITestBackend()

    private static let order = ["create_class", "add_students", "set_schedule"]
    private static let oneClass = #"{"id":"c1","name":"Toán 9A","startDate":"2026-11-23"}"#
    private static let userJSON = #"{"id":"u1","email":"co.lan@example.com","displayName":"Cô Lan","permissions":[]}"#

    private let lock = NSLock()
    private var onboardingCurrent: String? = "create_class"
    private var classes: [String] = []
    /// Mode `classes`: chi tiết lớp (thêm khóa `status` active/archived) và roster theo lớp, dạng JSON object.
    private var managed: [[String: Any]] = []
    private var rosters: [String: [[String: Any]]] = [:]
    /// Mode điểm danh: giờ buổi hôm nay (đặt lúc khởi động) và lớp đã bị máy chủ khóa chỉ đọc chưa.
    private var sessionStart = Date()
    private var classLocked = false
    /// Mode `attendanceNote`: dòng điểm danh đã ghi theo học sinh (`status`, `note` đúng như body gửi lên).
    private var recorded: [String: [String: Any]] = [:]
    /// Đã gửi một lô điểm danh (mode `attendanceUndoLoadFail`).
    private var attendanceSent = false
    /// Mode `parent`: đã gọi `POST /consents` chưa.
    private var parentConsented = false
    /// Mode `parent*`: báo vắng đang hiệu lực (JSON object).
    private var parentAbsences: [[String: Any]] = []
    /// Mode `parentInvite`: đã nhận lời mời chưa (chưa thì danh sách con rỗng).
    private var parentLinked = true
    /// Mode `parent*`: đã báo chuyển khoản hóa đơn inv1 chưa (#46b; rồi thì hóa đơn chờ xác nhận).
    private var parentClaimed = false
    private var parentInvoiceLoads = 0
    /// Mode `fees`: đã "Chốt & gửi" chưa (rồi thì kỳ `closed`, hóa đơn `issued`).
    private var feesIssued = false
    /// Mode `feesInvoice`: hóa đơn theo id (JSON object), điều chỉnh / hủy đổi luôn danh sách.
    private var feesInvoices: [String: [String: Any]] = [:]
    /// Mode `feesInvoice`: giảm trừ 503 đ lần đầu trả 503, lần sau thành công (ca lỗi lưu trong sheet).
    private var feesAdjustFailed = false
    /// Số lần tải Công nợ theo đường dẫn, để dựng lỗi ở một lần nhất định (`scenario`).
    private var debtCalls: [String: Int] = [:]
    /// Lý do đã hủy khoản thu p1 (`nil` = chưa hủy), và đã nhắc tay hóa đơn i1 chưa.
    private var debtVoidReason: String?
    private var debtReminded = false
    private var debtClaimed = false
    /// Khoản thu app vừa ghi (khóa, số tiền, hình thức, ngày), mới nhất trước; sống qua lần mở lại khi có `-uiTestKeepData`.
    private var debtRecorded: [[String: String]] {
        get { UserDefaults.standard.array(forKey: "uitest.recorded") as? [[String: String]] ?? [] }
        set { UserDefaults.standard.set(newValue, forKey: "uitest.recorded") }
    }
    /// `dunning-fails`: nhắc nợ theo ghi danh của "Học viên Một".
    private var debtDunning: [String: Bool] = [:]
    /// Mode `feesClaims`.
    private var claims = UITestClaimServer()
    /// Mode `invite`.
    private var invites = UITestInviteServer()
    /// Mode `students`.
    private var students = UITestStudentServer()
    /// Mode `account`: số lần tải vai trò (lần hai trở đi = màn xóa tài khoản đã mở), khóa của các lần `DELETE /me`, số lần gửi điểm danh từ lúc đó.
    private var roleLoads = 0
    private var deleteKeys: [String] = []
    private var accountSyncs = 0
    /// Mode `account`: tài khoản nhận tiền (chính đứng đầu), khóa của lệnh mất phản hồi, số lần tải.
    private var payouts: [[String: Any]] = []
    private var payoutLostKey: String?
    private var payoutLoads = 0
    /// T18, T19 theo đường dẫn; `PUT` thay cả bản.
    private var tenantSettings: [String: [String: Any]] = [
        "/v1/tenant/settings/dunning": ["enabled": true, "offsetsDays": [-1, 3]],
        "/v1/tenant/settings/quiet-hours": ["start": "21:30", "end": "07:00"],
    ]
    /// Mode `feesIssue`: khóa của lệnh chốt mất phản hồi, các khóa server đã từ chối hẳn.
    private var issueLostKey: String?
    private var issueRefusedKeys: Set<String> = []
    /// Mode `compliance`: trạng thái checklist và số giấy chứng nhận đã lưu.
    private var complianceStatus: [String: String] = [:]
    private var complianceNumber: String?

    /// Kịch bản `plan`: đã bật dùng thử.
    private var trialOn = false
    private static let trialPlan = #"{"plan":{"code":"pro","status":"trialing","currentPeriodEnd":"2027-01-10T17:30:00Z","daysLeft":14},"limits":{},"usage":{"activeClasses":3,"activeStudents":20}}"#

    /// Theo tín hiệu của `UITestSignals`.
    private var heldReleased = false
    private var expired = false
    var released: Bool { lock.withLock { heldReleased } }
    func releaseHeld() { lock.withLock { heldReleased = true } }
    func expireSession() { lock.withLock { expired = true } }
    func receiveDebtClaim() { lock.withLock { debtClaimed = true } }

    /// Đặt trạng thái ban đầu theo kịch bản được chọn qua launch argument.
    func configure(for mode: UITestLaunch.Mode) {
        lock.withLock {
            managed = []
            rosters = [:]
            sessionStart = Date().addingTimeInterval(-60)
            classLocked = false
            recorded = [:]
            attendanceSent = false
            parentConsented = mode == .parentConsented || mode == .parentInvite || UITestLaunch.scenario == "two-roles"
            parentLinked = mode != .parentInvite
            parentAbsences = []
            parentClaimed = false
            parentInvoiceLoads = 0
            feesIssued = false
            feesInvoices = switch mode {
            case .feesReplacement: Self.seedReplacement()
            case .feesReplacementList: Self.seedReplacementList()
            case .feesIssue: Self.seedIssue()
            default: Self.seedInvoices()
            }
            if mode == .feesInvoice, UITestLaunch.scenario == "unresolved" {
                feesInvoices["i0"]?["unresolvedAdjustments"] = [["month": "2026-10", "className": "Toán 9A", "sessionDates": ["2026-10-05", "2026-10-07"]]]
            }
            feesAdjustFailed = false
            debtCalls = [:]
            debtVoidReason = nil
            debtReminded = false
            debtClaimed = false
            claims = UITestClaimServer()
            invites = UITestInviteServer()
            students = UITestStudentServer()
            debtDunning = ["e1": true, "e2": true]
            (roleLoads, deleteKeys, accountSyncs) = (0, [], 0)
            (payouts, payoutLostKey, payoutLoads) = ([], nil, 0)
            (issueLostKey, issueRefusedKeys) = (nil, [])
            (complianceStatus, complianceNumber) = ([:], nil)
            if UITestLaunch.scenario == "payout-two" {
                payouts = [
                    ["id": "a1", "bankBin": "970436", "accountNoMasked": "******6789", "accountName": "NGUYEN THI LAN", "isPrimary": true],
                    ["id": "a2", "bankBin": "970407", "accountNoMasked": "******1111", "accountName": "LE LAN", "isPrimary": false],
                ]
            }
            switch mode {
            case .roleStudent, .invite, .students:
                onboardingCurrent = nil
                classes = []
            case .onboardingStudents:
                onboardingCurrent = "add_students"
                classes = [Self.oneClass]
            case .onboardingSchedule:
                onboardingCurrent = "set_schedule"
                classes = [Self.oneClass]
            case .fees, .feesEmpty, .feesInvoice, .feesReplacement, .feesReplacementList, .feesDebts, .feesIssue, .feesClaims, .feesOverview, .compliance:
                onboardingCurrent = nil
                classes = []
            case .account:
                onboardingCurrent = nil
                classes = []
                if UITestLaunch.scenario?.hasPrefix("classes") == true || UITestLaunch.scenario == "plan" { (managed, rosters) = Self.seedClasses() }
            case .classes, .attendanceReadOnly, .attendanceFailed, .attendanceNote, .attendanceLong, .attendanceOffline, .attendanceUndoLoadFail:
                onboardingCurrent = nil
                classes = []
                (managed, rosters) = Self.seedClasses()
            case .parentConsented:
                onboardingCurrent = nil
                classes = []
            default:
                onboardingCurrent = "create_class"
                classes = []
            }
        }
    }

    func respond(to request: URLRequest, mode: UITestLaunch.Mode) -> UITestStub {
        let method = request.httpMethod ?? "GET"
        let path = request.url?.path ?? ""
        if UITestLaunch.scenario == "offline-start" || UITestGradeServer.on || UITestFamilyGrades.on, !UITestConnectivity.shared.isOnline { return .offline }
        if request.value(forHTTPHeaderField: "Authorization") != nil || path == "/v1/auth/refresh", lock.withLock({ expired }) {
            return .error(401, "UNAUTHENTICATED")
        }
        if UITestFamilyGrades.on, let stub = UITestFamilyGrades.respond(method, path, query: request.url?.query, released: released) { return stub }
        if mode == .feesClaims, let stub = lock.withLock({ claims.respond(method, path, request) }) { return stub }
        if mode == .classes, UITestGradeServer.on, let stub = lock.withLock({ UITestGradeServer().respond(method, path, request) }) { return stub }
        if [.feesDebts, .classes].contains(mode), let stub = lock.withLock({ debtsRoute(method, path, request) }) { return stub }
        // "Mở Công nợ" sau khi lưu điểm danh.
        if mode == .attendanceNote, UITestLaunch.scenario != nil, method == "GET", path.hasPrefix("/v1/receivables"),
           let stub = lock.withLock({ debtsRoute(method, path, request) }) { return stub }
        if mode == .invite, let stub = lock.withLock({ invites.respond(method, path, request) }) { return stub }
        if mode == .students, let stub = lock.withLock({ students.respond(method, path, request) }) { return stub }
        if mode == .account, let stub = lock.withLock({ accountRoute(method, path, request) }) { return stub }
        if mode == .classes, let stub = lock.withLock({ classRoute(method, path, request) }) { return stub }
        if [.parent, .parentConsented, .parentInvite].contains(mode) || UITestLaunch.scenario == "two-roles", let stub = lock.withLock({ parentRoute(method, path, request) }) { return stub }
        if mode == .feesReplacement, let stub = lock.withLock({ replacementRoute(method, path, request) }) { return stub }
        if mode == .feesReplacementList, let stub = lock.withLock({ replacementListRoute(method, path, request) }) { return stub }
        if mode == .feesIssue, let stub = lock.withLock({ issueRoute(method, path, request) }) { return stub }
        if mode == .feesInvoice, let stub = lock.withLock({ feesInvoiceRoute(method, path, request) }) { return stub }
        if [.fees, .feesEmpty].contains(mode), let stub = lock.withLock({ feesRoute(method, path, mode) }) { return stub }
        if mode == .feesOverview, let stub = lock.withLock({ reportsRoute(method, path, request) }) { return stub }
        if mode == .compliance, let stub = lock.withLock({ complianceRoute(method, path, request) }) { return stub }
        if [.attendanceReadOnly, .attendanceFailed, .attendanceNote, .attendanceLong, .attendanceOffline, .attendanceUndoLoadFail].contains(mode),
           let stub = lock.withLock({ attendanceRoute(method, path, request, mode) }) { return stub }
        switch (method, path) {
        case (_, "/v1/app-config"):
            return .ok(#"{"minSupportedVersion":{"android":"0.0.0","ios":"0.0.0"}}"#)
        case (_, "/v1/me/memberships"):
            return .ok(memberships(for: mode))
        case ("POST", "/v1/auth/otp/send"):
            return .noContent
        case ("POST", "/v1/auth/login"):
            return login(for: mode)
        case ("GET", "/v1/auth/me"):
            return .ok(Self.userJSON)
        case ("GET", "/v1/onboarding"):
            return .ok(lock.withLock { Self.onboarding(current: onboardingCurrent) })
        case ("PATCH", let p) where p.hasPrefix("/v1/onboarding/steps/"):
            let next = Self.nextStep(after: String(p.dropFirst("/v1/onboarding/steps/".count)))
            lock.withLock { onboardingCurrent = next }
            return .ok(Self.onboarding(current: next))
        case ("GET", "/v1/classes"):
            return .ok(lock.withLock { #"{"items":[\#(classes.joined(separator: ","))]}"# })
        case ("POST", "/v1/classes"):
            return lock.withLock {
                if classes.isEmpty { classes = [Self.oneClass] }
                return .created(Self.oneClass)
            }
        case ("POST", let p) where p.hasSuffix("/enrollments"):
            return UITestStub(status: 201, json: #"{"joinedOn":"2026-01-01"}"#)
        case ("PUT", let p) where p.hasSuffix("/schedule-rules"):
            return .noContent
        case ("PATCH", let p) where p.hasPrefix("/v1/classes/"):
            return .ok(Self.oneClass)
        case ("GET", "/v1/students"):
            return .ok(#"{"items":[]}"#)
        case ("POST", "/v1/students"):
            return .created(#"{"id":"s1","fullName":"Nguyễn Văn Nam","guardians":[]}"#)
        case ("GET", "/v1/sessions"), ("GET", "/v1/receivables"), ("GET", "/v1/notifications"):
            return .ok(#"{"items":[]}"#)
        case ("GET", "/v1/payment-claims"):
            return .ok(#"{"items":[],"total":0}"#)
        default:
            return .ok("{}")
        }
    }

    // MARK: - Tab Thêm, xóa tài khoản (mode `account`)

    /// Gọi trong `lock`.
    private func accountRoute(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        let scenario = UITestLaunch.scenario ?? ""
        switch (method, path) {
        case ("GET", "/v1/me/memberships"):
            roleLoads += 1
            let teacher = #"{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1","timezone":"Asia/Ho_Chi_Minh"}"#
            let parent = #"{"id":"m2","role":"parent","label":"Phụ huynh của Nam"}"#
            let (items, last) = switch scenario {
            case "new": ("", "null")
            case "student": (#"{"id":"m3","role":"student","label":"Học sinh"}"#, #""m3""#)
            case "classes-parent": (teacher + "," + parent, #""m2""#)
            default: (teacher, #""m1""#)
            }
            return .ok(#"{"items":[\#(items)],"lastMembershipId":\#(last)}"#)
        case ("GET", "/v1/plan-usage"):
            if scenario == "plan" {
                if trialOn { return .ok(Self.trialPlan) }
                return .ok(#"{"plan":{"code":"free","status":"free","trialAvailable":true},"limits":{"maxActiveClasses":3,"maxActiveStudents":20},"usage":{"activeClasses":3,"activeStudents":20}}"#)
            }
            return .ok(#"{"plan":{"code":"pro","status":"trialing","currentPeriodEnd":"2026-12-31T17:30:00Z","daysLeft":6}}"#)
        case ("POST", "/v1/subscription/trial"):
            trialOn = true
            return .ok(Self.trialPlan)
        case ("GET", "/v1/notifications") where scenario == "plan":
            return .ok(#"{"items":[{"id":"n1","type":"subscription_expiring","payload":{"offsetDays":7},"createdAt":"2026-12-22T03:00:00Z"}]}"#)
        case ("GET", "/v1/classes"):
            return classRoute(method, path, request)
        // Đủ 3 lớp của gói Miễn phí: chỉ tạo được khi đã bật dùng thử.
        case ("POST", "/v1/classes") where scenario == "plan":
            guard trialOn else {
                return UITestStub(status: 402, json: #"{"code":"PLAN_LIMIT_EXCEEDED","message":"","requestId":"ui-test","details":{"limit":3,"current":3,"attempted":1}}"#)
            }
            let created = Self.body(of: request).merging(["status": "active", "warnings": [Any]()]) { $1 }
            managed.append(created)
            return .created(Self.json(created))
        case (_, let p) where scenario == "plan" && p.hasPrefix("/v1/classes/"):
            return classRoute(method, path, request)
        case ("POST", "/v1/auth/otp/send"):
            return ["delete_account", "payout_account"].contains(Self.body(of: request)["purpose"] as? String) ? .noContent : .error(422, "VALIDATION_FAILED")
        case ("GET", let p) where tenantSettings[p] != nil:
            return .ok(Self.json(tenantSettings[p]!))
        case ("PUT", let p) where tenantSettings[p] != nil:
            tenantSettings[p] = Self.body(of: request)
            return .ok(Self.json(tenantSettings[p]!))
        case ("GET", "/v1/tenant/settings/dunning/preview"):
            return .ok(#"{"title":"Nhắc học phí tháng 12","body":"Học phí của em Nam đã quá hạn."}"#)
        case ("GET", "/v1/banks"):
            return .ok(Self.banks)
        case ("GET", "/v1/payout-accounts"):
            payoutLoads += 1
            return scenario == "payout-failed" && payoutLoads <= 2 ? .offline : .ok(Self.json(["items": payouts]))
        case (_, let p) where p.hasPrefix("/v1/payout-accounts"):
            return payoutWrite(method, String(p.dropFirst("/v1/payout-accounts/".count)), request)
        case ("POST", "/v1/attendance/sync"):
            guard roleLoads > 1 else { return .offline }
            accountSyncs += 1
            switch scenario {
            case "attendance-refused": return .error(422, "VALIDATION_FAILED")
            case "attendance-cancelled": return .error(409, "SESSION_CANCELLED")
            default: return accountSyncs == 1 ? .error(500, "INTERNAL") : .ok(#"{"sessionId":"s1","sessionStatus":"taught","results":[],"parentsToNotify":0}"#)
            }
        case ("POST", "/v1/auth/refresh"):
            return .error(401, "UNAUTHENTICATED")
        case ("DELETE", "/v1/me"):
            let otp = Self.body(of: request)["otp"] as? String
            if otp == "111111" { return .error(401, "OTP_INVALID", attemptsLeft: 4) }
            guard otp == "999999" || otp == "888888" else { return .noContent }
            deleteKeys.append(request.value(forHTTPHeaderField: "Idempotency-Key") ?? "")
            if deleteKeys.count <= 2 { return .lost }
            if otp == "888888" { return .error(401, "TOKEN_EXPIRED") }
            return Set(deleteKeys).count == 1 ? .noContent : .error(409, "IDEMPOTENCY_KEY_REUSED")
        case ("GET", let p) where p.hasPrefix("/v1/family/"):
            return .error(403, "CONSENT_REQUIRED")
        default:
            return nil
        }
    }

    private static let banks = #"""
        {"items":[{"bin":"970436","shortName":"Vietcombank","name":"Ngân hàng TMCP Ngoại Thương Việt Nam","transferSupported":true},
        {"bin":"970407","shortName":"Techcombank","name":"Ngân hàng TMCP Kỹ Thương Việt Nam","transferSupported":true},
        {"bin":"970400","shortName":"Saigonbank","name":"Ngân hàng không nhận VietQR","transferSupported":false}]}
        """#

    /// Đổi danh sách như server: tài khoản đầu tiên thành chính, xóa tài khoản chính thì cái cũ nhất còn lại lên thay.
    private func payoutWrite(_ method: String, _ id: String, _ request: URLRequest) -> UITestStub {
        let body = Self.body(of: request)
        let key = request.value(forHTTPHeaderField: "Idempotency-Key")
        if body["otpCode"] as? String == "111111" { return .error(401, "OTP_INVALID", attemptsLeft: 4) }
        if body["otpCode"] as? String == "999999" {
            guard let lost = payoutLostKey else {
                payoutLostKey = key
                if UITestLaunch.scenario == "payout-push" {
                    // Sau khi màn đã báo chưa rõ kết quả.
                    Task { @MainActor in
                        try? await Task.sleep(for: .seconds(2))
                        PushController.shared.tapped(opensNotifications: true)
                    }
                }
                return .lost
            }
            if lost != key { return .error(401, "OTP_INVALID") }
        }
        switch method {
        case "POST":
            payouts.append([
                "id": body["id"] ?? "", "bankBin": body["bankBin"] ?? "", "accountName": body["accountName"] ?? "",
                "accountNoMasked": "******" + (body["accountNo"] as? String ?? "").suffix(4), "isPrimary": payouts.isEmpty,
            ])
            return .created("{}")
        case "DELETE":
            payouts.removeAll { $0["id"] as? String == id }
            for i in payouts.indices { payouts[i]["isPrimary"] = i == 0 }
            return .noContent
        default:
            guard let i = payouts.firstIndex(where: { $0["id"] as? String == id }) else { return .error(404, "NOT_FOUND") }
            if let name = body["accountName"] { payouts[i]["accountName"] = name }
            if let bin = body["bankBin"] { payouts[i]["bankBin"] = bin }
            if let no = body["accountNo"] as? String { payouts[i]["accountNoMasked"] = "******" + no.suffix(4) }
            if body["isPrimary"] != nil {
                let account = payouts.remove(at: i)
                payouts.insert(account, at: 0)
                for j in payouts.indices { payouts[j]["isPrimary"] = j == 0 }
            }
            return .ok("{}")
        }
    }

    // MARK: - Học phí giáo viên (mode `fees`)

    /// Kỳ 11/2026 với ba bản nháp tên giả; chốt xong thì kỳ `closed`, hóa đơn `issued`. `feesEmpty`: chưa có kỳ. Gọi trong `lock`.
    private func feesRoute(_ method: String, _ path: String, _ mode: UITestLaunch.Mode) -> UITestStub? {
        let (status, draft, issued, draftTotal, issuedTotal) = feesIssued ? ("closed", 0, 3, 0, 3_000_000) : ("drafting", 3, 0, 3_000_000, 0)
        let period = #""id":"p1","periodMonth":"2026-11-01","closeDate":"2026-11-30","dueDate":"2026-12-05","status":"\#(status)","draftCount":\#(draft),"issuedCount":\#(issued),"voidCount":0,"draftTotalAmount":\#(draftTotal),"issuedTotalAmount":\#(issuedTotal)"#
        switch (method, path) {
        case ("GET", "/v1/billing-periods"):
            if mode == .feesEmpty { return .ok(#"{"items":[],"total":0,"page":1,"pageSize":1}"#) }
            return .ok(#"{"items":[{\#(period)}],"total":1,"page":1,"pageSize":1}"#)
        case ("GET", "/v1/billing-periods/p1"):
            let st = feesIssued ? "issued" : "draft"
            let items = ["Học viên Một", "Học viên Hai", "Học viên Ba"].enumerated().map { i, name in
                #"{"id":"i\#(i)","code":null,"status":"\#(st)","studentId":"s\#(i)","studentName":"\#(name)","totalAmount":1000000,"hasOverride":false}"#
            }
            return .ok(#"{\#(period),"invoices":{"items":[\#(items.joined(separator: ","))],"total":3,"page":1,"pageSize":20}}"#)
        case ("POST", "/v1/billing-periods/p1/issue"):
            feesIssued = true
            return .ok(#"{"issuedCount":3,"skipped":[],"totalAmount":3000000,"invoices":[]}"#)
        default:
            return nil
        }
    }

    // MARK: - Tổng quan thu chi (mode `fees-overview`)

    /// "Bây giờ" ở server là 11/2026. Gọi trong `lock`.
    private func reportsRoute(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        guard method == "GET" else { return nil }
        let query = request.url.flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false)?.queryItems } ?? []
        func param(_ name: String) -> String? { query.first { $0.name == name }?.value }
        func collected(_ month: String) -> Int {
            switch month {
            case "2026-11": 65_600_000
            case "2026-10": 61_000_000
            default: 50_000_000 + (Int(month.suffix(2)) ?? 0) * 1_000_000
            }
        }
        let billed = 72_400_000
        switch path {
        case "/v1/reports/month-overview":
            let m = param("month") ?? "2026-11"
            return .ok(Self.json(["month": m, "billedAmount": billed, "collectedAmount": collected(m),
                                  "outstandingAmount": 9_150_000, "activeStudentCount": 46]))
        case "/v1/reports/revenue-by-class":
            let m = param("month") ?? "2026-11"
            return .ok(Self.json(["month": m, "items": [
                ["classId": "c1", "className": "Lớp Mẫu 1", "collectedAmount": 28_800_000, "attendancePercent": 90.5],
                ["classId": "c2", "className": "Lớp Mẫu 2", "archived": true, "collectedAmount": 36_000_000],
                ["collectedAmount": 800_000],
            ]]))
        case "/v1/reports/revenue-12m":
            let months = (0...11).reversed().map { i -> [String: Any] in
                let m = shiftMonth("2026-11", by: -i)
                return ["month": m, "collectedAmount": collected(m)]
            }
            return .ok(Self.json(["months": months]))
        case "/v1/reports/payments":
            let m = param("month") ?? "2026-11"
            let page = param("page").flatMap { Int($0) } ?? 1
            let pageSize = param("pageSize").flatMap { Int($0) } ?? 20
            let all = (1...23).map { i -> [String: Any] in
                ["id": "e\(i)", "kind": i == 2 ? "reversal" : "payment", "invoiceId": "i\(i)",
                 "invoiceCode": i == 3 ? NSNull() : String(format: "TH-MAU%03d", i),
                 "studentName": "Học viên \(i)", "method": i == 3 ? "momo" : (i % 2 == 0 ? "bank_transfer" : "cash"),
                 "entryDate": "2026-11-28", "amount": i == 2 ? -600_000 : 1_200_000]
            }
            let items = Array(all.dropFirst((page - 1) * pageSize).prefix(pageSize))
            return .ok(Self.json(["items": items, "total": all.count, "page": page, "totalAmount": collected(m)]))
        case "/v1/billing-periods":
            guard let m = param("month") else { return nil }
            return .ok(Self.json(["items": [
                ["id": "p-\(m)", "periodMonth": "\(m)-01", "closeDate": "\(m)-25", "dueDate": "\(m)-28", "status": "drafting",
                 "draftCount": 3, "issuedCount": 2, "voidCount": 0, "draftTotalAmount": 1_000_000, "issuedTotalAmount": 2_000_000],
            ], "total": 1, "page": 1, "pageSize": 1]))
        default:
            return nil
        }
    }

    // MARK: - Tuân thủ & thuế (mode `compliance`)

    /// "Bây giờ" ở server là 2026, lũy kế 412.350.000 đ gần ngưỡng 500 triệu. Gọi trong `lock`.
    private func complianceRoute(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        switch (method, path) {
        case ("GET", "/v1/plan-usage"):
            return .ok(#"{"plan":{"code":"free","status":"free"}}"#)
        case ("GET", "/v1/compliance/revenue-book"):
            let query = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems ?? []
            let year = query.first { $0.name == "year" }?.value.flatMap(Int.init) ?? 2026
            let total = year == 2026 ? 412_350_000 : 0
            let low: [String: Any] = ["thresholdAmount": 500_000_000, "warnAmount": 400_000_000, "progressPercent": year == 2026 ? 82.5 : 0.0, "status": year == 2026 ? "warning" : "below"]
            let high: [String: Any] = ["thresholdAmount": 1_000_000_000, "warnAmount": 800_000_000, "progressPercent": year == 2026 ? 41.2 : 0.0, "status": "below"]
            let alerts: [[String: Any]] = year == 2026 ? [["id": "low", "thresholdAmount": 500_000_000, "dismissedAt": NSNull()]] : []
            let entries: [[String: Any]] = year == 2026
                ? [["id": "e1", "kind": "reversal", "invoiceId": "i1", "invoiceCode": "HD-1", "studentName": "Học viên Một", "method": "cash", "entryDate": "\(year)-11-05", "amount": -600_000]]
                : []
            return .ok(Self.json([
                "year": year, "cumulativeAmount": total, "monthly": [Any](), "thresholds": [low, high], "alerts": alerts,
                "entries": ["items": entries, "total": entries.count, "page": 1, "pageSize": 1, "totalAmount": total],
            ]))
        case ("GET", "/v1/notifications"):
            return .ok(#"{"items":[{"id":"n1","type":"tax_threshold_alert","payload":{"fiscalYear":2026,"milestone":"400m"},"createdAt":"2026-12-22T03:00:00Z"}]}"#)
        case ("GET", "/v1/compliance/checklist"):
            return .ok(Self.json(["items": complianceChecklistItems()]))
        case ("PATCH", let p) where p.hasPrefix("/v1/compliance/checklist/"):
            let itemKey = String(p.dropFirst("/v1/compliance/checklist/".count))
            let body = Self.body(of: request)
            complianceStatus[itemKey] = body["status"] as? String ?? "todo"
            if itemKey == "registration_number", let data = body["data"] as? [String: Any] {
                complianceNumber = data["registrationNo"] as? String
            } else if itemKey == "registration_number" {
                complianceNumber = nil
            }
            return .ok(Self.json(["items": complianceChecklistItems()]))
        default:
            return nil
        }
    }

    private func complianceChecklistItems() -> [[String: Any]] {
        func item(_ key: String, _ title: String) -> [String: Any] {
            let data: Any
            if key == "registration_number", let no = complianceNumber {
                data = ["registrationNo": no]
            } else {
                data = NSNull()
            }
            return ["itemKey": key, "title": title, "description": "Mô tả", "status": complianceStatus[key] ?? "todo", "auto": false, "data": data]
        }
        return [item("business_registration", "Đăng ký hộ kinh doanh"), item("registration_number", "Lưu số giấy chứng nhận")]
    }

    // MARK: - Công nợ (mode `fees-debts`; `classes` dùng chung để mở từ hồ sơ học sinh)

    /// Gọi trong `lock`.
    private func debtsRoute(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        let scenario = UITestLaunch.scenario
        if method == "POST" { return debtWrite(path, request) }
        if method == "PUT", path.hasPrefix("/v1/enrollments/"), path.hasSuffix("/dunning") {
            debtCalls[path, default: 0] += 1
            let id = path.split(separator: "/")[2]
            if scenario == "dunning-fails", id == "e2", debtCalls[path] == 1 { return .error(500, "INTERNAL_ERROR") }
            debtDunning[String(id)] = Self.body(of: request)["enabled"] as? Bool
            return .ok("{}")
        }
        guard method == "GET" else { return nil }
        // `overpaid`: hóa đơn 1.000.000 đ, khoản thu 1.300.000 đ, nhắc tự động tắt; `overpaid-old`: thêm hóa đơn ngoài danh sách và không tải được.
        let overpaid = scenario?.hasPrefix("overpaid") == true
        let recorded = debtRecorded
        let paidAmount = (debtVoidReason == nil ? 200_000 : 0) + recorded.compactMap { Int($0["amount"] ?? "") }.reduce(0, +)
        let owed = 1_000_000 - paidAmount
        let day = { (offset: Int) in dayString(Date().addingTimeInterval(Double(offset) * 86_400), TimeZone(identifier: "Asia/Ho_Chi_Minh")!) }
        let query = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems ?? []
        func param(_ name: String) -> String? { query.first { $0.name == name }?.value }
        func fails(_ calls: [String: Int]) -> Bool { debtCalls[path] == calls[scenario ?? ""] }
        switch path {
        case "/v1/billing-periods" where UITestLaunch.mode == .feesDebts:
            return .ok(Self.json(["items": [["id": "p1", "periodMonth": "2026-11-01", "closeDate": "2026-11-30", "dueDate": day(-2), "status": "closed",
                                             "draftCount": 0, "issuedCount": 1, "voidCount": 0, "draftTotalAmount": 0, "issuedTotalAmount": 1_000_000]],
                                  "total": 1, "page": 1, "pageSize": 1]))
        case "/v1/billing-periods/p1" where UITestLaunch.mode == .feesDebts:
            return .ok(Self.json(["invoices": ["items": [["id": "i1", "code": "TH-i1", "status": paidAmount == 0 ? "issued" : "partially_paid", "studentId": "s1",
                                                          "studentName": "Học viên Một", "totalAmount": 1_000_000, "hasOverride": false]],
                                               "total": 1, "page": 1, "pageSize": 20]]))
        case "/v1/receivables":
            // Hôm nay chỉ lấy một dòng: không tính vào số lần tải.
            if param("pageSize") == "100" {
                debtCalls[path, default: 0] += 1
                if fails(["flaky": 1, "refresh-failed": 2]) { return .offline }
            }
            let one: [String: Any] = ["studentId": "s1", "studentName": "Học viên Một", "classNames": ["Toán 9A"], "outstandingAmount": owed,
                                      "oldestDueDate": day(-2), "overdueDays": 2, "agingBucket": "0-30"]
            let two: [String: Any] = ["studentId": "s2", "studentName": "Học viên Hai", "classNames": [String](), "outstandingAmount": 500_000,
                                      "oldestDueDate": day(5), "overdueDays": 0, "agingBucket": "0-30"]
            let all = scenario == "none" ? [] : [one, two]
            var items = param("overdue") == "true" ? all.filter { $0["overdueDays"] as? Int != 0 } : all
            if let bucket = param("agingBucket") { items = items.filter { $0["agingBucket"] as? String == bucket } }
            if param("sortField") == "studentName" { items.reverse() }
            let total = all.isEmpty ? 0 : owed + 500_000
            return .ok(Self.json([
                "items": items, "total": items.count, "page": 1, "pageSize": 100,
                "summary": [
                    "totalAmount": total,
                    "buckets": [["agingBucket": "0-30", "studentCount": all.count, "totalAmount": total],
                                ["agingBucket": "31-60", "studentCount": 0, "totalAmount": 0], ["agingBucket": "over-60", "studentCount": 0, "totalAmount": 0]],
                    "overdue": ["studentCount": all.isEmpty ? 0 : 1, "totalAmount": all.isEmpty ? 0 : owed],
                ],
            ]))
        case "/v1/receivables/s2":
            return .ok(Self.json([
                "studentId": "s2", "studentName": "Học viên Hai", "outstandingAmount": 500_000, "invoiceOutstandingAmount": 450_000,
                "ledgerBalanceAmount": 50_000, "oldestDueDate": day(5), "overdueDays": 0, "tenantDunningEnabled": true, "dunningEnabled": false,
                "enrollments": [Any](), "payments": [Any](), "reminders": [Any](),
                "invoices": [["id": "i2", "code": "TH-i2", "periodMonth": "2026-11-01", "status": "pending_confirmation", "totalAmount": 450_000,
                              "paidAmount": 0, "remainingAmount": 450_000, "dueDate": day(5)],
                             ["id": "i3", "code": "TH-i3", "periodMonth": "2026-10-01", "status": "paid", "totalAmount": 400_000,
                              "paidAmount": 400_000, "remainingAmount": 0, "dueDate": "2026-11-05"]],
            ]))
        case let p where p.hasPrefix("/v1/receivables/"):
            debtCalls[path, default: 0] += 1
            if fails(["flaky": 1]) { return .offline }
            let paid: [String: Any] = ["id": "p1", "invoiceId": "i1", "amount": overpaid ? 1_300_000 : 200_000, "method": "cash", "paidOn": "2026-12-01", "note": NSNull(),
                                       "recordedAt": "2026-12-01T09:00:00+07:00", 
                                       "voidedAt": debtVoidReason == nil ? NSNull() : "2026-12-03T09:00:00+07:00" as Any,
                                       "voidReason": debtVoidReason as Any? ?? NSNull(), "invoiceCode": "TH-i1"]
            let voided = paid.merging(["id": "p2", "amount": 50_000, "method": "bank_transfer", "voidedAt": "2026-12-02T09:00:00+07:00", "voidReason": "Ghi nhầm"]) { $1 }
            let auto: [String: Any] = ["invoiceId": "i1", "invoiceCode": "TH-i1", "offsetDays": 1, "scheduledFor": "2026-12-02T09:00:00+07:00", "status": "sent",
                                       "sentAt": NSNull(), "kind": "auto"]
            let manual = auto.merging(["offsetDays": 2, "scheduledFor": "2026-12-03T09:00:00+07:00", "kind": "manual"]) { $1 }
            let status = overpaid || owed == 0 ? "paid" : paidAmount == 0 ? "issued" : "partially_paid"
            let invoice: [String: Any] = [
                "id": "i1", "code": "TH-i1", "periodMonth": "2026-11-01", "totalAmount": 1_000_000, "dueDate": day(-2),
                "status": debtClaimed ? "pending_confirmation" : status,
                "paidAmount": overpaid ? 1_300_000 : paidAmount, "remainingAmount": overpaid ? 0 : owed,
            ]
            let classes = [("e1", "Toán 9A")] + (scenario == "dunning-fails" ? [("e2", "Lý 9")] : [])
            let enrollments = classes.map { id, name -> [String: Any] in
                ["enrollmentId": id, "classId": "c-\(id)", "className": name, "dunningEnabled": debtDunning[id] ?? true]
            }
            return .ok(Self.json([
                "studentId": "s1", "studentName": "Học viên Một", "outstandingAmount": overpaid ? 0 : owed, "invoiceOutstandingAmount": overpaid ? 0 : owed,
                "ledgerBalanceAmount": overpaid ? -300_000 : 0, "oldestDueDate": day(-2), "overdueDays": overpaid ? 0 : 2,
                "tenantDunningEnabled": !overpaid, "dunningEnabled": enrollments.contains { $0["dunningEnabled"] as? Bool == true },
                "enrollments": enrollments,
                "invoices": scenario == "overpaid-old" ? [] : [invoice],
                "payments": recorded.map { r in
                    paid.merging(["id": r["key"] ?? "", "amount": Int(r["amount"] ?? "") ?? 0, "method": r["method"] ?? "", "paidOn": r["paidOn"] ?? "",
                                  "voidedAt": NSNull(), "voidReason": NSNull()]) { $1 }
                } + [paid, voided],
                "reminders": debtReminded ? [manual, auto] : [auto],
            ]))
        case "/v1/invoices/i1" where scenario == "overpaid-old":
            return .offline
        case "/v1/invoices/i1":
            return Self.seedInvoices()["i1"].map {
                .ok(Self.json($0.merging(["code": "TH-i1", "status": "partially_paid", "studentId": "s1", "studentName": "Học viên Một", "totalAmount": 1_000_000,
                                          "paidAmount": 200_000, "remainingAmount": 800_000, "dueDate": day(-2)]) { $1 }))
            }
        case let p where p.hasPrefix("/v1/students/"):
            return .ok(Self.json(["id": "s1", "fullName": "Học viên Một", "status": "active",
                                  "guardians": [Any](), "enrollments": [Any](), "statusHistory": [Any](),
                                  "receivables": ["studentId": "s1", "studentName": "Học viên Một", "outstandingAmount": 800_000, "invoiceOutstandingAmount": 800_000,
                                                  "ledgerBalanceAmount": 0, "dunningEnabled": true]]))
        default:
            return nil
        }
    }

    // MARK: - Chi tiết hóa đơn giáo viên (mode `fees-invoice`)

    private static func seedInvoices() -> [String: [String: Any]] {
        func session(_ i: Int, _ cls: String) -> [String: Any] {
            let charged = i != 2
            return ["id": "s\(i)", "kind": "session", "description": "Buổi \(i)", "amount": charged ? 200_000 : 0, "charged": charged,
                    "notChargedReason": charged ? NSNull() : "excused_not_charged", "sessionId": NSNull(), "sessionDate": "2026-11-0\(i)",
                    "className": cls, "adjustmentReason": NSNull()]
        }
        func invoice(_ id: String, _ name: String, _ status: String, _ total: Int, _ lines: [[String: Any]]) -> [String: Any] {
            ["id": id, "periodId": "p1", "periodMonth": "2026-11-01", "code": status == "draft" ? NSNull() : "TH-25K7Q9", "transferNote": NSNull(),
             "qrPayload": NSNull(), "status": status, "studentId": "s-\(id)", "studentName": name, "totalAmount": total, "paidAmount": 0,
             "carriedAmount": 0, "remainingAmount": status == "draft" ? 0 : total, "dueDate": "2026-12-05", "issuedAt": NSNull(), "payout": NSNull(),
             "voidedAt": NSNull(), "voidReason": NSNull(), "replacesInvoiceId": NSNull(), "replacementInvoiceId": NSNull(), "lines": lines,
             "installmentNo": NSNull(), "installmentCount": NSNull(), "clampedAmount": 0, "createdAt": "2026-11-30T19:00:00Z"]
        }
        return [
            "i0": invoice("i0", "Học viên Một", "draft", 1_200_000, (1...7).map { session($0, "Toán 9A") }),
            "i1": invoice("i1", "Học viên Hai", "issued", 600_000, (1...4).map { session($0, "Lý 8") }),
        ]
    }

    /// Kỳ 11/2026 đang soạn với hai hóa đơn ở `feesInvoices`. Gọi trong `lock`.
    private func feesInvoiceRoute(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        let all = ["i0", "i1"].compactMap { feesInvoices[$0] }
        func amount(_ inv: [String: Any]) -> Int { inv["totalAmount"] as? Int ?? 0 }
        switch (method, path) {
        case ("GET", "/v1/billing-periods"):
            let drafts = all.filter { $0["status"] as? String == "draft" }
            let issued = all.filter { ($0["status"] as? String).map { $0 != "draft" && $0 != "void" } ?? false }
            return .ok(Self.json(["items": [[
                "id": "p1", "periodMonth": "2026-11-01", "closeDate": "2026-11-30", "dueDate": "2026-12-05", "status": "drafting",
                "draftCount": drafts.count, "issuedCount": issued.count, "voidCount": 0,
                "draftTotalAmount": drafts.map(amount).reduce(0, +), "issuedTotalAmount": issued.map(amount).reduce(0, +),
            ]], "total": 1, "page": 1, "pageSize": 1]))
        case ("GET", "/v1/billing-periods/p1"):
            let items = all.map { inv -> [String: Any] in
                ["id": inv["id"]!, "code": inv["code"]!, "status": inv["status"]!, "studentId": inv["studentId"]!, "studentName": inv["studentName"]!,
                 "totalAmount": inv["totalAmount"]!, "hasOverride": false]
            }
            return .ok(Self.json(["invoices": ["items": items, "total": items.count, "page": 1, "pageSize": 20]]))
        case ("GET", let p) where p.hasPrefix("/v1/invoices/"):
            return feesInvoices[String(p.dropFirst("/v1/invoices/".count))].map { .ok(Self.json($0)) } ?? .error(404, "NOT_FOUND")
        case ("POST", let p) where p.hasPrefix("/v1/invoices/") && p.hasSuffix("/adjustments"):
            let id = String(p.dropFirst("/v1/invoices/".count).dropLast("/adjustments".count))
            guard var inv = feesInvoices[id] else { return .error(404, "NOT_FOUND") }
            let body = Self.body(of: request)
            let value = body["amount"] as? Int ?? 0
            if value == -503, !feesAdjustFailed {
                feesAdjustFailed = true
                return .error(503, "UNAVAILABLE")
            }
            var lines = inv["lines"] as? [[String: Any]] ?? []
            lines.append(["id": "a\(lines.count)", "kind": body["kind"] ?? "manual_adjustment", "description": body["description"] ?? "", "amount": value,
                          "charged": true, "notChargedReason": NSNull(), "sessionId": NSNull(), "sessionDate": NSNull(), "className": NSNull(),
                          "adjustmentReason": body["adjustmentReason"] ?? NSNull()])
            inv["lines"] = lines
            inv["totalAmount"] = amount(inv) + value
            feesInvoices[id] = inv
            return .created(Self.json(inv))
        case ("POST", let p) where p.hasPrefix("/v1/invoices/") && p.hasSuffix("/void"):
            let id = String(p.dropFirst("/v1/invoices/".count).dropLast("/void".count))
            guard var inv = feesInvoices[id] else { return .error(404, "NOT_FOUND") }
            inv["status"] = "void"
            inv["remainingAmount"] = 0
            inv["voidedAt"] = "2026-12-02T02:00:00Z"
            inv["voidReason"] = Self.body(of: request)["reason"] ?? NSNull()
            feesInvoices[id] = inv
            return .ok(Self.json(["invoice": inv, "replacementInvoiceId": NSNull()]))
        default:
            return nil
        }
    }

    // MARK: - Hủy kèm hóa đơn thay thế (mode `fees-replacement`)

    private static func replacementInvoice(_ id: String, _ status: String, _ lines: [(kind: String, description: String, amount: Int)]) -> [String: Any] {
        let total = max(0, lines.map(\.amount).reduce(0, +))
        let today = Date()
        let due = dayString(today.addingTimeInterval(UITestLaunch.variants.contains("overdue") ? -2 * 86400 : 10 * 86400), .current)
        return ["id": id, "periodId": "p1", "periodMonth": "2026-12-01", "code": status == "draft" ? NSNull() : "TH-25K7Q9", "status": status,
                "studentId": "s1", "studentName": "Học viên Một", "totalAmount": total, "paidAmount": 0, "carriedAmount": 0,
                "remainingAmount": status == "issued" ? total : 0, "dueDate": due, "voidedAt": NSNull(), "voidReason": NSNull(),
                "replacesInvoiceId": NSNull(), "replacementInvoiceId": NSNull(),
                "lines": lines.enumerated().map { i, l in
                    ["id": "l\(i)", "kind": l.kind, "description": l.description, "amount": l.amount, "charged": true,
                     "className": l.kind == "session" ? "Toán 9A" : NSNull(), "sessionDate": l.kind == "session" ? "2026-12-01" : NSNull(),
                     "adjustmentReason": NSNull()] as [String: Any]
                }]
    }

    /// `draft`, `overdue`, `blocked`, `covered`: hóa đơn cũ đã hủy, có sẵn hóa đơn thay thế `b1`.
    private static func seedReplacement() -> [String: [String: Any]] {
        var all = ["a1": replacementInvoice("a1", "issued", [("session", "Buổi 1", 800_000), ("surcharge", "Tài liệu", 30_000)])]
        if ["draft", "overdue", "blocked", "covered"].contains(UITestLaunch.scenario) { voidA1(&all, reason: "Sai số buổi", replace: true) }
        return all
    }

    private static func voidA1(_ all: inout [String: [String: Any]], reason: Any, replace: Bool) {
        all["a1"]?.merge(["status": "void", "remainingAmount": 0, "voidedAt": "2026-12-26T02:00:00Z", "voidReason": reason,
                          "replacementInvoiceId": replace ? "b1" as Any : NSNull()]) { $1 }
        guard replace else { return }
        let lines: [(kind: String, description: String, amount: Int)] = switch UITestLaunch.scenario {
        case "blocked": [("session", "Buổi 1", 0)]
        case "covered": [("session", "Buổi 1", 700_000), ("carry_over", "Trả thừa kỳ trước", -700_000)]
        default: [("session", "Buổi 1", 700_000)]
        }
        var b = replacementInvoice("b1", "draft", lines)
        b["replacesInvoiceId"] = "a1"
        all["b1"] = b
    }

    /// Danh sách chỉ có hóa đơn mới nhất của học viên để chạm đúng một dòng. Gọi trong `lock`.
    private func replacementRoute(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        let latest = feesInvoices["b1"] ?? feesInvoices["a1"] ?? [:]
        switch (method, path) {
        case ("GET", "/v1/billing-periods"):
            return .ok(Self.json(["items": [[
                "id": "p1", "periodMonth": "2026-12-01", "closeDate": "2026-12-31", "dueDate": latest["dueDate"] ?? "", "status": "closed",
                "draftCount": 0, "issuedCount": 1, "voidCount": 0, "draftTotalAmount": 0, "issuedTotalAmount": latest["totalAmount"] ?? 0,
            ]], "total": 1, "page": 1, "pageSize": 1]))
        case ("GET", "/v1/billing-periods/p1"):
            return .ok(Self.json(["invoices": ["items": [latest], "total": 1, "page": 1, "pageSize": 20]]))
        case ("POST", "/v1/invoices/a1/void"):
            let body = Self.body(of: request)
            let replace = body["createReplacementDraft"] as? Bool ?? false
            if replace, UITestLaunch.scenario == "refused" {
                return UITestStub(status: 409, json: #"{"code":"CONFLICT_STALE","message":"","requestId":"ui-test","details":{"reason":"newer_period"}}"#)
            }
            Self.voidA1(&feesInvoices, reason: body["reason"] ?? NSNull(), replace: replace)
            return .ok(Self.json(["invoice": feesInvoices["a1"] ?? [:], "replacementInvoiceId": replace ? "b1" as Any : NSNull()]))
        case ("POST", "/v1/billing-periods/p1/issue"):
            guard Self.body(of: request)["invoiceIds"] as? [String] == ["b1"], let total = feesInvoices["b1"]?["totalAmount"] as? Int else {
                return .error(422, "VALIDATION_FAILED")
            }
            feesInvoices["b1"]?.merge(["status": total == 0 ? "paid" : "issued", "code": "TH-7M2X4K", "remainingAmount": total]) { $1 }
            return .ok(Self.json(["issuedCount": 1, "skipped": [Any](), "totalAmount": total, "invoices": [Any]()]))
        default:
            return feesInvoiceRoute(method, path, request)
        }
    }

    /// Hủy khoản thu p1, nhắc hóa đơn i1 (lần nhắc thứ hai bị giới hạn 24 giờ). `write-flaky`: lệnh ghi đầu tiên mất mạng. Gọi trong `lock`.
    private func debtWrite(_ path: String, _ request: URLRequest) -> UITestStub? {
        if path == "/v1/invoices/i1/payments" { return recordWrite(request) }
        guard ["/v1/payments/p1/void", "/v1/invoices/i1/reminders"].contains(path) else { return nil }
        debtCalls["write", default: 0] += 1
        if UITestLaunch.scenario == "write-flaky", debtCalls["write"] == 1 { return .offline }
        if path == "/v1/payments/p1/void" {
            debtVoidReason = debtVoidReason ?? Self.body(of: request)["reason"] as? String
            return .ok("{}")
        }
        if debtReminded {
            return UITestStub(status: 409, json: #"{"code":"REMINDER_TOO_SOON","message":"","requestId":"ui-test","details":{"retryAfter":"2026-12-08T15:30:00+07:00"}}"#)
        }
        debtReminded = true
        return .created("{}")
    }

    /// Như server: khóa đã ghi thì trả lại kết quả cũ. Gọi trong `lock`.
    private func recordWrite(_ request: URLRequest) -> UITestStub {
        let scenario = UITestLaunch.scenario
        let key = request.value(forHTTPHeaderField: "Idempotency-Key") ?? ""
        let created = UITestStub.created(#"{"payment":{"id":"\#(key)"}}"#)
        if debtRecorded.contains(where: { $0["key"] == key }) { return created }
        debtCalls["record", default: 0] += 1
        let first = debtCalls["record"] == 1
        func add(_ key: String, _ amount: Int, _ method: String, _ paidOn: String) {
            debtRecorded.insert(["key": key, "amount": String(amount), "method": method, "paidOn": paidOn], at: 0)
        }
        if first, scenario == "record-unsaved" { return .lost }
        if first, scenario == "record-stale" {
            add("may-khac", 300_000, "bank_transfer", "2026-12-03")
            return UITestStub(status: 409, json: #"{"code":"CONFLICT_STALE","message":"","requestId":"ui-test","details":{"reason":"remaining_changed","remainingAmount":500000}}"#)
        }
        let body = Self.body(of: request)
        guard let amount = body["amount"] as? Int, let method = body["method"] as? String, let paidOn = body["paidOn"] as? String,
              body["expectedRemainingAmount"] is Int else { return .error(422, "VALIDATION_FAILED") }
        add(key, amount, method, paidOn)
        if first, scenario == "record-lost" { return .lost }
        if first, scenario == "record-hang" { return UITestStub(status: 201, json: created.json, delay: 600) }
        return created
    }

    // MARK: - Hóa đơn thay thế trên T10 (mode `fees-replacement-list`)

    private static func seedReplacementList() -> [String: [String: Any]] {
        let newest = !["", "failed", "slow-open"].contains(UITestLaunch.scenario ?? "")
        let chi: [String: Any] = ["studentId": "s2", "studentName": "Học viên Chi", "periodId": newest ? "p1" : "p0", "periodMonth": newest ? "2026-12-01" : "2026-11-01"]
        return [
            "i1": replacementInvoice("i1", UITestLaunch.scenario == "closed" ? "issued" : "draft", [("session", "Buổi 1", 1_000_000)]),
            "a1": replacementInvoice("a1", "void", [("session", "Buổi 1", 100_000)]).merging(chi) { $1 }.merging(["replacementInvoiceId": "b1"]) { $1 },
            "b1": replacementInvoice("b1", "draft", [("session", "Buổi 1", 50_000)]).merging(chi) { $1 }.merging(["replacesInvoiceId": "a1"]) { $1 },
        ]
    }

    /// Danh sách kỳ trả tổng bản nháp cũ (9.000.000 đ), chi tiết kỳ trả số tính lại. Gọi trong `lock`.
    private func replacementListRoute(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        func inPeriod(_ id: String, _ status: String? = nil) -> [[String: Any]] {
            feesInvoices.values.filter { $0["periodId"] as? String == id && (status == nil || $0["status"] as? String == status) }
                .sorted { ($0["id"] as? String ?? "") > ($1["id"] as? String ?? "") }
        }
        func total(_ all: [[String: Any]]) -> Int { all.map { $0["totalAmount"] as? Int ?? 0 }.reduce(0, +) }
        func period(_ id: String) -> [String: Any] {
            let drafts = inPeriod(id, "draft"), issued = inPeriod(id, "issued")
            let drafting = drafts.contains { $0["id"] as? String == "i1" }
            return ["id": id, "periodMonth": id == "p1" ? "2026-12-01" : "2026-11-01", "closeDate": id == "p1" ? "2026-12-31" : "2026-11-30",
                    "dueDate": feesInvoices["i1"]?["dueDate"] ?? "", "status": drafting ? "drafting" : "closed",
                    "draftCount": drafts.count, "issuedCount": issued.count, "voidCount": inPeriod(id, "void").count,
                    "replacementDraftCount": drafts.filter { $0["replacesInvoiceId"] is String }.count,
                    "draftTotalAmount": total(drafts), "issuedTotalAmount": total(issued)]
        }
        let id = String(path.split(separator: "/").dropFirst(2).first ?? "")
        switch (method, path) {
        case ("GET", "/v1/billing-periods"):
            let items = ["p1", "p0"].map { period($0).merging(["draftTotalAmount": 9_000_000]) { $1 } }
            var stub = UITestStub.ok(Self.json(["items": items, "total": 2, "page": 1, "pageSize": 12]))
            debtCalls[path, default: 0] += 1
            // `slow-open`: lượt tải sau lượt mở tab (tìm hóa đơn của nút "Mở") về rất muộn.
            if UITestLaunch.scenario == "slow-open", debtCalls[path] ?? 0 > 1 { stub.delay = 12 }
            return stub
        case ("GET", "/v1/billing-periods/p1"), ("GET", "/v1/billing-periods/p0"):
            if id == "p0", UITestLaunch.scenario == "failed" { return .error(503, "UNAVAILABLE") }
            let query = request.url.flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false)?.queryItems } ?? []
            let items = inPeriod(id, query.first { $0.name == "status" }?.value)
            return .ok(Self.json(period(id).merging(["invoices": ["items": items, "total": items.count, "page": 1, "pageSize": 100]]) { $1 }))
        case ("POST", "/v1/billing-periods/p1/issue"), ("POST", "/v1/billing-periods/p0/issue"):
            let only = Self.body(of: request)["invoiceIds"] as? [String]
            let done = inPeriod(id, "draft").filter { inv in only?.contains(inv["id"] as? String ?? "") ?? true }
            for inv in done {
                feesInvoices[inv["id"] as? String ?? ""]?.merge(["status": "issued", "code": "TH-7M2X4K", "remainingAmount": inv["totalAmount"] ?? 0]) { $1 }
            }
            return .ok(Self.json(["issuedCount": done.count, "skipped": [Any](), "totalAmount": total(done), "invoices": [Any]()]))
        default:
            return feesInvoiceRoute(method, path, request)
        }
    }

    // MARK: - Chốt từng hóa đơn (mode `fees-issue`)

    private static func seedIssue() -> [String: [String: Any]] {
        let has = UITestLaunch.variants
        var all: [String: [String: Any]] = [:]
        for n in 0..<30 {
            let student: [String: Any] = ["studentName": String(format: "Học viên %02d", n), "studentId": "s\(n)"]
            all["i\(n)"] = replacementInvoice("i\(n)", "draft", [("session", "Buổi 1", 1_000_000)]).merging(student) { $1 }
        }
        if has.contains("covered") { setLines(&all, [("session", "Buổi 1", 700_000), ("carry_over", "Trả thừa kỳ trước", -700_000)]) }
        if has.contains("adjusted") {
            setLines(&all, [("session", "Buổi 1", 400_000), ("prev_adjustment", "Điều chỉnh kỳ trước", -400_000)])
            all["i0"]?["issuable"] = true
        }
        if has.contains("zero") { setLines(&all, [("session", "Buổi 1", 0)]) }
        if has.contains("replacement") {
            all["i0"]?["replacesInvoiceId"] = "a0"
            all["a0"] = replacementInvoice("a0", "void", [("session", "Buổi 1", 1_000_000)]).merging(["studentName": "Học viên 00", "replacementInvoiceId": "i0"]) { $1 }
        }
        return all
    }

    private static func setLines(_ all: inout [String: [String: Any]], _ lines: [(kind: String, description: String, amount: Int)]) {
        let new = replacementInvoice("i0", "draft", lines)
        for key in ["lines", "totalAmount"] { all["i0"]?[key] = new[key] }
    }

    /// Gọi trong `lock`.
    private func issueRoute(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        let has = UITestLaunch.variants
        let all = (0..<30).compactMap { feesInvoices["i\($0)"] }
        func total(_ invoices: [[String: Any]]) -> Int { invoices.map { $0["totalAmount"] as? Int ?? 0 }.reduce(0, +) }
        func isDraft(_ inv: [String: Any]) -> Bool { inv["status"] as? String == "draft" }
        let drafts = all.filter(isDraft), issued = all.filter { !isDraft($0) }
        let period: [String: Any] = [
            "id": "p1", "periodMonth": "2026-12-01", "closeDate": "2026-12-31", "dueDate": all[1]["dueDate"] ?? "", "status": drafts.isEmpty ? "closed" : "drafting",
            "draftCount": drafts.count, "issuedCount": issued.count, "voidCount": 0, "draftTotalAmount": total(drafts), "issuedTotalAmount": total(issued),
        ]
        switch (method, path) {
        case ("GET", "/v1/banks"): return .ok(Self.banks)
        case ("GET", "/v1/payout-accounts"): return .ok(Self.json(["items": payouts]))
        case (_, let p) where p.hasPrefix("/v1/payout-accounts"):
            return payoutWrite(method, String(p.dropFirst("/v1/payout-accounts/".count)), request)
        case ("GET", "/v1/billing-periods"):
            return .ok(Self.json(["items": [period], "total": 1, "page": 1, "pageSize": 12]))
        case ("GET", "/v1/billing-periods/p1"):
            let query = request.url.flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false)?.queryItems } ?? []
            func param(_ name: String) -> String? { query.first { $0.name == name }?.value }
            let status = param("status"), page = param("page").flatMap { Int($0) } ?? 1, size = param("pageSize").flatMap { Int($0) } ?? 20
            let matching = all.filter { status == nil || $0["status"] as? String == status }
            let items = Array(matching.dropFirst((page - 1) * size).prefix(size))
            return .ok(Self.json(period.merging(["invoices": ["items": items, "total": matching.count, "page": page, "pageSize": size]]) { $1 }))
        case ("GET", "/v1/invoices/i0") where has.contains("new-total-failed") && debtCalls["changed"] == 1:
            debtCalls["changed"] = 2
            return .offline
        case ("POST", "/v1/billing-periods/p1/issue"):
            let key = request.value(forHTTPHeaderField: "Idempotency-Key") ?? ""
            let body = Self.body(of: request)
            if issueRefusedKeys.contains(key) { return .error(422, "IDEMPOTENCY_KEY_REUSED") }
            if has.contains("no-payout"), payouts.isEmpty {
                issueRefusedKeys.insert(key)
                return .error(422, "PAYOUT_ACCOUNT_MISSING")
            }
            if has.contains("lost") {
                guard let lost = issueLostKey else {
                    issueLostKey = key
                    return .lost
                }
                if lost != key { return .error(422, "IDEMPOTENCY_KEY_REUSED") }
            }
            if debtCalls["changed"] == nil, has.contains("changed") || has.contains("changed-zero") {
                debtCalls["changed"] = 1
                Self.setLines(&feesInvoices, [("session", "Buổi 1", has.contains("changed") ? 900_000 : 0)])
            }
            let ids = body["invoiceIds"] as? [String]
            let chosen = ids.map { ids in ids.compactMap { feesInvoices[$0] } } ?? drafts
            guard chosen.allSatisfy(isDraft) else { return .error(422, "VALIDATION_FAILED") }
            if ids != nil, body["expectedTotalAmount"] as? Int != total(chosen) {
                issueRefusedKeys.insert(key)
                return UITestStub(
                    status: 409, json: #"{"code":"CONFLICT_STALE","message":"","requestId":"ui-test","details":{"reason":"total_changed","totalAmount":\#(total(chosen))}}"#
                )
            }
            for inv in chosen {
                let zero = inv["totalAmount"] as? Int == 0
                feesInvoices[inv["id"] as? String ?? ""]?.merge(["status": zero ? "paid" : "issued", "code": "TH-7M2X4K", "remainingAmount": inv["totalAmount"] ?? 0]) { $1 }
            }
            var stub = UITestStub.ok(Self.json(["issuedCount": chosen.count, "skipped": [Any](), "totalAmount": total(chosen), "invoices": [Any]()]))
            if has.contains("slow") { stub.delay = 6 }
            return stub
        default:
            return feesInvoiceRoute(method, path, request)
        }
    }

    // MARK: - Không gian phụ huynh (mode `parent`)

    /// Chưa đồng ý thì API `family` trả 403 `CONSENT_REQUIRED`; đồng ý xong thì có một con với một buổi có mặt hôm nay. Gọi trong `lock`.
    private func parentRoute(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        let terms = "2026-12-01"
        if path.hasPrefix("/v1/family/"), !parentConsented {
            return UITestStub(status: 403, json: #"{"code":"CONSENT_REQUIRED","message":"","requestId":"ui-test","details":{"termsVersion":"\#(terms)"}}"#)
        }
        switch (method, path) {
        case ("GET", "/v1/consents/status"):
            return .ok(#"{"role":"parent","currentTermsVersion":"\#(terms)","accepted":\#(parentConsented),"acceptedAt":null,"acceptedTermsVersion":null}"#)
        case ("POST", "/v1/consents"):
            parentConsented = true
            return .created(#"{"id":"c1","role":"parent","termsVersion":"\#(terms)","acceptedAt":"2026-12-15T10:30:00+07:00"}"#)
        case ("POST", "/v1/invites/redeem-code"):
            parentLinked = true
            return .ok(#"{"membershipId":"m2","studentId":"st1","studentName":"Nguyễn Nam"}"#)
        case ("GET", "/v1/family/students") where !parentLinked:
            return .ok(#"{"items":[]}"#)
        case ("GET", "/v1/family/students") where UITestLaunch.scenario == "away":
            return .ok(Self.json(["items": [
                ["id": "st1", "fullName": "Nguyễn Nam", "classes": [Any](), "status": "left", "statusEffectiveOn": "2026-12-27", "teacherName": "Cô Minh Hạnh"],
                ["id": "st2", "fullName": "Con 2", "classes": [["id": "c1", "name": "Toán 9A", "teacherName": "Cô Minh Hạnh"]],
                 "status": "paused", "statusEffectiveOn": "2026-12-20"],
            ]]))
        case ("GET", "/v1/family/students"):
            let count = UITestLaunch.scenario.flatMap { $0.hasPrefix("children-") ? Int($0.dropFirst("children-".count)) : nil } ?? 1
            return .ok(Self.json(["items": (1...count).map { i -> [String: Any] in
                ["id": "st\(i)", "fullName": i == 1 ? "Nguyễn Nam" : "Con \(i)",
                 "classes": [["id": "c1", "name": "Toán 9A", "teacherName": "Cô Minh Hạnh"]]]
            }]))
        case ("GET", "/v1/family/absence-requests"):
            return .ok(Self.json(["items": parentAbsences]))
        case ("POST", "/v1/family/absence-requests"):
            let body = Self.body(of: request)
            let item: [String: Any] = [
                "id": "ab1", "sessionId": body["sessionId"] ?? "", "studentId": "st1", "classId": "c1", "className": "Toán 9A",
                "sessionStartsAt": Self.tomorrow.formatted(.iso8601), "reason": body["reason"] ?? "sick",
                "note": body["note"] ?? NSNull(), "reportedAt": Date().formatted(.iso8601),
            ]
            parentAbsences = [item]
            return .created(Self.json(item))
        case ("DELETE", let p) where p.hasPrefix("/v1/family/absence-requests/"):
            parentAbsences = []
            return .noContent
        case ("GET", "/v1/family/students/st1/attendance"):
            let tz = TimeZone.current
            // Tuần sau (`?week=`): không có buổi.
            if URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems?.contains(where: { $0.name == "week" }) == true {
                return .ok(Self.json(["studentId": "st1", "weekStart": "2026-12-21", "weekEnd": "2026-12-27",
                                      "summary": [String: Int](), "sessions": [[String: Any]]()]))
            }
            let start = Date().addingTimeInterval(-3 * 3600)
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = tz
            cal.firstWeekday = 2
            let monday = cal.date(from: cal.dateComponents([.yearForWeekOfYear, .weekOfYear], from: start)) ?? start
            let session: [String: Any] = [
                // Giờ UTC `…Z` như backend thật (`toISOString()`).
                "sessionId": "ses1", "classId": "c1", "className": "Toán 9A", "startsAt": start.formatted(.iso8601),
                "endsAt": start.addingTimeInterval(90 * 60).formatted(.iso8601), "sessionStatus": "taught", "isMakeup": false,
                "attendanceStatus": "present",
            ]
            let upcoming: [String: Any] = [
                "sessionId": "ses2", "classId": "c1", "className": "Toán 9A", "startsAt": Self.tomorrow.formatted(.iso8601),
                "endsAt": Self.tomorrow.addingTimeInterval(90 * 60).formatted(.iso8601), "sessionStatus": "planned", "isMakeup": false,
                "attendanceStatus": NSNull(),
            ]
            let summary = ["present": 1, "late": 0, "excused": 0, "unexcused": 0, "notRecorded": 0, "upcoming": 0]
            return .ok(Self.json([
                "studentId": "st1", "weekStart": dayString(monday, tz), "weekEnd": dayString(monday.addingTimeInterval(6 * 86400), tz),
                "summary": summary, "sessions": [session, upcoming],
            ]))
        // P03 (#46a): một hóa đơn chưa trả có VietQR.
        case ("GET", "/v1/family/invoices"):
            return .ok(#"{"items":[{"id":"inv1","code":"TH-25K7Q9","status":"issued","studentId":"st1","studentName":"Nguyễn Nam","teacherName":"Cô Minh Hạnh","periodMonth":"2026-11-01","totalAmount":2500000,"paidAmount":0,"carriedAmount":0,"remainingAmount":2500000,"dueDate":"2026-12-05","issuedAt":"2026-11-30T09:00:00+07:00"}],"nextCursor":null}"#)
        // #46b: tải biên lai (PUT lên "kho" không được kèm token) rồi báo chuyển khoản.
        case ("POST", "/v1/files/upload-urls"):
            return .created(#"{"fileId":"f1","uploadUrl":"https://s3.uitest.invalid/receipts/f1?X-Amz-Signature=x","method":"PUT","headers":{"Content-Type":"image/jpeg"},"expiresAt":"2027-01-05T09:22:00+07:00"}"#)
        case ("PUT", "/receipts/f1"):
            return request.value(forHTTPHeaderField: "Authorization") == nil ? .ok("") : UITestStub(status: 403)
        case ("POST", "/v1/files/f1/complete"):
            return .ok(#"{"id":"f1","purpose":"receipt","entityId":"inv1","fileName":"IMG_0612.jpg","mimeType":"image/jpeg","sizeBytes":1,"status":"ready","createdAt":"2027-01-05T09:12:00+07:00"}"#)
        case ("POST", "/v1/family/invoices/inv1/payment-claims"):
            guard Self.body(of: request)["receiptFileId"] as? String == "f1" else { return .error(422, "VALIDATION_FAILED") }
            parentClaimed = true
            return .created(#"{"id":"pc1","invoiceId":"inv1","status":"pending","amount":2500000}"#)
        case ("GET", "/v1/family/invoices/inv1") where ["paid-zero", "void"].contains(UITestLaunch.scenario):
            let void = UITestLaunch.scenario == "void"
            return .ok(#"{"id":"inv1","code":"TH-25K7Q9","status":"\#(void ? "void" : "paid")","studentId":"st1","studentName":"Nguyễn Nam","teacherName":"Cô Minh Hạnh","periodMonth":"2026-11-01","totalAmount":\#(void ? 2_500_000 : 0),"paidAmount":0,"carriedAmount":0,"remainingAmount":0,"dueDate":"2026-12-05","issuedAt":"2026-11-30T09:00:00+07:00","lines":[],"payments":[],"transferNote":"TH 25K7Q9","qrPayload":null,"payout":null,"voidedAt":\#(void ? "\"2026-12-02T03:00:00Z\"" : "null")}"#)
        case ("GET", "/v1/banks"):
            return .ok(Self.banks)
        case ("GET", "/v1/family/invoices/inv1"):
            parentInvoiceLoads += 1
            let partial = UITestLaunch.scenario == "partial"
            let paid = partial && parentInvoiceLoads > 1 ? 500_000 : 0
            let owed = 2_500_000 - paid
            return .ok(#"{"id":"inv1","code":"TH-25K7Q9","status":"\#(parentClaimed ? "pending_confirmation" : paid > 0 ? "partially_paid" : "issued")","studentId":"st1","studentName":"Nguyễn Nam","teacherName":"Cô Minh Hạnh","periodMonth":"2026-11-01","totalAmount":2500000,"paidAmount":\#(paid),"carriedAmount":0,"remainingAmount":\#(owed),"dueDate":"2026-12-05","issuedAt":"2026-11-30T09:00:00+07:00","lines":[{"kind":"session","className":"Toán 9A","description":"12 buổi × 200.000 đ","amount":2500000}],"payments":[],"transferNote":"TH 25K7Q9","qrPayload":"00020101021238570010A000000727012700069704360113000000000000102080QRIBFTTA53037045407\#(owed)54025802VN62130809TH 25K7Q963047A1B",\#(partial ? "\"qrAmount\":\(owed)," : "")"payout":{"bankBin":"970436","bankName":"Vietcombank","accountNo":"0000000000001","accountName":"TRAN THI B"},"voidedAt":null}"#
                .replacing(UITestLaunch.scenario == "no-bank-name" ? #""bankName":"Vietcombank","# : "\u{0}", with: ""))
        default:
            return nil
        }
    }

    /// Buổi sắp tới của mode `parent*`: ngày mai, tròn giờ.
    private static let tomorrow = Date(timeIntervalSince1970: (Date().timeIntervalSince1970 / 3600).rounded(.down) * 3600 + 86400)

    // MARK: - Điểm danh lớp chỉ đọc (mode `attendanceReadOnly`, `attendanceFailed`)

    private static let sessionId = "ses-ro"

    /// Một buổi đang dạy của Hóa 10 (bắt đầu 1 phút trước). Máy chủ thật trả `canEdit = false` khi lớp chỉ đọc mà còn hạn
    /// sửa; lô đầu tiên bị từ chối thì lớp coi như đã khóa. Gọi trong `lock`.
    private func attendanceRoute(_ method: String, _ path: String, _ request: URLRequest, _ mode: UITestLaunch.Mode) -> UITestStub? {
        let tz = TimeZone.current
        let start = formatIso(sessionStart, tz)
        let common: [String: Any] = ["classId": "c-readonly", "className": "Hóa 10", "startsAt": start]
        switch (method, path) {
        case ("GET", "/v1/sessions"):
            let end = formatIso(sessionStart.addingTimeInterval(90 * 60), tz)
            let session = common.merging(["id": Self.sessionId, "endsAt": end, "status": recorded.isEmpty ? "planned" : "taught"]) { $1 }
            return .ok(Self.json(["items": [session]]))
        case ("GET", "/v1/classes"):
            return .ok(Self.json(["items": [["id": "c-readonly", "name": "Hóa 10", "location": "Phòng 201", "enrolledCount": 2]]]))
        case ("GET", "/v1/sessions/\(Self.sessionId)/attendance"):
            if mode == .attendanceUndoLoadFail && attendanceSent { return .error(403, "FORBIDDEN") }
            let items: [[String: Any]] = switch mode {
            case .attendanceNote, .attendanceOffline, .attendanceUndoLoadFail:
                [["studentId": "s1", "fullName": "Nguyễn Văn An"], ["studentId": "s2", "fullName": "Trần Thị Bình"]].map {
                    let reported: [String: Any] = UITestLaunch.scenario == "parent-reported" && $0["studentId"] == "s1"
                        ? ["parentReport": ["reason": "sick"], "note": "Sẽ học bù thứ Bảy"] : [:]
                    return ($0 as [String: Any]).merging(reported) { $1 }.merging(recorded[$0["studentId"]!] ?? [:]) { $1 }
                }
            case .attendanceLong: Self.longClass()
            default: [["studentId": "s5", "fullName": "Hoàng Gia Huy"], ["studentId": "s6", "fullName": "Vũ Thảo My"]]
            }
            return .ok(Self.json(common.merging([
                "sessionId": Self.sessionId, "sessionDate": dayString(sessionStart, tz), "sessionStatus": recorded.isEmpty ? "planned" : "taught",
                "canEdit": !classLocked, "editableUntil": formatIso(sessionStart.addingTimeInterval(2 * 86400), tz), "items": items,
                "serverTime": formatIso(.now, tz),
                "summary": UITestLaunch.scenario == "offline-start" ? ["present": recorded.count, "late": 0] as Any : NSNull(),
            ]) { $1 }))
        case ("POST", "/v1/attendance/sync") where mode == .attendanceOffline || mode == .attendanceUndoLoadFail:
            attendanceSent = true
            return .offline
        case ("POST", "/v1/attendance/sync") where UITestLaunch.scenario == "offline-start" && !recorded.isEmpty:
            return .error(422, "VALIDATION_FAILED")
        case ("POST", "/v1/attendance/sync") where mode == .attendanceNote:
            let mutations = Self.body(of: request)["mutations"] as? [[String: Any]] ?? []
            for m in mutations {
                recorded[m["studentId"] as? String ?? ""] = ["status": m["status"] ?? NSNull(), "note": m["note"] ?? NSNull()]
            }
            let gone = UITestLaunch.scenario == "follow-up-gone"
            let results = mutations.map { m -> [String: Any] in
                let row: [String: Any] = ["clientMutationId": m["clientMutationId"] ?? "", "studentId": m["studentId"] ?? "", "result": "applied"]
                return gone && m["studentId"] as? String == "s2" ? row.merging(["result": "rejected", "errorCode": "NOT_FOUND"]) { $1 } : row
            }
            let shifts: [[String: Any]] = switch UITestLaunch.scenario {
            case "follow-up-hand": [["studentId": "s1", "amount": -200_000]]
            case "follow-up-later": [["studentId": "s1", "amount": -200_000, "appliesToMonth": "2026-12"]]
            default: []
            }
            return .ok(Self.json(["sessionId": Self.sessionId, "sessionStatus": "taught", "results": results, "parentsToNotify": 0, "adjustments": shifts]))
        case ("POST", "/v1/attendance/sync"):
            guard mode == .attendanceReadOnly else { return .error(422, "VALIDATION_FAILED") }
            classLocked = true
            // Đúng dạng phản hồi thật: 200, từng phần tử `rejected` kèm `errorCode` (xem `verdictOf`).
            let results = (Self.body(of: request)["mutations"] as? [[String: Any]] ?? []).map {
                ["clientMutationId": $0["clientMutationId"] ?? "", "studentId": $0["studentId"] ?? "",
                 "result": "rejected", "errorCode": readOnlyPlanLimit]
            }
            return .ok(Self.json(["sessionId": Self.sessionId, "sessionStatus": "planned", "results": results, "parentsToNotify": 0]))
        default:
            return nil
        }
    }

    /// 40 học sinh tên dài; học sinh 1 "Muộn" kèm ghi chú dài (kiểm bố cục, #18). Học sinh 2 tên ngắn để so chiều cao hàng.
    static let longName = "Tôn Nữ Khánh Linh Phương Nguyễn Hoàng Bảo Ngọc Anh Thư"
    static let longNote = String(repeating: "Đến muộn 15 phút vì xe buýt hỏng giữa đường, phụ huynh đã gọi báo trước cho giáo viên chủ nhiệm. ", count: 5)
        .trimmingCharacters(in: .whitespaces)

    private static func longClass() -> [[String: Any]] {
        (1...40).map { i -> [String: Any] in
            var s: [String: Any] = ["studentId": "s\(i)", "fullName": i == 2 ? "An 2" : "\(longName) \(i)"]
            if i == 1 { s["status"] = "late"; s["note"] = longNote }
            return s
        }
    }

    // MARK: - Quản lý lớp (mode `classes`)

    /// Số liệu J04 cố định cho mọi lần đổi lịch.
    private static var scheduleImpact: [String: Any] { [
        "sessionsChanged": 0, "sessionsRemoved": 4, "sessionsAdded": 0, "sessionsKept": 3,
        "firstAffectedOn": "2026-12-23", "parentsToNotify": 3,
    ] }
    private static let invite = #"{"url":"https://dayhoc.vn/i/ABC123","shortCode":"ABC123"}"#

    /// `nil` = để các nhánh chung (học sinh, ghi danh…) trả lời. Gọi trong `lock`.
    private func classRoute(_ method: String, _ path: String, _ request: URLRequest) -> UITestStub? {
        let parts = path.split(separator: "/").map(String.init) // ["v1", "classes", id, sub?]
        if method == "GET", path == "/v1/classes" {
            let status = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?
                .queryItems?.first { $0.name == "status" }?.value ?? "active"
            let items = managed.filter { $0["status"] as? String == status }.map { c -> [String: Any] in
                var c = c
                c["enrolledCount"] = rosters[c["id"] as! String]?.count ?? 0
                return c
            }
            return .ok(Self.json(["items": items, "total": items.count]))
        }
        if method == "POST", parts.count == 4, parts[1] == "students", parts[3] == "invites" { return .created(Self.invite) }
        if method == "POST", parts.count == 4, parts[1] == "invites", parts[3] == "resend" { return .created(Self.invite) }
        guard parts.count >= 3, parts[1] == "classes", let index = managed.firstIndex(where: { $0["id"] as? String == parts[2] }) else {
            return nil
        }
        let id = parts[2]
        let body = Self.body(of: request)
        switch (method, parts.count > 3 ? parts[3] : "") {
        case ("GET", ""):
            return .ok(Self.json(managed[index]))
        case ("GET", "roster"):
            return .ok(Self.json(["items": rosters[id] ?? []]))
        case ("PATCH", ""):
            if managed[index]["readOnly"] as? Bool == true { return .error(402, "READONLY_PLAN_LIMIT") }
            return .ok(Self.json(patchClass(index, body)))
        case ("PUT", "schedule-rules"):
            if body["dryRun"] as? Bool != true { managed[index]["scheduleRules"] = body["rules"] ?? [] }
            return .ok(Self.json(["impact": Self.scheduleImpact]))
        case ("POST", "archive"):
            managed[index]["status"] = "archived"
            return .noContent
        case ("POST", "student-imports"):
            let commit = body["commit"] as? Bool == true
            if UITestLaunch.studentFile != nil {
                let rows = (body["rows"] as? [[String: Any]] ?? []).enumerated().map { i, r -> [String: Any] in
                    let row: [String: Any] = ["row": r["row"] ?? i, "status": "new", "errors": [Any]()]
                    return i == 0 ? row.merging(["status": "existing", "studentId": "s9", "returning": ["leftOn": "2026-11-15"]]) { $1 } : row
                }
                return .ok(Self.json(["committed": commit, "total": rows.count, "valid": rows.count, "invalid": 0, "rows": rows,
                                      "plan": ["current": 3, "adding": rows.count, "exceeds": false]]))
            }
            return .ok(#"{"committed":\#(commit),"total":0,"valid":0,"invalid":0,"rows":[],"plan":{"current":3,"adding":0,"exceeds":false}}"#)
        default:
            return nil
        }
    }

    /// `dryRun` trả bản sau khi sửa kèm `feeChange` nhưng không ghi gì; `feeOverrides = clear` bỏ giá riêng trong roster.
    private func patchClass(_ index: Int, _ body: [String: Any]) -> [String: Any] {
        let before = managed[index]
        var after = before
        for (key, value) in body where !["dryRun", "feeOverrides"].contains(key) {
            if key == "notificationSettings", let changes = value as? [String: Any] {
                after[key] = (after[key] as? [String: Any] ?? [:]).merging(changes) { $1 }
            } else {
                after[key] = value
            }
        }
        var response = after
        if body["feeType"] != nil || body["feeAmount"] != nil {
            let id = before["id"] as! String
            let overrides = rosters[id]?.filter { !($0["feeOverride"] is NSNull) && $0["feeOverride"] != nil }.count ?? 0
            func fee(_ c: [String: Any]) -> [String: Any] {
                ["feeType": c["feeType"] ?? NSNull(), "feeAmount": c["feeAmount"] ?? NSNull(), "feeRules": c["feeRules"] ?? NSNull()]
            }
            response["feeChange"] = ["before": fee(before), "after": fee(after), "appliesFromPeriod": "2027-01", "overrideCount": overrides]
        }
        if body["dryRun"] as? Bool == true { return response }
        managed[index] = after
        if body["feeOverrides"] as? String == "clear", let id = before["id"] as? String {
            rosters[id] = rosters[id]?.map { var s = $0; s["feeOverride"] = NSNull(); return s }
        }
        return response
    }

    static func body(of request: URLRequest) -> [String: Any] {
        var data = request.httpBody
        if data == nil, let stream = request.httpBodyStream {
            stream.open()
            defer { stream.close() }
            var buffer = Data()
            var chunk = [UInt8](repeating: 0, count: 4096)
            while stream.hasBytesAvailable {
                let n = stream.read(&chunk, maxLength: chunk.count)
                if n <= 0 { break }
                buffer.append(chunk, count: n)
            }
            data = buffer
        }
        return data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] } ?? [:]
    }

    private static func json(_ object: Any) -> String {
        String(decoding: (try? JSONSerialization.data(withJSONObject: object)) ?? Data("{}".utf8), as: UTF8.self)
    }

    /// Toán 9A: lớp thường, 3 học sinh (2 em có giá riêng). Lý 8B: đã có buổi điểm danh. Hóa 10: chỉ đọc (hết Pro).
    private static func seedClasses() -> ([[String: Any]], [String: [[String: Any]]]) {
        let notices: [String: Any] = ["absence": true, "grade": true, "homework": true, "invoice": true, "dunning": true, "schedule": true]
        func rule(_ weekday: Int, _ start: String) -> [String: Any] { ["weekday": weekday, "startTime": start, "durationMin": 90] }
        func cls(_ id: String, _ name: String, _ subject: String, _ grade: Int, _ rules: [[String: Any]]) -> [String: Any] {
            [
                "id": id, "name": name, "subject": subject, "grade": grade, "mode": "offline", "location": "Phòng 201",
                "capacity": 20, "startDate": "2026-09-07", "feeType": "per_session", "feeAmount": 150_000,
                "feeRules": ["chargeExcused": true, "chargeUnexcused": true], "scheduleRules": rules,
                "notificationSettings": notices, "reminderMinutes": 60, "weeklyDigest": true, "readOnly": false, "status": "active",
            ]
        }
        func student(_ id: String, _ name: String, _ invite: String, feeOverride: Int?) -> [String: Any] {
            [
                "studentId": id, "fullName": name, "studentStatus": "active", "inviteStatus": invite,
                "guardians": [["id": "g-\(id)", "fullName": "Phụ huynh của \(name)", "inviteStatus": invite]],
                "feeOverride": feeOverride.map { $0 as Any } ?? NSNull(),
            ]
        }
        var attended = cls("c-attended", "Lý 8B", "Lý", 8, [rule(2, "19:00")])
        attended["firstAttendedOn"] = "2026-09-08"
        var readOnly = cls("c-readonly", "Hóa 10", "Hóa", 10, [rule(5, "08:00")])
        readOnly["readOnly"] = true
        readOnly["readOnlyReason"] = "plan_limit"
        var classes = [cls("c-normal", "Toán 9A", "Toán", 9, [rule(1, "17:30"), rule(3, "17:30")]), attended, readOnly]
        if UITestGradeServer.on { classes.append(cls(UITestGradeServer.archivedClass, "Toán 8 · HK1", "Toán", 8, []).merging(["status": "archived"]) { $1 }) }
        let rosters: [String: [[String: Any]]] = [
            "c-normal": [
                student("s1", "Nguyễn Văn An", "activated", feeOverride: 120_000),
                student("s2", "Trần Thị Bình", "not_invited", feeOverride: 130_000),
                student("s3", "Lê Minh Châu", "not_invited", feeOverride: nil),
            ],
            "c-attended": [student("s4", "Phạm Thu Dung", "activated", feeOverride: nil)],
            "c-readonly": [student("s5", "Hoàng Gia Huy", "not_invited", feeOverride: nil)],
        ]
        return (classes, rosters)
    }

    // MARK: - Đăng nhập, onboarding

    private func login(for mode: UITestLaunch.Mode) -> UITestStub {
        switch mode {
        case .otpInvalid: return .error(422, "OTP_INVALID")
        case .otpLocked: return .error(429, "OTP_LOCKED", retryAfterSec: 900)
        default: return .ok(#"{"access_token":"a","refresh_token":"r","user":\#(Self.userJSON)}"#)
        }
    }

    private func memberships(for mode: UITestLaunch.Mode) -> String {
        switch mode {
        case .parent, .parentConsented where !UITestFamilyGrades.asTeacher, .parentInvite:
            return #"{"items":[{"id":"m2","role":"parent","label":"Phụ huynh của Nam"}],"lastMembershipId":"m2"}"#
        case .rolePicker:
            return #"{"items":[],"lastMembershipId":null}"#
        case .roleStudent:
            return #"{"items":[{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1"},{"id":"m3","role":"student","label":"Học sinh"}],"lastMembershipId":"m1"}"#
        case .feesClaims where UITestLaunch.scenario == "two-roles", .parentConsented where UITestFamilyGrades.asTeacher:
            return #"{"items":[{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1","timezone":"Asia/Ho_Chi_Minh"},{"id":"m2","role":"parent","label":"Phụ huynh của Nam"}],"lastMembershipId":"m1"}"#
        case .feesDebts, .feesIssue, .feesClaims:
            // Cùng múi giờ với ngày hạn trong `debtsRoute`, như máy chủ thật.
            return #"{"items":[{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1","timezone":"Asia/Ho_Chi_Minh"}],"lastMembershipId":"m1"}"#
        default:
            return #"{"items":[{"id":"m1","role":"tenant_owner","label":"Giáo viên · Cô Lan","tenantId":"t1"}],"lastMembershipId":"m1"}"#
        }
    }

    private static func onboarding(current: String?) -> String {
        let steps = order.map { step -> String in
            let done = current.map { order.firstIndex(of: step)! < order.firstIndex(of: $0)! } ?? true
            let status = done ? "done" : "pending"
            return #"{"step":"\#(step)","status":"\#(status)"}"#
        }
        let value = current.map { #""\#($0)""# } ?? "null"
        return #"{"steps":[\#(steps.joined(separator: ","))],"currentStep":\#(value)}"#
    }

    private static func nextStep(after step: String) -> String? {
        order.firstIndex(of: step).flatMap { $0 + 1 < order.count ? order[$0 + 1] : nil }
    }
}
#endif
