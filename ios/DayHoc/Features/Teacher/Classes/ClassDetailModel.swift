import Foundation
import Observation

/// Link mời vừa tạo, chờ mở bảng chia sẻ của hệ thống.
struct ShareInvite: Identifiable, Equatable, Sendable {
    let studentName: String
    let url: String
    let shortCode: String
    var id: String { url }
}

/// [T06] Chi tiết lớp. Tab Học sinh: thông tin lớp + roster tải song song; mời / gửi lại link phụ huynh (US-1.6).
/// Tab Cài đặt ([T06f]): công tắc đổi ngay trên màn rồi PATCH, từng lệnh một theo thứ tự bấm; lỗi thì trả về giá trị
/// server đang giữ, trừ khi giáo viên đã đổi tiếp trường đó (kể cả đổi đi rồi đổi lại).
/// Cùng ca kiểm thử với `ClassDetailViewModelTest` bên Android.
@Observable @MainActor
final class ClassDetailModel {
    private(set) var detail: ClassEditDTO?
    private(set) var rows: [RosterRow] = []
    /// Lần tải đầu, chưa có dữ liệu.
    private(set) var loading = true
    private(set) var failed = false
    private(set) var refreshing = false
    var query = ""
    var notActivatedOnly = false
    /// Học sinh đang tạo link mời (nút ở trạng thái Loading).
    private(set) var inviting: Set<String> = []
    var share: ShareInvite?
    /// Thông báo một lần (toast); màn nhận rồi xóa.
    var message: String?
    private(set) var archiving = false
    /// Lưu trữ xong: màn rời về danh sách lớp.
    private(set) var archived = false

    let classId: String
    private let source: any ClassesDataSource
    private let now: () -> Date
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var inviteKeys = IdempotencyKeys()
    @ObservationIgnored private var busy = false
    /// Bản server đang giữ (lần tải cuối + các PATCH đã thành công): lỗi thì trả công tắc về đây.
    @ObservationIgnored private var confirmed: ClassEditDTO?
    /// PATCH cuối trong hàng đợi: lệnh sau chờ lệnh trước xong mới gửi.
    @ObservationIgnored private var patchChain: Task<Void, Never>?
    @ObservationIgnored private var pendingPatches = 0
    /// Số lần đổi theo từng trường; bốn quy tắc buổi vắng chung một trường `feeRules`.
    @ObservationIgnored private var edits: [AnyKeyPath: Int] = [:]
    /// Thông tư 29 (E3): mỗi lần mở lớp hỏi một lần; hỏi lại khi khối, môn vừa đổi hoặc vừa chọn "Sửa lớp".
    let warning: WarningAsk
    @ObservationIgnored private var skipFirst: Bool
    @ObservationIgnored private var askedFor: GradeSubject?
    /// "Sửa lớp" ở hộp Thông tư 29: màn mở J02.
    private(set) var editInfo = false

    init(source: any ClassesDataSource, classId: String, warned: Bool = false, now: @escaping () -> Date = { .now }) {
        self.source = source
        self.classId = classId
        self.now = now
        self.skipFirst = warned
        self.warning = WarningAsk { [source] classId, key, body in
            try await source.acknowledgeWarning(classId, key: key, body: body)
        }
    }

    private struct GradeSubject: Equatable {
        let grade: Int
        let subject: String
    }

    private func askWarning(_ d: ClassEditDTO) {
        let now = GradeSubject(grade: d.grade, subject: d.subject)
        let skip = skipFirst || askedFor == now
        skipFirst = false
        askedFor = now
        if skip || d.readOnly || d.status == "archived" || !needsAcknowledge(d.warnings) { return }
        warning.ask(WarningPrompt(classId: d.id, className: d.name, created: false)) { [weak self] answer in
            guard let self, answer == .edit else { return }
            self.askedFor = nil
            self.editInfo = true
        }
    }

    func editInfoShown() { editInfo = false }

    var visible: [RosterRow] { filterRows(rows, query: query, notActivatedOnly: notActivatedOnly) }
    var notActivatedCount: Int { rows.filter { $0.state != .activated }.count }
    /// Số phụ huynh của lối vào "Mời phụ huynh cả lớp"; 0 = ẩn (lớp chỉ đọc, đang tìm).
    var inviteAllCount: Int {
        guard let detail, editable(detail), query.trimmingCharacters(in: .whitespaces).isEmpty else { return 0 }
        return rows.map(\.pendingGuardians).reduce(0, +)
    }

    /// Lần đầu, kéo để làm mới, quay lại từ form sửa. Đang tải thì bỏ qua.
    func refresh() async {
        if busy { return }
        busy = true
        defer { busy = false }
        let first = detail == nil
        loading = first
        refreshing = !first
        failed = false
        do {
            async let d = source.get(classId)
            async let r = source.roster(classId)
            let (detail, roster) = try await (d, r)
            let t = now()
            confirmed = detail
            var shown = detail
            // Còn PATCH chưa xong: giữ giá trị giáo viên vừa bật/tắt, không để bản tải về đè.
            if pendingPatches > 0, let cur = self.detail {
                shown.notificationSettings = cur.notificationSettings
                shown.feeRules = cur.feeRules
                shown.reminderMinutes = cur.reminderMinutes
                shown.weeklyDigest = cur.weeklyDigest
            }
            self.detail = shown
            rows = roster.items.map { toStudentRow($0, now: t) }
            askWarning(detail)
            // Đã thấy trạng thái mời mới nhất: khóa của lần mời mất phản hồi mà giữ thì có thể nhận lại link đã bị thu hồi.
            inviteKeys = IdempotencyKeys()
            loading = false
            refreshing = false
        } catch {
            if error is CancellationError {
                loading = false
                refreshing = false
                return
            }
            loading = false
            refreshing = false
            if first { failed = true } else { message = String(localized: "today.refreshFailed") }
        }
    }

