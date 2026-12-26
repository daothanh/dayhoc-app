import Foundation
import Testing
@testable import DayHoc

private let today = "2026-12-07"
private let claimedOn = "2026-12-06"
private let vn = TimeZone(identifier: "Asia/Ho_Chi_Minh")!
private let close = "Lý do đóng điền sẵn"

private func with<T>(_ v: T, _ change: (inout T) -> Void) -> T {
    var v = v
    change(&v)
    return v
}

/// Hóa đơn `i1` đổi số còn nợ, đã chuyển, trạng thái, tổng.
private func bill(_ status: String = "pending_confirmation", remaining: Int = 600_000, total: Int = 600_000, carried: Int = 0, issuedAt: String? = nil) -> DebtInvoiceDTO {
    debtInvoice("i1", status, remaining: remaining, total: total, carried: carried, issuedAt: issuedAt)
}

/// T11c: luật, cùng ca với `TransferClaimRulesTest` bên Android.
struct TransferClaimRulesTests {
    private let inv = bill()
    private var alone: StudentDebtDTO { makeDebt(net: 600_000, invoices: [inv]) }
    private var withOther: StudentDebtDTO { makeDebt(net: 900_000, invoices: [inv, debtInvoice("i2", remaining: 300_000)]) }

    private func form(_ claimed: Int, _ i: DebtInvoiceDTO? = nil, typed: String? = nil) -> RecordForm {
        with(claimForm(claim(amount: claimed), i ?? inv, today: today, vn)) { if let typed { $0.typed = typed } }
    }

    @Test func picksPendingClaimThenNewest() {
        let done = claim("c3", "rejected"), waiting = claim("c2"), old = claim("c1", "confirmed")
        #expect(pickClaim([done, waiting, old], nil) == waiting)
        #expect(pickClaim([done, old], nil) == done)
        #expect(pickClaim([done, waiting, old], "c1") == old)
        #expect(pickClaim([done], "la") == nil)
        #expect(pickClaim([], nil) == nil)
        // Trạng thái lạ của server mới: coi như đang chờ.
        #expect(pickClaim([done, claim("c9", "la")], nil)?.id == "c9")
    }

    @Test func modeFollowsClaimAndInvoice() {
        #expect(claimMode(claim(), inv) == .open)
        #expect(claimMode(claim("c1", "la"), inv) == .open)
        #expect(claimMode(claim(), bill("paid", remaining: 0)) == .settled)
        #expect(claimMode(claim(), bill("void", remaining: 0)) == .invoiceVoid)
        #expect(claimMode(claim(), bill(remaining: 0, carried: 600_000)) == .carried)
        // Đã chuyển một phần, phần còn lại vẫn thu ở đây.
        #expect(claimMode(claim(), bill(remaining: 200_000, carried: 400_000)) == .open)
        #expect(claimMode(claim("c1", "confirmed"), bill("void")) == .confirmed)
        #expect(claimMode(claim("c1", "rejected"), inv) == .rejected)
    }

    @Test func d8PrefillsTheSmallerOfClaimedAndRemaining() {
        #expect([400_000, 600_000, 1_100_000].map { form($0).amount } == [400_000, 600_000, 600_000])
        #expect(form(1).paidOn == claimedOn)
    }

    @Test func d8PaidOnIsTheClaimDayInTenantZoneWithinRange() {
        func at(_ createdAt: String, issuedAt: String? = nil) -> String {
            claimForm(claim(createdAt: createdAt), bill(issuedAt: issuedAt), today: today, vn).paidOn
        }
        // 23:30 ngày 5 UTC = 06:30 ngày 6 giờ Việt Nam.
        #expect(at("2026-12-05T23:30:00Z") == "2026-12-06")
        #expect(at("2026-12-05T10:00:00Z", issuedAt: "2026-12-06T01:00:00Z") == "2026-12-06")
        // Đồng hồ máy chậm hơn server: không vượt hôm nay.
        #expect(at("2026-12-08T10:00:00Z") == today)
        #expect(at("sai") == today)
    }

