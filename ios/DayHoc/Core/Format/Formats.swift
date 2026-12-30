import Foundation

// Định dạng dùng chung giữa các vai trò (giáo viên, phụ huynh).

// ISO8601DateFormatter an toàn đa luồng; Foundation chưa khai Sendable.
nonisolated(unsafe) private let plainISO = ISO8601DateFormatter()
nonisolated(unsafe) private let fractionalISO: ISO8601DateFormatter = {
    let f = ISO8601DateFormatter()
    f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    return f
}()

/// Địa chỉ có dạng `a@b.c`; server mới là nơi kiểm cuối cùng.
func isValidEmail(_ email: String) -> Bool {
    email.trimmingCharacters(in: .whitespacesAndNewlines).wholeMatch(of: #/[^@\s]+@[^@\s]+\.[^@\s]+/#) != nil
}

func parseInstant(_ iso: String) -> Date? { plainISO.date(from: iso) ?? fractionalISO.date(from: iso) }

private func hhmm(_ date: Date, _ tz: TimeZone) -> String {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = tz
    let c = cal.dateComponents([.hour, .minute], from: date)
    return String(format: "%02ld:%02ld", c.hour ?? 0, c.minute ?? 0)
}

func formatTime(_ date: Date, _ tz: TimeZone) -> String { hhmm(date, tz) }

/// Ngày theo giờ máy, dạng `yyyy-MM-dd` cho tham số `from`, `to`.
func dayString(_ date: Date, _ tz: TimeZone) -> String {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = tz
    let c = cal.dateComponents([.year, .month, .day], from: date)
    return String(format: "%04ld-%02ld-%02ld", c.year ?? 0, c.month ?? 0, c.day ?? 0)
}

/// 1 = thứ Hai … 7 = Chủ nhật.
func weekdayIndex(_ date: Date, _ tz: TimeZone) -> Int {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = tz
    return (cal.component(.weekday, from: date) + 5) % 7 + 1 // 1 = thứ Hai … 7 = Chủ nhật
}

/// "T2 16/11" cho dòng "Buổi tiếp theo".
func formatShortDay(_ date: Date, _ tz: TimeZone) -> String {
    let i = weekdayIndex(date, tz)
    let d = dayString(date, tz).split(separator: "-")
    return "\(i == 7 ? "CN" : "T\(i + 1)") \(d[2])/\(d[1])"
}

/// Số lẻ kiểu Việt, bỏ số 0 thừa: 10.0 → "10", 8.25 → "8,25".
func formatDecimal(_ n: Double) -> String {
    let s = "\(n)"
    return (s.hasSuffix(".0") ? String(s.dropLast(2)) : s).replacing(".", with: ",")
}

/// Trung bình máy chủ đã làm tròn, luôn một số lẻ: 7.0 → "7,0".
func formatAverage(_ n: Double) -> String { String(format: "%.1f", n).replacing(".", with: ",") }

/// "19:40, 12/11" cho câu "Đang xem bản tải lúc …".
func savedAtText(_ at: Date, _ tz: TimeZone) -> String {
    let d = dayString(at, tz).split(separator: "-")
    return "\(formatTime(at, tz)), \(d[2])/\(d[1])"
}

/// "2026-11-05" → ["2026", "11", "05"]; sai định dạng hoặc ngày không có thật (2026-02-30) → `nil`, như `LocalDate.parse` bên Android.
func dayParts(_ date: String) -> [Substring]? {
    let parts = date.split(separator: "-", omittingEmptySubsequences: false)
    guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
          let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]) else { return nil }
    return DateComponents(calendar: Calendar(identifier: .gregorian), year: y, month: m, day: d).isValidDate ? parts : nil
}

/// Loại đầu điểm, theo thứ tự ô chọn ở form (Figma G05).
let gradeKinds: [(kind: String, title: LocalizedStringResource)] = [
    ("homework", "grades.kind.homework"), ("test", "grades.kind.test"), ("mock_exam", "grades.kind.mockExam"),
]

/// `nil` = loại lạ.
func gradeKindName(_ kind: String) -> String? { gradeKinds.first { $0.kind == kind }.map { String(localized: $0.title) } }

/// "6.800.000 đ".
func formatVnd(_ amount: Int) -> String {
    let digits = Array(String(amount))
    var out = ""
    for (i, ch) in digits.enumerated() {
        if i > 0, (digits.count - i) % 3 == 0 { out.append(".") }
        out.append(ch)
    }
    return out + " đ"
}

/// Chữ số của ô tiền, kể cả khi dán "500.000,00 đ". Giữ dư một chữ số so với `max` để số quá dài vẫn vượt trần, không bị cắt
/// thành số hợp lệ.
func amountDigits(_ text: String, max: Int) -> String {
    let whole = text.replacing(/[.,][0-9]{1,2}[^0-9]*$/, with: "")
    let digits = String(whole.filter { $0.isASCII && $0.isNumber }).replacing(/^0+(?=[0-9])/, with: "")
    return String(digits.prefix(String(max).count + 1))
}

/// Như `amountDigits`, cho ô không có câu lỗi quá trần: số vượt `max` thì không nhận, giữ `old`.
func amountInput(_ text: String, old: String, max: Int) -> String {
    let digits = amountDigits(text, max: max)
    return (Int(digits) ?? 0) > max ? old : digits
}

/// Ô đang hiện `shown` ("500.000") vừa thành `text`: phần mới gõ hoặc xóa không có dấu ngăn cách thì các dấu chấm còn lại là của
/// app, bỏ hết, để "500.00" sau khi xóa một số là 50.000 chứ không phải 500 lẻ 00. Còn lại là số dán, giữ nguyên cho `amountDigits`.
// shortcut: dán đè đúng số đang hiện mà thiếu một chữ số cuối ("500.00" lên "500.000") thì hiểu là xóa; nâng cấp khi ô nhập báo được là dán.
func typedAmount(_ text: String, shown: String) -> String {
    let head = zip(text, shown).prefix { $0 == $1 }.count
    let tail = zip(text.reversed(), shown.reversed()).prefix(min(text.count, shown.count) - head).prefix { $0 == $1 }.count
    let typed = text.dropFirst(head).dropLast(tail)
    return typed.contains { $0 == "." || $0 == "," } ? text : text.filter { $0 != "." && $0 != "," }
}

/// Chữ số trơn → "1.200.000" (ô số tiền khi gõ).
func thousands(_ digits: String) -> String {
    String(digits.reversed().chunked(3).joined(separator: ".").reversed())
}

private extension Sequence where Element == Character {
    func chunked(_ n: Int) -> [String] {
        var out: [String] = []
        var cur = ""
        for c in self {
            cur.append(c)
            if cur.count == n {
                out.append(cur)
                cur = ""
            }
        }
        if !cur.isEmpty { out.append(cur) }
        return out
    }
}

/// Đếm ngược `m:ss`.
func mmss(_ seconds: Int) -> String { Duration.seconds(seconds).formatted(.time(pattern: .minuteSecond)) }

extension String {
    /// Rỗng hoặc chỉ có khoảng trắng.
    var isBlank: Bool { allSatisfy(\.isWhitespace) }
}
