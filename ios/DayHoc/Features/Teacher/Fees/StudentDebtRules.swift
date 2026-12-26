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

/// Giờ gửi các lời nhắc tay của một hóa đơn; so hai lần tải để biết có lời nhắc mới.
func manualReminderTimes(_ d: StudentDebtDTO, invoiceId: String) -> Set<String> {
    Set(sentReminders(d).filter { $0.invoiceId == invoiceId && $0.kind == "manual" }.map { $0.sentAt ?? $0.scheduledFor })
}

// Hủy khoản thu (T11e) và gửi lời nhắc (T11f).

/// Phần trả thừa bị rút khỏi số dư khi hủy khoản `amount` của `inv`: phần giảm đi, không phải toàn bộ phần thừa.
func overpaidRemoved(_ inv: DebtInvoiceDTO, amount: Int) -> Int {
    let over = inv.paidAmount - inv.totalAmount
    return max(over, 0) - max(over - amount, 0)
}

/// Trạng thái lạ thì không nhắc: có thể là trạng thái phụ huynh không còn phải trả.
func canRemind(_ inv: DebtInvoiceDTO) -> Bool {
    inv.remainingAmount > 0 && [.issued, .partiallyPaid].contains(InvoiceStatus(rawValue: inv.status))
}

/// Server từ chối nhắc, không gửi gì.
enum RemindRejection: Equatable {
    /// Mỗi hóa đơn một lời nhắc tay trong 24 giờ; `until` ISO, `nil` khi server không cho biết.
    case tooSoon(until: String?)
    case noParentAccount, studentLeft, classDunningDisabled, settled
    /// Đã thu đủ, đã hủy hoặc chờ xác nhận chuyển khoản.
    case changed(InvoiceStatus)
    case other
}

/// `nil` = lỗi khác, xem `invoiceWriteError`.
func remindRejection(_ e: APIError) -> RemindRejection? {
    let details = e.body.flatMap { try? JSONDecoder().decode(RemindErrorBody.self, from: $0) }?.details
    switch e.code {
    case "REMINDER_TOO_SOON": return .tooSoon(until: details?.retryAfter)
    case "INVOICE_NOT_REMINDABLE":
        switch details?.reason {
        case "no_parent_account": return .noParentAccount
        case "student_left": return .studentLeft
        case "class_dunning_disabled": return .classDunningDisabled
        case "settled": return .settled
        case "status":
            guard let status = details?.status.flatMap(InvoiceStatus.init), [.paid, .void, .pendingConfirmation].contains(status) else { return .other }
            return .changed(status)
        default: return .other
        }
    default: return nil
    }
}

private struct RemindErrorBody: Decodable {
    struct Details: Decodable {
        var reason: String?
        var status: String?
        var retryAfter: String?
    }

    var details: Details?
}
