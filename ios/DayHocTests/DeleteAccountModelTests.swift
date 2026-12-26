import Foundation
import Testing
@testable import DayHoc

/// Cùng ca kiểm thử với `DeleteAccountViewModelTest` bên Android.
@MainActor
final class DeleteAccountModelTests {
    private var roles: () throws -> [String] = { [Roles.teacher, Roles.parent] }
    private var classes: () throws -> Int = { 0 }
    private var left = OutboxSessions()
    /// Điểm danh còn lại sau khi bấm đồng bộ.
    private var afterSync: OutboxSessions?
    private var unsendable: Set<String> = []
    private var emailError: APIError?
    private var unsyncedError: (any Error)?
    private var unsyncedGate: AsyncGate?
    private var syncs = 0
    private var classChecks = 0
    private var sent: [String] = []
    private var cleaned: [String?] = []
    private let api = FakeAccountAPI()
    private lazy var deletion = AccountDeletion(
        send: { [api] in await api.send($0) }, tokens: InMemoryTokenStore(Tokens(accessToken: "at", refreshToken: "rt")),
        refresh: { _ in throw lostReply }, userId: { "u1" }, cleanUp: { [unowned self] in cleaned.append($0) }, retryDelay: .zero
    )

    private func model() -> DeleteAccountModel {
        DeleteAccountModel(source: DeleteAccountSource(
            roles: { [unowned self] in try roles() },
            email: { [unowned self] in
                if let emailError { throw emailError }
                return "lan@example.com"
            },
            sendOtp: { [unowned self] in sent.append($0) },
            countActiveClasses: { [unowned self] in
                classChecks += 1
                return try classes()
            },
            unsynced: { [unowned self] in
                await unsyncedGate?.wait()
                if let unsyncedError { throw unsyncedError }
                return left
            },
            sync: { [unowned self] in
                syncs += 1
                if let afterSync { left = afterSync }
                return unsendable
            }
        ), deletion: deletion)
    }

    private func loaded() async -> DeleteAccountModel {
        let m = model()
        await m.load()
        return m
    }

    private func atCode() async -> DeleteAccountModel {
        let m = await loaded()
        await m.proceed()
        await runPending()
        #expect(m.step == .code)
        return m
    }

    /// Lệnh xóa đã gửi hai lần mà mất phản hồi.
    private func atUnconfirmed(then replies: APIError?...) async -> DeleteAccountModel {
        api.replies = [lostReply, lostReply] + replies
        let m = await atCode()
        m.enterCode("123456")
        await m.delete()
        #expect(m.step == .unconfirmed(signedIn: true))
        return m
    }

    private func waiting(_ s: String...) -> OutboxSessions { OutboxSessions(pending: Set(s)) }
    private func failed(_ s: String...) -> OutboxSessions { OutboxSessions(pending: Set(s), failed: Set(s)) }

    @Test func nothingInTheWaySendsCodeThenDeletesAndLocksScreen() async {
        api.replies = [nil]
        let m = await atCode()
        #expect(sent == ["lan@example.com"])
        m.enterCode("123456")
        #expect(api.calls.isEmpty)
        await m.delete()
        #expect(api.calls.count == 1)
        #expect(cleaned.count == 1)
        #expect(m.deleting)
        #expect(!m.canGoBack)
    }

    @Test func doubleTapSendsOneCommandAndBackIsLockedWhileDeleting() async {
        api.replies = [nil]
        let gate = AsyncGate()
        api.gate = gate
        let m = await atCode()
        m.enterCode("123456")
        let first = Task { await m.delete() }
        while api.calls.isEmpty { await Task.yield() }
        await m.delete()
        #expect(m.back())
        #expect(m.step == .code)
        await gate.open()
        await first.value
        #expect(api.calls.count == 1)
    }

    /// Đóng màn khi đang kiểm tra (chọn giữ tài khoản) thì không gửi mã.
    @Test func closingWhileCheckingSendsNoCode() async {
        let gate = AsyncGate()
        unsyncedGate = gate
        let m = await loaded()
        let check = Task { await m.proceed() }
        while !m.checking { await Task.yield() }
        await runPending()
        m.close()
        await gate.open()
        await check.value
        await runPending()
        #expect(sent.isEmpty)
        #expect(m.step == .warning)
    }

    /// Đóng màn không hủy lệnh xóa đã gửi.
    @Test func closingWhileDeletingLetsTheCommandFinish() async {
        api.replies = [nil]
        let gate = AsyncGate()
        api.gate = gate
        let m = await atCode()
        m.enterCode("123456")
        let delete = Task { await m.delete() }
        while api.calls.isEmpty { await Task.yield() }
        m.close()
        await gate.open()
        await delete.value
        #expect(cleaned.count == 1)
    }

    @Test func rolesFailToLoadBlocksContinueAndCanRetry() async {
        roles = { throw APIError(kind: .offline) }
        let m = await loaded()
        #expect(m.failure == .network)
        await m.proceed()
        #expect(sent.isEmpty)
        roles = { [Roles.parent] }
        await m.retry()
        #expect(m.failure == nil)
        #expect(m.roles == [Roles.parent])
    }

