import Foundation
import Observation

enum GradeFormDone { case saved, deleted }

enum GradeSending { case save, delete }

/// Vì sao lần lưu gần nhất chưa xong; lần xóa không có `partly`, `scaleKept`.
enum GradeProblem {
    /// Chắc chắn chưa tới máy chủ.
    case network
    /// Máy chủ từ chối, thử lại sau.
    case later
    /// Lần trước đã lưu, phần sửa thêm bị từ chối.
    case partly
    /// 409: vừa có điểm nên thang giữ nguyên.
    case scaleKept
    case readOnly, archived
}

/// Một lệnh ghi: gửi lại luôn đúng khóa và nội dung này. `itemId` `nil` = tạo; `maybeSent`: có thể đã tới máy chủ.
struct GradeCommand: Codable, Hashable, Sendable {
    let key: String
    let itemId: String?
    var body: GradeItemBody?
    var force = false
    var maybeSent = false
}

/// Phần giữ lại khi hệ thống dừng app, đủ để mở lại đúng form.
struct KeptGradeItem: Codable, Hashable, Sendable {
    let classId: String
    let className: String
    let fields: GradeFields
    /// Ngày lúc mở form thêm, để biết form đã bị sửa chưa.
    let openedOn: String
    let base: GradeItemDTO?
    let save: GradeCommand?
    let delete: GradeCommand?
}

/// Hàng ghi chung của các bản giữ: bản lớn mã hóa lâu không về sau và đè lần xóa ngay sau nó.
@MainActor
final class DraftQueue {
    private var last: Task<Void, Never>?

    nonisolated init() {}

    func add(_ work: @escaping @MainActor () async -> Void) async {
        let previous = last
        let task = Task {
            await previous?.value
            await work()
        }
        last = task
        await task.value
    }

    func settled() async { await last?.value }
}

/// Nội dung đang nhập dở của sổ điểm, ghi trong CSDL mã hóa theo người dùng và tenant; đăng xuất thì `LocalStore` xóa cùng các bản lưu khác.
/// Mỗi lúc chỉ có một form và một màn nhập điểm nên mỗi `kind` chỉ có một bản.
struct GradeDraftStore<Kept: Codable & Sendable>: Sendable {
    let kind: String
    let cache: any JsonCache
    let owner: OutboxOwner?
    var queue = DraftQueue()
    /// `false` = nội dung đã bị bỏ cùng cả màn: lệnh cũ xong muộn không được ghi lại.
    var alive: @MainActor @Sendable () -> Bool = { true }

    func load() async -> Kept? {
        guard let owner else { return nil }
        await queue.settled()
        return await cache.load(Kept?.self, kind: kind, userId: owner.userId, tenantId: owner.tenantId)?.value
    }

    /// `nil` = không còn gì để giữ. `JsonCache.save` mã hóa ngoài luồng chính.
    @MainActor func keep(_ item: Kept?) async {
        await queue.add {
            guard let owner, alive() else { return }
            await cache.save(item, kind: kind, userId: owner.userId, tenantId: owner.tenantId)
        }
    }
}

/// [T20a] Thêm, sửa, xóa đầu điểm. Lần gửi chưa rõ kết quả giữ nguyên khóa và nội dung tới khi máy chủ trả lời chắc chắn (`settlesLostWrite`);
/// bấm Thử lại thì gửi lại đúng lần đó trước, rồi mới gửi phần sửa thêm (A21). Hệ thống dừng app thì khôi phục từ `kept` (L11).
/// Cùng ca kiểm thử với `GradeItemViewModelTest` bên Android.
@Observable @MainActor
final class GradeItemModel {
    private(set) var fields: GradeFields
    /// Bản trên máy chủ; `nil` = chưa tạo.
    private(set) var base: GradeItemDTO?
    /// Đã bấm lưu một lần: từ đó hiện lỗi dưới ô.
    private(set) var showErrors = false
    private(set) var sending: GradeSending?
    private(set) var problem: GradeProblem?
    private(set) var deleteProblem: GradeProblem?
    /// Có lần gửi mất phản hồi, chưa biết máy chủ đã làm chưa.
    private(set) var saveUnsure = false
    private(set) var deleteUnsure = false
    private(set) var confirmDelete = false
    /// Đầu điểm đã bị xóa ở máy khác.
    private(set) var gone = false
    private(set) var done: GradeFormDone?

