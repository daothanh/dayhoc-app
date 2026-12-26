import Foundation

// Luật của mục Công nợ (T11), cùng ca kiểm thử với `ReceivablesRulesTest` bên Android.
// Số nợ, tuổi nợ và số ngày quá hạn lấy nguyên từ server.

/// Chip lọc, loại trừ nhau. `.overdue` = `overdueDays` > 0, không theo nhóm tuổi nợ.
enum DebtChip: CaseIterable, Equatable {
    case all, overdue, upTo30, upTo60, over60

    var bucket: String? {
        switch self {
        case .all, .overdue: nil
        case .upTo30: "0-30"
        case .upTo60: "31-60"
        case .over60: "over-60"
        }
    }
}

enum DebtSort: CaseIterable, Equatable {
    case amount, overdue, name

    var field: String {
        switch self {
        case .amount: "amount"
        case .overdue: "overdueDays"
        case .name: "studentName"
        }
    }

    var order: String { self == .name ? "asc" : "desc" }
}

/// Tình trạng hạn của học viên còn nợ; `due` giữ ngày `YYYY-MM-DD`.
enum DueState: Equatable { case overdue(Int), today, due(String) }

/// `nil` = chưa rõ hạn: màn không hiện gì, không được báo là chưa quá hạn. `today` theo múi giờ tenant.
func dueState(oldestDueDate: String?, overdueDays: Int, today: String) -> DueState? {
    if overdueDays > 0 { return .overdue(overdueDays) }
    guard let due = oldestDueDate, parseDay(due) != nil else { return nil }
    return due == today ? .today : .due(due)
}

/// Hạn của một hóa đơn còn nợ.
func invoiceDue(_ dueDate: String, today: String) -> DueState? {
    let days = parseDay(dueDate)?.date.flatMap { due in
        parseDay(today)?.date.flatMap { Calendar(identifier: .gregorian).dateComponents([.day], from: due, to: $0).day }
    }
    return dueState(oldestDueDate: dueDate, overdueDays: days ?? 0, today: today)
}

func bucketAmount(_ s: ReceivablesSummaryDTO, _ chip: DebtChip) -> Int {
    s.buckets.first { $0.agingBucket == chip.bucket }?.totalAmount ?? 0
}

/// Số học viên của chip theo `summary`; `nil` = server cũ không trả số quá hạn.
func debtorCount(_ s: ReceivablesSummaryDTO, _ chip: DebtChip) -> Int? {
    switch chip {
    case .all: s.buckets.map(\.studentCount).reduce(0, +)
    case .overdue: s.overdue?.studentCount
    default: s.buckets.first { $0.agingBucket == chip.bucket }?.studentCount ?? 0
    }
}
