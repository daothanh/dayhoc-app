import Foundation

/// Luật của P03 (#46a), cùng ca kiểm thử với `InvoicesTest` bên Android.
enum InvoiceStatus: String {
    case issued, pendingConfirmation = "pending_confirmation", partiallyPaid = "partially_paid", paid, void
}

/// Chip trạng thái của hóa đơn (Figma C07/C09/C10): màn chọn chuỗi và màu theo giá trị.
enum InvoiceBadge: Equatable { case due, partial, overdue, carried, pending, paid, void }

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

/// Còn nợ (chưa trả hoặc trả một phần, `remaining` > 0) và đã qua hạn theo ngày máy (`today` = `dayString(now, tz)`).
/// Chờ xác nhận, đã chuyển hết sang kỳ sau thì không.
func isOverdue(_ status: InvoiceStatus?, dueDate: String, remaining: Int, today: String) -> Bool {
    guard parseDay(dueDate) != nil else { return false }
    return (status == .issued || status == .partiallyPaid) && remaining > 0 && today > dueDate
}

/// `nil` khi trạng thái lạ: không hiện chip. Còn nợ 0 mà chưa `paid` (nợ đã chuyển sang kỳ sau) → `.carried`.
func invoiceBadge(_ status: InvoiceStatus?, dueDate: String, remaining: Int, today: String) -> InvoiceBadge? {
    switch status {
    case .issued, .partiallyPaid:
        if remaining <= 0 { return .carried }
        if isOverdue(status, dueDate: dueDate, remaining: remaining, today: today) { return .overdue }
        return status == .issued ? .due : .partial
    case .pendingConfirmation: return .pending
    case .paid: return .paid
    case .void: return .void
    case nil: return nil
    }
}

/// Trạng thái còn chuyển khoản được (chờ xác nhận vẫn giữ thông tin chuyển khoản, Figma C09).
func isPayable(_ status: InvoiceStatus?) -> Bool { status == .issued || status == .partiallyPaid || status == .pendingConfirmation }

/// Hiện khối chuyển khoản (tài khoản, số tiền, nội dung): trạng thái còn trả được và còn nợ.
func showPaySection(_ invoice: FamilyInvoiceDTO) -> Bool { isPayable(InvoiceStatus(rawValue: invoice.status)) && invoice.remainingAmount > 0 }

/// Chuỗi VietQR để vẽ. Chỉ khi chưa trả đồng nào (còn nợ = tổng) và chưa báo chuyển khoản: mã ghi tổng tiền lúc phát hành.
/// `nil` khi đã trả một phần, chờ xác nhận, đã thu đủ (contract: client ẩn), đã hủy (server không gửi) hoặc rỗng.
/// shortcut: QR theo tổng tiền nên ẩn khi trả một phần; hiện lại khi backend dựng VietQR theo số còn nợ (daothanh/teachhub-backend#236).
func qrToShow(_ invoice: FamilyInvoiceDTO) -> String? {
    let status = InvoiceStatus(rawValue: invoice.status)
    let unpaid = invoice.remainingAmount > 0 && invoice.remainingAmount == invoice.totalAmount
    guard let qr = invoice.qrPayload, !qr.isEmpty, unpaid, status == .issued || status == .partiallyPaid else { return nil }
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
