import Foundation
import Observation

/// Một lần sửa của một em. Trạng thái để nguyên chữ server: giá trị lạ vẫn hiện được. `by` `nil` = không rõ người sửa.
struct HistoryEdit: Equatable, Sendable, Identifiable {
    let id: String
    let studentName: String
    let from: String
    let to: String
    let noteBefore: String?
    let noteAfter: String?
    let by: String?
    let at: Date?

    var statusChanged: Bool { from != to }
    var noteChanged: Bool { noteBefore != noteAfter }
}

/// `nil` = không phải lần sửa: lần điểm danh đầu, hoặc không đổi gì.
func historyEdit(_ d: AttendanceHistoryItemDTO) -> HistoryEdit? {
    guard let before = d.before else { return nil }
    let edit = HistoryEdit(
        id: d.id,
        studentName: d.studentName,
        from: before.status,
        to: d.after.status,
        noteBefore: cleanNote(before.note),
        noteAfter: cleanNote(d.after.note),
        by: d.changedByName.flatMap { $0.isBlank ? nil : $0 },
        at: parseInstant(d.changedAt)
    )
    return (edit.statusChanged || edit.noteChanged) ? edit : nil
}

/// [T05d] Lịch sử sửa điểm danh của một buổi. Cùng ca kiểm thử với `AttendanceHistoryTest` bên Android.
@Observable @MainActor
final class AttendanceHistoryModel {
    /// `nil` = đang tải lần đầu, trừ khi `error`.
    private(set) var edits: [HistoryEdit]?
    private(set) var nextCursor: String?
    private(set) var loadingMore = false
    /// Lỗi tải: trang đầu (`edits` `nil`) hoặc trang sau.
    private(set) var error: APIError?

    private let service: any AttendanceService
    private let sessionId: String

    init(service: any AttendanceService, sessionId: String) {
        self.service = service
        self.sessionId = sessionId
    }

    /// Trang đầu, trang sau, và thử lại của cả hai.
    func load() async {
        if loadingMore || (edits != nil && nextCursor == nil) { return }
        loadingMore = true
        error = nil
        do {
            var cursor = nextCursor
            var found: [HistoryEdit] = []
            // Trang toàn lần điểm danh đầu thì tải tiếp, không để người dùng bấm "Xem thêm" mà không thấy gì.
            repeat {
                let asked = cursor
                let page = try await service.history(sessionId: sessionId, cursor: asked)
                found += page.items.compactMap(historyEdit)
                cursor = page.nextCursor.flatMap { $0 == asked ? nil : $0 }
            } while found.isEmpty && cursor != nil
            var all = edits ?? []
            for edit in found where !all.contains(where: { $0.id == edit.id }) { all.append(edit) }
            edits = all
            nextCursor = cursor
            loadingMore = false
        } catch let e {
            loadingMore = false
            error = e as? APIError ?? APIError(kind: .invalidResponse)
        }
    }
}
