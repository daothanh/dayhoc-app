import SwiftUI

/// Chip trạng thái hóa đơn (`invoiceBadge`) của phụ huynh (P03) và giáo viên (T10a); `paidOn` = ngày thu gần nhất nếu biết.
struct InvoiceBadgeChip: View {
    let badge: InvoiceBadge
    let dueDate: String
    var paidOn: String?

    var body: some View {
        let due = invoiceDayMonth(dueDate)
        let (text, style): (String, DhChipStyle) = switch badge {
        case .due: (String(localized: "invoice.badge.due \(due)"), .warningFilled)
        case .partial: (String(localized: "invoice.badge.partial \(due)"), .warningFilled)
        case .overdue: (String(localized: "invoice.badge.overdue \(due)"), .dangerFilled)
        case .pending: (String(localized: "invoice.badge.pending"), .filled)
        case .paid: (paidOn.map { String(localized: "invoice.badge.paidOn \(invoiceDayMonth($0))") } ?? String(localized: "invoice.badge.paid"), .success)
        case .carried: (String(localized: "invoice.badge.carried"), .outline)
        case .void: (String(localized: "invoice.badge.void"), .outline)
        }
        DhChip(text: text, style: style)
    }
}
