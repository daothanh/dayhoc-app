import Foundation
import Testing
@testable import DayHoc

private func old(_ id: String, _ month: String, _ replacements: Int, status: String = "closed") -> BillingPeriodDTO {
    period(id: id, month: month, status: status, draftCount: replacements, issuedCount: 5, replacements: replacements)
}

private func draft(_ id: String, _ name: String, _ total: Int, plain: Bool = false) -> InvoiceSummaryDTO {
    InvoiceSummaryDTO(id: id, status: "draft", studentId: "s-\(id)", studentName: name, totalAmount: total, replacesInvoiceId: plain ? nil : "a-\(id)")
}

private func skip(_ id: String, _ name: String) -> IssueSkippedDTO { IssueSkippedDTO(invoiceId: id, studentName: name, reason: "ZERO_AMOUNT") }

/// Hóa đơn thay thế trên T10 (backend#239): cùng ca kiểm thử với `FeesReplacementRulesTest` bên Android.
struct FeesReplacementRulesTests {
    @Test func p5p7BannerLooksAtOldPeriodsAndClosedNewest() {
        #expect(replacementBanner([]) == nil)
        #expect(replacementBanner([period(), old("p0", "2026-10-01", 0)]) == nil)
        #expect(replacementBanner([period(replacements: 2)]) == nil)
        #expect(replacementBanner([period(status: "closed", replacements: 1)]) == ReplacementBanner(count: 1, periodId: "p1", periodMonth: "2026-11-01"))
        // Không xét trạng thái của kỳ cũ.
        #expect(replacementBanner([period(), old("p0", "2026-10-01", 1, status: "drafting")]) == ReplacementBanner(count: 1, periodId: "p0", periodMonth: "2026-10-01"))
    }

    @Test func p5ManyPeriodsSumAndOpenOldestFirst() {
        let rest = [old("p0", "2026-10-01", 2), old("p9", "2026-09-01", 1), old("p8", "2026-08-01", 0)]
        #expect(replacementBanner([period(status: "closed", replacements: 1)] + rest) == ReplacementBanner(count: 4, periodId: "p9", periodMonth: "2026-09-01"))
        #expect(replacementBanner([period(replacements: 1)] + rest) == ReplacementBanner(count: 3, periodId: "p9", periodMonth: "2026-09-01"))
    }

    @Test func p7DropSkippedByIdAdjustingOnlyDropsReplacement() {
        let skipped = [skip("i0", "Học viên Một"), skip("i1", "Học viên Một")]
        #expect(dropSkipped(skipped, detailInvoice()) == skipped)
        #expect(dropSkipped(skipped, replacementInvoice()).map(\.invoiceId) == ["i1"])
        #expect(dropSkipped(skipped, detailInvoice(status: "issued")).map(\.invoiceId) == ["i1"])
        #expect(dropSkipped(skipped, detailInvoice(status: "void")).map(\.invoiceId) == ["i1"])
        #expect(dropSkipped(skipped, replacementInvoice(id: "khac")) == skipped)
    }

    @Test func oldServerWithoutNewFieldsDefaultsToZeroAndNil() throws {
        let fields = #""id":"p1","periodMonth":"2026-12-01","closeDate":"2026-12-31","dueDate":"2027-01-10","status":"closed","draftCount":1,"issuedCount":2,"voidCount":4,"draftTotalAmount":0,"issuedTotalAmount":5,"invoices":{"items":[],"total":0,"page":1,"pageSize":1}"#
        func decode(_ json: String) throws -> BillingPeriodDTO { try JSONDecoder().decode(BillingPeriodDTO.self, from: Data(json.utf8)) }
        #expect(try decode("{\(fields)}").replacementDraftCount == 0)
        #expect(try decode("{\(fields)}").voidCount == 4)
        #expect(try decode("{\(fields),\"replacementDraftCount\":1}").replacementDraftCount == 1)
        let row = #"{"id":"i","status":"draft","studentId":"s","studentName":"Học viên Một","totalAmount":1}"#
        #expect(try JSONDecoder().decode(InvoiceSummaryDTO.self, from: Data(row.utf8)).replacesInvoiceId == nil)
    }
}