    @Test func unknownEmailHidesWarningAndCanRetry() async {
        emailError = APIError(kind: .offline)
        let m = await loaded()
        #expect(m.failure == .network)
        #expect(m.roles == nil)
        emailError = nil
        await m.retry()
        #expect(m.email == "lan@example.com")
        #expect(m.roles?.count == 2)
    }

    @Test func activeClassesBlockBeforeAnyCodeIsSent() async {
        classes = { 2 }
        let m = await loaded()
        await m.proceed()
        #expect(m.step == .activeClasses(2))
        #expect(sent.isEmpty)
        #expect(m.back())
        #expect(m.step == .warning)
        #expect(!m.back())
    }

    @Test func parentsAndUsersWithoutRoleSkipClassCheck() async {
        for r in [[Roles.parent], []] {
            roles = { r }
            _ = await atCode()
        }
        #expect(classChecks == 0)
    }

    @Test func classCountOfflineReturnsToWarning() async {
        classes = { throw APIError(kind: .timeout) }
        let m = await loaded()
        await m.proceed()
        #expect(m.step == .warning)
        #expect(m.failure == .network)
        #expect(sent.isEmpty)
        classes = { 0 }
        await m.retry()
        #expect(m.step == .code)
    }

    @Test func waitingAttendanceBlocksBeforeClassCheckAndContinuesAfterSync() async {
        left = waiting("s1", "s2")
        let m = await loaded()
        await m.proceed()
        #expect(m.step == .unsynced(2))
        #expect(!m.syncFailed)
        #expect(syncs == 0)
        #expect(classChecks == 0)
        afterSync = waiting("s2")
        await m.syncNow()
        #expect(m.step == .unsynced(1))
        #expect(m.syncFailed)
        afterSync = OutboxSessions()
        await m.syncNow()
        #expect(m.step == .code)
    }

    @Test func refusedBatchesAskToDropOnlyWhenNothingElseCanBeSent() async {
        left = OutboxSessions(pending: ["s1", "s2"], failed: ["s2"])
        let m = await loaded()
        await m.proceed()
        #expect(m.drop == nil)
        afterSync = failed("s2")
        await m.syncNow()
        #expect(m.drop == .init(sessions: ["s2"], awaitingUpgrade: false))
        m.keepAttendance()
        #expect(m.drop == nil)
        #expect(m.step == .unsynced(1))
        #expect(sent.isEmpty)
        await m.syncNow()
        await m.dropAttendance()
        await runPending()
        #expect(m.step == .code)
        // Chưa xóa tài khoản thì điểm danh vẫn còn trên máy.
        #expect(left.pending == ["s2"])
    }

    @Test func outOfAttemptsBatchIsSyncedAgainNotOfferedToDrop() async {
        left = OutboxSessions(pending: ["s1"], failed: ["s1"], stalled: ["s1"])
        let m = await loaded()
        await m.proceed()
        #expect(m.step == .unsynced(1))
        #expect(m.drop == nil)
        // Server vẫn lỗi: ở lại M06 với câu lỗi.
        await m.syncNow()
        #expect(syncs == 1)
        #expect(m.step == .unsynced(1))
        #expect(m.syncFailed)
        #expect(m.drop == nil)
        afterSync = OutboxSessions()
        await m.syncNow()
        #expect(m.step == .code)
    }

    @Test func awaitingUpgradeAsksToDropWithItsOwnText() async {
        left = OutboxSessions(pending: ["s1"], awaitingUpgrade: ["s1"])
        let m = await loaded()
        await m.proceed()
        #expect(m.drop == .init(sessions: ["s1"], awaitingUpgrade: true))
    }

    @Test func nonNetworkErrorsUseTheGeneralMessage() async {
        roles = { throw apiError(500, "INTERNAL") }
        let m = await loaded()
        #expect(m.failure == .other)
        roles = { [Roles.teacher] }
        await m.retry()
        unsyncedError = KeychainError(status: errSecNotAvailable)
        await m.proceed()
        #expect(m.failure == .other)
        unsyncedError = nil
        classes = { throw APIError(kind: .timeout) }
        await m.proceed()
        #expect(m.failure == .network)
        #expect(sent.isEmpty)
    }

    @Test func droppedOnSyncStaysUntilUserContinues() async {
        left = waiting("s1", "s2")
        afterSync = OutboxSessions()
        unsendable = ["s1"]
        let m = await loaded()
        await m.proceed()
        await m.syncNow()
        #expect(m.step == .unsynced(1))
        #expect(m.unsendable == 1)
        #expect(!m.syncFailed)
        #expect(sent.isEmpty)
        // Lùi rồi vào lại mà chưa bấm "Tiếp tục" thì vẫn phải báo.
        _ = m.back()
        await m.proceed()
        #expect(m.unsendable == 1)
        await m.continueWithoutUnsendable()
        #expect(m.step == .code)
        #expect(syncs == 1)
    }

