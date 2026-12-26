import Foundation
import Observation

/// Việc màn Xóa tài khoản cần từ phần còn lại của app.
struct DeleteAccountSource {
    /// Mọi vai trò đang có, tải mới từ server.
    var roles: () async throws -> [String]
    var email: @MainActor () async throws -> String
    var sendOtp: @MainActor (String) async throws -> Void
    var countActiveClasses: () async throws -> Int
    /// Điểm danh chưa đồng bộ của người này ở mọi tenant.
    var unsynced: () async throws -> OutboxSessions
    /// Gửi điểm danh; trả các buổi bị bỏ vì đã hủy hoặc quá hạn sửa.
    var sync: () async throws -> Set<String>
}

/// [T16] Xóa tài khoản: cảnh báo → điểm danh chưa gửi → lớp đang hoạt động → mã → xóa.
/// Cùng ca kiểm thử với `DeleteAccountViewModelTest` bên Android.
@Observable @MainActor
final class DeleteAccountModel {
    enum Step: Equatable {
        /// M04.
        case warning
        /// M06: còn chừng này buổi chưa đồng bộ.
        case unsynced(Int)
        /// M05: `nil` khi server báo còn lớp mà không đếm được.
        case activeClasses(Int?)
        case hasStaff
        /// M08.
        case code
        /// M09.
        case unconfirmed(signedIn: Bool)
    }

    /// M07: hỏi bỏ điểm danh của các buổi server không nhận.
    struct DropRequest: Equatable {
        let sessions: Set<String>
        let awaitingUpgrade: Bool
    }

    enum Failure { case network, other }

    private(set) var step: Step
    /// `nil` = chưa tải được.
    private(set) var roles: [String]?
    /// Tải cùng `roles`: câu cảnh báo nêu đúng tài khoản sắp xóa.
    private(set) var email: String?
    /// M04: không tải được vai trò hoặc không kiểm tra được.
    private(set) var failure: Failure?
    /// Đang kiểm tra (M04), đồng bộ (M06) hoặc gửi lại lệnh xóa (M09).
    private(set) var checking = false
    /// M06, M09: vừa bấm nút mà điểm danh vẫn chưa gửi được.
    private(set) var syncFailed = false
    private(set) var drop: DropRequest?
    /// M06, M09: số buổi vừa bị bỏ khi đồng bộ vì đã hủy hoặc quá hạn sửa; người dùng bấm tiếp mới đi tiếp.
    private(set) var unsendable = 0
    /// M08: đang gửi lệnh xóa. Khóa lùi.
    private(set) var deleting = false
    /// M08: server từ chối vì lý do khác, chưa xóa gì.
    private(set) var rejected = false

    let otp: OtpEntry
    private let source: DeleteAccountSource
    private let deletion: AccountDeletion

    /// Buổi người dùng đã đồng ý bỏ ở M07. Chỉ xóa khỏi máy khi tài khoản đã xóa xong.
    @ObservationIgnored private var dropped: Set<String> = []
    /// Buổi bị bỏ khi đồng bộ mà người dùng chưa đọc thông báo.
    @ObservationIgnored private var untold: Set<String> = []
    @ObservationIgnored private var checkTask: Task<Void, Never>?
    @ObservationIgnored private var loadingRoles = false

    init(source: DeleteAccountSource, deletion: AccountDeletion, otp: OtpEntry? = nil) {
        self.source = source
        self.deletion = deletion
        self.otp = otp ?? OtpEntry(loadEmail: source.email, send: source.sendOtp)
        // Lệnh trước chưa rõ kết quả: về đúng M09.
        step = deletion.pending ? .unconfirmed(signedIn: true) : .warning
    }

    var canGoBack: Bool {
        if case .unconfirmed(let signedIn) = step { return !checking && signedIn }
        return !deleting
    }

    /// Màn gọi một lần khi mở.
    func load() async {
        guard roles == nil, !loadingRoles else { return }
        loadingRoles = true
        defer { loadingRoles = false }
        failure = nil
        do {
            let roles = try await source.roles()
            let email = try await source.email()
            (self.roles, self.email) = (roles, email)
        } catch {
            if !(error is CancellationError) { failure = Self.failure(of: error) }
        }
    }

    /// "Thử lại" ở M04.
    func retry() async {
        if roles == nil { await load() } else { await proceed() }
    }

    /// "Tiếp tục" ở M04: chỉ kiểm tra, còn điểm danh chờ gửi thì hỏi ở M06.
    func proceed() async {
        if roles != nil { await check(flush: false) }
    }

    /// "Đồng bộ ngay" ở M06.
    func syncNow() async { await check(flush: true) }

    /// "Tiếp tục" ở M06 sau khi đã đọc là có buổi không gửi được.
    func continueWithoutUnsendable() async {
        guard !checking else { return }
        untold = []
        await check(flush: false)
    }

