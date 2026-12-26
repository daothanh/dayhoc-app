import Foundation

// Định dạng dùng chung giữa các vai trò (giáo viên, phụ huynh).

// ISO8601DateFormatter an toàn đa luồng; Foundation chưa khai Sendable.
nonisolated(unsafe) private let plainISO = ISO8601DateFormatter()
nonisolated(unsafe) private let fractionalISO: ISO8601DateFormatter = {
    let f = ISO8601DateFormatter()
    f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    return f
}()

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
