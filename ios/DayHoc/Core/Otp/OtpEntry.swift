import Foundation
import Observation

/// Nhập mã xác nhận một thao tác khi đã đăng nhập (T16, T17): gửi mã, đếm ngược, sai mã, hết hạn, tạm khóa.
/// Không tự gửi khi đủ 6 số; nơi dùng đọc `canSubmit` rồi báo kết quả bằng `rejected`, `locked`.
/// Cùng luật và ca kiểm thử với `OtpEntry` bên Android.
@Observable @MainActor
final class OtpEntry {
    enum Failure: Equatable {
        /// Sai mã, còn `attemptsLeft` lần.
        case wrong(attemptsLeft: Int)
        /// Mã hết hạn hoặc không còn dùng được: xin mã mới.
        case expired
        /// Mã vừa xin vẫn không dùng được: chạm trần nhập sai theo giờ của server.
        case tooMany
        /// Bị giới hạn khi gửi mã; thời gian chờ là `resendIn`.
        case sendLimited
        case sendFailed
    }

    nonisolated static let codeLength = 6
    /// Server cho gửi lại sau 60 giây.
    nonisolated static let resendAfterSec = 60
    private static let lockDefaultSec = 15 * 60
    private static let codeTTL = Duration.seconds(5 * 60)

    private(set) var email: String?
    private(set) var code = ""
    private(set) var sending = false
    /// Có thể đã có mã trong hộp thư: cho nhập.
    private(set) var codeSent = false
    /// Chắc chắn đã gửi mã từ màn này: mới hiện "đã gửi tới".
    private(set) var sentHere = false
    private(set) var resendIn = 0
    private(set) var lockedFor = 0
    private(set) var failure: Failure?

    /// Lỗi thuộc về mã đang nhập: tắt nút gửi cho tới khi sửa mã.
    var codeRejected: Bool {
        switch failure {
        case .wrong, .expired, .tooMany: true
        default: false
        }
    }
    var inputEnabled: Bool { codeSent && !sending && lockedFor == 0 && failure != .tooMany }
    var canSubmit: Bool { inputEnabled && code.count == Self.codeLength && !codeRejected }

    // `@MainActor`: không nhảy sang luồng khác rồi về, nên thứ tự chạy không đổi khi máy tải cao.
    /// Email của tài khoản.
    private let loadEmail: @MainActor () async throws -> String
    private let send: @MainActor (String) async throws -> Void
    /// Mốc thời gian đơn điệu, tính cả lúc máy ngủ.
    private let now: () -> Duration
    private let sleep: @MainActor (Duration) async throws -> Void

    @ObservationIgnored private var sendTask: Task<Void, Never>?
    @ObservationIgnored private var resendTask: Task<Void, Never>?
    @ObservationIgnored private var lockTask: Task<Void, Never>?
    @ObservationIgnored private var sentAt: Duration?
    /// Còn bị giới hạn gửi tới mốc này; giữ qua `close` để mở lại không gửi thừa.
    @ObservationIgnored private var limitedUntil: Duration?
    /// `sentAt` của mã đã báo `expired`; `nil` khi lần gần nhất không phải vậy.
    @ObservationIgnored private var expiredCodeSentAt: Duration?

    init(
        loadEmail: @escaping @MainActor () async throws -> String,
        send: @escaping @MainActor (String) async throws -> Void,
        now: @escaping () -> Duration = { [start = ContinuousClock.now] in start.duration(to: .now) },
        sleep: @escaping @MainActor (Duration) async throws -> Void = { try await Task.sleep(for: $0) }
    ) {
        self.loadEmail = loadEmail
        self.send = send
        self.now = now
        self.sleep = sleep
    }

    /// Bắt đầu lại từ đầu và gửi mã. Mã gửi chưa tới 60 giây thì server báo chờ, mã đó vẫn dùng được.
    func open() {
        close()
        sendCode()
    }

    func close() {
        for task in [sendTask, resendTask, lockTask] { task?.cancel() }
        code = ""
        sending = false
        codeSent = false
        sentHere = false
        resendIn = 0
        lockedFor = 0
        failure = nil
    }

