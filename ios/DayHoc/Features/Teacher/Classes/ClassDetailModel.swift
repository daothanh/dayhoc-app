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
/// Tab Cài đặt ([T06f]): công tắc đổi ngay trên màn rồi PATCH; lỗi thì trả công tắc về như cũ.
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
    @ObservationIgnored private var busy = false

    init(source: any ClassesDataSource, classId: String, now: @escaping () -> Date = { .now }) {
        self.source = source
        self.classId = classId
        self.now = now
    }

    var visible: [RosterRow] { filterRows(rows, query: query, notActivatedOnly: notActivatedOnly) }
    var notActivatedCount: Int { rows.filter { $0.state != .activated }.count }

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
            self.detail = detail
            rows = roster.items.map { toStudentRow($0, now: t) }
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
        guard let action = row.action, !inviting.contains(row.id) else { return }
        if action == .noGuardian {
            message = String(localized: "classDetail.noGuardian")
            return
        }
        inviting.insert(row.id)
        do {
            let source = source
            let created: InviteCreatedDTO = try await keys.run("invite-\(row.id)", "\(action)") {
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
            } else if stale {
                String(localized: "classDetail.inviteStale")
            } else {
                String(localized: "onboarding.errorGeneric")
            }
            inviting.remove(row.id)
            if stale { await refresh() }
        }
    }

    /// Bật/tắt một loại thông báo cho phụ huynh (US-6.2).
    func setNotice(_ n: ParentNotice, _ on: Bool) async {
        guard var d = detail, d.notificationSettings[n] != on else { return }
        d.notificationSettings[n] = on
        detail = d
        await patch(noticeBody(n, on)) { $0.notificationSettings[n] = !on }
    }

    /// Quy tắc buổi vắng của lớp thu theo buổi: `excused` = vắng có phép, ngược lại vắng không phép.
    func setAbsenceRule(excused: Bool, _ on: Bool) async {
        guard var d = detail, let rules = d.feeRules else { return }
        var next = rules
        if excused { next.chargeExcused = on } else { next.chargeUnexcused = on }
        if next == rules { return }
        d.feeRules = next
        detail = d
        await patch(feeRulesBody(next)) {
            if excused { $0.feeRules?.chargeExcused = !on } else { $0.feeRules?.chargeUnexcused = !on }
        }
    }

    /// [T06h] Nhắc trước buổi; `nil` = tắt. Áp dụng từ lượt nhắc kế tiếp (server quét 5 phút một lần).
    func setReminder(_ minutes: Int?) async {
        guard var d = detail, d.reminderMinutes != minutes else { return }
        let old = d.reminderMinutes
        d.reminderMinutes = minutes
        detail = d
        await patch(reminderBody(minutes)) { $0.reminderMinutes = old }
    }

    func setWeeklyDigest(_ on: Bool) async {
        guard var d = detail, d.weeklyDigest != on else { return }
        d.weeklyDigest = on
        detail = d
        await patch(weeklyDigestBody(on)) { $0.weeklyDigest = !on }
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

    /// Mỗi lần đổi một khóa mới: hai công tắc bấm liền nhau là hai thay đổi khác nhau, không phải gửi lại.
    private func patch(_ body: JSONBody, revert: (inout ClassEditDTO) -> Void) async {
        do {
            try await source.update(classId, body, key: UUID().uuidString)
        } catch {
            if var d = detail {
                revert(&d)
                detail = d
            }
            message = Self.settingsError(error)
        }
    }

    private static func settingsError(_ error: any Error) -> String {
        guard let e = error as? APIError else { return String(localized: "onboarding.errorGeneric") }
        if e.kind == .offline || e.kind == .timeout { return String(localized: "error.offline") }
        if e.code == "READONLY_PLAN_LIMIT" { return String(localized: "classSettings.readOnly") }
        if e.status == 409 { return String(localized: "classForm.errorArchived") }
        return String(localized: "onboarding.errorGeneric")
    }
}