    let className: String
    private let source: any GradesDataSource
    private let classId: String
    private let openedOn: String
    private let keep: @Sendable (KeptGradeItem?) async -> Void
    @ObservationIgnored private var saveCommand: GradeCommand?
    @ObservationIgnored private var deleteCommand: GradeCommand?
    /// Bản ghi cuối trong hàng đợi: ghi lần lượt để bản cũ không đè bản mới.
    @ObservationIgnored private var writing: Task<Void, Never>?

    init(
        source: any GradesDataSource, classId: String, className: String, item: GradeItemDTO?, today: String, kept: KeptGradeItem? = nil,
        keep: @escaping @Sendable (KeptGradeItem?) async -> Void = { _ in }
    ) {
        self.source = source
        self.classId = classId
        self.className = className
        self.keep = keep
        openedOn = kept?.openedOn ?? today
        base = kept == nil ? item : kept?.base
        fields = kept?.fields ?? item.map { gradeFields(of: $0, today: today) } ?? GradeFields(date: today)
        saveCommand = kept?.save
        deleteCommand = kept?.delete
        saveUnsure = kept?.save?.maybeSent == true
        deleteUnsure = kept?.delete?.maybeSent == true
    }

    var errors: [GradeField: GradeFieldError] { showErrors ? gradeErrors(fields) : [:] }
    var dirty: Bool { base == nil ? fields != GradeFields(date: openedOn) : gradeBody(base, fields)?.isEmpty != true }
    var unsure: Bool { saveUnsure || deleteUnsure }
    var unsaved: Bool { done == nil && (dirty || unsure) }
    var locked: Bool { sending != nil || done != nil || gone }
    /// Lớp vừa thành chỉ xem: không nhận lệnh mới, chỉ gửi lại được lệnh chưa rõ.
    var closed: Bool { problem == .readOnly || problem == .archived }
    var canSave: Bool { !locked && (saveUnsure || !closed && (base == nil || dirty)) }

    /// Gọi sau mọi thay đổi của form và của hai lệnh. Không còn gì để mất thì xóa bản giữ.
    @discardableResult
    private func persist() -> Task<Void, Never> {
        let lost = saveCommand?.maybeSent == true || deleteCommand?.maybeSent == true
        let kept = done == nil && (unsaved || lost)
            ? KeptGradeItem(classId: classId, className: className, fields: fields, openedOn: openedOn, base: base, save: saveCommand, delete: deleteCommand)
            : nil
        return write(kept)
    }

    private func write(_ kept: KeptGradeItem?) -> Task<Void, Never> {
        let (previous, keep) = (writing, keep)
        let task = Task {
            await previous?.value
            await keep(kept)
        }
        writing = task
        return task
    }

    /// Rời form (đóng, bỏ thay đổi, đầu điểm đã bị xóa): lần mở app sau không mở lại nữa.
    func leave() { _ = write(nil) }

    /// Đợi các bản giữ đã ghi xong.
    func settled() async { await writing?.value }

    func update(_ edit: (inout GradeFields) -> Void) {
        if locked { return }
        var next = fields
        edit(&next)
        if base?.scaleLocked == true { next.scale = fields.scale }
        if next == fields { return }
        fields = next
        persist()
    }

    /// Trả `false` khi form còn lỗi (màn cuộn tới ô đầu tiên).
    @discardableResult
    func save() async -> Bool {
        guard canSave else { return true }
        showErrors = true
        guard gradeErrors(fields).isEmpty else { return false }
        let wasClosed = closed
        sending = .save
        if !wasClosed { problem = nil }
        deleteProblem = nil
        let lost = saveCommand?.maybeSent == true ? saveCommand : nil
        if let lost, await !send(lost, partly: false) { return true }
        if let next = nextSave() {
            if wasClosed {
                sending = nil
                persist()
                return true
            }
            if await !send(next, partly: lost != nil) { return true }
        }
        sending = nil
        done = .saved
        persist()
        return true
    }

    /// `nil` = không còn gì khác bản trên máy chủ. Nội dung như lần chưa gửi được thì dùng lại khóa.
    private func nextSave() -> GradeCommand? {
        guard let body = gradeBody(base, fields), !body.isEmpty else { return nil }
        if let saveCommand, saveCommand.body == body { return saveCommand }
        return GradeCommand(key: UUID().uuidString.lowercased(), itemId: base?.id, body: body)
    }