    @Test func rebaseRefillsUntouchedAmountAndKeepsEdited() {
        let c = claim(amount: 600_000)
        let less = bill(remaining: 200_000)
        #expect(rebaseClaim(form(600_000), c, less).typed == "200000")
        #expect(rebaseClaim(rebaseClaim(form(600_000), c, less), c, inv).typed == "600000")
        #expect(rebaseClaim(form(600_000, typed: "500000"), c, less).typed == "500000")
        // Số server vừa chê đã được thay.
        #expect(rebaseClaim(with(form(600_000)) { $0.rejected = [.amount, .paidOn, .note] }, c, less).rejected == [.paidOn, .note])
    }

    @Test func d9ExactOrShortClaimHasNoBanner() {
        for amount in [400_000, 600_000] { #expect(claimBanner(form(amount), withOther, claimed: amount) == nil) }
    }

    @Test func l14OverclaimedWithNoOtherInvoiceTellsAndAllowsEditing() {
        #expect(claimBanner(form(1_100_000), alone, claimed: 1_100_000) == .overclaimed(claimed: 1_100_000, excess: 500_000))
        #expect(claimBanner(form(1_100_000, typed: "1100000"), alone, claimed: 1_100_000) == .record(.over(excess: 500_000)))
        #expect(claimBanner(form(1_100_000, typed: "500000"), alone, claimed: 1_100_000) == nil)
    }

    @Test func l14aOtherOpenInvoiceMeansSplitEvenWithPrefilledAmount() {
        #expect(claimBanner(form(1_100_000), withOther, claimed: 1_100_000) == .splitOther(amount: 600_000))
        #expect(claimBanner(form(600_000, typed: "1100000"), withOther, claimed: 600_000) == .splitOther(amount: 600_000))
        #expect(recordHasProblem(form(1_100_000, typed: "1100000"), withOther))
        #expect(!recordHasProblem(form(1_100_000), withOther))
    }

    @Test func l14bPartOfDebtAlreadyCarried() {
        let carried = bill(total: 1_000_000, carried: 400_000)
        let debt = makeDebt(net: 1_000_000, invoices: [carried, debtInvoice("i2", remaining: 400_000)])
        #expect(claimBanner(form(1_000_000, carried), debt, claimed: 1_000_000) == .splitCarried(amount: 600_000))
    }
}

/// T11c: luồng, cùng ca với `TransferClaimViewModelTest` bên Android.
@MainActor
struct TransferClaimModelTests {
    private let images = FakeImages()
    private let offline = APIError(kind: .offline)
    private let timeout = APIError(kind: .timeout)
    private let unsent = with(APIError(kind: .offline)) { $0.neverLeftDevice = true }

    private func open(_ source: FakeTransferClaims, _ claimId: String? = nil) async -> TransferClaimModel {
        let now = parseInstant("2026-12-07T09:00:00+07:00")!
        let model = TransferClaimModel(source: source, images: images, invoiceId: "i0", claimId: claimId, timeZone: vn, now: { now }, closePrefill: close)
        await model.refresh()
        if model.data != nil {
            await until { if case .loading = model.photo { false } else { true } }
        }
        return model
    }

    private func confirm(_ m: TransferClaimModel) async {
        m.askConfirm()
        #expect(m.confirming)
        await m.confirm()
    }

    private func reject(_ m: TransferClaimModel, _ reason: String = "Chưa thấy tiền") async {
        m.askReject()
        m.setRejectReason(reason)
        await m.reject()
    }

    private func until(_ condition: () -> Bool) async {
        for _ in 0..<2_000 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
        #expect(condition())
    }

    @Test func tc4ConfirmSendsShownAmountAndDay() async {
        let source = FakeTransferClaims()
        let m = await open(source)
        #expect(m.form?.typed == "1200000")
        await confirm(m)
        #expect(source.calls.map(\.body) == [ResolveClaimRequest(decision: "confirm", amount: 1_200_000, paidOn: "2026-12-06")])
        #expect(m.done == .confirmed(amount: 1_200_000, studying: true))
    }

