import Foundation
import Testing
@testable import DayHoc

/// Nhường luồng cho các `Task` đang chờ trên `MainActor` chạy hết phần chạy được.
@MainActor
func runPending() async {
    for _ in 0..<30 { await Task.yield() }
}

/// Đồng hồ giả: thời gian chỉ trôi khi gọi `advance`.
@MainActor
final class ManualClock {
    private(set) var now = Duration.zero
    private var waiters: [(until: Duration, go: CheckedContinuation<Void, Never>)] = []

    func sleep(_ d: Duration) async throws {
        let until = now + d
        await withCheckedContinuation { waiters.append((until, $0)) }
        try Task.checkCancellation()
    }

    /// Mốc kế tiếp tới `end`; chưa thấy thì chờ thêm một nhịp thật, vì máy chậm có khi chưa kịp gọi lại `sleep`.
    private func nextDue(by end: Duration) async -> Duration? {
        func due() -> Duration? { waiters.map(\.until).min().flatMap { $0 <= end ? $0 : nil } }
        if let next = due() { return next }
        try? await Task.sleep(for: .milliseconds(30))
        await runPending()
        return due()
    }

    func advance(_ total: Duration) async {
        await runPending()
        let end = now + total
        while let next = await nextDue(by: end) {
            now = max(now, next)
            let due = waiters.filter { $0.until <= now }
            waiters.removeAll { $0.until <= now }
            due.forEach { $0.go.resume() }
            await runPending()
        }
        now = end
    }

    /// Đánh thức mọi nơi đang chờ để `Task` của ca này kết thúc.
    func finish() {
        waiters.forEach { $0.go.resume() }
        waiters = []
    }
}

func limited(_ sec: Int?) -> APIError { APIError(kind: .http, status: 429, code: "RATE_LIMITED", retryAfterSec: sec) }

/// A7 và bảng "màn nhập mã" của dot1-ui.md. Cùng ca kiểm thử với `OtpEntryTest` bên Android.
@MainActor
final class OtpEntryTests {
    private let clock = ManualClock()
    private var sent: [String] = []
    private var sendError: APIError?
    private var emailError: APIError?

    private func entry() -> OtpEntry {
        OtpEntry(
            loadEmail: { [unowned self] in
                if let emailError { throw emailError }
                return "lan@example.com"
            },
            send: { [unowned self] in
                sent.append($0)
                if let sendError { throw sendError }
            },
            now: { [clock] in clock.now },
            sleep: { [clock] in try await clock.sleep($0) }
        )
    }

    private func opened() async -> OtpEntry {
        let otp = entry()
        otp.open()
        await runPending()
        return otp
    }

    private func end(_ otp: OtpEntry) async {
        otp.close()
        clock.finish()
        await runPending()
    }

    @Test func sendsThenCountsDownSixtySecondsBeforeResend() async {
        let otp = entry()
        otp.open()
        #expect(otp.sending)
        #expect(!otp.inputEnabled)
        await runPending()
        #expect(otp.email == "lan@example.com")
        #expect(otp.inputEnabled)
        #expect(otp.resendIn == 60)
        otp.sendCode()
        await runPending()
        #expect(sent.count == 1)
        await clock.advance(.seconds(59))
        #expect(otp.resendIn == 1)
        await clock.advance(.seconds(1))
        #expect(otp.resendIn == 0)
        otp.sendCode()
        await runPending()
        #expect(sent.count == 2)
        await end(otp)
    }

    @Test func doubleTapSendsOneCode() async {
        let otp = entry()
        otp.sendCode()
        otp.sendCode()
        await runPending()
        #expect(sent.count == 1)
        await end(otp)
    }

    @Test func acceptsSixDigitsOnly() async {
        let otp = entry()
        otp.enterCode("1")
        #expect(otp.code == "")
        otp.open()
        await runPending()
        otp.enterCode("12a34 5")
        #expect(otp.code == "12345")
        #expect(!otp.canSubmit)
        otp.enterCode("1234567")
        #expect(otp.code == "123456")
        #expect(otp.canSubmit)
        await end(otp)
    }

    @Test func wrongCodeDisablesSubmitUntilEdited() async {
        let otp = await opened()
        otp.enterCode("123456")
        otp.rejected(attemptsLeft: 3)
        #expect(otp.failure == .wrong(attemptsLeft: 3))
        #expect(otp.code == "123456")
        #expect(!otp.canSubmit)
        otp.enterCode("123456")
        #expect(!otp.canSubmit)
        otp.enterCode("12345")
        #expect(otp.failure == nil)
        otp.enterCode("123457")
        #expect(otp.canSubmit)
        await end(otp)
    }

