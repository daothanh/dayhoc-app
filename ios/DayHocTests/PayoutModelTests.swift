import Foundation
import Testing
@testable import DayHoc

/// Ghi lại mọi lệnh; `replies` lần lượt là lỗi, `nil` = thành công. Hết kịch bản thì hỏng test.
@MainActor
private final class FakePayoutAPI {
    struct Call: Equatable {
        let write: PayoutWrite
        let key: String
        let token: String
    }

    var items: () async throws -> [PayoutAccountDTO] = { [payout1, payout2] }
    var lists = 0
    var calls: [Call] = []
    var replies: [APIError?] = []
    var gate: AsyncGate?
    /// Danh sách sau lệnh thành công.
    var after: [PayoutAccountDTO]?

    func list() async throws -> [PayoutAccountDTO] {
        lists += 1
        return try await items()
    }

    func send(_ write: PayoutWrite, _ key: String, _ token: String) async -> SendFailure? {
        calls.append(Call(write: write, key: key, token: token))
        await gate?.wait()
        guard !replies.isEmpty else {
            Issue.record("gửi thừa một lệnh")
            return SendFailure(lostReply)
        }
        if let error = replies.removeFirst() { return SendFailure(error) }
        if let after { items = { after } }
        return nil
    }

    var creates: [CreatePayoutRequest] { calls.compactMap { if case .create(let b) = $0.write { b } else { nil } } }
}

/// Cùng ca kiểm thử với `PayoutViewModelTest` bên Android.
@MainActor
final class PayoutModelTests {
    private let api = FakePayoutAPI()
    private let tokens = InMemoryTokenStore(Tokens(accessToken: "at", refreshToken: "rt"))
    private let clock = ManualClock()
    private var refresh: () async throws -> Void = { Issue.record("không được làm mới phiên") }
    private var banks: () async throws -> [BankDTO] = { [vcb, tcb, oldBank] }
    private var emailGate: AsyncGate?
    private var emailFails = false
    private var otpSent = 0
    private var ids = 0
    private let invalid = apiError(401, "OTP_INVALID")

    private func launch(adding: Bool = false) async -> PayoutModel {
        let m = PayoutModel(
            loadAccounts: { [api] in try await api.list() },
            sender: PayoutSender(tokens: tokens, refresh: { [unowned self] _ in try await refresh() }, write: { [api] in await api.send($0, $1, $2) }),
            loadBanks: { [unowned self] in try await banks() },
            loadEmail: { [unowned self] in
                if emailFails { throw APIError(kind: .offline) }
                return "lan@example.com"
            },
            otp: OtpEntry(
                loadEmail: { [unowned self] in
                    await emailGate?.wait()
                    return "lan@example.com"
                },
                send: { [unowned self] _ in otpSent += 1 },
                now: { [clock] in clock.now }, sleep: { [clock] in try await clock.sleep($0) }
            ),
            newId: { [unowned self] in
                ids += 1
                return "id-\(ids)"
            },
            adding: adding
        )
        m.start()
        await runPending()
        return m
    }

    /// Đánh thức các đồng hồ đếm ngược còn chờ để `Task` của ca này kết thúc.
    private func end(_ m: PayoutModel) async {
        m.otp.close()
        clock.finish()
        await runPending()
    }

    private func fillAdd(_ m: PayoutModel) async {
        if m.step == .list { m.openAdd() }
        m.setBank("970436")
        m.setNumber("0123456789")
        m.setName("Nguyễn Thị Lan")
        #expect(m.submitForm() == nil)
        #expect(m.step == .review)
        m.confirmReview()
        await runPending()
    }

    private func atCode(_ replies: APIError?...) async -> PayoutModel {
        api.replies = replies
        let m = await launch()
        await fillAdd(m)
        return m
    }

    private func code(_ m: PayoutModel, _ code: String = "123456") async {
        m.enterCode(code)
        await submitCode(m)
    }

    private func submitCode(_ m: PayoutModel) async {
        m.submitCode()
        await runPending()
    }

    private func submitForm(_ m: PayoutModel) async {
        m.submitForm()
        await runPending()
    }

    /// Đổi số ở màn sửa đang mở, xem lại, xin mã.
    private func editNumber(_ m: PayoutModel, _ no: String = "123456") async {
        m.setNumber(no)
        m.submitForm()
        #expect(m.step == .review)
        m.confirmReview()
        await runPending()
    }

    private func askDelete(_ m: PayoutModel, _ account: PayoutAccountDTO) async {
        m.openAccount(account)
        m.askDelete()
        await runPending()
    }