    @Test func tc5EditAmountAndDayIgnoringDaysOutOfRange() async {
        let source = FakeTransferClaims()
        let m = await open(source)
        m.setAmount("1.000.000")
        m.setPaidOn("2026-11-30")
        m.setPaidOn("2026-12-08")
        #expect(m.form?.paidOn == claimedOn)
        m.setPaidOn("2026-12-01")
        await confirm(m)
        #expect(source.calls.map(\.body) == [ResolveClaimRequest(decision: "confirm", amount: 1_000_000, paidOn: "2026-12-01")])
        #expect(source.bill.remainingAmount == 200_000)
    }

    @Test func editedAmountDayOrReasonIsUnsavedUntilSent() async {
        let m = await open(FakeTransferClaims())
        #expect(!m.hasUnsavedChanges)
        m.setPaidOn("2026-12-01")
        #expect(m.hasUnsavedChanges)
        m.setPaidOn(claimedOn)
        #expect(!m.hasUnsavedChanges)
        m.askReject()
        m.setRejectReason("Chưa thấy tiền")
        #expect(m.hasUnsavedChanges)
        m.setRejectReason("")
        m.dismissReject()
        m.setAmount("1000000")
        #expect(m.hasUnsavedChanges)
        await confirm(m)
        #expect(!m.hasUnsavedChanges)
    }

    @Test func tc6WrongAmountDoesNotOpenDialogNorSend() async {
        let source = FakeTransferClaims(claimed: 2_000_000, other: 300_000)
        let m = await open(source)
        m.setAmount("")
        m.askConfirm()
        #expect(m.form?.missing == true)
        m.setAmount("2000000")
        m.askConfirm()
        #expect(!m.confirming)
        await m.confirm()
        #expect(source.calls.isEmpty)
    }

    @Test func tc6OverclaimedWithNoOtherInvoiceCanBeTyped() async {
        let source = FakeTransferClaims(claimed: 1_700_000)
        let m = await open(source)
        #expect(m.form?.typed == "1200000")
        m.setAmount("1700000")
        await confirm(m)
        #expect(source.calls.map(\.body.amount) == [1_700_000])
    }

    @Test func tc7RejectNeedsReasonAndClosingSheetKeepsTyping() async {
        let source = FakeTransferClaims()
        let m = await open(source)
        await reject(m, "   ")
        #expect(m.reasonProblem == .required)
        m.setRejectReason(String(repeating: "a", count: 301))
        await m.reject()
        #expect(m.reasonProblem == .tooLong)
        #expect(source.calls.isEmpty)
        m.setRejectReason("đang gõ")
        m.dismissReject()
        #expect(m.rejectReason == "đang gõ")
        await reject(m, " Chưa thấy tiền ")
        #expect(source.calls.map(\.body) == [ResolveClaimRequest(decision: "reject", reason: "Chưa thấy tiền")])
        #expect(m.done == .rejected(studying: true))
        #expect(!m.rejecting)
    }

    @Test func tc8LostReplyReloadsAndShowsTheRealResultWithoutClaimingSuccess() async {
        let noCode = APIError(status: 403, body: Data(), retryAfterHeader: nil)
        for lost in [timeout, offline, serverRefused("INTERNAL", 500), APIError(kind: .invalidResponse), noCode, URLError(.networkConnectionLost)] as [any Error] {
            let source = FakeTransferClaims()
            source.lostWith = lost
            let m = await open(source)
            m.setAmount("1000000")
            await confirm(m)
            #expect(m.data?.mode == .confirmed, "\(lost)")
            #expect(m.data?.payment?.amount == 1_000_000, "\(lost)")
            #expect(m.done == nil, "\(lost)")
            #expect(m.error == nil, "\(lost)")
            #expect(source.calls.count == 1, "\(lost)")
        }
    }

    @Test func tc8LostReplyOnRejectShowsRejectedAndClosesSheet() async {
        let source = FakeTransferClaims()
        source.lostWith = timeout
        let m = await open(source)
        await reject(m)
        #expect(m.data?.mode == .rejected)
        #expect(m.data?.claim.rejectReason == "Chưa thấy tiền")
        #expect(!m.rejecting)
        #expect(m.done == nil)
    }