/// Cùng ca kiểm thử với `FeesReplacementViewModelTest` bên Android.
@MainActor @Suite(.timeLimit(.minutes(1)))
struct FeesReplacementModelTests {
    private let source = FakeFeesSource()

    private func loaded() async -> FeesModel {
        let model = FeesModel(source: source)
        await model.refresh()
        return model
    }

    /// Tên trên banner tải riêng, `refresh()` không chờ.
    private func named(_ model: FeesModel, _ name: String) async {
        while model.replacement?.studentName != name { await Task.yield() }
    }

    /// Kỳ mới nhất đang soạn, kỳ 10/2026 còn một hóa đơn thay thế của Chi.
    private func oldPeriodPending() {
        source.periods = [period(), old("p0", "2026-10-01", 1)]
        source.drafts["p0"] = [draft("n", "Học viên Nháp", 900_000, plain: true), draft("b", "Học viên Chi", 50_000)]
    }

    @Test func noBannerNeededMakesNoExtraCall() async {
        source.periods = [period(replacements: 1), old("p0", "2026-10-01", 0)]
        let m = await loaded()
        #expect(m.replacement == nil)
        #expect(source.draftCalls.isEmpty)
        #expect(source.detailCalls.map(\.0) == [1])
        #expect(source.periodsCalls == 1)
    }

    @Test func p5OldPeriodBannerHasNameSkipsPlainDrafts() async {
        oldPeriodPending()
        let m = await loaded()
        await named(m, "Học viên Chi")
        #expect(m.replacement == ReplacementBanner(count: 1, periodId: "p0", periodMonth: "2026-10-01", studentName: "Học viên Chi"))
        #expect(source.draftCalls == ["p0 draft"])
        // Tổng > 0: không cần đọc từng hóa đơn.
        #expect(source.invoiceCalls == 0)
        #expect(await m.openReplacement() == "b")
        #expect(!m.openingReplacement)
    }

    @Test func p5OnlyZeroDraftsSkipsOneWithoutIncurred() async {
        oldPeriodPending()
        source.drafts["p0"] = [draft("an", "Học viên An", 0), draft("chi", "Học viên Chi", 0)]
        source.others["an"] = replacementInvoice(id: "an", line("s", "session", 0))
        source.others["chi"] = replacementInvoice(id: "chi", line("s", "session", 700_000), line("c", "carry_over", -700_000))
        let m = await loaded()
        await named(m, "Học viên Chi")
        #expect(await m.openReplacement() == "chi")
        // Có bản tổng > 0 thì chọn nó trước, không đọc bản 0 đ.
        source.otherCalls = []
        source.drafts["p0"]?.append(draft("binh", "Học viên Bình", 50_000))
        #expect(await m.openReplacement() == "binh")
        #expect(source.otherCalls.isEmpty)
    }

    @Test func oldPeriodFailsKeepsT10BannerWithoutNameOpenTells() async {
        oldPeriodPending()
        source.failDrafts = APIError(kind: .offline)
        let m = await loaded()
        while source.draftCalls.isEmpty { await Task.yield() }
        #expect(m.invoices.count == 3)
        #expect(!m.failed)
        #expect(m.refreshFailures == 0)
        #expect(m.replacement == ReplacementBanner(count: 1, periodId: "p0", periodMonth: "2026-10-01"))
        #expect(await m.openReplacement() == nil)
        #expect(m.notice == .replacementOpenFailed)
        #expect(feesNoticeText(.replacementOpenFailed) == "Chưa mở được hóa đơn thay thế. Thử lại sau.")
        #expect(!m.openingReplacement)
        source.failDrafts = nil
        #expect(await m.openReplacement() == "b")
    }

