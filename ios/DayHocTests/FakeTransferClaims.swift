import CoreGraphics
import Foundation
@testable import DayHoc

/// 20:14 06/12/2026 giờ Việt Nam. Dữ liệu giả rõ ràng (repo public).
func claim(_ id: String = "c1", _ status: String = "pending", amount: Int = 1_200_000, createdAt: String = "2026-12-06T13:14:00Z") -> ClaimDTO {
    ClaimDTO(id: id, status: status, amount: amount, note: "Lời nhắn giả", receiptFileId: "file-\(id)",
             claimedBy: ClaimActorDTO(id: "p1", name: "Phụ huynh Một"), createdAt: createdAt)
}

/// Một hóa đơn `i0`, các lần báo của nó, công nợ của học sinh. Xử lý như server: mỗi lần báo một lần.
@MainActor
final class FakeTransferClaims: TransferClaimDataSource {
    var claims: [ClaimDTO]
    var bill: TeacherInvoiceDTO
    var classes = ["Toán 9A"]
    let otherDebt: Int
    var payments: [DebtPaymentDTO] = []

    /// Lỗi của mọi lần tải; `debtFail`, `paymentsFail` chỉ của phần đó.
    var fail: APIError?
    var debtFail: APIError?
    var paymentsFail: APIError?
    /// Khác `nil`: `claims` chụp dữ liệu lúc gọi rồi chờ.
    var gate: FeesGate?
    /// Như `gate`, cho `studentDebt`.
    var debtGate: FeesGate?

    /// Lần báo chờ của cả không gian, mới trước.
    var pending: [PendingClaimDTO] = []
    var pendingPages: [Int] = []
    /// Chạy sau khi trả mỗi trang: danh sách đổi giữa hai trang.
    var afterPage: () -> Void = {}

    struct Call: Equatable { let id: String, key: String, body: ResolveClaimRequest }

    private(set) var calls: [Call] = []
    /// Mỗi lần gửi lấy một phần tử để ném trước khi xử lý.
    var errors: [any Error] = []
    /// Xử lý xong rồi mất phản hồi, một lần.
    var lostWith: (any Error)?
    var sendGate: FeesGate?
    /// Khác `nil`: trả trạng thái này, không xử lý.
    var strangeStatus: String?

    init(claimed: Int = 1_200_000, total: Int = 1_200_000, other: Int = 0) {
        claims = [claim(amount: claimed)]
        otherDebt = other
        bill = with(detailInvoice(status: "pending_confirmation")) {
            $0.studentId = "s1"
            $0.totalAmount = total
            $0.remainingAmount = total
            $0.issuedAt = "2026-12-01T02:00:00Z"
        }
    }

    func pendingClaims(page: Int) async throws -> PendingClaimPageDTO {
        pendingPages.append(page)
        let reply = PendingClaimPageDTO(items: Array(pending.dropFirst((page - 1) * claimsPageSize).prefix(claimsPageSize)), total: pending.count)
        if let gate { await gate.wait() }
        if let fail { throw fail }
        afterPage()
        return reply
    }

    func claims(invoiceId: String) async throws -> [ClaimDTO] {
        let snapshot = claims
        if let gate { await gate.wait() }
        if let fail { throw fail }
        return snapshot
    }

    func invoice(id: String) async throws -> TeacherInvoiceDTO {
        if let fail { throw fail }
        return bill
    }

    func studentDebt(studentId: String) async throws -> StudentDebtDTO {
        if let debtGate { await debtGate.wait() }
        if let e = fail ?? debtFail { throw e }
        var open = [debtInvoice("i0", bill.status, remaining: bill.remainingAmount, total: bill.totalAmount, carried: bill.carriedAmount, issuedAt: bill.issuedAt)]
        if otherDebt > 0 { open.append(debtInvoice("i9", remaining: otherDebt, total: otherDebt)) }
        return makeDebt(net: open.map(\.remainingAmount).reduce(0, +), invoices: open.filter { $0.remainingAmount > 0 }, classes: classes)
    }

    func payments(invoiceId: String) async throws -> [DebtPaymentDTO] {
        if let e = fail ?? paymentsFail { throw e }
        return payments
    }

    func resolve(claimId: String, key: String, _ body: ResolveClaimRequest) async throws -> String {
        calls.append(Call(id: claimId, key: key, body: body))
        if let sendGate { await sendGate.wait() }
        if !errors.isEmpty { throw errors.removeFirst() }
        if let strangeStatus { return strangeStatus }
        try apply(claimId, body)
        if let lost = lostWith {
            lostWith = nil
            throw lost
        }
        return claims.first { $0.id == claimId }!.status
    }

    /// Lần báo được xử lý, từ app này hoặc máy khác.
    func apply(_ claimId: String, _ body: ResolveClaimRequest) throws {
        guard let i = claims.firstIndex(where: { $0.id == claimId }), claims[i].status == "pending" else { throw serverRefused("CONFLICT_STALE") }
        let confirm = body.decision == "confirm"
        if confirm {
            if bill.remainingAmount == 0 { throw serverRefused("INVOICE_NOT_PAYABLE", details: #"{"status":"\#(bill.status)","remainingAmount":0}"#) }
            let amount = body.amount!
            payments = [DebtPaymentDTO(id: "pay-\(claimId)", invoiceId: "i0", amount: amount, method: "bank_transfer", paidOn: body.paidOn!)]
            bill.remainingAmount = max(bill.remainingAmount - amount, 0)
            bill.paidAmount += amount
            bill.status = bill.remainingAmount == 0 ? "paid" : "partially_paid"
        } else if bill.status == "pending_confirmation" {
            bill.status = "issued"
        }
        claims[i].status = confirm ? "confirmed" : "rejected"
        claims[i].resolvedAt = "2026-12-07T02:00:00Z"
        claims[i].resolvedBy = ClaimActorDTO(id: "t1", name: "Giáo viên Một")
        claims[i].rejectReason = body.reason
        claims[i].paymentId = confirm ? "pay-\(claimId)" : nil
    }
}

/// Ảnh giả: lấy một lỗi ở đầu `errors` để ném, hết lỗi thì trả ảnh.
@MainActor
final class FakeImages: ImageLoading {
    private(set) var calls: [String] = []
    var errors: [any Error] = []

    func load(fileId: String) async throws -> CGImage {
        calls.append(fileId)
        if !errors.isEmpty { throw errors.removeFirst() }
        return blankImage(1, 1)
    }
}

func blankImage(_ width: Int, _ height: Int) -> CGImage {
    CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceGray(), bitmapInfo: 0)!.makeImage()!
}