    @Test func tc18StillPendingKeepsInputAndKeyUntilTheAmountChanges() async {
        let source = FakeTransferClaims()
        source.errors = [timeout, timeout]
        let m = await open(source)
        m.setAmount("1000000")
        await confirm(m)
        #expect(m.error == .stillPending)
        #expect(m.form?.typed == "1000000")
        await confirm(m)
        m.setAmount("900000")
        #expect(m.error == nil)
        await confirm(m)
        let keys = source.calls.map(\.key)
        #expect(keys.count == 3 && keys[0] == keys[1] && keys[1] != keys[2])
        #expect(m.done == .confirmed(amount: 900_000, studying: true))
    }

    @Test func tc18StillPendingAllowsTheOtherDecision() async {
        let source = FakeTransferClaims()
        source.errors = [timeout]
        let m = await open(source)
        await confirm(m)
        await reject(m)
        #expect(m.done == .rejected(studying: true))
    }

    @Test func tc18ReloadAlsoFailingLeavesOnlyReload() async {
        let source = FakeTransferClaims()
        source.lostWith = timeout
        let m = await open(source)
        m.askConfirm()
        source.fail = offline
        await m.confirm()
        #expect(m.unsure)
        #expect(m.hasUnsavedChanges, "chưa rõ kết quả thì rời màn phải hỏi")
        // Khóa mọi thứ, kể cả đổi quyết định.
        m.setAmount("1")
        m.askConfirm()
        m.askReject()
        #expect(m.form?.typed == "1200000")
        #expect(!m.confirming && !m.rejecting)
        await m.refresh()
        #expect(m.unsure)
        source.fail = nil
        await m.refresh()
        #expect(!m.unsure)
        #expect(m.data?.mode == .confirmed)
        #expect(source.calls.count == 1)
    }

    @Test func openSheetClosesWhenUnsureAndReloadFails() async {
        let source = FakeTransferClaims()
        source.errors = [timeout]
        let m = await open(source)
        m.askReject()
        m.setRejectReason("Lý do")
        source.fail = offline
        await m.reject()
        #expect(m.unsure)
        #expect(!m.rejecting)
        source.fail = nil
        await m.refresh()
        #expect(m.error == .stillPending)
        #expect(m.rejectReason == "Lý do")
    }

    @Test func okReplyWithAnotherStatusIsNotSuccess() async {
        let source = FakeTransferClaims()
        source.strangeStatus = "la"
        let m = await open(source)
        await confirm(m)
        #expect(m.done == nil)
        #expect(m.error == .stillPending)
    }

    @Test func tc9OtherDeviceResolvedFirstShowsRecordedAmountNotClaimed() async throws {
        let source = FakeTransferClaims()
        let m = await open(source)
        try source.apply("c1", ResolveClaimRequest(decision: "confirm", amount: 700_000, paidOn: "2026-12-05"))
        await confirm(m)
        #expect(m.data?.mode == .confirmed)
        #expect(m.data?.payment?.amount == 700_000)
        #expect(m.error == nil)
        #expect(m.done == nil)
        #expect(source.payments.count == 1)
    }

    @Test func d16VoidedPaymentAndPaymentNotLoaded() async throws {
        let source = FakeTransferClaims()
        try source.apply("c1", ResolveClaimRequest(decision: "confirm", amount: 700_000, paidOn: "2026-12-05"))
        source.payments[0].voidedAt = "2026-12-07T03:00:00Z"
        #expect(await open(source).data?.payment?.voidedAt == "2026-12-07T03:00:00Z")
        source.paymentsFail = offline
        let m = await open(source)
        #expect(m.data?.mode == .confirmed)
        #expect(m.data?.payment == nil)
        source.paymentsFail = nil
        await m.refresh()
        #expect(m.data?.payment?.amount == 700_000)
    }