    @Test func openWhenNoneLeftTellsAndRemovesBanner() async {
        oldPeriodPending()
        let m = await loaded()
        source.periods = [period(), old("p0", "2026-10-01", 0)]
        #expect(await m.openReplacement() == nil)
        #expect(m.notice == .replacementGone)
        #expect(feesNoticeText(.replacementGone) == "Hóa đơn này đã được gửi hoặc đã hủy trước đó.")
        #expect(m.replacement == nil)
    }

    @Test func issuableFromListDecidesWithoutReadingInvoices() async {
        oldPeriodPending()
        var an = draft("an", "Học viên An", 0), chi = draft("chi", "Học viên Chi", 0)
        (an.issuable, chi.issuable) = (false, true)
        source.drafts["p0"] = [an, chi]
        let m = await loaded()
        await named(m, "Học viên Chi")
        #expect(await m.openReplacement() == "chi")
        #expect(source.invoiceCalls == 0)
        #expect(source.otherCalls.isEmpty)
    }

    @Test func openTwiceSearchesOnceLeavingScreenStops() async {
        oldPeriodPending()
        let m = await loaded()
        await named(m, "Học viên Chi")
        let gate = FeesGate()
        source.draftsGate = gate
        let calls = source.draftCalls.count
        let first = Task { await m.openReplacement() }
        while gate.waiting < 1 { await Task.yield() }
        #expect(m.openingReplacement)
        #expect(await m.openReplacement() == nil)
        #expect(source.draftCalls.count == calls + 1)
        first.cancel()
        gate.release()
        #expect(await first.value == nil)
        #expect(!m.openingReplacement)
        #expect(m.notice == nil)
    }

    @Test func lateNameDoesNotOverwriteNewBannerListDoesNotWait() async {
        oldPeriodPending()
        let gate = FeesGate()
        source.draftsGate = gate
        let m = await loaded()
        while gate.waiting < 1 { await Task.yield() }
        #expect(m.loaded)
        #expect(m.replacement != nil)
        #expect(m.replacement?.studentName == nil)
        source.draftsGate = nil
        source.periods = [period(), old("p0", "2026-10-01", 1), old("p9", "2026-09-01", 1)]
        source.drafts["p9"] = [draft("d", "Học viên Dung", 50_000)]
        await m.refresh()
        await named(m, "Học viên Dung")
        gate.release()
        for _ in 0..<20 { await Task.yield() }
        #expect(m.replacement == ReplacementBanner(count: 2, periodId: "p9", periodMonth: "2026-09-01", studentName: "Học viên Dung"))
    }

    @Test func p5DialogUsesPeriodDetailNotList() async {
        let m = await loaded()
        source.totals = period(draftTotal: 2_700_000, replacements: 1)
        await m.askIssue()
        #expect(m.confirmPeriod?.draftTotalAmount == 2_700_000)
        #expect(m.confirmPeriod?.replacementDraftCount == 1)
        // Kéo làm mới lúc hộp thoại đang mở: số trong hộp không về số cũ của danh sách.
        await m.refresh()
        #expect(m.period?.draftTotalAmount == 3_000_000)
        #expect(m.confirmPeriod?.draftTotalAmount == 2_700_000)
        await m.issue()
        await m.issue()
        #expect(source.issuePeriods == ["p1"])
        #expect(source.issueBodies == [IssueRequest(invoiceIds: nil)])
    }

    @Test func issueAllLostResponseKeepsKeyUnlessPeriodChanged() async {
        let m = await loaded()
        func send(_ totals: BillingPeriodDTO, _ result: Result<IssueResultDTO, APIError>) async {
            source.totals = totals
            source.issueQueue = [result]
            await m.askIssue()
            await m.issue()
        }
        await send(period(draftCount: 1, issuedCount: 2), .failure(APIError(kind: .offline)))
        await send(period(draftCount: 1, issuedCount: 2), .failure(APIError(kind: .offline)))
        #expect(source.issueKeys[0] == source.issueKeys[1])
        // Hủy A, B thay thế bằng đúng số tiền: chỉ cần voidCount khác là khóa mới.
        await send(period(draftCount: 1, issuedCount: 2, voidCount: 1), .success(IssueResultDTO(issuedCount: 1, totalAmount: 1_000_000)))
        #expect(source.issueKeys.count == 3)
        #expect(source.issueKeys[1] != source.issueKeys[2])
        #expect(m.notice == .sent(1))
        #expect(feesNoticeText(.sent(1)) == "Đã chốt 1 hóa đơn")
    }

