import Foundation

/// Luật hóa đơn dùng chung cho giáo viên và phụ huynh, cùng ca kiểm thử với `core/billing/InvoiceRules.kt` bên Android.
enum InvoiceStatus: String {
    case draft, issued, pendingConfirmation = "pending_confirmation", partiallyPaid = "partially_paid", paid, void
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

/// `nil` khi bản nháp hoặc trạng thái lạ: không hiện chip. Còn nợ 0 mà chưa `paid` (nợ đã chuyển sang kỳ sau) → `.carried`.
func invoiceBadge(_ status: InvoiceStatus?, dueDate: String, remaining: Int, today: String) -> InvoiceBadge? {
    switch status {
    case .issued, .partiallyPaid:
        if remaining <= 0 { return .carried }
        if isOverdue(status, dueDate: dueDate, remaining: remaining, today: today) { return .overdue }
        return status == .issued ? .due : .partial
    case .pendingConfirmation: return .pending
    case .paid: return .paid
    case .void: return .void
    case .draft, nil: return nil
    }
}

/// Số tiền dòng hóa đơn (có dấu): âm → "− 100.000 đ", còn lại như `formatVnd`.
func signedVnd(_ amount: Int) -> String { amount < 0 ? "− \(formatVnd(-amount))" : formatVnd(amount) }

/// Ngân hàng nhận: tên tra từ BIN, thiếu thì hiện BIN.
func bankLabel(_ p: PayoutDTO) -> String {
    if let name = p.bankName, !name.isEmpty { return name }
    return p.bankBin
}

/// Mô tả dòng hóa đơn để hiện: dòng buổi server ghi "Buổi 2026-12-19 (không tính)" → "Buổi 19/12 (không tính)".
/// Dòng khác giữ nguyên vì mô tả có thể do giáo viên gõ.
/// shortcut: sửa trong chuỗi vì `FamilyInvoiceLine` chưa có `sessionDate`; có thì định dạng theo trường đó.
func lineDescription(kind: String, _ description: String) -> String {
    guard kind == "session" else { return description }
    return description.replacing(/\b\d{4}-(\d{2})-(\d{2})\b/) { "\($0.output.2)/\($0.output.1)" }
}

/// `bankName` `nil` khi BIN không có trong bảng của server: hiện BIN.
struct PayoutDTO: Decodable, Equatable, Sendable {
    let bankBin: String
    var bankName: String?
    let accountNo: String
    let accountName: String
}
