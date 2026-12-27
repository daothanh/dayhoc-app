import Foundation
import Observation

enum SaveProblem: Equatable { case unsure, rateLimited, guardiansStale, generic }

/// Form đóng và T07 phải tải lại.
enum EditResult: Equatable {
    /// `reinvite`: người có link vừa hết hiệu lực vì đổi SĐT hoặc email.
    case saved(reinvite: [String])
    /// Lệnh đã vào, hoặc không còn hợp với hồ sơ mới: câu báo ở T07.
    case done(String)
    /// Chưa rõ đã lưu chưa, hoặc hồ sơ không còn: chỉ tải lại, để T07 cho biết.
    case unknown
}

/// [T07f] Sửa hồ sơ và phụ huynh. Hồ sơ vừa tải ngay trước khi mở form (A2). Không gửi gì tới khi bấm Lưu.
/// Cùng ca kiểm thử với `StudentEditViewModelTest` bên Android.
@Observable @MainActor
final class StudentEditModel {
    /// Hồ sơ trên server lúc mở form (hoặc lúc tải lại phụ huynh).
    private(set) var base: StudentProfileDTO
    private(set) var edit: StudentEdit
    private(set) var showErrors = false
    private(set) var serverErrors: [EditField: String] = [:]
    /// Ô cần cuộn tới và đặt con trỏ; màn nhận rồi xóa.
    var focus: EditField?
    /// Đang hỏi lại vì có gỡ người đã kích hoạt.
    private(set) var confirming = false
    private(set) var saving = false
    /// Có lần lưu mất phản hồi: thay đổi có thể đã vào server, dù sau đó đã sửa tiếp.
    private(set) var unsure = false
    private(set) var problem: SaveProblem?
    /// Đang tải lại phụ huynh.
    private(set) var reloading = false
    private(set) var result: EditResult?
    /// Thông báo một lần (toast); màn nhận rồi xóa.
    var message: String?

    var dirty: Bool { edit != studentEditOf(base) }
    var locked: Bool { saving || reloading || result != nil }
    var canSave: Bool { (dirty || unsure) && !locked && problem != .guardiansStale }
    var errors: [EditField] { showErrors ? editErrors(edit) : [] }

    private let source: any ClassesDataSource
    @ObservationIgnored private let keys = IdempotencyKeys()
    /// Khóa 0, 1 là của phụ huynh có sẵn.
    @ObservationIgnored private var nextKey = maxGuardians
    /// Lần lưu chưa rõ đã gửi phụ huynh: từ đó luôn gửi cả danh sách, kẻo sửa về như cũ mà server giữ bản đã gửi.
    @ObservationIgnored private var guardiansSent = false
    /// Id người có thể đã mất link ở lần lưu chưa rõ: nhắc mời lại dù sau đó trả số về như cũ.
    @ObservationIgnored private var maybeLost: Set<String> = []
    /// Nội dung đã được đồng ý gỡ người: gửi lại thì không hỏi nữa.
    @ObservationIgnored private var confirmedEdit: StudentEdit?

    init(source: any ClassesDataSource, profile: StudentProfileDTO) {
        self.source = source
        base = profile
        edit = studentEditOf(profile)
    }

    /// Ô vừa nhận focus, SwiftUI ghi lại đúng chuỗi cũ: chưa sửa gì thì giữ câu lỗi.
    func update(_ field: EditField, _ change: (inout StudentEdit) -> Void) {
        guard !locked else { return }
        var e = edit
        change(&e)
        guard e != edit else { return }
        edit = e
        serverErrors[field] = nil
    }

    func updateGuardian(_ key: Int, _ name: String, _ change: (inout GuardianEdit) -> Void) {
        update(EditField(name, key)) { e in
            if let i = e.guardians.firstIndex(where: { $0.key == key }) { change(&e.guardians[i]) }
        }
    }

    func addGuardian() {
        guard !locked, edit.kept.count < maxGuardians else { return }
        edit.guardians.append(GuardianEdit(key: nextKey))
        nextKey += 1
    }

    /// Người có sẵn: đánh dấu, gỡ khi lưu. Người vừa thêm: bỏ hẳn.
    func removeGuardian(_ key: Int) {
        guard !locked, let i = edit.guardians.firstIndex(where: { $0.key == key }) else { return }
        if edit.guardians[i].original == nil { edit.guardians.remove(at: i) } else { edit.guardians[i].removed = true }
    }

    func undoRemove(_ key: Int) {
        guard !locked, edit.kept.count < maxGuardians, let i = edit.guardians.firstIndex(where: { $0.key == key }) else { return }
        edit.guardians[i].removed = false
    }

    func dismissConfirm() { confirming = false }

    func confirmRemove() async {
        confirmedEdit = edit
        confirming = false
        await save()
    }

    func save() async {
        guard canSave else { return }
        let sent = edit
        if let wrong = editErrors(sent).first {
            showErrors = true
            focus = wrong
            return
        }
        if !removedActivated(sent).isEmpty, confirmedEdit != sent {
            confirming = true
            return
        }
        let body = studentPatch(base, sent, withGuardians: guardiansSent)
        saving = true
        problem = nil
        serverErrors = [:]
        do {
            let (source, id) = (source, base.id)
            // Cùng nội dung thì cùng khóa; đã sửa thì khóa mới.
            try await keys.run("save", body) { try await source.updateStudent(id, body, key: $0) }
            saving = false
            result = .saved(reinvite: sent.kept.filter { g in losesInvite(g) || g.original.map { maybeLost.contains($0.id) } == true }
                .map { $0.fullName.trimmingCharacters(in: .whitespacesAndNewlines) })
        } catch {
            // Bị hủy giữa chừng hay lỗi lạ cũng là chưa rõ.
            failed(error as? APIError ?? APIError(kind: .invalidResponse), sent, withGuardians: body["guardians"] != nil)
        }
    }

    private func failed(_ e: APIError, _ sent: StudentEdit, withGuardians: Bool) {
        // 401 và 429 bị chặn trước khi tới lệnh: lần này chắc chắn chưa lưu.
        let lost = e.retryable && e.status != 401 && e.status != 429
        if lost, withGuardians {
            guardiansSent = true
            maybeLost.formUnion(sent.guardians.filter(losesInvite).compactMap { $0.original?.id })
        }
        let fields = e.status == 422 ? serverFieldErrors(e.fieldErrors, sent: sent.kept) : [:]
        saving = false
        unsure = unsure || lost
        serverErrors = fields
        focus = firstField(Set(fields.keys), sent)
        result = e.status == 404 ? .unknown : nil
        problem = if lost {
            .unsure
        } else if e.status == 429 {
            .rateLimited
        } else if e.status == 422, guardiansStale(e.fieldErrors) {
            .guardiansStale
        } else if e.status == 404 || !fields.isEmpty {
            nil
        } else {
            .generic
        }
    }

    /// Phụ huynh vừa đổi ở máy khác: lấy danh sách mới, giữ thông tin học sinh đang nhập.
    func reloadGuardians() async {
        guard !locked else { return }
        reloading = true
        do {
            let fresh = try await source.studentProfile(base.id)
            guardiansSent = false
            maybeLost.formIntersection(fresh.guardians.filter { $0.inviteStatus == "not_invited" }.map(\.id))
            base = fresh
            edit.guardians = studentEditOf(fresh).guardians
            reloading = false
            problem = nil
            // Vừa thấy đúng bản trên server.
            unsure = false
        } catch {
            reloading = false
            if (error as? APIError)?.status == 404 { result = .unknown } else { message = String(localized: "today.refreshFailed") }
        }
    }
}
