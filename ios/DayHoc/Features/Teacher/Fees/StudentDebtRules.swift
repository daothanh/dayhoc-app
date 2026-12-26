import Foundation

// Luật của màn Công nợ của học sinh (T11d), cùng ca kiểm thử với `StudentDebtRulesTest` bên Android.

/// Trần số bản ghi server trả về; chạm trần thì màn ghi rõ "gần nhất".
let debtInvoicesMax = 24
let debtPaymentsMax = 50
let debtRemindersMax = 50

/// Hóa đơn còn nợ, gồm cả đang chờ xác nhận chuyển khoản; trạng thái lạ coi như đã phát hành.
func isOpenInvoice(_ inv: DebtInvoiceDTO) -> Bool {
    guard inv.remainingAmount > 0 else { return false }
    return switch rowStatus(inv.status) {
    case .issued, .partiallyPaid, .pendingConfirmation: true
    case .draft, .paid, .void: false
    }
}

/// Chip của thẻ nợ ròng.
enum NetChip: Equatable { case byDue(DueState), stillOpen, settled }

/// `nil` = không chip: chưa từng có hóa đơn, hoặc còn nợ mà chưa rõ hạn.
func netChip(_ d: StudentDebtDTO, today: String) -> NetChip? {
    if d.outstandingAmount > 0 { return dueState(oldestDueDate: d.oldestDueDate, overdueDays: d.overdueDays, today: today).map(NetChip.byDue) }
    if hasOpenDebt(d) { return .stillOpen }
    return d.invoices.isEmpty ? nil : .settled
}

/// Xét cả tổng của server: hóa đơn còn nợ có thể nằm ngoài `debtInvoicesMax` hóa đơn trả về.
private func hasOpenDebt(_ d: StudentDebtDTO) -> Bool { d.invoiceOutstandingAmount > 0 || d.invoices.contains(where: isOpenInvoice) }

func neverInvoiced(_ d: StudentDebtDTO) -> Bool { d.invoices.isEmpty && d.ledgerBalanceAmount == 0 && d.outstandingAmount == 0 }

/// `.original`: chỉ ghi hạn gốc (còn nợ ở sổ). `.carried`: kèm câu giải thích vì hóa đơn bên dưới có hạn khác.
enum DueNoteKind: Equatable { case plain, original, carried }

struct DueNote: Equatable {
    let kind: DueNoteKind
    let date: String
}

func dueNote(_ d: StudentDebtDTO) -> DueNote? {
    guard d.outstandingAmount > 0, let date = d.oldestDueDate, parseDay(date) != nil else { return nil }
    let open = d.invoices.filter(isOpenInvoice)
    let kind: DueNoteKind = if open.isEmpty {
        .original
    } else if open.contains(where: { $0.dueDate == date }) {
        .plain
    } else {
        d.ledgerBalanceAmount > 0 ? .original : .carried
    }
    return DueNote(kind: kind, date: date)
}

/// Chú thích số dư sổ: nợ cũ (`debt…`) hoặc trả thừa (`credit…`); `…Open` = trả thừa mà vẫn còn hóa đơn mở, nợ ròng 0.
enum LedgerNote: Equatable { case debtNextInvoice, debtNoClass, creditNextInvoice, creditNoClass, creditNextInvoiceOpen, creditNoClassOpen }

func ledgerNote(_ d: StudentDebtDTO) -> LedgerNote? {
    let hasClass = !d.enrollments.isEmpty
    if d.ledgerBalanceAmount == 0 { return nil }
    if d.ledgerBalanceAmount > 0 { return hasClass ? .debtNextInvoice : .debtNoClass }
    if d.outstandingAmount == 0, hasOpenDebt(d) { return hasClass ? .creditNextInvoiceOpen : .creditNoClassOpen }
    return hasClass ? .creditNextInvoice : .creditNoClass
}

/// Nhắc nợ tự động chỉ chạy khi cả tenant và học viên cùng bật; `nil` = server cũ không trả công tắc của tenant, ẩn dòng.
func autoDunning(_ d: StudentDebtDTO) -> Bool? { d.tenantDunningEnabled.map { $0 && d.dunningEnabled } }

func sentReminders(_ d: StudentDebtDTO) -> [DebtReminderDTO] { d.reminders.filter { $0.status == "sent" } }