    @Test func tc10InvoiceNotPayableTurnsIntoClosingTheClaim() async {
        let source = FakeTransferClaims()
        let m = await open(source)
        source.bill.status = "paid"
        source.bill.paidAmount = 1_200_000
        source.bill.remainingAmount = 0
        await confirm(m)
        #expect(m.data?.mode == .settled)
        #expect(m.closeReason == close)
        await m.close()
        m.setCloseReason("")
        m.askClose()
        #expect(m.reasonProblem == .required)
        m.setCloseReason("Đã đủ")
        m.askClose()
        await m.close()
        #expect(source.calls.last?.body == ResolveClaimRequest(decision: "reject", reason: "Đã đủ"))
        #expect(source.calls.count == 2)
        #expect(m.done == .closed)
        #expect(source.payments.isEmpty)
    }

    @Test func d18VoidInvoiceCannotBeResolved() async {
        let source = FakeTransferClaims()
        source.bill.status = "void"
        source.bill.remainingAmount = 0
        let m = await open(source)
        #expect(m.data?.mode == .invoiceVoid)
        m.askConfirm()
        m.askReject()
        m.askClose()
        #expect(!m.confirming && !m.rejecting && !m.closing)
    }

    @Test func tc17DebtNotLoadedLocksConfirmButNotReject() async {
        let source = FakeTransferClaims()
        source.debtFail = offline
        let m = await open(source)
        #expect(!m.canConfirm)
        m.askConfirm()
        #expect(!m.confirming)
        source.debtFail = nil
        await m.refresh()
        #expect(m.canConfirm)
        source.debtFail = offline
        await m.refresh()
        await reject(m)
        // Không biết còn học không thì không hứa báo lại được.
        #expect(m.done == .rejected(studying: false))
    }

    @Test func tc20StudentLeftMeansNoReceiptPromise() async {
        let source = FakeTransferClaims()
        source.classes = []
        let m = await open(source)
        await confirm(m)
        #expect(m.done == .confirmed(amount: 1_200_000, studying: false))
    }

    @Test func tc19DoubleTapSendsOnceAndSendingLocksEverything() async {
        let source = FakeTransferClaims()
        let gate = FeesGate()
        source.sendGate = gate
        let m = await open(source)
        m.askConfirm()
        async let first: Void = m.confirm()
        async let second: Void = m.confirm()
        await until { gate.waiting == 1 }
        m.askConfirm()
        m.askReject()
        m.setAmount("5")
        await m.refresh()
        #expect(m.sending == .confirm)
        #expect(m.form?.typed == "1200000")
        #expect(!m.confirming && !m.rejecting)
        gate.release()
        _ = await (first, second)
        #expect(source.calls.count == 1)
        #expect(m.done != nil)
    }

    @Test func tc19OfflineBeforeSendingTellsAtOnceWithoutReload() async {
        let source = FakeTransferClaims()
        source.errors = [unsent]
        let m = await open(source)
        await confirm(m)
        #expect(m.error == .offline)
        #expect(!m.unsure)
        await confirm(m)
        #expect(Set(source.calls.map(\.key)).count == 1)
        #expect(m.done == .confirmed(amount: 1_200_000, studying: true))
    }

