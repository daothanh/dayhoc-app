import Foundation
import Observation

/// Một thẻ lớp của [T06L]; chữ "Khối", "Tại chỗ"… ghép ở màn theo Localizable.
struct ClassCard: Identifiable, Equatable, Sendable {
    let id: String
    let name: String
    let subject: String
    let grade: Int
    let online: Bool
    /// "T2-T4-T6 · 17:30–19:00"; các buổi khác giờ thì chỉ có thứ; chưa có lịch thì `nil`.
    let schedule: String?
    let enrolled: Int
    let capacity: Int?

    /// Lớp đầy: tag sĩ số tông Warning.
    var full: Bool { capacity.map { enrolled >= $0 } ?? false }

    init(_ d: ClassListItemDTO) {
        id = d.id
        name = d.name
        subject = d.subject
        grade = d.grade
        online = d.mode == "online"
        schedule = scheduleLine(d.scheduleRules)
        enrolled = d.enrolledCount
        capacity = d.capacity
    }
}

func scheduleLine(_ rules: [ClassRuleDTO]) -> String? {
    guard let days = repeatLabel(rules.map(\.weekday)) else { return nil }
    let slots = Set(rules.map { "\($0.startTime)|\($0.durationMin)" })
    guard slots.count == 1, let r = rules.first else { return days }
    let parts = r.startTime.split(separator: ":").compactMap { Int($0) }
    guard parts.count == 2, (0..<24).contains(parts[0]), (0..<60).contains(parts[1]) else { return days }
    let start = parts[0] * 60 + parts[1]
    let end = (start + r.durationMin) % (24 * 60)
    func hm(_ m: Int) -> String { String(format: "%02d:%02d", m / 60, m % 60) }
    return "\(days) · \(hm(start))–\(hm(end))"
}

/// [T06L] Danh sách lớp: tải song song lớp đang mở và đã lưu trữ để chip có đủ số đếm.
/// `onAllWritable`: tải xong mà không lớp đang mở nào chỉ đọc (đã nâng cấp): gửi lại điểm danh chờ vì lớp chỉ đọc.
/// Cùng ca kiểm thử với `ClassesViewModelTest` bên Android.
@Observable @MainActor
final class ClassesModel {
    private(set) var active: [ClassCard] = []
    private(set) var archived: [ClassCard] = []
    private(set) var activeTotal = 0
    private(set) var archivedTotal = 0
    /// Lần tải đầu, chưa có dữ liệu: skeleton.
    private(set) var loading = true
    private(set) var failed = false
    /// Đếm lần làm mới lỗi khi đã có dữ liệu: màn báo toast mỗi lần tăng.
    private(set) var errorCount = 0

    private let source: any ClassesDataSource
    private let onAllWritable: () -> Void
    private var loaded = false
    @ObservationIgnored private var busy = false

    init(source: any ClassesDataSource, onAllWritable: @escaping () -> Void = {}) {
        self.source = source
        self.onAllWritable = onAllWritable
    }

    /// Đang tải thì bỏ qua (kéo làm mới liên tiếp, quay lại màn lúc đang tải).
    /// Task riêng: màn ẩn rồi hiện lại ngay thì `.task` cũ bị hủy, lần mới lại bị bỏ qua vì `busy`, danh sách hiện trống.
    func refresh() async { await Task { await load() }.value }

    private func load() async {
        if busy { return }
        busy = true
        let first = !loaded
        if first { loading = true }
        // Bị hủy giữa chừng cũng tắt skeleton.
        defer {
            busy = false
            loading = false
        }
        failed = false
        do {
            async let a = source.list(status: "active")
            async let r = source.list(status: "archived")
            let (act, arc) = try await (a, r)
            if Task.isCancelled { return }
            active = act.items.map(ClassCard.init)
            archived = arc.items.map(ClassCard.init)
            activeTotal = act.total
            archivedTotal = arc.total
            loaded = true
            if !act.items.contains(where: \.readOnly) { onAllWritable() }
        } catch {
            if Task.isCancelled || error is CancellationError { return }
            if first { failed = true } else { errorCount += 1 }
        }
    }
}
