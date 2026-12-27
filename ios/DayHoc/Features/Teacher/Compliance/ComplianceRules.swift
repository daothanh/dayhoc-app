import Foundation

// Luật của T13 (overview.md T1–T11), cùng ca kiểm thử với bên Android. Ngưỡng, mốc cảnh báo, phần trăm và mức đều do server trả.

let REGISTERED = "business_registration"
let REGISTRATION_NO = "registration_number"
let DONE = "done"
let TODO = "todo"
let REGISTRATION_MAX = 50

/// Giá trị lạ coi như [below] (contract).
enum TaxLevel: Sendable {
    case below, warning, exceeded
}

extension TaxThresholdDTO {
    var level: TaxLevel {
        switch status {
        case "warning": .warning
        case "exceeded": .exceeded
        default: .below
        }
    }
}

/// Ngưỡng cao nhất đang ở mức cảnh báo hoặc đã đạt: phụ đề ở tab Thêm.
func highestAlerting(_ thresholds: [TaxThresholdDTO]) -> TaxThresholdDTO? {
    thresholds.filter { $0.level != .below }.max { $0.thresholdAmount < $1.thresholdAmount }
}

/// Ngưỡng của thanh tiến độ: thấp nhất chưa đạt, đạt hết thì ngưỡng cao nhất.
func barThreshold(_ thresholds: [TaxThresholdDTO]) -> TaxThresholdDTO? {
    thresholds.filter { $0.level != .exceeded }.min { $0.thresholdAmount < $1.thresholdAmount }
        ?? thresholds.max { $0.thresholdAmount < $1.thresholdAmount }
}

/// Cảnh báo chưa đóng mà ngưỡng của nó vẫn ở mức cảnh báo hoặc đã đạt, mốc thấp trước (thứ tự gửi lệnh đóng).
func openAlerts(_ book: RevenueBookDTO, _ dismissed: Set<String>) -> [(alert: TaxAlertDTO, threshold: TaxThresholdDTO)] {
    book.alerts
        .filter { $0.dismissedAt == nil && !dismissed.contains($0.id) }
        .compactMap { a in book.thresholds.first { $0.thresholdAmount == a.thresholdAmount && $0.level != .below }.map { (a, $0) } }
        .sorted { $0.threshold.thresholdAmount < $1.threshold.thresholdAmount }
}

/// "500 triệu", "1 tỷ"; số lẻ thì ghi đủ.
func shortVnd(_ amount: Int) -> String {
    if amount > 0 && amount % 1_000_000_000 == 0 { return "\(plainNumber(amount / 1_000_000_000)) tỷ" }
    if amount > 0 && amount % 1_000_000 == 0 { return "\(plainNumber(amount / 1_000_000)) triệu" }
    return formatVnd(amount)
}

/// Năm chọn được, mới trước. [now] = năm nay theo server, `nil` khi chưa biết; [notified] = năm của thông báo đã mở màn.
func yearOptions(_ now: Int?, _ notified: Int?, _ viewing: Int?) -> [Int] {
    var seen = Set<Int>()
    var out: [Int] = []
    for y in [now, now.map { $0 - 1 }, notified, viewing].compactMap({ $0 }) where !seen.contains(y) {
        seen.insert(y)
        out.append(y)
    }
    return out.sorted(by: >)
}

/// Chỉ hai mục này làm được trong app; mục khác, kể cả khóa lạ, không hiện và không đếm.
func visibleItems(_ c: ChecklistDTO) -> [ChecklistItemDTO] {
    var seen = Set<String>()
    return c.items.filter { ($0.itemKey == REGISTERED || $0.itemKey == REGISTRATION_NO) && seen.insert($0.itemKey).inserted }
}

func savedNumber(_ c: ChecklistDTO?) -> String? {
    c?.items.first { $0.itemKey == REGISTRATION_NO && $0.done }?.data?.registrationNo
}

enum WriteError: Equatable, Sendable {
    /// Chưa gửi vì không có mạng.
    case offline
    /// [message] câu của server, `nil` thì dùng câu của app.
    case invalid(String?)
    case inProgress
    /// Đã gửi mà không có trả lời rõ ràng: server có thể đã lưu.
    case unsure
    case failed

    var isInvalid: Bool { if case .invalid = self { return true }; return false }
}

func writeError(_ e: APIError) -> WriteError {
    if e.kind != .http || (e.status ?? 0) >= 500 { return .unsure }
    if e.code == "IDEMPOTENCY_IN_PROGRESS" { return .inProgress }
    if e.code == "VALIDATION_FAILED" {
        let first = e.firstFieldError
        return .invalid((first?.isEmpty == false) ? first : nil)
    }
    return .failed
}
