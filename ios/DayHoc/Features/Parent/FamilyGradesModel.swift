import Foundation
import Observation

struct FamilyGradesState: Equatable {
    /// Con của `classes`; màn chỉ hiện khi đúng con của mình.
    var studentId: String?
    /// `nil` = chưa có gì để hiện.
    var classes: [FamilyGradeClassDTO]?
    /// Lúc tải `classes` từ máy chủ.
    var loadedAt = Date.distantPast
    var loading = false
    var failed = false
    /// Lần tải gần nhất không có mạng; `classes` là bản cũ.
    var offline = false
    /// Có mạng nhưng máy chủ chưa trả lời được; `classes` là bản cũ.
    var stale = false
    /// Máy chủ không cho xem con này nữa (404, 403).
    var gone = false
}

/// Điểm của con đang xem, dùng chung cho khối Điểm ở tab Con (P02) và P20. Mất mạng thì xem bản tải lần trước (L11).
/// Cùng ca kiểm thử với `FamilyGradesViewModelTest` bên Android.
@Observable @MainActor
final class FamilyGradesModel {
    private(set) var state = FamilyGradesState()

    @ObservationIgnored var onError: (APIError) -> Void = { _ in }
    private let source: any ParentDataSource
    private let cache: FamilyCache?
    private let now: () -> Date
    private let wait: Duration
    @ObservationIgnored private var job: Task<Void, Never>?
    /// Hiện bản lưu khi mạng chậm, của `job`.
    @ObservationIgnored private var slow: Task<Void, any Error>?

    init(source: any ParentDataSource, cache: FamilyCache? = nil, now: @escaping () -> Date = { .now }, wait: Duration = APIError.cacheWait) {
        self.source = source
        self.cache = cache
        self.now = now
        self.wait = wait
    }

    /// Màn của `studentId` hiện lên, mạng vừa đổi. Đổi con thì bỏ ngay điểm của con cũ.
    @discardableResult
    func show(_ studentId: String) -> Task<Void, Never>? {
        if state.studentId != studentId { state = FamilyGradesState(studentId: studentId) }
        return refresh()
    }

    /// Bỏ lượt đang bay: nó có thể cũ hơn, hoặc của con khác. `loading` bật ngay khi gọi, chưa cần chờ `Task`.
    @discardableResult
    func refresh() -> Task<Void, Never>? {
        guard let id = state.studentId else { return nil }
        job?.cancel()
        slow?.cancel()
        (state.loading, state.failed, state.gone) = (true, false, false)
        slow = Task {
            try await Task.sleep(for: wait)
            guard let old = await saved(id), !Task.isCancelled else { return }
            (state.classes, state.loadedAt, state.stale) = (old.classes, old.at, !state.offline)
        }
        let task = Task { await load(id) }
        job = task
        return task
    }

    private func load(_ id: String) async {
        let user = cache?.userId()
        do {
            let data = try await source.grades(studentId: id)
            if Task.isCancelled { return }
            slow?.cancel()
            state = FamilyGradesState(studentId: id, classes: data.classes, loadedAt: now())
            await cache?.saveGrades(user, id, data)
        } catch {
            if Task.isCancelled { return }
            slow?.cancel()
            let e = error as? APIError ?? APIError(kind: .invalidResponse)
            if e.status == 404 || e.status == 403 {
                await cache?.forgetGrades(user, id)
                if Task.isCancelled { return }
                state = FamilyGradesState(studentId: id, failed: true, gone: true)
            } else {
                let old = e.allowsCache ? await saved(id) : shown
                if Task.isCancelled { return }
                (state.loading, state.offline) = (false, e.isOffline)
                if let old {
                    (state.classes, state.loadedAt, state.stale) = (old.classes, old.at, !e.isOffline)
                } else {
                    state.failed = true
                }
            }
            onError(e)
        }
    }

    private var shown: (classes: [FamilyGradeClassDTO], at: Date)? { state.classes.map { ($0, state.loadedAt) } }

    /// Bản đang hiện, không thì bản trên máy.
    private func saved(_ id: String) async -> (classes: [FamilyGradeClassDTO], at: Date)? {
        if let shown { return shown }
        return await cache?.grades(id).map { ($0.data.classes, $0.at) }
    }
}
