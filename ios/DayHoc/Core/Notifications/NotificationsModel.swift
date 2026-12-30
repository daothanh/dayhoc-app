import Foundation
import Observation

/// [T03b] Thông báo của vai trò đang mở (giáo viên, phụ huynh): phân trang theo cursor, đánh dấu đã đọc lạc quan (lỗi thì hoàn lại).
/// Cùng ca kiểm thử với `NotificationsViewModelTest` bên Android.
@Observable @MainActor
final class NotificationsModel {
    private(set) var items: [NotificationItem] = []
    private(set) var unreadCount = 0 { didSet { if unreadCount != oldValue { onUnreadChange(unreadCount) } } }
    /// Lần tải đầu, chưa có dữ liệu: skeleton.
    private(set) var loading = true
    private(set) var failed = false
    /// Mã thông báo chưa đọc bị bỏ qua khi dựng (loại lạ, payload hỏng) nhưng server vẫn đếm: "Đọc hết" vẫn gửi để số về 0.
    private(set) var hiddenUnreadIds: Set<String> = []
    private(set) var loadingMore = false
    /// Đếm lần làm mới / "Đọc hết" lỗi khi đã có dữ liệu: màn báo toast mỗi lần tăng.
    private(set) var errorCount = 0
    /// Lần làm mới gần nhất lỗi vì mất mạng: màn có thể hiện banner ngoại tuyến.
    private(set) var offline = false
    /// Tin của push vừa chạm, có màn đích: màn mở rồi gọi `opened`.
    private(set) var open: NotificationItem?

    /// Báo số chưa đọc mới cho Hôm nay (chấm trên chuông).
    @ObservationIgnored var onUnreadChange: (Int) -> Void = { _ in }
    /// Lỗi API khi làm mới (phụ huynh: 403 `CONSENT_REQUIRED` → P01a).
    @ObservationIgnored var onError: (APIError) async -> Void = { _ in }

    private var nextCursor: String?
    private let source: any NotificationsDataSource
    private let tz: TimeZone
    /// Vai trò của không gian chứa danh sách: máy khác mở vai trò khác thì tin và số chưa đọc ở đây không đổi theo.
    private let membershipId: String?
    private let pageSize = 30
    private let pushPages = 5
    private var loaded = false
    /// Đang tải trang đầu: lần gọi `refresh()` chồng lên bị bỏ qua.
    private var refreshing = false
    /// Tin của push vừa chạm, chờ trang đầu tải xong.
    private var pushed: String?
    /// Lượt tải cũ hơn số này thì bỏ kết quả.
    private var generation = 0

    init(
        source: any NotificationsDataSource, timeZone: TimeZone = .autoupdatingCurrent, membershipId: String? = nil
    ) {
        self.source = source
        tz = timeZone
        self.membershipId = membershipId
    }

    var timeZone: TimeZone { tz }

    /// Còn gì để "Đọc hết": dòng chưa đọc đang hiện hoặc thông báo ẩn chưa đọc.
    var hasUnread: Bool { !hiddenUnreadIds.isEmpty || items.contains { !$0.read } }

    private func build(_ dtos: [NotificationDTO]) -> (items: [NotificationItem], hidden: Set<String>) {
        var items: [NotificationItem] = []
        var hidden: Set<String> = []
        for dto in dtos {
            if let item = notificationItem(dto, timeZone: tz) { items.append(item) } else if dto.readAt == nil { hidden.insert(dto.id) }
        }
        return (items, hidden)
    }

    /// Chạm push: tải lại trang đầu rồi mở tin `id`. Không thấy tin (của không gian khác, đã cũ) thì ở lại danh sách.
    func openPushed(_ id: String) async {
        expectPushed(id)
        await refresh()
    }

    /// Phần đầu của `openPushed`, khi chưa tải được ngay.
    func expectPushed(_ id: String) {
        pushed = id
        generation += 1
        refreshing = false
    }

