import Foundation
import Observation

/// [T07] Hồ sơ học sinh (US-1.4, US-1.7): xem hồ sơ, mời / gửi lại link phụ huynh (US-1.6), bật tắt nhắc nợ của em, mở form sửa [T07f].
/// Cùng ca kiểm thử với `StudentProfileViewModelTest`, `StudentProfileActionsTest` bên Android.
@Observable @MainActor
final class StudentProfileModel {
    private(set) var profile: StudentProfileDTO?
    /// Lần tải đầu, chưa có dữ liệu.
    private(set) var loading = true
    private(set) var failed = false
    /// Hồ sơ không còn (404).
    private(set) var notFound = false
    private(set) var refreshing = false
    /// Phụ huynh đang tạo link mời (nút ở trạng thái Loading).
    private(set) var invitingGuardianId: String?
    /// Đang tải lại để mở form sửa.
    private(set) var opening = false
    /// Đã có bản mới nhất: màn mở form rồi xóa.
    var editReady = false
    private(set) var dunning = DunningSwitch()
    /// Đang hủy lịch chờ.
    private(set) var cancelling = false
    /// Mọi lớp đang mở của em đều chỉ xem (vượt gói): khóa Mời / Gửi lại.
    private(set) var inviteLocked = false
    var share: ShareInvite?
    /// Thông báo một lần (toast); màn nhận rồi xóa.
    var message: String?

    /// Mỗi lúc một việc: link vừa tạo mà sửa SĐT ngay thì chết trước khi kịp gửi.
    var busy: Bool { invitingGuardianId != nil || opening || dunning.busy || cancelling }

    let studentId: String
    private let source: any ClassesDataSource
    @ObservationIgnored private var keys = IdempotencyKeys()
    /// shortcut: như Android, khóa hủy lịch giữ qua lần tải lại trong cùng màn, chỉ lưu trong bộ nhớ.
    @ObservationIgnored private let cancelKeys = IdempotencyKeys()
    /// Lần tải, hoặc lần đổi nhắc nợ, đang chạy.
    @ObservationIgnored private var task: Task<Void, Never>?
    /// Lần đổi nhắc nợ chờ dữ liệu mới để kết luận.
    @ObservationIgnored private var dunningChange: DunningChange?
    /// Lần kiểm tra khóa mời chạy riêng, không chặn lần tải sau.
    @ObservationIgnored private var lockTask: Task<Void, Never>?

    init(source: any ClassesDataSource, studentId: String) {
        self.source = source
        self.studentId = studentId
    }

    /// Bỏ việc đang chạy, làm `work`. Bị thay giữa chừng thì `work` tự thôi, không ghi trạng thái.
    private func replace(_ work: @escaping @MainActor () async -> Void) async {
        task?.cancel()
        let t = Task {
            await work()
            if !Task.isCancelled { task = nil }
        }
        task = t
        await t.value
    }

    /// Lần đầu, kéo để làm mới, sau khi mời. Đang tải hoặc đang đổi nhắc nợ thì bỏ qua.
    func refresh() async {
        guard task == nil else { return }
        let first = profile == nil
        loading = first
        refreshing = !first
        failed = false
        await replace { [self] in
            do {
                let p = try await source.studentProfile(studentId)
                if Task.isCancelled { return }
                loaded(p)
            } catch {
                if Task.isCancelled || gone(error) { return }
                if first { failed = true } else { message = String(localized: "today.refreshFailed") }
                loading = false
                refreshing = false
            }
        }
    }

    private func loaded(_ p: StudentProfileDTO) {
        // Đã thấy trạng thái mời mới nhất. Giữ khóa của lần mời mất phản hồi thì sau khi đổi SĐT, server trả lại link đã bị thu hồi.
        keys = IdempotencyKeys()
        profile = p
        loading = false
        refreshing = false
        concludeDunning(p)
        updateInviteLock(p)
    }

    /// Chạy riêng để hồ sơ hiện ngay và không chặn lần tải sau; lỗi thì để mở, server vẫn chặn.
    private func updateInviteLock(_ p: StudentProfileDTO) {
        lockTask?.cancel()
        lockTask = Task { [weak self] in
            guard let self else { return }
            var locked = false
            if p.guardians.contains(where: { $0.inviteStatus != "activated" }),
               let items = try? await self.source.list(status: "active").items {
                locked = allClassesReadOnly(p, Set(items.filter(\.readOnly).map(\.id)))
            }
            if Task.isCancelled { return }
            self.inviteLocked = locked
        }
    }

    private func reset() {
        profile = nil
        loading = true
        failed = false
        notFound = false
        refreshing = false
        opening = false
        editReady = false
        dunning = DunningSwitch()
        dunningChange = nil
        cancelling = false
        share = nil
        message = nil
    }

    private func gone(_ error: any Error) -> Bool {
        guard (error as? APIError)?.status == 404 else { return false }
        reset()
        loading = false
        notFound = true
        return true
    }

    /// "Sửa": tải lại rồi mới mở form, vì lưu phụ huynh là thay cả danh sách (A2).
    func openEdit() async {
        guard !busy, profile != nil else { return }
        opening = true
        refreshing = false
        await replace { [self] in
            do {
                let p = try await source.studentProfile(studentId)
                if Task.isCancelled { return }
                loaded(p)
                opening = false
                editReady = true
            } catch {
                if Task.isCancelled || gone(error) { return }
                opening = false
                message = String(localized: "studentEdit.openFailed")
            }
        }
    }

