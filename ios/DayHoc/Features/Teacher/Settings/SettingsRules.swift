import Foundation

let maxOffsets = 6
let beforeMaxDays = 7
let afterMaxDays = 30

/// Thứ tự ô chọn của sheet "Thêm mốc nhắc".
enum OffsetSide: Sendable { case before, dueDay, after }

enum OffsetProblem: Sendable { case beforeRange, afterRange, duplicate }

enum OffsetInput: Equatable, Sendable { case ok(Int), bad(OffsetProblem) }

func offsetInput(_ side: OffsetSide, _ days: String, _ offsets: [Int]) -> OffsetInput {
    let n = Int(days) ?? 0
    let offset: Int
    switch side {
    case .before: guard (1...beforeMaxDays).contains(n) else { return .bad(.beforeRange) }
        offset = -n
    case .dueDay: offset = 0
    case .after: guard (1...afterMaxDays).contains(n) else { return .bad(.afterRange) }
        offset = n
    }
    return offsets.contains(offset) ? .bad(.duplicate) : .ok(offset)
}

private let dayMinutes = 24 * 60
private let dunningMinute = 9 * 60

/// Chuẩn hóa mốc nhắc: không trùng, tăng dần.
func sorted(_ d: DunningSettingsDTO) -> DunningSettingsDTO {
    DunningSettingsDTO(enabled: d.enabled, offsetsDays: Array(Set(d.offsetsDays)).sorted())
}

private func floorMod(_ a: Int, _ b: Int) -> Int { ((a % b) + b) % b }

/// Phút của khung yên lặng; qua đêm khi kết thúc sớm hơn bắt đầu.
func quietMinutes(_ q: QuietHoursDTO) -> Int { floorMod(minutesOf(q.end) - minutesOf(q.start), dayMinutes) }

func overnight(_ q: QuietHoursDTO) -> Bool { minutesOf(q.end) < minutesOf(q.start) }

/// Lời nhắc học phí gửi lúc 09:00: rơi vào khung thì chờ tới giờ kết thúc.
func holdsDunning(_ q: QuietHoursDTO) -> Bool { floorMod(dunningMinute - minutesOf(q.start), dayMinutes) < quietMinutes(q) }

/// Giờ server sai dạng thì coi như phản hồi hỏng, không để màn hình đọc nhầm hay sập.
func checked(_ q: QuietHoursDTO) throws -> QuietHoursDTO {
    let hhmmPattern = /([01]\d|2[0-3]):[0-5]\d/
    guard q.start.wholeMatch(of: hhmmPattern) != nil, q.end.wholeMatch(of: hhmmPattern) != nil else {
        throw APIError(kind: .invalidResponse)
    }
    return q
}

enum SettingSaveError: Equatable, Sendable { case unknown, rateLimited, failed }

func saveError(_ e: APIError) -> SettingSaveError {
    if e.status == 429 { return .rateLimited }
    return e.retryable ? .unknown : .failed
}

/// Server đang bật nhắc nợ? Lần lưu trước chưa rõ kết quả thì coi như server giữ bản ngược với bản đang sửa,
/// để câu cảnh báo không hứa thừa.
func enabledOnServer(_ s: SettingState<DunningSettingsDTO>) -> Bool {
    if s.unsure { return s.draft?.enabled == false }
    return s.saved?.enabled == true
}
