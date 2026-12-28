import Foundation
import Observation

/// [T20] Đầu điểm của một lớp. Mất mạng thì xem bản tải lần trước (L11). Cùng ca kiểm thử với `GradeBookViewModelTest` bên Android.
@Observable @MainActor
final class GradeBookModel {
    /// `nil` = chưa có gì để hiện.
    private(set) var items: [GradeItemDTO]?
    /// Lúc tải `items` từ máy chủ.
    private(set) var loadedAt = Date.distantPast
    private(set) var loading = true
    private(set) var failed = false
    /// Lần tải gần nhất không có mạng; `items` là bản cũ.
    private(set) var offline = false
    /// Có mạng nhưng máy chủ chưa trả lời được; `items` là bản cũ.
    private(set) var stale = false
    /// Thông báo một lần (toast); màn nhận rồi xóa.
    var message: String?

    private let source: any GradesDataSource
    private let classId: String
    private let cache: any JsonCache
    private let owner: @MainActor () async -> OutboxOwner?
    private let now: () -> Date
    private let wait: Duration
    /// Lượt tải mới nhất: lượt cũ về muộn không ghi gì.
    @ObservationIgnored private var turn = 0
    @ObservationIgnored private var job: Task<Void, Never>?
    private var kind: String { "grade_items/\(classId)" }

    init(
        source: any GradesDataSource, classId: String, cache: any JsonCache, owner: @escaping @MainActor () async -> OutboxOwner?,
        now: @escaping () -> Date = { .now }, wait: Duration = APIError.cacheWait
    ) {
        self.source = source
        self.classId = classId
        self.cache = cache
        self.owner = owner
        self.now = now
        self.wait = wait
    }

    /// Mở tab, quay lại từ form, kéo làm mới, mạng vừa đổi. Bỏ lượt đang bay: nó có thể cũ hơn đầu điểm vừa lưu.
    func refresh() async {
        job?.cancel()
        turn += 1
        loading = true
        failed = false
        let mine = turn
        // Task riêng: màn bị che hay người dùng thả tay khi kéo không làm hỏng lượt tải.
        let task = Task { await load(mine) }
        job = task
        await task.value
    }

    private func load(_ mine: Int) async {
        let me = await owner()
        let slow = Task {
            try await Task.sleep(for: wait)
            guard let old = await saved(me), !Task.isCancelled, mine == turn else { return }
            show(old)
            stale = !offline
        }
        defer { slow.cancel() }
        do {
            let list = try await source.list(classId: classId)
            guard mine == turn else { return }
            slow.cancel()
            show((list.items, now()))
            (loading, failed, offline, stale) = (false, false, false, false)
            if let me { await cache.save(list, kind: kind, userId: me.userId, tenantId: me.tenantId) }
        } catch {
            slow.cancel()
            let e = error as? APIError
            let old = e?.allowsCache == true ? await saved(me) : nil
            guard mine == turn else { return }
            loading = false
            let noNetwork = e?.kind == .offline
            if let old {
                show(old)
                (offline, stale) = (noNetwork, !noNetwork)
            } else if items == nil {
                (failed, offline) = (true, noNetwork)
            } else {
                message = String(localized: "today.refreshFailed")
            }
        }
    }

    private func show(_ copy: (items: [GradeItemDTO], at: Date)) { (items, loadedAt) = copy }

    /// Bản đang hiện, không thì bản trên máy.
    private func saved(_ me: OutboxOwner?) async -> (items: [GradeItemDTO], at: Date)? {
        if let items { return (items, loadedAt) }
        guard let me, let copy = await cache.load(GradeItemListDTO.self, kind: kind, userId: me.userId, tenantId: me.tenantId) else { return nil }
        return (copy.value.items, copy.at)
    }

    /// Form vừa đóng; danh sách tự tải lại khi màn hiện lên.
    func formClosed(_ done: GradeFormDone) {
        message = String(localized: done == .saved ? "gradeForm.saved" : "gradeForm.deleted")
    }
}
