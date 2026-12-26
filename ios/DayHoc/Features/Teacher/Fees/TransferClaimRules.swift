import Foundation

// Luật của màn xử lý báo chuyển khoản (T11c), cùng ca kiểm thử với `TransferClaimRulesTest` bên Android.
// Luật tiền dùng chung với ghi thu tay: RecordPaymentRules.

let claimConfirmed = "confirmed"
let claimRejected = "rejected"

private func isPending(_ c: ClaimDTO) -> Bool { c.status != claimConfirmed && c.status != claimRejected }

/// Không có `claimId` (vào từ T10a, T11d): lần đang chờ, không còn thì lần mới nhất. `nil` = không tìm thấy.
func pickClaim(_ claims: [ClaimDTO], _ claimId: String?) -> ClaimDTO? {
    if let claimId { return claims.first { $0.id == claimId } }
    return claims.first(where: isPending) ?? claims.first
}

/// Hóa đơn như màn công nợ thấy; ưu tiên bản trong `debt` để số còn nợ khớp tổng nợ khi xét L14a.
func claimBill(_ inv: TeacherInvoiceDTO, _ debt: StudentDebtDTO?) -> DebtInvoiceDTO {
    debt?.invoices.first { $0.id == inv.id } ?? DebtInvoiceDTO(
        id: inv.id, code: inv.code, periodMonth: inv.periodMonth, status: inv.status, totalAmount: inv.totalAmount, paidAmount: inv.paidAmount,
        remainingAmount: inv.remainingAmount, dueDate: inv.dueDate, carriedAmount: inv.carriedAmount, issuedAt: inv.issuedAt
    )
}

/// Lần báo còn chờ mà hóa đơn hết nợ thì chỉ còn đóng lần báo: `settled` đã thu đủ (D17), `carried` nợ đã sang hóa đơn kỳ sau.
/// `invoiceVoid`: không xử lý được (D18).
enum ClaimMode {
    case open, settled, carried, invoiceVoid, confirmed, rejected

    var closable: Bool { self == .settled || self == .carried }
}

func claimMode(_ claim: ClaimDTO, _ bill: DebtInvoiceDTO) -> ClaimMode {
    if claim.status == claimConfirmed { return .confirmed }
    if claim.status == claimRejected { return .rejected }
    if InvoiceStatus(rawValue: bill.status) == .void { return .invoiceVoid }
    if bill.remainingAmount == 0 { return bill.carriedAmount > 0 ? .carried : .settled }
    return .open
}

/// Số điền sẵn: nhỏ hơn giữa khai và còn nợ (D8).
private func prefill(_ claim: ClaimDTO, _ bill: DebtInvoiceDTO) -> String {
    let amount = min(claim.amount, bill.remainingAmount)
    return amount > 0 ? String(amount) : ""
}

/// D8: số điền sẵn; ngày phụ huynh báo, trong khoảng cho phép. `today` là `yyyy-MM-dd` theo múi giờ tenant.
func claimForm(_ claim: ClaimDTO, _ bill: DebtInvoiceDTO, today: String, _ zone: TimeZone) -> RecordForm {
    let claimedOn = parseInstant(claim.createdAt).map { dayString($0, zone) } ?? today
    return RecordForm(
        invoice: bill, paidOn: min(max(claimedOn, firstPayDay(bill, zone) ?? claimedOn), today), full: false, typed: prefill(claim, bill)
    )
}

/// Số mới của hóa đơn về: ô còn nguyên số điền sẵn thì điền lại, giáo viên đã sửa thì giữ.
func rebaseClaim(_ f: RecordForm, _ claim: ClaimDTO, _ bill: DebtInvoiceDTO) -> RecordForm {
    var next = rebase(f, bill)
    let typed = prefill(claim, bill)
    if f.typed != prefill(claim, f.invoice) || f.typed == typed { return next }
    next.typed = typed
    next.missing = false
    next.rejected.remove(.amount)
    return next
}

/// Banner trên nút xác nhận.
enum ClaimBanner: Equatable {
    case record(RecordBanner)
    /// L14a: ghi `amount` ở đây, phần còn lại ở hóa đơn khác.
    case splitOther(amount: Int)
    /// L14b: phần còn lại ở hóa đơn kỳ sau.
    case splitCarried(amount: Int)
    /// Khai thừa, được phép ghi thừa, ô còn đúng số nợ.
    case overclaimed(claimed: Int, excess: Int)
}

/// Khai thừa thì báo ngay, kể cả khi ô còn số điền sẵn: xét luật tiền cho cả số trong ô và số phụ huynh khai.
func claimBanner(_ form: RecordForm, _ debt: StudentDebtDTO, claimed: Int) -> ClaimBanner? {
    if let banner = recordBanner(form, debt) { return .record(banner) }
    var asClaimed = form
    asClaimed.typed = String(claimed)
    asClaimed.rejected = []
    let onClaimed = amountNote(asClaimed, debt)
    let notes = [amountNote(form, debt), onClaimed]
    let remaining = form.invoice.remainingAmount
    if notes.contains(where: { if case .carriedMax = $0 { true } else { false } }) { return .splitCarried(amount: remaining) }
    if notes.contains(.otherOpen) { return .splitOther(amount: remaining) }
    if case .over(let excess) = onClaimed, form.amount == remaining { return .overclaimed(claimed: claimed, excess: excess) }
    return nil
}
