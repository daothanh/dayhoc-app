import Foundation
import Observation

/// Đang tạo link thứ `done` + 1 trên `total`.
struct LinkProgress: Equatable {
    var done: Int
    let total: Int
}

/// [T06i] Mời phụ huynh cả lớp (A5, A6): tạo link lần lượt, lỗi một người không chặn người khác. Link chỉ lấy được một lần nên chỉ
/// giữ trong bộ nhớ của màn; app bị đóng thì mở lại thấy người đó ở "Đã mời" với nút "Tạo link mới".
/// Cùng ca kiểm thử với `InviteAllViewModelTest` bên Android.
@Observable @MainActor
final class InviteAllModel {
    /// `nil` = đang tải lần đầu, trừ khi `failed`.
    private(set) var plan: InvitePlan?
    private(set) var failed = false
    /// Dòng đã bấm tạo trong lần mở màn này, giữ nguyên thứ tự.
    private(set) var links: [LinkRow] = []
    /// Đang tải lại danh sách trước khi tạo hàng loạt.
    private(set) var preparing = false
    private(set) var progress: LinkProgress?
    /// Lượt đang chạy là tạo cả lớp (V11); tạo lẻ và tạo lại thì vẫn ở V12.
    private(set) var batchRunning = false
    /// Đã chạy tạo cả lớp: chỉ còn các dòng vừa tạo (V12).
    private(set) var batchRun = false
    private(set) var elsewhere: Set<String> = []
    /// Phụ huynh đang mở bảng chia sẻ.
    private(set) var sharing: String?
    /// Thông báo một lần (toast); màn nhận rồi xóa.
    var message: String?

    var busy: Bool { preparing || progress != nil }
    private var taken: Set<String> { Set(links.map(\.id)) }
    var toCreate: [Invitee] { plan?.toCreate.filter { !taken.contains($0.id) } ?? [] }
    var invited: [Invitee] { plan?.invited.filter { !taken.contains($0.id) } ?? [] }
    /// Định tạo lại thì thấy máy khác vừa mời: vẫn phải hiện ở V12 để giáo viên tự quyết "Tạo link mới".
    var invitedElsewhere: [Invitee] { invited.filter { elsewhere.contains($0.id) } }
    var retryable: [LinkRow] { links.filter { canRetry($0.state) } }

    private let source: any ClassesDataSource
    private let classId: String
    private let online: @MainActor () -> Bool
    private let now: () -> Date
    /// Chờ trước khi tự gửi lại.
    private let pause: @Sendable () async -> Void
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var stopAsked = false
    /// Từng mất phản hồi: link đang chờ trên server là của lần đó, chưa ai cầm, nên được thay.
    @ObservationIgnored private var lostReply: Set<String> = []

    init(
        source: any ClassesDataSource, classId: String, online: @escaping @MainActor () -> Bool, now: @escaping () -> Date = { .now },
        pause: @escaping @Sendable () async -> Void = { try? await Task.sleep(for: .seconds(1)) }
    ) {
        self.source = source
        self.classId = classId
        self.online = online
        self.now = now
        self.pause = pause
    }

    /// Lần đầu, và khi quay lại từ hồ sơ (vừa thêm phụ huynh).
    func refresh() async {
        guard !busy, task == nil else { return }
        failed = false
        let t = Task {
            do {
                let fresh = try await load()
                if Task.isCancelled { return }
                plan = fresh
            } catch {
                if Task.isCancelled { return }
                if plan == nil { failed = true } else { message = String(localized: "today.refreshFailed") }
            }
            task = nil
        }
        task = t
        await t.value
    }

    private func load() async throws -> InvitePlan { invitePlan(try await source.roster(classId), now: now()) }

    private func cancelLoad() {
        task?.cancel()
        task = nil
    }

    /// Tải lại roster rồi mới tạo: ai vừa kích hoạt hoặc vừa được mời ở máy khác thì không tạo nữa.
    func createAll() async {
        guard !busy else { return }
        cancelLoad()
        stopAsked = false
        preparing = true
        guard let fresh = try? await load() else {
            preparing = false
            message = String(localized: "today.refreshFailed")
            return
        }
        plan = fresh
        preparing = false
        let targets = toCreate
        if !stopAsked, !targets.isEmpty { await run(targets, batch: true) }
    }

    /// "Tạo link mới", "Tạo", "Tạo lại" của một dòng.
    func create(_ who: Invitee) async { await createThese([who]) }

    /// "Tạo lại n link": chỉ các dòng chưa có link.
    func retryAll() async { await createThese(retryable.map(\.who)) }

    private func createThese(_ targets: [Invitee]) async {
        guard !busy, !targets.isEmpty else { return }
        cancelLoad()
        stopAsked = false
        progress = LinkProgress(done: 0, total: targets.count)
        guard let fresh = try? await load() else {
            progress = nil
            message = String(localized: "today.refreshFailed")
            return
        }
        let ready = reconcile(fresh, targets)
        if stopAsked || ready.isEmpty { progress = nil } else { await run(ready, batch: false) }
    }