    /// "Kiểm tra lại" ở M09.
    func recheck() async {
        guard !checking else { return }
        if unsendable > 0 { untold = [] }
        await runCheck { [self] in
            // Rời M09 rồi điểm danh tiếp thì gửi trước đã, vì lệnh cũ có thể xóa thật ở lần gửi lại này.
            if try await !source.unsynced().pending.isEmpty { try await flush() }
            if try await attendanceSettled(flushed: true) { await handle(deletion.resend()) }
        }
    }

    func keepAttendance() { drop = nil }

    func dropAttendance() async {
        guard let drop else { return }
        dropped = drop.sessions
        self.drop = nil
        if case .unconfirmed = step { await recheck() } else { await check(flush: false) }
    }

    /// Chỉ nút "Xóa tài khoản" ở M08 gọi.
    func delete() async {
        guard step == .code, !deleting, otp.canSubmit else { return }
        deleting = true
        rejected = false
        await handle(deletion.start(otp: otp.code))
    }

    func enterCode(_ input: String) {
        guard !deleting else { return }
        if input != otp.code { rejected = false }
        otp.enterCode(input)
    }

    func resendCode() {
        if !deleting { otp.sendCode() }
    }

    /// Phiên hết khi chưa rõ kết quả.
    func sessionExpired() {
        if case .unconfirmed = step { step = .unconfirmed(signedIn: false) }
    }

    /// `false` = không còn bước nào phía trước, màn tự đóng.
    func back() -> Bool {
        guard canGoBack else { return true }
        switch step {
        case .warning, .unconfirmed: return false
        default: break
        }
        close()
        step = .warning
        failure = nil
        syncFailed = false
        drop = nil
        unsendable = 0
        rejected = false
        return true
    }

    /// Màn đóng: dừng kiểm tra để không gửi mã cho người đã chọn giữ tài khoản. Lệnh xóa đã gửi vẫn chạy tiếp.
    func close() {
        checkTask?.cancel()
        otp.close()
        checking = false
    }

    private func check(flush: Bool) async {
        guard !checking else { return }
        await runCheck { [self] in
            if flush { try await self.flush() }
            // Điểm danh trước, lớp sau: không để lưu trữ lớp khi còn điểm danh chưa gửi.
            guard try await attendanceSettled(flushed: flush) else { return }
            let classes = roles?.contains(Roles.teacher) == true ? try await source.countActiveClasses() : 0
            try Task.checkCancellation()
            if classes > 0 {
                step = .activeClasses(classes)
            } else {
                step = .code
                rejected = false
                otp.open()
            }
        }
    }

    private func flush() async throws {
        untold.formUnion(try await source.sync())
        try Task.checkCancellation()
    }

    private func runCheck(_ block: @escaping () async throws -> Void) async {
        checking = true
        failure = nil
        syncFailed = false
        let task = Task {
            do {
                try await block()
            } catch {
                // Lùi giữa chừng: trạng thái đã đặt lại, không ghi đè.
                if Task.isCancelled { return }
                // Không kiểm tra được thì không đi tiếp. M09 giữ nguyên màn, bấm lại được.
                if case .unconfirmed = step {} else {
                    step = .warning
                    failure = Self.failure(of: error)
                }
            }
            if !Task.isCancelled { checking = false }
        }
        checkTask = task
        await task.value
    }

    private static func failure(of error: any Error) -> Failure {
        let kind = (error as? APIError)?.kind
        return kind == .offline || kind == .timeout ? .network : .other
    }

    /// `true` khi không còn điểm danh nào ngoài phần người dùng đã đồng ý bỏ; ngược lại hiện M06 hoặc M07.
    private func attendanceSettled(flushed: Bool) async throws -> Bool {
        let left = try await source.unsynced()
        try Task.checkCancellation()
        let refused = left.refused
        let waiting = left.waiting
        if waiting.isEmpty && untold.isEmpty && dropped.isSuperset(of: refused) { return true }
        let told = waiting.isEmpty ? untold : []
        if case .unconfirmed = step {} else { step = .unsynced(left.pending.union(told).count) }
        unsendable = told.count
        syncFailed = flushed && !waiting.isEmpty
        // Chỉ hỏi bỏ khi mọi lô gửi được đã gửi xong và đã đọc buổi nào không gửi được.
        drop = waiting.isEmpty && told.isEmpty ? DropRequest(sessions: refused, awaitingUpgrade: refused == left.awaitingUpgrade) : nil
        return false
    }

    private func handle(_ result: DeletionResult) async {
        let next: Step
        switch result {
        // Giữ màn khóa: `AppModel` đã về Đăng nhập.
        case .deleted: return
        case .unconfirmed(let signedIn): next = .unconfirmed(signedIn: signedIn)
        case .blocked(.staff): next = .hasStaff
        case .blocked(.classes): next = .activeClasses((try? await source.countActiveClasses()).flatMap { $0 > 0 ? $0 : nil })
        case .wrongCode(let left):
            otp.rejected(attemptsLeft: left)
            next = .code
        case .locked(let seconds):
            otp.locked(seconds: seconds)
            next = .code
        case .rejected: next = .code
        }
        step = next
        deleting = false
        unsendable = 0
        rejected = result == .rejected
    }
}