    private func confirmDelete(_ m: PayoutModel) async {
        m.confirmDelete()
        await runPending()
    }

    private func added(_ id: String) -> PayoutAccountDTO {
        PayoutAccountDTO(id: id, bankBin: "970436", accountNoMasked: "******6789", accountName: "NGUYEN THI LAN")
    }

    private func offline() { api.items = { throw APIError(kind: .offline) } }

    private var fullSet: [PayoutAccountDTO] {
        (0..<5).map { PayoutAccountDTO(id: "x\($0)", bankBin: "970407", accountNoMasked: "******1111", accountName: "LAN") }
    }

    private func reviewed(bin: String) -> PayoutWrite {
        .update(id: "a1", UpdatePayoutRequest(bankBin: bin, accountNo: "123456", accountName: "NGUYEN THI LAN", otpCode: "123456"))
    }

    // MARK: Nội dung chưa lưu, để nhận lời mời hỏi trước khi thay màn

    @Test func unsavedOnlyAfterTypingAndClearedOnceSaved() async {
        let m = await launch()
        #expect(!m.hasUnsavedChanges)
        m.openAdd()
        #expect(!m.hasUnsavedChanges, "mở form chưa nhập gì")
        m.setNumber("012")
        #expect(m.hasUnsavedChanges)
        _ = m.back()
        m.confirmDiscard()
        #expect(!m.hasUnsavedChanges)
        await fillAdd(m)
        #expect(m.hasUnsavedChanges, "đang nhập mã")
        #expect(!m.resultUnknown)
        api.replies = [nil]
        await code(m)
        #expect(m.step == .list)
        #expect(!m.hasUnsavedChanges)
        await end(m)
    }

    @Test func unknownResultStaysUnsavedEvenBackAtTheList() async {
        let m = await atCode(lostReply, nil)
        await code(m)
        #expect(m.resultUnknown)
        _ = m.back()
        await runPending()
        #expect(m.step == .list)
        #expect(m.resultUnknown && m.hasUnsavedChanges)
        m.openAdd()
        await submitCode(m)
        #expect(!m.resultUnknown && !m.hasUnsavedChanges)
        await end(m)
    }

    @Test func addingDirectlyIsUnsavedUntilAdded() async {
        api.items = { [] }
        api.replies = [lostReply, nil]
        let m = await launch(adding: true)
        #expect(!m.hasUnsavedChanges)
        await fillAdd(m)
        #expect(m.hasUnsavedChanges && !m.resultUnknown)
        let gate = AsyncGate()
        api.gate = gate
        await code(m)
        #expect(m.sending)
        await gate.open()
        await runPending()
        #expect(!m.sending && m.resultUnknown)
        await submitCode(m)
        #expect(m.closed == true)
        #expect(!m.hasUnsavedChanges)
        #expect(!m.sending, "đã lưu xong, chỉ chờ đóng màn")
        await end(m)
    }

    @Test func lostRenameIsUnsavedUntilSaved() async {
        let m = await launch()
        m.openAccount(payout1)
        m.setName("Tên Mới")
        #expect(!m.resultUnknown)
        api.replies = [lostReply, nil]
        await submitForm(m)
        #expect(m.resultUnknown)
        await submitForm(m)
        #expect(!m.resultUnknown && !m.hasUnsavedChanges)
        await end(m)
    }

    @Test func refusedRenameRetryLeavesOnlyTheUnsavedForm() async {
        let m = await launch()
        m.openAccount(payout1)
        m.setName("Tên Mới")
        api.replies = [lostReply, apiError(409, "CONFLICT_STALE")]
        await submitForm(m)
        #expect(m.resultUnknown)
        await submitForm(m)
        #expect(api.calls.count == 2)
        #expect(api.calls.first == api.calls.last)
        #expect(m.notice == .failed)
        #expect(!m.resultUnknown)
        #expect(m.hasUnsavedChanges)
        #expect(m.step == .form)
        await end(m)
    }

    // MARK: Danh sách

    @Test func listLoadsEmptyFailsAndRetries() async {
        offline()
        let m = await launch()
        #expect(m.failed && m.items == nil)
        api.items = { [] }
        m.load()
        #expect(!m.failed)
        await runPending()
        #expect(m.items == [])
        #expect(m.email == "lan@example.com")
    }

    @Test func lateLoadDoesNotOverwriteNewerOne() async {
        let gate = AsyncGate()
        api.items = {
            await gate.wait()
            return [payout1]
        }
        let m = await launch()
        api.items = { [payout2] }
        m.load()
        await runPending()
        await gate.open()
        await runPending()
        #expect(m.items == [payout2])
    }

