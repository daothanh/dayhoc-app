import Foundation
import Testing
@testable import DayHoc

let sampleQr = "00020101021238570010A000000727012700069704360113000000000000102080QRIBFTTA53037045407250000054025802VN62130809TH 25K7Q963047A1B"

func invoiceSummary(_ id: String, status: String = "issued", studentId: String = "a") -> FamilyInvoiceSummaryDTO {
    FamilyInvoiceSummaryDTO(
        id: id, code: "TH-25K7Q9", status: status, studentId: studentId, studentName: "Nguyễn Nam", teacherName: "Cô Lan",
        periodMonth: "2026-11-01", totalAmount: 2_500_000, paidAmount: 0, carriedAmount: 0,
        remainingAmount: status == "void" ? 0 : 2_500_000, dueDate: "2026-12-10"
    )
}

func invoiceDetail(
    _ id: String, status: String = "issued", qrPayload: String?? = .none, qrAmount: Int? = nil, payments: [FamilyPaymentDTO] = [], paid: Int = 0
) -> FamilyInvoiceDTO {
    FamilyInvoiceDTO(
        id: id, code: "TH-25K7Q9", status: status, studentId: "a", studentName: "Nguyễn Nam", teacherName: "Cô Lan",
        periodMonth: "2026-11-01", totalAmount: 2_500_000, paidAmount: paid, carriedAmount: 0,
        remainingAmount: status == "void" || status == "paid" ? 0 : 2_500_000 - paid, dueDate: "2026-12-05",
        lines: [
            FamilyInvoiceLineDTO(kind: "session", className: "Toán 9A", description: "12 buổi × 200.000 đ", amount: 2_400_000),
            FamilyInvoiceLineDTO(kind: "discount", className: nil, description: "Giảm trừ anh chị em", amount: -100_000),
        ],
        payments: payments, transferNote: "TH 25K7Q9",
        qrPayload: qrPayload ?? (status == "void" ? nil : sampleQr), qrAmount: qrAmount,
        payout: status == "void" ? nil : PayoutDTO(bankBin: "970436", bankName: "Vietcombank", accountNo: "0000000000001", accountName: "NGUYEN VAN A"),
        voidedAt: status == "void" ? "2026-12-02T03:00:00Z" : nil
    )
}

/// #46a, cùng ca với `InvoicesTest` bên Android: luật trạng thái, danh sách, chi tiết, sao chép, mã QR, chạm thông báo về hóa đơn.
@MainActor
struct InvoicesTests {
    private let today = "2026-12-10"

    // MARK: Luật

    @Test func badgeByStatusDueDateAndRemaining() {
        #expect(invoiceBadge(.issued, dueDate: "2026-12-10", remaining: 100, today: today) == .due)
        #expect(invoiceBadge(.issued, dueDate: "2026-12-09", remaining: 100, today: today) == .overdue)
        #expect(invoiceBadge(.partiallyPaid, dueDate: "2026-12-31", remaining: 100, today: today) == .partial)
        #expect(invoiceBadge(.partiallyPaid, dueDate: "2026-12-01", remaining: 100, today: today) == .overdue)
        // Nợ đã chuyển hết sang kỳ sau: không "Quá hạn".
        #expect(invoiceBadge(.partiallyPaid, dueDate: "2026-12-01", remaining: 0, today: today) == .carried)
        #expect(!isOverdue(.issued, dueDate: "2026-12-01", remaining: 0, today: today))
        // Chờ xác nhận, đã trả, đã hủy không bao giờ quá hạn.
        #expect(invoiceBadge(.pendingConfirmation, dueDate: "2026-12-01", remaining: 100, today: today) == .pending)
        #expect(invoiceBadge(.paid, dueDate: "2026-12-01", remaining: 0, today: today) == .paid)
        #expect(invoiceBadge(.void, dueDate: "2026-12-01", remaining: 0, today: today) == .void)
        #expect(invoiceBadge(InvoiceStatus(rawValue: "draft"), dueDate: "2026-12-01", remaining: 100, today: today) == nil)
        #expect(!isOverdue(.issued, dueDate: "sai", remaining: 100, today: today))
    }

