import Foundation

/// Luật của P03 (#46a), cùng ca kiểm thử với `InvoicesTest` bên Android.
enum InvoiceStatus: String {
    case issued, pendingConfirmation = "pending_confirmation", partiallyPaid = "partially_paid", paid, void
}

/// Chip trạng thái của hóa đơn (Figma C07/C09/C10): màn chọn chuỗi và màu theo giá trị.
enum InvoiceBadge: Equatable { case due, partial, overdue, pending, paid, void }

/// Ngày `YYYY-MM-DD` (lịch Gregory) → (năm, tháng, ngày); sai định dạng hoặc ngày không có thật → `nil`.
func parseDay(_ s: String) -> DateComponents? {
    let parts = s.split(separator: "-", omittingEmptySubsequences: false)
    guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
          let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]) else { return nil }
    let c = DateComponents(calendar: Calendar(identifier: .gregorian), year: y, month: m, day: d)
    return c.isValidDate ? c : nil
}

/// "2026-11-01" → "11/2026".
func invoicePeriod(_ periodMonth: String) -> String {
    guard let c = parseDay(periodMonth), let m = c.month, let y = c.year else { return periodMonth }
    return String(format: "%02d/%d", m, y)
}

/// "2026-12-05" → "05/12".
func invoiceDayMonth(_ date: String) -> String {
    guard let c = parseDay(date), let m = c.month, let d = c.day else { return date }
    return String(format: "%02d/%02d", d, m)
}

/// "2026-12-05" → "05/12/2026".
func invoiceDayMonthYear(_ date: String) -> String {
    guard let c = parseDay(date), let y = c.year else { return date }
    return "\(invoiceDayMonth(date))/\(y)"
}

/// Còn phải trả (chưa trả hoặc trả một phần) và đã qua hạn theo ngày máy (`today` = `dayString(now, tz)`). Chờ xác nhận thì không tính quá hạn.
func isOverdue(_ status: InvoiceStatus?, dueDate: String, today: String) -> Bool {
    guard parseDay(dueDate) != nil else { return false }
    return (status == .issued || status == .partiallyPaid) && today > dueDate
}

/// `nil` khi trạng thái lạ: không hiện chip.
func invoiceBadge(_ status: InvoiceStatus?, dueDate: String, today: String) -> InvoiceBadge? {
    switch status {
    case .issued: isOverdue(status, dueDate: dueDate, today: today) ? .overdue : .due
    case .partiallyPaid: isOverdue(status, dueDate: dueDate, today: today) ? .overdue : .partial
    case .pendingConfirmation: .pending
    case .paid: .paid
    case .void: .void
    case nil: nil
    }
}

/// Còn chuyển khoản được: hiện khối VietQR và tài khoản nhận (chờ xác nhận vẫn hiện như Figma C09).
func isPayable(_ status: InvoiceStatus?) -> Bool { status == .issued || status == .partiallyPaid || status == .pendingConfirmation }

/// Chuỗi VietQR để vẽ; `nil` khi đã hủy (server không gửi), đã thu đủ (contract: client ẩn) hoặc rỗng.
func qrToShow(_ invoice: FamilyInvoiceDTO) -> String? {
    guard let qr = invoice.qrPayload, !qr.isEmpty, isPayable(InvoiceStatus(rawValue: invoice.status)) else { return nil }
    return qr
}

/// Ngày thu (`YYYY-MM-DD`) của biên nhận chưa hủy mới nhất (chip "Đã thanh toán dd/MM").
func lastPaidOn(_ invoice: FamilyInvoiceDTO) -> String? {
    invoice.payments.filter { $0.voidedAt == nil && parseDay($0.paidOn) != nil }.map(\.paidOn).max()
}

/// Số tiền dòng hóa đơn (có dấu): âm → "− 100.000 đ", còn lại như `formatVnd`.
func signedVnd(_ amount: Int) -> String { amount < 0 ? "− \(formatVnd(-amount))" : formatVnd(amount) }

/// Ngân hàng nhận: tên tra từ BIN, thiếu thì hiện BIN.
func bankLabel(_ p: PayoutDTO) -> String {
    if let name = p.bankName, !name.isEmpty { return name }
    return p.bankBin
}

/// Trường sao chép được ở P03.
enum CopyField: Equatable { case account, amount, note }

/// Giá trị đưa vào clipboard: số tiền là chữ số thuần (app ngân hàng không nhận dấu chấm), số tài khoản, nội dung CK.
func copyValue(_ invoice: FamilyInvoiceDTO, _ field: CopyField) -> String? {
    switch field {
    case .account: invoice.payout?.accountNo
    case .amount: String(invoice.remainingAmount)
    case .note: invoice.transferNote
    }
}