    private func send(_ command: GradeCommand, partly: Bool) async -> Bool {
        guard let body = command.body else { return true }
        // Ghi trước khi gửi: app bị dừng giữa chừng thì lần này cũng là chưa rõ.
        saveCommand = command
        saveCommand?.maybeSent = true
        await persist().value
        let failure: SendFailure
        do {
            let answered = if let id = command.itemId {
                try await source.update(id, key: command.key, body: body)
            } else {
                try await source.create(classId: classId, key: command.key, body: body)
            }
            saveCommand = nil
            fields = afterSaved(fields, base: base, sent: body, server: answered)
            base = answered
            saveUnsure = false
            persist()
            return true
        } catch {
            failure = SendFailure(error as? APIError ?? APIError(kind: .invalidResponse))
        }
        defer { persist() }
        sending = nil
        let e = failure.error
        if command.maybeSent || failure.maybeApplied, !settlesLostWrite(e) {
            saveUnsure = true
            return false
        }
        saveUnsure = false
        // Máy chủ đã trả lời: lần bấm sau là lệnh mới. 401, 429 chưa tới lệnh nên giữ khóa.
        saveCommand = e.retryable ? command : nil
        gone = e.status == 404 && base != nil
        if e.code == Self.hasGrades { lockScale(e) }
        if closed { return false }
        problem = e.code == Self.hasGrades ? .scaleKept : closedBy(e) ?? (partly ? .partly : retryLater(e))
        return false
    }

    private static let hasGrades = "GRADE_ITEM_HAS_GRADES"

    private func retryLater(_ e: APIError) -> GradeProblem { e.kind == .http ? .later : .network }

    private func closedBy(_ e: APIError) -> GradeProblem? {
        if e.code == readOnlyPlanLimit { return .readOnly }
        return e.code == "CONFLICT_STALE" && e.reason == "class_archived" ? .archived : nil
    }

    /// Máy chủ báo vừa có điểm: lấy số đếm mới, trả thang cũ, giữ các ô khác.
    private func lockScale(_ e: APIError) {
        guard var counted = base else { return }
        // Thiếu số đếm vẫn biết chắc có ít nhất một em, để lần xóa sau gửi `force`.
        counted.gradedCount = e.detailInt("gradedCount") ?? max(counted.gradedCount, 1)
        counted.gradedLeftCount = e.detailInt("gradedLeftCount") ?? counted.gradedLeftCount
        counted.commentCount = e.detailInt("commentCount") ?? counted.commentCount
        counted.scaleLocked = true
        base = counted
        fields.scale = formatDecimal(counted.scale)
    }

    func askDelete() { if !locked, !closed, base != nil { confirmDelete = true } }

    func keepItem() { confirmDelete = false }

    /// Đã xác nhận ở hộp thoại, hoặc "Thử lại" sau lần xóa chưa xong.
    func delete() async {
        guard let base, !locked, !closed || deleteUnsure else { return }
        let force = base.gradedCount > 0
        let command = deleteCommand.flatMap { $0.maybeSent || $0.force == force ? $0 : nil }
            ?? GradeCommand(key: UUID().uuidString.lowercased(), itemId: base.id, force: force)
        sending = .delete
        confirmDelete = false
        if !closed { problem = nil }
        deleteProblem = nil
        // Ghi trước khi gửi, như `send`.
        deleteCommand = command
        deleteCommand?.maybeSent = true
        await persist().value
        var failure: SendFailure?
        do {
            try await source.delete(base.id, key: command.key, force: command.force)
        } catch {
            failure = SendFailure(error as? APIError ?? APIError(kind: .invalidResponse))
        }
        defer { persist() }
        sending = nil
        // 404: đã bị xóa ở máy khác, đúng việc người dùng muốn.
        guard let failure, failure.error.status != 404 else {
            (saveCommand, deleteCommand) = (nil, nil)
            (saveUnsure, deleteUnsure) = (false, false)
            done = .deleted
            return
        }
        let e = failure.error
        if command.maybeSent || failure.maybeApplied, !settlesLostWrite(e) {
            deleteUnsure = true
            return
        }
        deleteUnsure = false
        deleteCommand = e.retryable ? command : nil
        let graded = e.code == Self.hasGrades
        if graded { lockScale(e) }
        let shut = closedBy(e) ?? (closed ? problem : nil)
        confirmDelete = graded && shut == nil
        problem = shut
        deleteProblem = shut ?? (graded ? nil : retryLater(e))
    }
}