    @Test func fullOrUnloadedListDoesNotOpenAdd() async {
        let full = fullSet
        api.items = { full }
        let m = await launch()
        m.openAdd()
        #expect(m.step == .list)
        offline()
        m.load()
        await runPending()
        m.openAdd()
        #expect(m.step == .list)
    }

    @Test func bankCatalogFailureKeepsListAndCanRetry() async {
        banks = { throw APIError(kind: .timeout) }
        let m = await launch()
        #expect(m.banksFailed)
        #expect(m.items?.count == 2)
        banks = { [vcb] }
        m.retryBanks()
        await runPending()
        #expect(m.banks == [vcb])
        #expect(!m.banksFailed)
    }

    // MARK: Mở thẳng màn thêm (M18)

    private func adding(_ replies: APIError?...) async -> PayoutModel {
        api.replies = replies
        let m = await launch(adding: true)
        await fillAdd(m)
        return m
    }

    /// `id` đã gửi ở lệnh thêm đầu tiên.
    private var sentId: String { api.creates.first?.id ?? "" }

    @Test func directAddClosesWhenAddedWithoutShowingList() async {
        api.items = { [] }
        api.replies = [nil]
        let m = await launch(adding: true)
        #expect(m.step == .form)
        await fillAdd(m)
        let lists = api.lists
        await code(m)
        #expect(m.closed == true)
        #expect(m.step == .code)
        #expect(m.message == nil)
        #expect(api.lists == lists)
        // Bấm thêm lần nữa trong lúc màn đang đóng: không gửi gì.
        await submitCode(m)
        #expect(m.back())
        #expect(api.calls.count == 1)
        await end(m)
    }

    @Test func directAddBackClosesDirtyAsksFirst() async {
        api.items = { [] }
        let clean = await launch(adding: true)
        #expect(clean.back())
        #expect(clean.closed == false)

        let m = await launch(adding: true)
        m.setNumber("0123")
        #expect(m.back())
        #expect(m.closed == nil)
        #expect(m.dialog == .discard(.close))
        m.confirmDiscard()
        #expect(m.closed == false)
        #expect(m.form == PayoutForm())
    }

    @Test func directAddWorksWhileListOffline() async {
        offline()
        let m = await adding()
        #expect(m.step == .code)
        #expect(m.closed == nil)
        await end(m)
    }

    @Test func directAddLostReplyThenBackClosesWhenListHasIt() async {
        api.items = { [] }
        let m = await adding(lostReply)
        await code(m)
        #expect(m.unknown)
        #expect(m.closed == nil)
        let saved = added(sentId)
        api.items = { [saved] }
        #expect(m.back())
        await runPending()
        #expect(m.closed == true)
        await end(m)
    }

    @Test func directAddWithFiveAccountsReportsOnList() async {
        let slow = AsyncGate(), full = fullSet
        api.items = {
            await slow.wait()
            return full
        }
        let m = await adding(apiError(422, "VALIDATION_FAILED"))
        await slow.open()
        await runPending()
        await code(m)
        #expect(m.closed == nil)
        #expect(m.step == .list)
        #expect(m.message == .limitReached)
        #expect(!m.back())
        await end(m)
    }

    /// App bị tắt sau khi server đã lưu: form trắng mở lại không được mời nhập trùng.
    @Test func directAddUntouchedGoesToListWhenAccountsExist() async {
        let m = await launch(adding: true)
        #expect(m.step == .list)
        #expect(m.items?.count == 2)
        #expect(m.closed == nil)
        #expect(!m.back())
    }

    @Test func directAddLateListDoesNotLeaveTypedForm() async {
        let slow = AsyncGate()
        api.items = {
            await slow.wait()
            return [payout1]
        }
        let m = await launch(adding: true)
        m.setNumber("0123")
        await slow.open()
        await runPending()
        #expect(m.items == [payout1])
        #expect(m.step == .form)
        #expect(m.form.accountNo == "0123")
    }

    @Test func directAddRefusedButSavedClosesAsAdded() async {
        for refusal in [apiError(409, "CONFLICT_STALE"), apiError(401, "OTP_INVALID")] {
            api.calls = []
            api.items = { [] }
            let m = await adding(lostReply, refusal)
            await code(m)
            let saved = added(sentId)
            api.items = { [saved] }
            await submitCode(m)
            #expect(m.closed == true)
            #expect(m.savedBefore == nil)
            await end(m)
        }
    }