    @Test func unsendableIsToldBeforeAskingToDropRefused() async {
        left = waiting("s1", "s2")
        afterSync = failed("s2")
        unsendable = ["s1"]
        let m = await loaded()
        await m.proceed()
        await m.syncNow()
        #expect(m.step == .unsynced(2))
        #expect(m.drop == nil)
        await m.continueWithoutUnsendable()
        #expect(m.drop?.sessions == ["s2"])
        #expect(m.unsendable == 0)
    }

    @Test func recheckTellsUnsendableFirstThenSends() async {
        let m = await atUnconfirmed(then: nil)
        left = waiting("s1")
        afterSync = OutboxSessions()
        unsendable = ["s1"]
        await m.recheck()
        #expect(api.calls.count == 2)
        #expect(m.unsendable == 1)
        await m.recheck()
        #expect(api.calls.count == 3)
        #expect(cleaned.count == 1)
    }

    @Test func wrongCodeAndLock() async {
        api.replies = [apiError(401, "OTP_INVALID", attemptsLeft: 4), apiError(429, "OTP_LOCKED", retryAfterSec: 600)]
        let m = await atCode()
        m.enterCode("111111")
        await m.delete()
        #expect(m.otp.failure == .wrong(attemptsLeft: 4))
        #expect(!m.deleting)
        await m.delete()
        #expect(api.calls.count == 1)
        m.enterCode("222222")
        await m.delete()
        #expect(m.otp.lockedFor == 600)
        #expect(m.otp.code == "222222")
        #expect(m.step == .code)
    }

    @Test func serverReportsClassesAndUnknownCountHasNoNumber() async {
        let blocked = apiError(409, "CONFLICT_STALE", reason: "TENANT_HAS_ACTIVE_CLASSES")
        api.replies = [blocked, blocked]
        let first = await atCode()
        classes = { 3 }
        first.enterCode("111111")
        await first.delete()
        #expect(first.step == .activeClasses(3))
        classes = { 0 }
        let second = await atCode()
        classes = { throw APIError(kind: .offline) }
        second.enterCode("111111")
        await second.delete()
        #expect(second.step == .activeClasses(nil))
    }

    @Test func staffHasItsOwnStepAndBackReturnsToWarning() async {
        api.replies = [apiError(409, "CONFLICT_STALE", reason: "OWNER_HAS_STAFF")]
        let m = await atCode()
        m.enterCode("111111")
        await m.delete()
        #expect(m.step == .hasStaff)
        #expect(m.back())
        #expect(m.step == .warning)
    }

    /// Mất mạng lúc xóa, rời màn, mở lại vẫn là M09 và gửi lại đúng lệnh cũ.
    @Test func reopeningWhileUnconfirmedResendsSameKey() async {
        let m = await atUnconfirmed(then: apiError(401, "UNAUTHENTICATED"))
        #expect(cleaned.isEmpty)
        #expect(!m.back())
        let again = await loaded()
        #expect(again.step == .unconfirmed(signedIn: true))
        async let a: Void = again.recheck()
        async let b: Void = again.recheck()
        _ = await (a, b)
        #expect(api.calls.count == 3)
        #expect(Set(api.calls.map(\.key)).count == 1)
        #expect(cleaned.count == 1)
    }

    @Test func recheckReportedWrongCodeReturnsToCodeAndCanAskNewOne() async {
        _ = await atUnconfirmed(then: apiError(401, "OTP_INVALID"))
        let again = await loaded()
        await again.recheck()
        #expect(again.step == .code)
        #expect(again.otp.failure == .expired)
        again.resendCode()
        await runPending()
        #expect(sent.count == 2)
        #expect(!deletion.pending)
    }

    /// Rời M09 rồi điểm danh tiếp: phải gửi hoặc hỏi bỏ trước khi gửi lại lệnh xóa.
    @Test func recheckWithNewAttendanceWaitsUntilSettled() async {
        let m = await atUnconfirmed(then: nil)
        left = waiting("s1")
        await m.recheck()
        #expect(syncs == 1)
        #expect(api.calls.count == 2)
        #expect(m.syncFailed)
        #expect(m.step == .unconfirmed(signedIn: true))
        afterSync = failed("s1")
        await m.recheck()
        #expect(api.calls.count == 2)
        #expect(m.drop?.sessions.count == 1)
        await m.dropAttendance()
        #expect(api.calls.count == 3)
        #expect(cleaned.count == 1)
    }

    @Test func sessionExpiredWhileUnconfirmedSwitchesToSignInAgain() async {
        let m = await atUnconfirmed()
        m.sessionExpired()
        #expect(m.step == .unconfirmed(signedIn: false))
        #expect(!m.canGoBack)
    }

    @Test func consequencesPerRole() {
        #expect(consequences(Roles.teacher).points.count == 4)
        #expect(consequences(Roles.parent).points.map(\.key) == ["delete.parent.links", "delete.parent.kept"])
        #expect(consequences(Roles.student).points.map(\.key) == ["delete.student"])
    }
}