    /// Form đóng sau khi đã gửi: bỏ bản đang có, kẻo tải lại lỗi mà màn vẫn hiện hồ sơ cũ.
    func edited(_ result: EditResult) async {
        task?.cancel()
        task = nil
        reset()
        switch result {
        case .saved(let names):
            message = names.isEmpty ? String(localized: "studentEdit.done") : String(localized: "studentEdit.doneReinvite \(names.joined(separator: ", "))")
        case .done(let text): message = text
        case .unknown: break
        }
        await refresh()
    }

    /// Bật/tắt nhắc nợ cho mọi lớp chưa đúng. Có lỗi nào cũng tải lại rồi mới kết luận: lệnh mất phản hồi có thể đã vào, em có thể vừa rời lớp.
    func setDunning(_ on: Bool) async {
        let targets = dunning.targets(on, profile?.receivables)
        guard !busy, !targets.isEmpty, profile.flatMap(transferDate) == nil else { return }
        dunning = dunning.started(on)
        refreshing = false
        await replace { [self] in
            let source = source
            let change = await sendDunning(on, targets) { try await source.setDunning($0, $1) }
            if Task.isCancelled { return }
            dunningChange = change
            do {
                guard var fresh = profile else { return }
                if change.clean {
                    fresh.receivables = fresh.receivables.withDunning(change.targets, on)
                } else {
                    fresh = try await source.studentProfile(studentId)
                }
                if Task.isCancelled { return }
                profile = fresh
                concludeDunning(fresh)
            } catch {
                if !Task.isCancelled, !gone(error) { dunning = DunningSwitch(unknown: true) }
            }
        }
    }

    /// "Hủy lịch" đã xác nhận. Có lỗi nào cũng tải lại: lịch có thể vừa có hiệu lực, hoặc máy khác vừa hủy.
    func cancelChange() async {
        guard !busy, let change = profile?.pendingChange else { return }
        cancelling = true
        refreshing = false
        await replace { [self] in
            var text = String(localized: "change.cancelDone")
            do {
                let source = source
                try await cancelKeys.run("cancel", change.id) { try await source.cancelStudentChange(change.id, key: $0) }
            } catch {
                text = cancelError(error as? APIError, change)
            }
            if Task.isCancelled { return }
            do {
                let p = try await source.studentProfile(studentId)
                if Task.isCancelled { return }
                loaded(p)
                cancelling = false
            } catch {
                if Task.isCancelled || gone(error) { return }
                // Không rõ hồ sơ giờ ra sao: bỏ bản cũ, kẻo vẫn hiện lịch đã hủy.
                reset()
                loading = false
                failed = true
            }
            message = text
        }
    }

    private func cancelError(_ e: APIError?, _ c: StudentChangeDTO) -> String {
        let name = c.kind == ChangeKind.transfer.rawValue ? c.toClassName : c.fromClassName
        return if e?.status == 429 {
            String(localized: "invite.rateLimited")
        } else if e?.status == 404 {
            String(localized: "change.cancelFailed")
        } else if e?.retryable != false, e?.status != 401 {
            String(localized: "change.cancelUnsure")
        } else if e?.reason == "already_applied" {
            String(localized: "change.cancelApplied")
        } else if e?.reason == "class_archived" {
            name.map { String(localized: "change.cancelArchived \($0)") } ?? String(localized: "change.cancelArchivedAny")
        } else {
            String(localized: "change.cancelFailed")
        }
    }

    private func concludeDunning(_ p: StudentProfileDTO) {
        let change = dunningChange
        dunningChange = nil
        dunning = dunning.concluded(change, p.receivables)
        guard let change else { return }
        switch dunningOutcome(change, p.receivables) {
        case .done: message = change.on ? String(localized: "studentDunning.doneOn \(p.fullName)") : String(localized: "studentDunning.doneOff \(p.fullName)")
        case .failed: message = String(localized: "studentDunning.failed")
        case .partial: break
        }
    }

    /// "Mời" / "Gửi lại" cho một phụ huynh: tạo link mới rồi mở sheet chia sẻ; xong tải lại để chip đổi trạng thái.
    func invite(_ g: GuardianDTO) async {
        guard let action = inviteActionFor(g), !busy, !inviteLocked else { return }
        invitingGuardianId = g.id
        do {
            let source = source
            let sid = studentId
            // Thử lại sau lỗi mạng dùng lại khóa: server trả link đã tạo, không tạo link thứ hai.
            let created: InviteCreatedDTO = try await keys.run("invite-\(g.id)", "\(action)") {
                switch action {
                case .create(let guardianId): try await source.createInvite(studentId: sid, guardianId: guardianId, key: $0)
                case .resend(let inviteId): try await source.resendInvite(inviteId, key: $0)
                case .noGuardian: throw CancellationError()
                }
            }
            invitingGuardianId = nil
            share = ShareInvite(studentName: profile?.fullName ?? "", url: created.url, shortCode: created.shortCode)
            message = String(localized: "classDetail.inviteCreated")
            // Bản đang tải dở có thể đọc từ trước khi có link.
            task?.cancel()
            task = nil
            await refresh()
        } catch {
            // Phụ huynh vừa kích hoạt ở máy khác: tải lại để nút biến mất.
            let e = error as? APIError
            let stale = e?.code == "CONFLICT_STALE"
            let readOnly = e?.code == "READONLY_PLAN_LIMIT"
            message = if e?.kind == .offline || e?.kind == .timeout {
                String(localized: "error.offline")
            } else if familyAccessEnded(e) {
                String(localized: "invite.familyEnded \(profile?.fullName ?? "")")
            } else if stale {
                String(localized: "classDetail.inviteStale")
            } else if readOnly {
                String(localized: "classSettings.readOnly")
            } else {
                String(localized: "onboarding.errorGeneric")
            }
            invitingGuardianId = nil
            inviteLocked = inviteLocked || readOnly
            if stale { await refresh() }
        }
    }
}