    @Test func freshCodeAlsoRejectedMeansTooManyAttempts() async {
        let otp = await opened()
        otp.rejected(attemptsLeft: nil)
        #expect(otp.failure == .expired)
        await clock.advance(.seconds(61))
        otp.sendCode()
        await runPending()
        #expect(otp.failure == nil)
        otp.rejected(attemptsLeft: nil)
        #expect(otp.failure == .tooMany)
        #expect(!otp.inputEnabled)
        await end(otp)
    }

    @Test func twoCodesThatReallyExpiredAreNotTooMany() async {
        let otp = await opened()
        await clock.advance(.seconds(301))
        otp.rejected(attemptsLeft: nil)
        otp.sendCode()
        await runPending()
        await clock.advance(.seconds(301))
        otp.rejected(attemptsLeft: nil)
        #expect(otp.failure == .expired)
        await end(otp)
    }

    @Test func sameExpiredCodeTwiceIsNotTooMany() async {
        let otp = await opened()
        otp.rejected(attemptsLeft: nil)
        otp.rejected(attemptsLeft: nil)
        #expect(otp.failure == .expired)
        await end(otp)
    }

    @Test func lockBlocksInputCountsDownThenClearsOldCode() async {
        let otp = await opened()
        otp.enterCode("123456")
        otp.locked(seconds: 900)
        #expect(otp.lockedFor == 900)
        #expect(!otp.inputEnabled)
        #expect(!otp.canSubmit)
        await clock.advance(.seconds(100))
        otp.sendCode()
        await runPending()
        #expect(sent.count == 1)
        await clock.advance(.seconds(800))
        #expect(otp.lockedFor == 0)
        #expect(otp.code == "")
        #expect(otp.inputEnabled)
        await end(otp)
    }

    @Test func shortWaitMeansPreviousCodeStillWorks() async {
        let otp = await opened()
        otp.close()
        sendError = limited(40)
        otp.open()
        await runPending()
        #expect(otp.inputEnabled)
        #expect(otp.failure == nil)
        #expect(otp.resendIn == 40)
        await end(otp)
    }

    @Test func shortWaitWithoutAnySendAllowsInputButDoesNotClaimSent() async {
        sendError = limited(40)
        let otp = await opened()
        #expect(otp.inputEnabled)
        #expect(!otp.sentHere)
        #expect(otp.failure == nil)
        #expect(otp.resendIn == 40)
        otp.enterCode("123456")
        #expect(otp.canSubmit)
        sendError = nil
        await clock.advance(.seconds(40))
        otp.sendCode()
        await runPending()
        #expect(otp.sentHere)
        await end(otp)
    }

    @Test func leavingAndReopeningWhileLimitedKeepsCountingWithoutSending() async {
        sendError = limited(1_441)
        let otp = await opened()
        otp.close()
        await clock.advance(.seconds(441))
        sendError = nil
        otp.open()
        await runPending()
        #expect(sent.count == 1)
        #expect(otp.failure == .sendLimited)
        #expect(otp.resendIn == 1_000)
        await clock.advance(.seconds(1_000))
        #expect(otp.failure == nil)
        otp.sendCode()
        await runPending()
        #expect(sent.count == 2)
        #expect(otp.inputEnabled)
        await end(otp)
    }

    @Test func hourlyLimitShowsMinutesAndBlocksInput() async {
        sendError = limited(1_441)
        let otp = await opened()
        #expect(otp.failure == .sendLimited)
        #expect(waitMinutes(otp.resendIn) == 25)
        #expect(!otp.inputEnabled)
        await clock.advance(.seconds(1_441))
        #expect(otp.failure == nil)
        #expect(otp.resendIn == 0)
        await end(otp)
    }

    @Test func offlineLoadingEmailOrSendingCanRetryAtOnce() async {
        emailError = APIError(kind: .offline)
        let otp = await opened()
        #expect(otp.failure == .sendFailed)
        #expect(!otp.sending)
        #expect(sent.isEmpty)
        emailError = nil
        sendError = APIError(kind: .timeout)
        otp.sendCode()
        await runPending()
        #expect(otp.failure == .sendFailed)
        sendError = nil
        otp.sendCode()
        await runPending()
        #expect(otp.inputEnabled)
        await end(otp)
    }

    @Test func closingDropsResultOfSendInFlight() async {
        let otp = entry()
        otp.sendCode()
        otp.close()
        await runPending()
        #expect(!otp.codeSent)
        #expect(!otp.sending)
    }
}
