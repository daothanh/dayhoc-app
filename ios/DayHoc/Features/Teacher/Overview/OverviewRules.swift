import Foundation

// Luật của Tổng quan (T12), cùng ca kiểm thử với `OverviewRulesTests` bên Android. Mọi số lấy nguyên từ server, app không tự cộng.

/// Ô Phải thu. `periodId` khác `nil` thì chạm mở kỳ đó ở mục Kỳ này.
enum Billed: Equatable {
    /// Không có kỳ, hoặc kỳ chưa có hóa đơn nào.
    case none
    /// Mới có bản nháp.
    case unsent(periodId: String)
    case amount(Int, periodId: String?, hasDrafts: Bool)

    /// Khác `nil` thì chạm mở kỳ đó.
    var periodId: String? {
        switch self {
        case .none: nil
        case .unsent(let id): id
        case .amount(_, let id, _): id
        }
    }
}

/// [periods] = kết quả tra kỳ của [month]; `nil` = tra lỗi, khi đó chỉ hiện số tiền, không đoán nhãn.
func billedOf(_ month: String, _ amount: Int, _ periods: [BillingPeriodDTO]?) -> Billed {
    guard let periods else { return .amount(amount, periodId: nil, hasDrafts: false) }
    guard let p = periods.first(where: { $0.periodMonth.hasPrefix(month) }) else { return .none }
    let drafting = p.status != "closed"
    if p.issuedCount == 0 && p.draftCount == 0 && p.voidCount == 0 { return .none }
    if drafting && p.issuedCount == 0 && p.draftCount > 0 { return .unsent(periodId: p.id) }
    return .amount(amount, periodId: p.id, hasDrafts: drafting && p.draftCount > 0)
}

/// "2026-09" → (năm, tháng); sai định dạng hoặc tháng không có thật → `nil`.
func parseMonth(_ month: String) -> (year: Int, month: Int)? {
    let parts = month.split(separator: "-", omittingEmptySubsequences: false)
    guard parts.count == 2, parts[0].count == 4, parts[1].count == 2,
          let y = Int(parts[0]), let m = Int(parts[1]), (1...12).contains(m) else { return nil }
    return (y, m)
}

/// [month] dạng `YYYY-MM`.
func shiftMonth(_ month: String, by: Int) -> String {
    guard let (y, m) = parseMonth(month) else { return month }
    var total = y * 12 + (m - 1) + by
    var ny = total / 12
    var nm = total % 12
    if nm < 0 { nm += 12; ny -= 1 }
    return String(format: "%04d-%02d", ny, nm + 1)
}

/// "2026-09" → "9/2026".
func monthLabel(_ month: String) -> String {
    guard let (y, m) = parseMonth(month) else { return month }
    return "\(m)/\(y)"
}

/// 92.0 → "92", 90.5 → "90,5"; server đã làm tròn một chữ số.
func percentText(_ p: Double) -> String {
    var s = String(p)
    if s.hasSuffix(".0") { s.removeLast(2) }
    return s.replacingOccurrences(of: ".", with: ",")
}

/// Chiều cao từng cột so với cột cao nhất, 0 tới 1.
func barFractions(_ amounts: [Int]) -> [CGFloat] {
    guard let peak = amounts.max(), peak > 0 else { return amounts.map { _ in 0 } }
    return amounts.map { CGFloat(max(0, $0)) / CGFloat(peak) }
}

/// Số nguyên đồng bỏ " đ": "1.200.000".
func plainNumber(_ n: Int) -> String { formatVnd(n).replacingOccurrences(of: " đ", with: "") }

/// "600.000 đồng", số âm "trừ 600.000 đồng" cho VoiceOver.
func spokenVnd(_ amount: Int) -> String {
    amount < 0 ? String(localized: "ov.spoken.minus \(plainNumber(-amount))") : String(localized: "ov.spoken.vnd \(plainNumber(amount))")
}