    private func state(of id: String) -> LinkState? { links.first { $0.id == id }?.state }

    /// Đối chiếu với roster vừa tải: bỏ người đã gỡ, đã kích hoạt, hoặc vừa được mời ở máy khác.
    private func reconcile(_ fresh: InvitePlan, _ targets: [Invitee]) -> [Invitee] {
        let byId = Dictionary((fresh.toCreate + fresh.invited).map { ($0.id, $0) }) { $1 }
        let activated = Set(targets.map(\.id)).intersection(fresh.activatedIds)
        let others = Set(targets.filter { who in
            byId[who.id].map { $0.state == .invited && $0.action != who.action } == true && !lostReply.contains(who.id)
        }.map(\.id))
        let ready = targets.filter { !others.contains($0.id) }.compactMap { who in
            // Chưa rõ thì gửi lại đúng lệnh cũ để nhận lại link đã tạo.
            byId[who.id].map { state(of: who.id) == .unsure ? who : $0 }
        }
        let dropped = Set(targets.map(\.id)).subtracting(activated).subtracting(ready.map(\.id))
        plan = fresh
        elsewhere.formUnion(others)
        if !others.isEmpty { message = String(localized: "inviteAll.elsewhere") }
        links.removeAll { dropped.contains($0.id) }
        for id in activated { set(id, .activated) }
        return ready
    }

    /// Lùi lúc đang tạo: xong link hiện tại thì dừng, để không có link nào tạo ra mà giáo viên không thấy.
    func stop() { stopAsked = true }

    private func run(_ targets: [Invitee], batch: Bool) async {
        let unsure = Set(links.filter { $0.state == .unsure }.map(\.id))
        for who in targets {
            let row = LinkRow(who: who, state: .waiting)
            if let i = links.firstIndex(where: { $0.id == who.id }) { links[i] = row } else { links.append(row) }
        }
        progress = LinkProgress(done: 0, total: targets.count)
        batchRunning = batch
        batchRun = batchRun || batch
        for who in targets {
            if stopAsked || !online() { break }
            set(who.id, .creating)
            let (result, stop) = await send(who, wasUnsure: unsure.contains(who.id))
            set(who.id, result)
            progress?.done += 1
            if stop { break }
        }
        progress = nil
        batchRunning = false
        // Chưa tới lượt: trước đó chưa rõ thì vẫn là chưa rõ.
        for i in links.indices where links[i].state == .waiting { links[i].state = unsure.contains(links[i].id) ? .unsure : .notCreated }
    }

    /// Mất phản hồi thì tự gửi lại một lần cùng khóa: server trả đúng link đã tạo. `true` = dừng cả lượt.
    private func send(_ who: Invitee, wasUnsure: Bool) async -> (LinkState, Bool) {
        var unsure = wasUnsure
        let source = source
        for attempt in 0..<2 {
            if attempt > 0 { await pause() }
            do {
                let created: InviteCreatedDTO = try await keys.run("invite-\(who.id)", who.action) {
                    if case .resend(let inviteId) = who.action { return try await source.resendInvite(inviteId, key: $0) }
                    return try await source.createInvite(studentId: who.studentId, guardianId: who.guardianId, key: $0)
                }
                return (.ready(ShareInvite(studentName: who.studentName, url: created.url, shortCode: created.shortCode), shared: nil), false)
            } catch {
                let e = error as? APIError ?? APIError(kind: .invalidResponse)
                if e.status == 401 || e.status == 429 {
                    message = e.status == 429 ? String(localized: "invite.rateLimited") : String(localized: "onboarding.errorGeneric")
                    return (unsure ? .unsure : .notCreated, true)
                }
                if familyAccessEnded(e) { return (.familyEnded, false) }
                // Chưa rõ thì 409 có thể chỉ là link lần trước đã quá hạn phát lại: lần sau tạo link mới.
                if e.code == "CONFLICT_STALE" { return (unsure ? .failed : .activated, false) }
                if !e.retryable {
                    // Bị từ chối lần này không xóa được chỗ chưa rõ của lần trước.
                    if unsure { return (.unsure, false) }
                    return (e.code == "READONLY_PLAN_LIMIT" ? .readOnly : .failed, false)
                }
                unsure = true
                lostReply.insert(who.id)
            }
        }
        return (.unsure, false)
    }

    private func set(_ id: String, _ state: LinkState) {
        if let i = links.firstIndex(where: { $0.id == id }) { links[i].state = state }
    }

    func openShare(_ guardianId: String) { sharing = guardianId }

    /// Đóng bảng bằng ✕ hay vuốt xuống: chưa chia sẻ gì.
    func closeShare() { sharing = nil }

    func shared(_ guardianId: String, _ way: ShareWay) {
        if case .ready(let invite, _) = state(of: guardianId) { set(guardianId, .ready(invite, shared: way)) }
    }
}