    @Test func refusalsThatSurelyWroteNothingAreToldInPlace() async {
        let source = FakeTransferClaims()
        source.errors = [
            serverRefused("RATE_LIMITED", 429), serverRefused("LA", 400), serverRefused("IDEMPOTENCY_IN_PROGRESS"),
            serverRefused("VALIDATION_FAILED", 422, errors: #"{"paidOn":["sai"]}"#),
        ]
        let m = await open(source)
        for expected in [ClaimIssue.rateLimited, .generic, .inProgress] {
            await confirm(m)
            #expect(m.error == expected)
        }
        await confirm(m)
        #expect(m.form?.rejected == [.paidOn])
        m.askConfirm()
        #expect(!m.confirming)
        m.setPaidOn(today)
        source.errors = [serverRefused("VALIDATION_FAILED", 422, errors: #"{"reason":["sai"]}"#)]
        await reject(m)
        #expect(m.reasonProblem == .invalid)
        #expect(m.rejecting)
    }

    @Test func loadFailureNotFoundAndRetry() async {
        let source = FakeTransferClaims()
        source.fail = offline
        let m = await open(source)
        #expect(m.failed)
        source.fail = nil
        await m.refresh()
        #expect(m.data?.claim.id == "c1")
        #expect(await open(source, "la").notFound)
        source.claims = []
        #expect(await open(source).notFound)
        source.fail = serverRefused("NOT_FOUND", 404)
        #expect(await open(source).notFound)
    }

    @Test func failedRefreshKeepsDataButLocksConfirm() async {
        let source = FakeTransferClaims()
        let m = await open(source)
        source.fail = offline
        await m.refresh()
        #expect(m.data?.claim.id == "c1")
        #expect(!m.canConfirm)
    }

    @Test func pinsTheClaimBeingViewed() async throws {
        let source = FakeTransferClaims()
        let m = await open(source)
        try source.apply("c1", ResolveClaimRequest(decision: "reject", reason: "Ở máy khác"))
        source.claims.insert(claim("c2"), at: 0)
        await m.refresh()
        #expect(m.data?.claim.id == "c1")
        #expect(await open(source).data?.claim.id == "c2")
    }

    @Test func lateOldLoadDoesNotOverwriteTheDecision() async {
        let source = FakeTransferClaims()
        let m = await open(source)
        let gate = FeesGate(), sendGate = FeesGate()
        source.gate = gate
        source.sendGate = sendGate
        async let old: Void = m.refresh()
        await until { gate.waiting == 1 }
        m.askReject()
        m.setRejectReason("Chưa thấy tiền")
        async let send: Void = m.reject()
        await until { sendGate.waiting == 1 }
        // Lượt cũ về lúc đang gửi: không được mở khóa nút.
        gate.release()
        await old
        #expect(m.sending == .reject)
        sendGate.release()
        await send
        #expect(m.done == .rejected(studying: true))
        #expect(!m.loading)
    }

    @Test func debtChangedOnReloadKeepsTypedAmountAndTells() async throws {
        let source = FakeTransferClaims()
        let m = await open(source)
        m.setAmount("1000000")
        source.bill.paidAmount = 400_000
        source.bill.remainingAmount = 800_000
        await m.refresh()
        #expect(m.form?.typed == "1000000")
        let data = try #require(m.data), form = try #require(m.form), debt = try #require(data.debt)
        #expect(claimBanner(form, debt, claimed: data.claim.amount) == .record(.changed(from: 1_200_000, to: 800_000, excess: 200_000)))
    }

    @Test func debtChangedWithUntouchedAmountRefills() async {
        let source = FakeTransferClaims()
        let m = await open(source)
        source.bill.paidAmount = 400_000
        source.bill.remainingAmount = 800_000
        await m.refresh()
        #expect(m.form?.typed == "800000")
    }

    @Test func claimIsLoadedAfterDebtSoItIsAlwaysNewest() async throws {
        let source = FakeTransferClaims()
        let gate = FeesGate()
        source.debtGate = gate
        async let opened = open(source)
        await until { gate.waiting == 1 }
        try source.apply("c1", ResolveClaimRequest(decision: "reject", reason: "Ở máy khác"))
        gate.release()
        #expect(await opened.data?.mode == .rejected)
    }

    @Test func d26OnceUnsureLaterOfflineIsStillUnsure() async throws {
        let source = FakeTransferClaims()
        source.errors = [timeout, unsent]
        let m = await open(source)
        await confirm(m)
        #expect(m.error == .stillPending)
        m.askConfirm()
        source.fail = offline
        await m.confirm()
        #expect(m.unsure)
        #expect(m.error == nil)
        // Lệnh đầu tới server muộn: tải lại thấy kết quả thật.
        try source.apply("c1", source.calls[0].body)
        source.fail = nil
        await m.refresh()
        #expect(m.data?.mode == .confirmed)
    }

    @Test func carriedDebtClosesWithTypedReason() async {
        let source = FakeTransferClaims()
        source.bill.remainingAmount = 0
        source.bill.carriedAmount = 1_200_000
        let m = await open(source)
        #expect(m.data?.mode == .carried)
        #expect(m.closeReason.isEmpty)
        #expect(!m.hasUnsavedChanges)
        m.askClose()
        #expect(m.reasonProblem == .required)
        m.setCloseReason("Đã chuyển sang kỳ sau")
        #expect(m.hasUnsavedChanges)
        m.askClose()
        await m.close()
        #expect(source.calls.map(\.body) == [ResolveClaimRequest(decision: "reject", reason: "Đã chuyển sang kỳ sau")])
        #expect(m.done == .closed)
    }

    @Test func invoiceNotPayableBecauseJustCarriedDoesNotSayPaid() async {
        let source = FakeTransferClaims()
        let m = await open(source)
        source.bill.remainingAmount = 0
        source.bill.carriedAmount = 1_200_000
        await confirm(m)
        #expect(m.data?.mode == .carried)
        #expect(m.closeReason.isEmpty)
    }

    @Test func tc3BrokenPhotoDoesNotBlockAndCanReload() async {
        for e in [StorageRejected(status: 404), offline, UnreadableImage(), FileTooLarge()] as [any Error] {
            images.errors = [e]
            let m = await open(FakeTransferClaims())
            guard case .failed = m.photo else { Issue.record("phải báo ảnh lỗi: \(e)"); continue }
            #expect(m.canConfirm)
            await m.loadPhoto()?.value
            guard case .ready = m.photo else { Issue.record("phải tải lại được: \(e)"); continue }
        }
        let calls = images.calls.count
        let m = await open(FakeTransferClaims())
        await m.refresh()
        await m.loadPhoto()?.value
        #expect(images.calls.count == calls + 1, "làm mới không tải lại ảnh")
    }
}

/// Xử lý lần báo qua `APIClient` thật, cùng ca với `TransferClaimNetworkTest` bên Android.
struct TransferClaimNetworkTests {
    private func api(_ reply: @escaping @Sendable (URLRequest) -> Stub) -> (MockServer, TransferClaimAPI) {
        let server = MockServer(handler: reply)
        return (server, TransferClaimAPI(api: server.makeClient(tokenStore: InMemoryTokenStore(Tokens(accessToken: "at", refreshToken: "rt")))))
    }

    @Test func bodyFollowsContractAndExtraFieldsAreIgnored() async throws {
        let (server, api) = api { request in
            request.value(forHTTPHeaderField: "Idempotency-Key") == "k1"
                ? Stub(json: #"{"claim":{"id":"c1","status":"confirmed","la":1},"result":{"payment":{"id":"p1"}}}"#)
                : Stub(json: #"{"claim":{"id":"c1","status":"rejected"},"result":null}"#)
        }
        #expect(try await api.resolve(claimId: "c1", key: "k1", ResolveClaimRequest(decision: "confirm", amount: 1_000, paidOn: "2026-12-06")) == "confirmed")
        #expect(try await api.resolve(claimId: "c1", key: "k2", ResolveClaimRequest(decision: "reject", reason: "Lý do")) == "rejected")
        let sent = server.requests(to: "payment-claims/c1/resolve")
        #expect(sent.count == 2)
        let bodies = try sent.map { try #require(JSONSerialization.jsonObject(with: $0.bodyData) as? NSDictionary) }
        #expect(bodies == [["decision": "confirm", "amount": 1_000, "paidOn": "2026-12-06"], ["decision": "reject", "reason": "Lý do"]])
    }

    @Test func droppedAfterServerReceivedIsNotResent() async {
        let (server, api) = api { _ in Stub(failure: URLError(.networkConnectionLost)) }
        await #expect(throws: APIError.self) { try await api.resolve(claimId: "c1", key: "k1", ResolveClaimRequest(decision: "reject", reason: "x")) }
        #expect(server.requests.count == 1)
    }
}