    @Test func qrWhenAmountMatchesRemainingPaySectionWhileOwing() {
        #expect(qrToShow(invoiceDetail("i")) == sampleQr)
        #expect(qrToShow(invoiceDetail("i", qrAmount: 2_500_000)) == sampleQr)
        // Trả một phần: server mới ghi số còn nợ vào mã.
        var partial = invoiceDetail("i", status: "partially_paid", qrAmount: 2_000_000, paid: 500_000)
        #expect(qrToShow(partial) == sampleQr)
        // Server cũ (không có qrAmount): mã ghi tổng tiền nên ẩn, vẫn chép được số còn lại.
        partial.qrAmount = nil
        #expect(qrToShow(partial) == nil)
        #expect(showPaySection(partial))
        // Số trong mã lệch số còn nợ: ẩn.
        partial.qrAmount = 2_500_000
        #expect(qrToShow(partial) == nil)
        #expect(qrToShow(invoiceDetail("i", qrAmount: 2_000_000)) == nil)
        // Server không dựng được mã: vẫn còn khối chuyển khoản.
        partial.qrPayload = nil
        partial.qrAmount = nil
        #expect(qrToShow(partial) == nil)
        #expect(showPaySection(partial))
        // Chờ xác nhận: ẩn QR dù số khớp, giữ dòng sao chép.
        let pending = invoiceDetail("i", status: "pending_confirmation", qrAmount: 2_500_000)
        #expect(qrToShow(pending) == nil)
        #expect(showPaySection(pending))
        // Nợ đã chuyển sang kỳ sau: không còn gì để trả.
        var carried = invoiceDetail("i", status: "partially_paid", paid: 500_000)
        carried = FamilyInvoiceDTO(
            id: carried.id, code: carried.code, status: carried.status, studentId: carried.studentId, studentName: carried.studentName,
            teacherName: carried.teacherName, periodMonth: carried.periodMonth, totalAmount: carried.totalAmount, paidAmount: 500_000,
            carriedAmount: 2_000_000, remainingAmount: 0, dueDate: carried.dueDate, lines: carried.lines, payments: [],
            transferNote: carried.transferNote, qrPayload: carried.qrPayload, payout: carried.payout, voidedAt: nil
        )
        #expect(qrToShow(carried) == nil)
        #expect(!showPaySection(carried))
        #expect(qrToShow(invoiceDetail("i", status: "void")) == nil)
        #expect(!showPaySection(invoiceDetail("i", status: "void")))
        #expect(qrToShow(invoiceDetail("i", status: "paid", qrPayload: .some(sampleQr))) == nil)
        #expect(!showPaySection(invoiceDetail("i", status: "paid", paid: 2_500_000)))
        #expect(qrToShow(invoiceDetail("i", status: "paid", qrPayload: .some(sampleQr), qrAmount: 0)) == nil)
        #expect(qrToShow(invoiceDetail("i", qrPayload: .some(""))) == nil)
    }

    @Test func p8SettledWithoutPayment() {
        #expect(settledWithoutPayment(invoiceDetail("i", status: "paid", paid: 0)))
        #expect(!settledWithoutPayment(invoiceDetail("i", status: "paid", paid: 2_500_000)))
        #expect(!settledWithoutPayment(invoiceDetail("i", status: "issued", paid: 0)))
        #expect(!settledWithoutPayment(invoiceDetail("i", status: "void", paid: 0)))
    }

    @Test func amountsPeriodPaidOnAndCopyValues() {
        #expect(signedVnd(-100_000) == "− 100.000 đ")
        #expect(signedVnd(2_400_000) == "2.400.000 đ")
        #expect(invoicePeriod("2026-11-01") == "11/2026")
        #expect(invoiceDayMonth("2026-12-05") == "05/12")
        let inv = invoiceDetail("i", status: "paid", payments: [
            FamilyPaymentDTO(id: "p1", amount: 2_000_000, method: "cash", paidOn: "2026-12-07", recordedAt: "2026-12-07T01:00:00Z"),
            FamilyPaymentDTO(id: "p2", amount: 500_000, method: "bank_transfer", paidOn: "2026-12-09", recordedAt: "2026-12-09T01:00:00Z", voidedAt: "2026-12-09T02:00:00Z"),
            FamilyPaymentDTO(id: "p3", amount: 500_000, method: "bank_transfer", paidOn: "2026-12-05", recordedAt: "2026-12-05T01:00:00Z"),
        ], paid: 2_500_000)
        // Biên nhận đã hủy không tính.
        #expect(lastPaidOn(inv) == "2026-12-07")
        let partial = invoiceDetail("i", status: "partially_paid", paid: 500_000)
        #expect(copyValue(partial, .amount) == "2000000")
        #expect(copyValue(partial, .note) == "TH 25K7Q9")
        #expect(copyValue(partial, .account) == "0000000000001")
        #expect(copyValue(invoiceDetail("i", status: "void"), .account) == nil)
    }