    @Test func directAddSavedDifferentNumberStopsOnList() async {
        api.items = { [] }
        let m = await adding(lostReply, apiError(409, "CONFLICT_STALE"))
        await code(m)
        let id = sentId
        api.items = { [PayoutAccountDTO(id: id, bankBin: "970436", accountNoMasked: "******1111", accountName: "NGUYEN THI LAN")] }
        await submitCode(m)
        #expect(m.closed == nil)
        #expect(m.savedBefore == id)
        await end(m)
    }

    // MARK: Thêm

    @Test func missingFieldReportsFirstWrongOneAndSendsNothing() async {
        let m = await launch()
        m.openAdd()
        #expect(m.submitForm() == .bank)
        #expect(m.showErrors)
        m.setBank("970436")
        #expect(m.submitForm() == .number)
        m.setNumber("123456")
        #expect(m.submitForm() == .name)
        #expect(m.step == .form)
        #expect(otpSent == 0)
    }

    @Test func addShowsFullNumberAndSendsCodeOnlyAfterConfirming() async {
        api.replies = [nil]
        let m = await launch()
        m.openAdd()
        m.setBank("970436")
        m.setNumber("0123 456 789")
        m.setName("Nguyễn Thị Lan")
        m.submitForm()
        #expect(m.form.accountNo == "0123456789")
        #expect(m.form.accountName == "NGUYEN THI LAN")
        #expect(otpSent == 0)
        // Ô chữ báo muộn không đổi được nội dung đang xem lại.
        m.setNumber("999999")
        #expect(m.form.accountNo == "0123456789")
        m.confirmReview()
        await runPending()
        #expect(otpSent == 1)
        api.after = [payout1, payout2, added("id-1")]
        await code(m)
        #expect(api.calls.single?.token == "at")
        #expect(api.creates == [CreatePayoutRequest(id: "id-1", bankBin: "970436", accountNo: "0123456789", accountName: "NGUYEN THI LAN", otpCode: "123456")])
        #expect(m.message == .added)
        #expect(m.step == .list)
        #expect(m.items?.count == 3)
        // Số đầy đủ không ở lại trong bộ nhớ của màn.
        #expect(m.form == PayoutForm())
        await end(m)
    }

    @Test func backFromCodeAndReviewKeepsContent() async {
        let m = await atCode()
        #expect(m.back())
        #expect(m.step == .review)
        #expect(m.back())
        #expect(m.step == .form)
        #expect(m.form.accountNo == "0123456789")
        #expect(m.back())
        #expect(m.dialog == .discard(.close))
        m.confirmDiscard()
        #expect(m.step == .list)
        #expect(m.form == PayoutForm())
        #expect(!m.back())
        await end(m)
    }

    @Test func doubleTapSendsOnceAndLocksBackAndCodeWhileSending() async {
        let gate = AsyncGate()
        api.gate = gate
        let m = await atCode(nil)
        await code(m)
        m.submitCode()
        m.enterCode("999999")
        #expect(m.back())
        await runPending()
        #expect(api.calls.count == 1)
        #expect(m.step == .code)
        #expect(m.otp.code == "123456")
        await gate.open()
        await runPending()
        #expect(m.message == .added)
        await end(m)
    }

    @Test func lostReplyLocksCodeAndRetryResendsSameRequestAndKey() async {
        let m = await atCode(lostReply, nil)
        await code(m)
        #expect(m.unknown)
        #expect(m.notice == .unknown)
        m.enterCode("999999")
        m.resendCode()
        await runPending()
        #expect(m.otp.code == "123456")
        #expect(otpSent == 1)
        await submitCode(m)
        #expect(api.calls.count == 2)
        #expect(api.calls.allSatisfy { $0 == api.calls[0] })
        #expect(m.message == .added)
        await end(m)
    }

    /// D1-27.
    @Test func lostReplyNotSavedThenNewCodeKeepsOneIdWithNewKey() async {
        let m = await atCode(lostReply, invalid, nil)
        await code(m)
        await submitCode(m)
        #expect(!m.unknown)
        #expect(m.notice == .codeUsed)
        #expect(m.form.accountNo == "0123456789")
        await clock.advance(.seconds(61))
        m.resendCode()
        await runPending()
        #expect(otpSent == 2)
        await code(m, "654321")
        #expect(api.creates.count == 3)
        #expect(Set(api.creates.map(\.id)).count == 1)
        #expect(api.creates.last?.otpCode == "654321")
        #expect(api.creates.last?.accountNo == "0123456789")
        #expect(api.calls[0].key == api.calls[1].key)
        #expect(api.calls[1].key != api.calls.last?.key)
        #expect(m.message == .added)
        await end(m)
    }