    func enterCode(_ input: String) {
        let digits = String(input.filter { ("0"..."9").contains($0) }.prefix(Self.codeLength))
        guard inputEnabled, digits != code else { return }
        if codeRejected { failure = nil }
        code = digits
    }

    func sendCode() {
        guard !sending, resendIn == 0, lockedFor == 0 else { return }
        if let limitedUntil, limitedUntil > now() {
            failure = .sendLimited
            return startResend(until: limitedUntil)
        }
        sending = true
        failure = nil
        sendTask = Task {
            do {
                let to: String
                if let email { to = email } else { to = try await loadEmail() }
                if Task.isCancelled { return }
                email = to
                try await send(to)
                if Task.isCancelled { return }
                sentAt = now()
                sending = false
                codeSent = true
                sentHere = true
                code = ""
                startResend(until: now() + .seconds(Self.resendAfterSec))
            } catch {
                if Task.isCancelled || error is CancellationError { return }
                sending = false
                sendFailed(error as? APIError)
            }
        }
    }

    private func sendFailed(_ error: APIError?) {
        guard let error, error.status == 429 else {
            failure = .sendFailed
            return
        }
        let wait = error.retryAfterSec ?? Self.resendAfterSec
        let until = now() + .seconds(wait)
        if wait <= Self.resendAfterSec {
            // Chờ ngắn = thường là vừa gửi một mã xong (vd mở lại màn): cho nhập, nhưng chỉ ghi "đã gửi" khi màn này từng gửi được.
            codeSent = true
            sentHere = sentAt != nil
        } else {
            failure = .sendLimited
            limitedUntil = until
        }
        startResend(until: until)
    }

    /// Mã vừa dùng xong: lần `open` sau không ghi là mã cũ còn trong hộp thư.
    func consumed() {
        sentAt = nil
        expiredCodeSentAt = nil
    }

    /// Server từ chối mã. `attemptsLeft` `nil` = mã không còn dùng được.
    func rejected(attemptsLeft: Int?) {
        if let attemptsLeft {
            failure = .wrong(attemptsLeft: attemptsLeft)
        } else if let previous = expiredCodeSentAt, let sentAt, sentAt != previous, now() - sentAt < Self.codeTTL {
            // Đã xin mã mới sau lần trước, mã đó còn trong hạn 5 phút mà vẫn bị từ chối.
            failure = .tooMany
        } else {
            failure = .expired
        }
        expiredCodeSentAt = failure == .expired ? sentAt : nil
        // Tới được bước gửi lệnh thì đã từng có mã (kể cả khi màn mở lại): cho sửa mã.
        codeSent = true
    }

    /// Nhập sai quá số lần: khóa ô nhập; hết giờ thì mã cũ cũng đã hết hạn nên xóa mã đang nhập.
    func locked(seconds: Int?) {
        lockTask?.cancel()
        failure = nil
        lockTask = countdown(until: now() + .seconds(seconds ?? Self.lockDefaultSec)) { [weak self] left in
            self?.lockedFor = left
            if left == 0 { self?.code = "" }
        }
    }

    private func startResend(until: Duration) {
        resendTask?.cancel()
        resendTask = countdown(until: until) { [weak self] left in
            self?.resendIn = left
            if left == 0, self?.failure == .sendLimited { self?.failure = nil }
        }
    }

    /// Theo đồng hồ, không cộng dồn từng giây: app ngủ rồi mở lại vẫn đúng giờ còn lại.
    private func countdown(until end: Duration, _ set: @escaping (Int) -> Void) -> Task<Void, Never> {
        let (now, sleep) = (now, sleep)
        func left() -> Int { max(0, Int(((end - now()) / .seconds(1)).rounded(.up))) }
        set(left())
        return Task {
            while left() > 0 {
                do { try await sleep(.seconds(1)) } catch { return }
                if Task.isCancelled { return }
                set(left())
            }
        }
    }
}

/// Số phút làm tròn lên cho "Thử lại sau {n} phút".
func waitMinutes(_ seconds: Int) -> Int { (seconds + 59) / 60 }
