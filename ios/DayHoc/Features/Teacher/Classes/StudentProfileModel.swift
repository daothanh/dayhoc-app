import Foundation
import Observation

/// [T07] Hồ sơ học sinh (US-1.4, US-1.7): chỉ đọc toàn bộ hồ sơ + mời / gửi lại link phụ huynh (US-1.6).
/// Các phần cần API khác (đổi trạng thái học, thêm phụ huynh thứ 2, chuyên cần) chưa có nên không đưa vào màn.
/// Cùng ca kiểm thử với `StudentProfileViewModelTest` bên Android.
@Observable @MainActor
final class StudentProfileModel {
    private(set) var profile: StudentProfileDTO?
    /// Lần tải đầu, chưa có dữ liệu.
    private(set) var loading = true
    private(set) var failed = false
    private(set) var refreshing = false
    /// Phụ huynh đang tạo link mời (nút ở trạng thái Loading).
    private(set) var invitingGuardianId: String?
    var share: ShareInvite?
    /// Thông báo một lần (toast); màn nhận rồi xóa.
    var message: String?

    let studentId: String
    private let source: any ClassesDataSource
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var busy = false

    init(source: any ClassesDataSource, studentId: String) {
        self.source = source
        self.studentId = studentId
    }

    /// Lần đầu, kéo để làm mới, sau khi mời. Đang tải thì bỏ qua.
    func refresh() async {
        if busy { return }
        busy = true
        defer { busy = false }
        let first = profile == nil
        loading = first
        refreshing = !first
        failed = false
        do {
            profile = try await source.studentProfile(studentId)
        } catch is CancellationError {
        } catch {
            if first { failed = true } else { message = String(localized: "today.refreshFailed") }
        }
        loading = false
        refreshing = false
    }

    /// "Mời" / "Gửi lại" cho một phụ huynh: tạo link mới rồi mở sheet chia sẻ; xong tải lại để chip đổi trạng thái.
    func invite(_ g: GuardianDTO) async {
        guard let action = inviteActionFor(g), invitingGuardianId == nil else { return }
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
            invitingGuardianId = nil
            if stale { await refresh() }
        }
    }
}