    @Test(arguments: [409, 401]) func lostReplyRefusedButListedSaysSavedBefore(status: Int) async throws {
        api.items = { [payout1] }
        let m = await atCode(lostReply, status == 409 ? apiError(409, "CONFLICT_STALE") : invalid)
        await code(m)
        let saved = added(try #require(api.creates.single).id)
        api.items = { [payout1, saved] }
        await submitCode(m)
        #expect(m.step == .list)
        #expect(m.savedBefore == saved.id)
        #expect(m.message == nil)
        #expect(m.form == PayoutForm())
        await end(m)
    }

    @Test func lostReplyRefusedWithoutListStaysUnknownAndRetryOnlyReloads() async throws {
        let m = await atCode(lostReply, invalid)
        await code(m)
        offline()
        await submitCode(m)
        #expect(m.unknown)
        let saved = added(try #require(api.creates.first).id)
        api.items = { [saved] }
        await submitCode(m)
        #expect(api.calls.count == 2)
        #expect(m.savedBefore == saved.id)
        await end(m)
    }

    @Test func idTakenElsewhereUsesNewIdNextTime() async {
        let m = await atCode(apiError(409, "CONFLICT_STALE"), nil)
        await code(m)
        #expect(m.notice == .failed)
        #expect(m.form.accountNo == "0123456789")
        await submitCode(m)
        #expect(Set(api.creates.map(\.id)).count == 2)
        await end(m)
    }

    @Test func leavingUnknownReportsAddedWhenListHasIt() async throws {
        let m = await atCode(lostReply)
        await code(m)
        let saved = added(try #require(api.creates.single).id)
        api.items = { [payout1, saved] }
        #expect(m.back())
        await runPending()
        #expect(m.message == .added)
        #expect(m.form == PayoutForm())
        m.openAdd()
        #expect(m.step == .form)
        await end(m)
    }

    @Test func leavingUnknownNotListedReopensSameRequestWithContent() async {
        let m = await atCode(lostReply, invalid, nil)
        await code(m)
        _ = m.back()
        await runPending()
        #expect(m.step == .list)
        m.openAccount(payout2)
        #expect(m.step == .code)
        #expect(m.unknown)
        await submitCode(m)
        #expect(api.calls.count == 2)
        #expect(api.calls.allSatisfy { $0 == api.calls[0] })
        await clock.advance(.seconds(61))
        m.resendCode()
        await runPending()
        await code(m, "654321")
        #expect(api.creates.last?.accountNo == "0123456789")
        #expect(m.message == .added)
        await end(m)
    }

    @Test func wrongCodeKeepsContentAndEditedCodeUsesNewKey() async {
        let m = await atCode(apiError(401, "OTP_INVALID", attemptsLeft: 3), nil)
        await code(m, "111111")
        #expect(api.calls.count == 1)
        #expect(m.otp.failure == .wrong(attemptsLeft: 3))
        #expect(m.notice == nil)
        await submitCode(m)
        #expect(api.calls.count == 1)
        await code(m, "222222")
        #expect(Set(api.calls.map(\.key)).count == 2)
        #expect(m.message == .added)
        await end(m)
    }

    @Test func lockedCodeCountsDownAndKeepsContent() async {
        let m = await atCode(apiError(429, "OTP_LOCKED", retryAfterSec: 900))
        await code(m)
        #expect(m.otp.lockedFor == 900)
        #expect(m.form.accountNo == "0123456789")
        await submitCode(m)
        #expect(api.calls.count == 1)
        await end(m)
    }

    @Test func notSentLimitedAndRefusedKeepContentAndSayWhy() async {
        let m = await atCode(neverSent, apiError(429, "RATE_LIMITED"), apiError(422, "VALIDATION_FAILED"))
        await code(m)
        #expect(m.notice == .notSent)
        #expect(!m.unknown)
        await submitCode(m)
        #expect(m.notice == .rate)
        await submitCode(m)
        #expect(m.notice == .failed)
        #expect(m.form.accountNo == "0123456789")
        await end(m)
    }

    @Test func otherDeviceFilledFiveReturnsToListAndSaysSo() async {
        let m = await atCode(apiError(422, "VALIDATION_FAILED"))
        let full = fullSet
        api.items = { full }
        await code(m)
        #expect(m.step == .list)
        #expect(m.message == .limitReached)
        await end(m)
    }

    @Test func expiredTokenRefreshesOnceWithSameKey() async {
        refresh = { [tokens] in tokens.save(Tokens(accessToken: "at2", refreshToken: "rt2")) }
        let m = await atCode(apiError(401, "TOKEN_EXPIRED"), nil)
        await code(m)
        #expect(api.calls.map(\.token) == ["at", "at2"])
        #expect(Set(api.calls.map(\.key)).count == 1)
        #expect(m.message == .added)
        await end(m)
    }

    @Test func failedRefreshNeverReportsSaved() async {
        refresh = { throw lostReply }
        let m = await atCode(apiError(401, "TOKEN_EXPIRED"), lostReply, apiError(403, "FORBIDDEN"))
        await code(m)
        #expect(m.notice == .notSent)
        await submitCode(m)
        #expect(m.unknown)
        // Mất phản hồi rồi bị chặn quyền: vẫn chưa rõ.
        await submitCode(m)
        #expect(m.unknown)
        #expect(api.calls.count == 3)
        #expect(Set(api.calls.dropFirst().map(\.key)).count == 1)
        await end(m)
    }

    @Test func lostReplyThenRateLimitStaysUnknownWithSameKey() async {
        let m = await atCode(lostReply, apiError(429, "RATE_LIMITED"), nil)
        await code(m)
        await submitCode(m)
        #expect(m.unknown)
        await submitCode(m)
        #expect(api.calls.count == 3)
        #expect(api.calls.allSatisfy { $0 == api.calls[0] })
        #expect(m.message == .added)
        await end(m)
    }

    // MARK: Sửa

    @Test func renameNeedsNoCodeAndSendsNameOnly() async {
        api.replies = [nil]
        let m = await launch()
        m.openAccount(payout1)
        await submitForm(m)
        #expect(api.calls.isEmpty)
        m.setName("Lê Lan")
        m.submitForm()
        await submitForm(m)
        #expect(api.calls.map(\.write) == [.update(id: "a1", UpdatePayoutRequest(accountName: "LE LAN"))])
        #expect(otpSent == 0)
        #expect(m.message == .saved)
    }

    @Test func lostRenameReusesKeyOnlyForSameContent() async {
        api.replies = [lostReply, lostReply, nil]
        let m = await launch()
        m.openAccount(payout1)
        m.setName("LE LAN")
        await submitForm(m)
        #expect(m.step == .form)
        #expect(m.notice == .unknown)
        await submitForm(m)
        #expect(api.calls.count == 2)
        #expect(api.calls.allSatisfy { $0 == api.calls[0] })
        m.setName("LE THI LAN")
        await submitForm(m)
        #expect(Set(api.calls.map(\.key)).count == 2)
    }

    @Test func newBankClearsNumberThenNeedsReviewAndCode() async {
        api.replies = [nil]
        let m = await launch()
        m.openAccount(payout1)
        m.setNumber("999999")
        m.setBank("970407")
        #expect(m.form.accountNo == "")
        #expect(m.submitForm() == .number)
        await editNumber(m)
        #expect(m.op == .edit(payout1))
        await code(m)
        #expect(api.calls.map(\.write) == [reviewed(bin: "970407")])
        #expect(m.message == .saved)
        await end(m)
    }

    @Test func otherDeviceChangedBankStillSendsReviewedSet() async {
        api.replies = [nil]
        let m = await launch()
        m.openAccount(payout1)
        api.items = { [PayoutAccountDTO(id: "a1", bankBin: "970407", accountNoMasked: "******6789", accountName: "LE LAN", isPrimary: true), payout2] }
        await editNumber(m)
        await code(m)
        #expect(api.calls.map(\.write) == [reviewed(bin: "970436")])
        await end(m)
    }

    @Test func lostRenameThenOldNameWithNewNumberSendsOldNameToo() async {
        api.replies = [lostReply, nil]
        let m = await launch()
        m.openAccount(payout1)
        m.setName("LE LAN")
        await submitForm(m)
        m.setName("Nguyễn Thị Lan")
        await editNumber(m)
        await code(m)
        #expect(api.calls.last?.write == reviewed(bin: "970436"))
        #expect(Set(api.calls.map(\.key)).count == 2)
        await end(m)
    }

    @Test func lostRenameThenOldNameAndBackReloadsList() async {
        api.replies = [lostReply]
        let m = await launch()
        m.openAccount(payout1)
        m.setName("LE LAN")
        await submitForm(m)
        m.setName("NGUYEN THI LAN")
        api.items = { [PayoutAccountDTO(id: "a1", bankBin: "970436", accountNoMasked: "******6789", accountName: "LE LAN", isPrimary: true), payout2] }
        _ = m.back()
        await runPending()
        #expect(m.step == .list)
        #expect(m.items?.first?.accountName == "LE LAN")
    }

    @Test func lostNumberChangeThenUsedCodeIsNotReportedSaved() async {
        api.replies = [lostReply, invalid]
        let m = await launch()
        m.openAccount(payout1)
        await editNumber(m, "1236789")
        await code(m)
        await submitCode(m)
        #expect(m.notice == .codeUsed)
        #expect(m.message == nil)
        #expect(m.form.accountNo == "1236789")
        await end(m)
    }

    @Test func accountDeletedElsewhereReturnsToFreshList() async {
        api.replies = [apiError(404, "NOT_FOUND")]
        let m = await launch()
        m.openAccount(payout2)
        m.setName("LE LAN")
        api.items = { [payout1] }
        await submitForm(m)
        #expect(m.message == .gone)
        #expect(m.step == .list)
        #expect(m.items == [payout1])
    }

    // MARK: Đặt làm chính

    @Test func makePrimaryNeedsCodeSendsFlagOnlyAndAsksToDiscardFirst() async {
        api.replies = [nil]
        let m = await launch()
        m.openAccount(payout2)
        m.setName("LE LAN")
        m.makePrimary()
        #expect(m.dialog == .discard(.makePrimary))
        #expect(m.step == .form)
        m.confirmDiscard()
        await runPending()
        #expect(m.step == .review)
        #expect(m.op == .makePrimary(payout2, current: payout1))
        m.confirmReview()
        await runPending()
        await code(m)
        #expect(api.calls.map(\.write) == [.update(id: "a2", UpdatePayoutRequest(isPrimary: true, otpCode: "123456"))])
        #expect(m.message == .primaryChanged)
        await end(m)
    }

    @Test func makePrimaryReviewsLatestNumber() async {
        let m = await launch()
        m.openAccount(payout2)
        let changed = PayoutAccountDTO(id: "a2", bankBin: "970436", accountNoMasked: "******3333", accountName: "NGUYEN THI LAN")
        let primary = PayoutAccountDTO(id: "a3", bankBin: "970407", accountNoMasked: "******2222", accountName: "NGUYEN THI LAN", isPrimary: true)
        api.items = { [primary, changed] }
        m.makePrimary()
        m.makePrimary()
        #expect(m.step == .form)
        await runPending()
        #expect(api.lists == 2)
        #expect(m.step == .review)
        #expect(m.op == .makePrimary(changed, current: primary))
        // Lùi về sửa cũng là bản mới, không bị coi là đang sửa dở.
        _ = m.back()
        #expect(m.editing == changed)
        #expect(!isDirty(m.form, m.editing))
    }

    @Test func makePrimaryOnFailedLoadAlreadyPrimaryOrMissing() async {
        let m = await launch()
        m.openAccount(payout2)
        offline()
        m.makePrimary()
        await runPending()
        #expect(m.message == .loadFailed)
        #expect(m.step == .form)
        #expect(!m.submitting)
        api.items = { [PayoutAccountDTO(id: "a2", bankBin: "970407", accountNoMasked: "******1111", accountName: "NGUYEN THI LAN", isPrimary: true)] }
        m.makePrimary()
        await runPending()
        #expect(m.message == .listChanged)
        #expect(m.step == .list)
        m.openAccount(payout2)
        api.items = { [payout1] }
        m.makePrimary()
        await runPending()
        #expect(m.message == .gone)
        #expect(otpSent == 0)
    }

    // MARK: Xóa

    /// D1-26.
    @Test func deletingPrimaryNamesSuccessorFromFreshList() async {
        api.replies = [nil]
        let m = await launch()
        m.openAccount(payout1)
        // Máy khác vừa xóa a2: tài khoản lên thay phải là a3.
        api.items = { [payout1, payout3] }
        m.askDelete()
        #expect(m.dialog == nil)
        await runPending()
        #expect(m.dialog == .delete(.delete(payout1, successor: payout3, last: false)))
        await confirmDelete(m)
        #expect(m.step == .code)
        #expect(otpSent == 1)
        #expect(api.calls.isEmpty)
        await code(m)
        #expect(api.calls.map(\.write) == [.delete(id: "a1", DeletePayoutRequest(otpCode: "123456"))])
        #expect(m.message == .deleted)
        await end(m)
    }

    @Test func deleteIsNotAskedWithoutFreshList() async {
        let m = await launch()
        offline()
        await askDelete(m, payout1)
        #expect(m.dialog == nil)
        #expect(m.message == .loadFailed)
        #expect(!m.submitting)
    }

    /// Không phải tài khoản chính, hoặc là cái cuối cùng (D1-33).
    @Test(arguments: [false, true]) func deletingSecondaryOrLastNeedsNoCodeAndDoubleTapSendsOnce(last: Bool) async {
        let account = last ? payout1 : payout2
        api.items = { last ? [payout1] : [payout1, payout2] }
        api.replies = [nil]
        let m = await launch()
        await askDelete(m, account)
        #expect(m.dialog == .delete(.delete(account, successor: nil, last: last)))
        m.confirmDelete()
        await confirmDelete(m)
        #expect(api.calls.map(\.write) == [.delete(id: account.id, DeletePayoutRequest())])
        #expect(m.message == .deleted)
        #expect(m.dialog == nil)
        #expect(otpSent == 0)
    }

    @Test func lostDeleteIsSettledByFreshList() async {
        api.replies = [lostReply, lostReply]
        let m = await launch()
        await askDelete(m, payout2)
        await confirmDelete(m)
        #expect(m.message == .deleteUnknown)
        await askDelete(m, payout2)
        api.items = { [payout1] }
        await confirmDelete(m)
        #expect(m.message == .deleted)
        #expect(m.items == [payout1])
    }

    @Test func secondaryPromotedElsewhereIsNotDeletedSilently() async {
        api.replies = [apiError(422, "VALIDATION_FAILED")]
        let m = await launch()
        await askDelete(m, payout2)
        await confirmDelete(m)
        #expect(m.message == .listChanged)
        #expect(m.dialog == nil)
    }

    @Test func lostPrimaryDeleteThen404MeansDeleted() async {
        api.replies = [lostReply, apiError(404, "NOT_FOUND")]
        let m = await launch()
        await askDelete(m, payout1)
        await confirmDelete(m)
        await code(m)
        #expect(m.unknown)
        api.items = { [payout2] }
        await submitCode(m)
        #expect(m.message == .deleted)
        #expect(m.items == [payout2])
        await end(m)
    }

    // MARK: Chỉ iOS: đóng màn và chuẩn hóa tên

    @Test func closingWhileCheckingAsksNothingAndSendsNoCode() async {
        let m = await launch()
        let gate = AsyncGate()
        api.items = {
            await gate.wait()
            return [payout1, payout2]
        }
        m.openAccount(payout1)
        m.askDelete()
        await runPending()
        m.close()
        await gate.open()
        await runPending()
        #expect(m.dialog == nil)
        #expect(!m.submitting)
        #expect(otpSent == 0)
    }

    @Test func closingWhileCodeIsBeingRequestedSendsNoEmail() async {
        let gate = AsyncGate()
        emailGate = gate
        let m = await atCode()
        m.close()
        await gate.open()
        await runPending()
        #expect(otpSent == 0)
        // Quay lại sau khi bị màn khác phủ lên: xem lại từ đầu, nội dung còn nguyên.
        #expect(m.step == .review)
        #expect(m.form.accountNo == "0123456789")
    }

    @Test func closingDuringFirstLoadLoadsAgainWhenShownAgain() async {
        let gate = AsyncGate()
        api.items = {
            await gate.wait()
            return [payout1]
        }
        let m = await launch()
        m.close()
        await gate.open()
        await runPending()
        #expect(m.items == nil)
        m.start()
        await runPending()
        #expect(m.items == [payout1])
    }

    @Test func closingWhileSavingLetsTheCommandFinish() async {
        let gate = AsyncGate()
        api.gate = gate
        let m = await atCode(nil)
        await code(m)
        m.close()
        await gate.open()
        await runPending()
        #expect(api.calls.count == 1)
        #expect(m.message == .added)
        #expect(m.form == PayoutForm())
        await end(m)
    }

    @Test func emailFailedAtFirstIsTakenFromTheSentCode() async {
        emailFails = true
        let m = await atCode()
        #expect(m.email == nil)
        #expect(m.back())
        #expect(m.step == .review)
        #expect(m.otp.email == "lan@example.com")
        await end(m)
    }

    @Test func leavingNameFieldShowsTheNameThatWillBeSent() async {
        let m = await launch()
        m.openAdd()
        m.setName("Nguyễn Thị Lan")
        #expect(m.form.accountName == "Nguyễn Thị Lan")
        m.normalizeName()
        #expect(m.form.accountName == "NGUYEN THI LAN")
    }
}