    /// "Mời" / "Gửi lại": tạo link mới rồi mở bảng chia sẻ; xong tải lại roster để phụ đề thành "đã mời".
    func invite(_ row: RosterRow) async {
        guard let action = row.action else { return }
        if readOnlyBlocked() { return }
        if inviting.contains(row.id) { return }
        if action == .noGuardian {
            message = String(localized: "classDetail.noGuardian")
            return
        }
        inviting.insert(row.id)
        do {
            let source = source
            let created: InviteCreatedDTO = try await inviteKeys.run("invite-\(row.id)", "\(action)") {
                switch action {
                case .create(let guardianId): try await source.createInvite(studentId: row.id, guardianId: guardianId, key: $0)
                case .resend(let inviteId): try await source.resendInvite(inviteId, key: $0)
                case .noGuardian: throw CancellationError()
                }
            }
            inviting.remove(row.id)
            share = ShareInvite(studentName: row.name, url: created.url, shortCode: created.shortCode)
            message = String(localized: "classDetail.inviteCreated")
            await refresh()
        } catch {
            // Phụ huynh vừa kích hoạt ở máy khác: tải lại để nút biến mất.
            let e = error as? APIError
            let stale = e?.code == "CONFLICT_STALE"
            message = if e?.kind == .offline || e?.kind == .timeout {
                String(localized: "error.offline")
            } else if familyAccessEnded(e) {
                String(localized: "invite.familyEnded \(row.name)")
            } else if stale {
                String(localized: "classDetail.inviteStale")
            } else if e?.code == "READONLY_PLAN_LIMIT" {
                String(localized: "classSettings.readOnly")
            } else {
                String(localized: "onboarding.errorGeneric")
            }
            inviting.remove(row.id)
            if stale { await refresh() }
        }
    }

    /// Bật/tắt một loại thông báo cho phụ huynh (US-6.2).
    func setNotice(_ n: ParentNotice, _ on: Bool) async {
        await patch(\.notificationSettings[n], on, noticeBody(n, on))
    }

    /// [T06h] Nhắc trước buổi; `nil` = tắt. Áp dụng từ lượt nhắc kế tiếp (server quét 5 phút một lần).
    func setReminder(_ minutes: Int?) async {
        await patch(\.reminderMinutes, minutes, reminderBody(minutes))
    }

    func setWeeklyDigest(_ on: Bool) async {
        await patch(\.weeklyDigest, on, weeklyDigestBody(on))
    }

    /// "Nâng cấp" trên banner chỉ đọc (D35, I22).
    /// shortcut: app chưa có màn gói/nâng cấp (T14) nên báo "đang hoàn thiện"; mở T14 khi có màn đó.
    func upgrade() { message = String(localized: "coming.soon") }

    /// Lớp chỉ đọc (D35, I22): màn đã khóa nút, đây là chốt chặn cuối; báo toast như khi server từ chối.
    private func readOnlyBlocked() -> Bool {
        guard detail?.readOnly == true else { return false }
        message = String(localized: "classSettings.readOnly")
        return true
    }

    func archive() async {
        guard !archiving else { return }
        archiving = true
        do {
            let source = source
            let cid = classId
            try await keys.run("archive", cid) { try await source.archive(cid, key: $0) }
            archiving = false
            archived = true
        } catch {
            archiving = false
            message = Self.settingsError(error)
        }
    }

    /// Đổi ngay trên màn rồi xếp hàng PATCH. Mỗi lần đổi một khóa mới: hai công tắc bấm liền nhau là hai thay đổi
    /// khác nhau, không phải gửi lại. Lỗi: chỉ trả về khi chưa có lần đổi nào mới hơn của cùng trường.
    private func patch<V: Equatable & Sendable>(_ path: WritableKeyPath<ClassEditDTO, V> & Sendable, _ value: V, _ body: JSONBody) async {
        if readOnlyBlocked() { return }
        guard var d = detail, d[keyPath: path] != value else { return }
        d[keyPath: path] = value
        detail = d
        edits[path, default: 0] += 1
        let mine = edits[path]
        pendingPatches += 1
        let previous = patchChain
        let task = Task {
            await previous?.value
            defer { pendingPatches -= 1 }
            do {
                try await source.update(classId, body, key: UUID().uuidString)
                confirmed?[keyPath: path] = value
            } catch {
                if edits[path] == mine, let old = confirmed?[keyPath: path] { detail?[keyPath: path] = old }
                message = Self.settingsError(error)
            }
        }
        patchChain = task
        await task.value
    }

    private static func settingsError(_ error: any Error) -> String {
        guard let e = error as? APIError else { return String(localized: "onboarding.errorGeneric") }
        if e.kind == .offline || e.kind == .timeout { return String(localized: "error.offline") }
        if e.code == "READONLY_PLAN_LIMIT" { return String(localized: "classSettings.readOnly") }
        if e.status == 409 { return String(localized: "classForm.errorArchived") }
        return String(localized: "onboarding.errorGeneric")
    }
}