    /// Người dùng đã đi chỗ khác: tin của push tải xong muộn không được tự mở màn.
    func forgetPushed() { pushed = nil }

    func opened() { open = nil }

    /// Tải lại từ trang đầu (lần đầu, kéo xuống, thử lại).
    func refresh() async {
        guard !refreshing else { return }
        refreshing = true
        let mine = generation
        defer { if mine == generation { refreshing = false } }
        let first = !loaded
        if first { loading = true }
        failed = false
        do {
            var page = try await source.page(membershipId: membershipId, cursor: nil, limit: pageSize)
            let unread = page.unreadCount
            var dtos = page.items
            var pages = 1
            while let target = pushed, !dtos.contains(where: { $0.id == target }), let next = page.nextCursor, pages < pushPages {
                pages += 1
                page = try await source.page(membershipId: membershipId, cursor: next, limit: pageSize)
                let known = Set(dtos.map(\.id))
                dtos += page.items.filter { !known.contains($0.id) }
            }
            if Task.isCancelled || mine != generation { return }
            let built = build(dtos)
            items = built.items
            if let hit = items.first(where: { $0.id == pushed && ($0.claim != nil || $0.plan || $0.tax != nil || $0.attendance != nil || $0.period != nil || $0.child?.grade != nil) }) { open = hit }
            pushed = nil
            hiddenUnreadIds = built.hidden
            nextCursor = page.nextCursor
            unreadCount = unread
            loaded = true
            offline = false
        } catch {
            if Task.isCancelled || error is CancellationError || mine != generation { return }
            let api = error as? APIError
            offline = api?.kind == .offline || api?.kind == .timeout
            if first { failed = true } else { errorCount += 1 }
            if let api { await onError(api) }
        }
        loading = false
        if let open { await markRead(open.id) }
    }

    /// Dòng cuối hiện ra thì tải trang kế.
    func loadMoreIfLast(_ id: String) async {
        guard id == items.last?.id, let cursor = nextCursor, !loadingMore else { return }
        loadingMore = true
        defer { loadingMore = false }
        do {
            let page = try await source.page(membershipId: membershipId, cursor: cursor, limit: pageSize)
            let known = Set(items.map(\.id))
            let built = build(page.items)
            items += built.items.filter { !known.contains($0.id) }
            hiddenUnreadIds.formUnion(built.hidden)
            nextCursor = page.nextCursor
            unreadCount = page.unreadCount
        } catch {
            if !(error is CancellationError) { errorCount += 1 }
        }
    }

    /// Lỗi thì trả dòng về chưa đọc, không báo gì. Tin của push đang tải thì thôi tự mở.
    func markRead(_ id: String) async {
        forgetPushed()
        await mark(items.filter { $0.id == id && !$0.read }.map(\.id))
    }

    /// "Đọc hết": mọi dòng đã tải còn chưa đọc.
    func markAllRead() async {
        if await !mark(items.filter { !$0.read }.map(\.id) + hiddenUnreadIds.sorted()) { errorCount += 1 }
    }

    /// `false` = có lô bị lỗi.
    @discardableResult
    private func mark(_ ids: [String]) async -> Bool {
        guard !ids.isEmpty else { return true }
        set(ids, read: true)
        unreadCount = max(0, unreadCount - ids.count)
        var failedIds: [String] = []
        for start in stride(from: 0, to: ids.count, by: 100) {
            let chunk = Array(ids[start..<min(start + 100, ids.count)])
            do {
                unreadCount = try await source.markRead(ids: chunk, membershipId: membershipId)
                hiddenUnreadIds.subtract(chunk)
            } catch {
                failedIds += chunk
            }
        }
        if !failedIds.isEmpty {
            set(failedIds, read: false)
            unreadCount += failedIds.count
        }
        return failedIds.isEmpty
    }

    private func set(_ ids: [String], read: Bool) {
        let set = Set(ids)
        for i in items.indices where set.contains(items[i].id) { items[i].read = read }
    }
}