    @Test func recalculateFailsDoesNotOpenDialog() async {
        let m = await loaded()
        source.failTotals = APIError(kind: .offline)
        await m.askIssue()
        #expect(!m.confirming)
        #expect(!m.checking)
        #expect(m.refreshFailures == 1)
    }

    @Test func newPeriodDuringRecalculateDoesNotOpenOldDialog() async {
        let m = await loaded()
        let gate = FeesGate()
        source.totalsGate = gate
        let ask = Task { await m.askIssue() }
        while gate.waiting < 1 { await Task.yield() }
        source.periods = [period(id: "p2", month: "2026-12-01"), period()]
        await m.refresh()
        gate.release()
        await ask.value
        #expect(!m.confirming)
        #expect(!m.checking)
        #expect(m.period?.id == "p2")
    }

    @Test func p7SkippedAnAndBinhAnIssuedSeparatelyLeavesBinh() async {
        // Cùng tên: không được lọc theo tên.
        source.issueQueue = [.success(IssueResultDTO(issuedCount: 1, skipped: [skip("an", "Học viên Trùng"), skip("binh", "Học viên Trùng")], totalAmount: 1_000_000))]
        let m = await loaded()
        await m.askIssue()
        source.periods = [period(status: "closed", draftCount: 2, issuedCount: 1)]
        await m.issue()
        #expect(m.skipped.count == 2)
        #expect(m.replacement == nil)

        // Bình là nháp thường: điều chỉnh xong vẫn chưa gửi.
        await m.markChanged(with(replacementInvoice(id: "binh")) { $0.replacesInvoiceId = nil })
        #expect(m.skipped.count == 2)

        let an = replacementInvoice(id: "an", line("u", "surcharge", 50_000))
        source.periods = [period(status: "closed", draftCount: 2, issuedCount: 1, replacements: 1)]
        source.drafts["p1"] = [draft("an", "Học viên Trùng", 50_000), draft("binh", "Học viên Trùng", 0, plain: true)]
        await m.markChanged(an)
        await named(m, "Học viên Trùng")
        #expect(m.skipped.map(\.invoiceId) == ["binh"])
        #expect(m.replacement == ReplacementBanner(count: 1, periodId: "p1", periodMonth: "2026-11-01", studentName: "Học viên Trùng"))
        #expect(await m.openReplacement() == "an")

        source.periods = [period(status: "closed", draftCount: 1, issuedCount: 2)]
        await m.markChanged(with(an) { $0.status = "issued" })
        #expect(m.replacement == nil)
        #expect(m.highlightId == "an")
        #expect(m.skipped.map(\.invoiceId) == ["binh"])
    }

    /// iOS báo T10 ngay từng hóa đơn (T10 còn trong ngăn xếp), Android gom lại tới khi về T10: kết quả phải như nhau.
    @Test func manyChangesBeforeReturningDropAllKeepLastHighlight() async {
        source.issueQueue = [.success(IssueResultDTO(issuedCount: 1, skipped: [skip("b1", "Học viên Một")], totalAmount: 1_000_000))]
        let m = await loaded()
        await m.askIssue()
        await m.issue()
        #expect(m.skipped.count == 1)
        // Chốt riêng b1, hủy kèm b2, điều chỉnh b2.
        await m.markChanged(replacementInvoice(id: "b1", status: "void"))
        await m.markChanged(with(replacementInvoice(id: "b2")) { $0.replacesInvoiceId = "b1" })
        #expect(m.skipped.isEmpty)
        #expect(m.highlightId == "b2")
    }
}