    @Test func vietQrImageRendersSquare() throws {
        let image = try #require(vietQrImage(sampleQr))
        #expect(image.width == image.height)
        #expect(image.width >= 21)
        #expect(vietQrImage(String(repeating: "x", count: 5000)) == nil)
    }

    // MARK: Giải mã

    @Test func decodesContractExamples() throws {
        let list = try JSONDecoder().decode(FamilyInvoiceListDTO.self, from: Data(#"""
        {"items":[{"id":"019c0a10-0001-7b30-8c01-000000000001","code":"TH-25K7Q9","status":"issued","studentId":"s1","studentName":"Nguyễn Minh Anh",
        "teacherName":"Cô Lan","periodMonth":"2026-12-01","totalAmount":1200000,"paidAmount":0,"carriedAmount":0,"remainingAmount":1200000,
        "dueDate":"2027-01-10","issuedAt":"2027-01-02T09:00:00+07:00"}],"nextCursor":"c2"}
        """#.utf8))
        #expect(list.items.first?.totalAmount == 1_200_000)
        #expect(list.nextCursor == "c2")
        #expect(try JSONDecoder().decode(FamilyInvoiceListDTO.self, from: Data(#"{"items":[],"nextCursor":null}"#.utf8)).nextCursor == nil)

        let inv = try JSONDecoder().decode(FamilyInvoiceDTO.self, from: Data(#"""
        {"id":"i1","code":"TH-25K7Q9","status":"partially_paid","studentId":"s1","studentName":"An","teacherName":"Cô Lan",
        "periodMonth":"2026-12-01","totalAmount":100000000000,"paidAmount":500000,"carriedAmount":0,"remainingAmount":700000,
        "dueDate":"2027-01-10","issuedAt":"2027-01-02T09:00:00+07:00",
        "lines":[{"kind":"session","className":"Toán 9A","description":"12 buổi","amount":1300000},{"kind":"future_kind","className":null,"description":"Giảm","amount":-100000}],
        "payments":[{"id":"p1","amount":500000,"method":"bank_transfer","paidOn":"2027-01-05","recordedAt":"2027-01-05T09:12:00+07:00","voidedAt":null}],
        "transferNote":"TH 25K7Q9","qrPayload":"000201","qrAmount":700000,"payout":{"bankBin":"970436","bankName":null,"accountNo":"0001","accountName":"NGUYEN VAN A"},"voidedAt":null}
        """#.utf8))
        #expect(inv.totalAmount == 100_000_000_000)
        #expect(inv.qrAmount == 700_000)
        #expect(inv.lines[1].amount == -100_000)
        #expect(inv.lines[1].className == nil)
        let payout = try #require(inv.payout), banks = [BankDTO(bin: "970436", shortName: "Vietcombank")]
        #expect(payoutBankName(payout, banks) == "Vietcombank")
        #expect(payoutBankName(payout, nil) == nil)
        #expect(payoutBankName(PayoutDTO(bankBin: "111111", accountNo: "0001", accountName: "A"), banks) == nil)
        #expect(payoutBankName(PayoutDTO(bankBin: "970436", bankName: "VCB", accountNo: "0001", accountName: "A"), banks) == "VCB")
        #expect(bankTitle(nil, "970436") == "Mã ngân hàng 970436")

        let void = try JSONDecoder().decode(FamilyInvoiceDTO.self, from: Data(#"""
        {"id":"i2","code":"TH-25K7Q9","status":"void","studentId":"s1","studentName":"An","teacherName":"Cô Lan","periodMonth":"2026-12-01",
        "totalAmount":1200000,"paidAmount":0,"carriedAmount":0,"remainingAmount":0,"dueDate":"2027-01-10","issuedAt":"2027-01-02T09:00:00+07:00",
        "lines":[],"payments":[],"transferNote":"TH 25K7Q9","qrPayload":null,"payout":null,"voidedAt":"2027-01-03T09:00:00+07:00"}
        """#.utf8))
        #expect(void.qrPayload == nil)
        #expect(void.qrAmount == nil) // server cũ không trả trường này
        #expect(void.payout == nil)
        #expect(qrToShow(void) == nil)
    }

    // MARK: Danh sách

    @Test func listLoadsFirstPageThenNext() async {
        let source = FakeParentSource()
        source.invoicePage = { _, cursor in
            cursor == nil
                ? FamilyInvoiceListDTO(items: [invoiceSummary("1"), invoiceSummary("2")], nextCursor: "c2")
                : FamilyInvoiceListDTO(items: [invoiceSummary("2"), invoiceSummary("3")], nextCursor: nil)
        }
        let m = InvoicesModel(source: source)
        await m.refresh()
        #expect(m.items.map(\.id) == ["1", "2"])
        #expect(!m.loading)
        await m.loadMoreIfLast("2")
        #expect(m.items.map(\.id) == ["1", "2", "3"])
        #expect(m.nextCursor == nil)
        await m.loadMoreIfLast("3")
        #expect(source.calls == ["invoices:nil:nil", "invoices:nil:c2"])
    }

    @Test func filterByChildReloadsWithStudentId() async {
        let source = FakeParentSource()
        source.invoicePage = { sid, _ in FamilyInvoiceListDTO(items: [invoiceSummary("x-\(sid ?? "all")", studentId: sid ?? "a")], nextCursor: nil) }
        let m = InvoicesModel(source: source)
        await m.refresh()
        await m.select("b")
        #expect(m.studentId == "b")
        #expect(m.items.map(\.id) == ["x-b"])
        await m.select("b")
        await m.select(nil)
        #expect(source.calls == ["invoices:nil:nil", "invoices:b:nil", "invoices:nil:nil"])
    }

    @Test func emptyList() async {
        let m = InvoicesModel(source: FakeParentSource())
        await m.refresh()
        #expect(m.loaded)
        #expect(m.items.isEmpty)
        #expect(!m.failed)
    }

    @Test func networkErrorFailsOfflineThenRetryKeepsDataOnLaterError() async {
        let source = FakeParentSource()
        source.invoicePage = { _, _ in throw APIError(kind: .offline) }
        let m = InvoicesModel(source: source)
        await m.refresh()
        #expect(m.failed)
        #expect(m.offline)
        source.invoicePage = { _, _ in FamilyInvoiceListDTO(items: [invoiceSummary("1")], nextCursor: nil) }
        await m.refresh()
        #expect(!m.failed)
        #expect(!m.offline)
        // Đã có dữ liệu: làm mới lỗi thì giữ danh sách, chỉ bật ngoại tuyến.
        source.invoicePage = { _, _ in throw APIError(kind: .timeout) }
        await m.refresh()
        #expect(m.items.count == 1)
        #expect(!m.failed)
        #expect(m.offline)
    }

    @Test func consentRequiredOpensP01a() async {
        let source = FakeParentSource()
        source.students = { [child("a")] }
        let parent = ParentModel(source: source, timeZone: vnZone)
        await parent.load()
        #expect(parent.phase == .ready)
        source.invoicePage = { _, _ in throw consentRequired() }
        let m = InvoicesModel(source: source)
        m.onError = { await parent.handleAPIError($0) }
        await m.refresh()
        #expect(parent.phase == .consent)
    }

    // MARK: Chi tiết

    @Test func detailLoadsVariants() async throws {
        for status in ["issued", "pending_confirmation", "paid", "void"] {
            let source = FakeParentSource()
            source.invoiceFor = { invoiceDetail($0, status: status) }
            let m = InvoiceDetailModel(source: source, invoiceId: "i-\(status)")
            await m.load()
            let inv = try #require(m.invoice)
            #expect(inv.status == status)
            #expect(!m.loading)
            #expect((qrToShow(inv) != nil) == (status == "issued"))
            #expect((inv.payout != nil) == (status != "void"))
        }
    }

    @Test func reloadAfterPartialPaymentShowsNewQr() async throws {
        let source = FakeParentSource()
        source.invoiceFor = { invoiceDetail($0, qrAmount: 2_500_000) }
        let m = InvoiceDetailModel(source: source, invoiceId: "i")
        await m.load()
        #expect(qrToShow(try #require(m.invoice)) == sampleQr)
        source.invoiceFor = { invoiceDetail($0, status: "partially_paid", qrPayload: .some("moi"), qrAmount: 2_000_000, paid: 500_000) }
        await m.load()
        #expect(qrToShow(try #require(m.invoice)) == "moi")
    }

    @Test func detailNotFoundNetworkRetryAndConsent() async {
        let source = FakeParentSource()
        source.invoiceFor = { _ in throw APIError(status: 404, body: Data(#"{"code":"NOT_FOUND","message":"","requestId":"t"}"#.utf8), retryAfterHeader: nil) }
        let missing = InvoiceDetailModel(source: source, invoiceId: "x")
        await missing.load()
        #expect(missing.notFound)

        source.invoiceFor = { _ in throw APIError(kind: .offline) }
        let m = InvoiceDetailModel(source: source, invoiceId: "i")
        await m.load()
        #expect(m.failed)
        #expect(m.offline)
        source.invoiceFor = { invoiceDetail($0) }
        await m.load()
        #expect(m.invoice != nil)
        #expect(!m.failed)

        source.invoiceFor = { _ in throw consentRequired() }
        let consent = InvoiceDetailModel(source: source, invoiceId: "i")
        await consent.load()
        #expect(consent.consentRequired)
    }

    @Test func copyReturnsValueAndCountsToast() async {
        let m = InvoiceDetailModel(source: FakeParentSource(), invoiceId: "i")
        #expect(m.copy(.note) == nil) // chưa tải xong
        await m.load()
        #expect(m.copy(.note) == "TH 25K7Q9")
        #expect(m.copied == .note)
        #expect(m.copyCount == 1)
        #expect(m.copy(.amount) == "2500000")
        #expect(m.copied == .amount)
        #expect(m.copyCount == 2)
    }

    // MARK: Thông báo

    @Test func invoiceNotificationsCarryInvoiceId() {
        func item(_ type: String, _ payload: [String: PayloadValue]) -> NotificationItem? {
            notificationItem(NotificationDTO(id: "n", type: type, createdAt: "2026-11-09T08:05:00+07:00", payload: payload), timeZone: vnZone)
        }
        #expect(item("invoice_issued", [
            "invoiceId": .string("i1"), "studentName": .string("Bảo"), "periodMonth": .string("2026-11-01"),
            "totalAmount": .number(1_200_000), "dueDate": .string("2026-11-20"),
        ])?.invoiceId == "i1")
        #expect(item("payment_recorded", [
            "invoiceId": .string("i2"), "studentName": .string("Bảo"), "amount": .number(500_000), "status": .string("paid"),
        ])?.invoiceId == "i2")
        #expect(item("payment_reminder", [
            "invoiceId": .string("i3"), "studentName": .string("Bảo"), "remainingAmount": .number(500_000), "dueDate": .string("2026-11-20"),
        ])?.invoiceId == "i3")
        #expect(item("payment_claim_rejected", ["invoiceId": .string("i4"), "claimId": .string("c"), "reason": .string("Sai số tiền")])?.invoiceId == "i4")
        // Loại khác không mở hóa đơn (kể cả payment_claim_created của giáo viên có invoiceId).
        let claim = item("payment_claim_created", ["invoiceId": .string("i5"), "claimId": .string("c")])
        #expect(claim != nil && claim?.invoiceId == nil)
        let correction = item("student_absent_correction", ["studentName": .string("Bảo")])
        #expect(correction != nil && correction?.invoiceId == nil)
    }
}
