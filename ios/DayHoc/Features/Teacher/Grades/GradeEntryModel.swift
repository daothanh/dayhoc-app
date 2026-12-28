import Foundation
import Observation

/// Vì sao lần lưu gần nhất chưa xong; chưa rõ kết quả là `GradeEntryState.unsure`.
enum EntryProblem: String, Codable, Sendable {
    /// Chắc chắn chưa tới máy chủ.
    case network
    /// Máy chủ từ chối, thử lại sau.
    case later
    /// Quá 500 em hoặc 1 MB một lần lưu.
    case tooBig
    case readOnly, archived
}

/// Một lần lưu: gửi lại luôn đúng khóa và nội dung này. `maybeSent`: có thể đã tới máy chủ.
struct GradesCommand: Codable, Equatable, Sendable {
    let key: String
    let body: GradesBody
    var maybeSent = false
}

/// Phần giữ lại khi hệ thống dừng app, đủ để mở lại đúng màn (L11, A22).
struct KeptGrades: Codable, Equatable, Sendable {
    let classId: String
    let className: String
    let item: GradeItemDTO
    let scale: Double
    let cells: [GradeCell]
    let command: GradesCommand?
    let problem: EntryProblem?
    let scaleFrom: Double?
    let left: [String]
    let conflicts: [GradeConflict]
    let resolving: Bool
    let savedSoFar: SavedSoFar?
    let loadedAt: Date
}

struct GradeEntryState: Equatable {
    var item: GradeItemDTO
    /// Thang giáo viên đang thấy; tải lại không đổi khi còn ô chưa lưu.
    var scale: Double
    /// `nil` = chưa có gì để hiện.
    var cells: [GradeCell]?
    /// Lúc tải `cells` từ máy chủ.
    var loadedAt = Date.distantPast
    /// `cells` là bản lưu trên máy: chỉ xem.
    var fromCache = false
    var loading = true
    var failed = false
    /// Lần tải gần nhất không có mạng.
    var offline = false
    var saving = false
    /// Lần gửi trước mất phản hồi, chưa biết máy chủ đã lưu chưa.
    var unsure = false
    var problem: EntryProblem?
    /// Thang cũ khi vừa bị đổi ở máy khác, tới khi lưu xong.
    var scaleFrom: Double?
    /// Tên các em vừa rời lớp, ô đã bị bỏ.
    var left: [String] = []
    var conflicts: [GradeConflict] = []
    /// Đang ở màn chọn ([T20c]).
    var resolving = false
    var savedSoFar: SavedSoFar?
    /// Đầu điểm đã bị xóa.
    var gone = false

    init(item: GradeItemDTO) { (self.item, scale) = (item, item.scale) }

    init(kept k: KeptGrades) {
        self.init(item: k.item)
        (scale, cells, loadedAt, loading) = (k.scale, k.cells, k.loadedAt, false)
        (unsure, problem, scaleFrom, left) = (k.command?.maybeSent == true, k.problem, k.scaleFrom, k.left)
        (conflicts, resolving, savedSoFar) = (k.conflicts, k.resolving, k.savedSoFar)
    }

    var rows: [GradeCell] { cells ?? [] }
    var dirty: Bool { rows.contains(where: \.dirty) }
    var unsaved: Bool { unsure || dirty }
    /// Lớp chỉ xem ngay từ lúc tải.
    var locked: Bool { lockedRows(rows.map(\.row)) }
    /// Lớp thành chỉ xem lúc đang nhập: chỉ gửi lại được lệnh chưa rõ.
    var closed: Bool { problem == .readOnly || problem == .archived }
    var savedBefore: Int { savedSoFar?.students.count ?? 0 }
    var open: Int { openChoices(rows, conflicts) }
    var nothingToSend: Bool { resolving && open == 0 && !resolved(rows, conflicts).contains(where: \.dirty) }
    var canSave: Bool { !saving && !gone && (unsure || !closed && dirty && !(resolving && open > 0)) }
    /// Đang lưu, đang chọn hay đã bị xóa: không tải đè lên.
    var busy: Bool { saving || resolving || gone }
}

/// [T20b], [T20c] Nhập điểm cả lớp. Lần gửi chưa rõ kết quả giữ nguyên khóa và nội dung tới khi máy chủ trả lời chắc chắn
/// (`settlesLostWrite`); bấm Thử lại thì gửi đúng lần đó trước, rồi mới gửi phần sửa thêm (A21).
/// Nội dung đang nhập được ghi qua `keep`; app bị dừng thì không gian giáo viên mở lại màn này từ `kept`.
/// Cùng ca kiểm thử với `GradeEntryViewModelTest` bên Android.
@Observable @MainActor
final class GradeEntryModel {
    private(set) var s: GradeEntryState
    /// Thông báo một lần (toast); màn hiện rồi xóa.
    var message: String?

    let className: String
    private let classId: String
    private let source: any GradesDataSource
    private let cache: any JsonCache
    private let owner: @MainActor () async -> OutboxOwner?
    private let timeZone: TimeZone
    private let now: () -> Date
    private let wait: Duration
    private let writeDelay: Duration
    private let keep: @Sendable (KeptGrades?) async -> Void

    @ObservationIgnored private var command: GradesCommand?
    /// Bảng đang hiện lấy từ câu trả lời phát lại của lần gửi cũ, có thể cũ hơn máy chủ: phải tải lại.
    @ObservationIgnored private var replayed = false
    /// Lượt tải mới nhất: lượt cũ về muộn không ghi gì.
    @ObservationIgnored private var turn = 0
    /// Bản ghi đang chờ gom phím, và bản cuối trong hàng: ghi lần lượt để bản cũ không đè bản mới.
    @ObservationIgnored private var waiting: Task<Void, Never>?
    @ObservationIgnored private var writing: Task<Void, Never>?
    @ObservationIgnored private var written: KeptGrades??

    private var bookKind: String { "gradebook/\(s.item.id)" }

    init(
        source: any GradesDataSource, classId: String, className: String, item: GradeItemDTO, kept: KeptGrades? = nil, cache: any JsonCache,
        owner: @escaping @MainActor () async -> OutboxOwner?, timeZone: TimeZone, now: @escaping () -> Date = { .now },
        wait: Duration = APIError.cacheWait, writeDelay: Duration = .milliseconds(300), keep: @escaping @Sendable (KeptGrades?) async -> Void
    ) {
        (self.source, self.classId, self.className, self.cache) = (source, classId, className, cache)
        (self.owner, self.timeZone, self.now, self.wait) = (owner, timeZone, now, wait)
        (self.writeDelay, self.keep) = (writeDelay, keep)
        s = kept.map(GradeEntryState.init) ?? GradeEntryState(item: item)
        command = kept?.command
    }

    // MARK: Giữ nội dung đang nhập

    /// Sửa trạng thái rồi hẹn ghi; các phím gõ liền nhau gom thành một lần ghi.
    private func change(_ edit: (inout GradeEntryState) -> Void) {
        edit(&s)
        guard waiting == nil else { return }
        waiting = Task {
            try? await Task.sleep(for: writeDelay)
            waiting = nil
            await persist().value
        }
    }

    /// Ghi đúng trạng thái lúc tới lượt; không còn gì chưa lưu thì xóa nội dung cũ.
    @discardableResult
    private func persist() -> Task<Void, Never> {
        let previous = writing
        let task = Task {
            await previous?.value
            let draft = draft
            guard written != .some(draft) else { return }
            await keep(draft)
            written = .some(draft)
        }
        writing = task
        return task
    }

    private var draft: KeptGrades? {
        guard s.unsaved || command?.maybeSent == true, !s.gone else { return nil }
        return KeptGrades(
            classId: classId, className: className, item: s.item, scale: s.scale, cells: s.rows, command: command, problem: s.problem, scaleFrom: s.scaleFrom,
            left: s.left, conflicts: s.conflicts, resolving: s.resolving, savedSoFar: s.savedSoFar, loadedAt: s.loadedAt
        )
    }

    /// Đợi các bản giữ đã ghi xong.
    func settled() async {
        await waiting?.value
        await writing?.value
    }

    // MARK: Tải

    /// Màn hiện lên, mạng vừa đổi, bấm Thử lại. Bỏ lượt đang bay.
    func refresh() async {
        // Lần đầu màn hiện lên: mở mới thì xóa nội dung cũ. Không làm ở `init`: SwiftUI dựng thừa model mỗi khi cha vẽ lại.
        if written == nil { persist() }
        if s.busy { return }
        turn += 1
        (s.loading, s.failed) = (true, false)
        let mine = turn
        // Task riêng: màn bị che không làm hỏng lượt tải.
        await Task { await load(mine) }.value
    }

    private func load(_ mine: Int) async {
        let slow = Task {
            try await Task.sleep(for: wait)
            if s.cells == nil { await showCached(mine, offline: false) }
        }
        defer { slow.cancel() }
        do {
            let book = try await source.gradebook(s.item.id)
            guard mine == turn else { return }
            slow.cancel()
            replayed = false
            change { loaded(&$0, book) }
            await store(book)
        } catch {
            guard mine == turn else { return }
            slow.cancel()
            let e = error as? APIError
            let offline = e?.kind == .offline
            if e?.status == 404 {
                change { ($0.loading, $0.gone) = (false, true) }
            } else if replayed, !s.dirty {
                (s.loading, s.fromCache, s.offline) = (false, true, offline)
            } else if s.cells != nil, !s.fromCache {
                (s.loading, s.offline) = (false, offline)
                if !offline { message = String(localized: "today.refreshFailed") }
            } else {
                if e?.allowsCache == true {
                    if s.cells == nil { await showCached(mine, offline: offline) }
                    guard mine == turn else { return }
                    if s.cells != nil {
                        (s.loading, s.offline) = (false, offline)
                        return
                    }
                }
                (s.cells, s.fromCache, s.loading, s.failed, s.offline) = (nil, false, false, true, offline)
            }
        }
    }

    private func loaded(_ s: inout GradeEntryState, _ book: GradebookDTO) {
        let editing = s.unsaved
        let sent = command?.maybeSent == true ? command.map { Set($0.body.cells.map(\.studentId)) } : nil
        s.item = book.item
        if !editing { (s.scale, s.scaleFrom) = (book.item.scale, nil) }
        s.cells = mergeRows(s.rows, book.rows, sent: sent ?? [])
        s.loadedAt = now()
        (s.fromCache, s.loading, s.failed, s.offline) = (false, false, false, false)
        let locked = lockedRows(book.rows)
        if s.closed {
            if !locked || !editing { s.problem = nil }
        } else if locked, editing {
            s.problem = .readOnly
        }
    }

    private func showCached(_ mine: Int, offline: Bool) async {
        guard let me = await owner(),
              let copy = await cache.load(GradebookDTO.self, kind: bookKind, userId: me.userId, tenantId: me.tenantId), mine == turn, s.cells == nil else { return }
        (s.item, s.scale, s.cells) = (copy.value.item, copy.value.item.scale, copy.value.rows.map { GradeCell(row: $0) })
        (s.loadedAt, s.fromCache, s.offline) = (copy.at, true, offline)
    }

    private func store(_ book: GradebookDTO) async {
        if let me = await owner() { await cache.save(book, kind: bookKind, userId: me.userId, tenantId: me.tenantId) }
    }

    // MARK: Nhập, chọn

    func score(_ studentId: String, _ text: String) {
        edit(studentId, .score) { $0.score = ScoreEdit(base: $0.score == nil ? $0.row.score : $0.score?.base, text: decimalInput(text)) }
    }

    func comment(_ studentId: String, _ text: String) {
        edit(studentId, .comment) { $0.comment = CommentEdit(base: $0.comment == nil ? $0.row.comment : $0.comment?.base, text: commentInput(text)) }
    }

    private func edit(_ studentId: String, _ part: GradePart, _ next: (inout GradeCell) -> Void) {
        guard !s.saving, !s.closed, !s.gone, !s.fromCache, let i = s.cells?.firstIndex(where: { $0.id == studentId }), s.cells?[i].row.editable == true else { return }
        change {
            next(&$0.cells![i])
            // Sửa lại ô vừa lệch thì lựa chọn cũ không còn đúng.
            if let c = $0.conflicts.firstIndex(where: { $0.studentId == studentId }) { $0.conflicts[c].choices[part] = nil }
        }
    }

    func choose(_ studentId: String, _ part: GradePart, _ side: Side) {
        guard !s.saving, let i = s.conflicts.firstIndex(where: { $0.studentId == studentId }) else { return }
        change { $0.conflicts[i].choices[part] = side }
    }

    /// Về bảng điểm, giữ mọi ô và lựa chọn.
    func leaveConflicts() { change { $0.resolving = false } }

    /// Bỏ mọi thứ chưa lưu, kể cả lệnh chưa rõ. Gọi trước khi rời màn.
    func discard() {
        command = nil
        var clean = GradeEntryState(item: s.item)
        clean.cells = s.cells.map { $0.map { GradeCell(row: $0.row) } }
        (clean.loadedAt, clean.fromCache, clean.loading, clean.offline) = (s.loadedAt, s.fromCache, s.loading, s.offline)
        s = clean
        persist()
    }

    /// Form sửa đầu điểm vừa lưu.
    func itemSaved() { message = String(localized: "gradeForm.saved") }

    // MARK: Lưu

    /// Trả mã học sinh đầu tiên có ô sai (chưa gửi gì), không thì `nil` khi đã gửi xong.
    @discardableResult
    func save() async -> String? {
        guard s.canSave else { return nil }
        // Lớp đã khóa thì chỉ gửi lại lệnh chưa rõ, ô sai không sửa được nữa và không chặn.
        let closed = s.closed
        if !closed, let bad = s.rows.first(where: { $0.error(s.scale) != nil }) { return bad.id }
        if !s.resolving, hasQuestions(s.rows, s.conflicts) {
            change { $0.resolving = true }
            return nil
        }
        turn += 1
        change {
            $0.cells = resolved($0.rows, $0.conflicts)
            ($0.conflicts, $0.resolving, $0.left) = ([], false, [])
            ($0.saving, $0.loading) = (true, false)
            if !closed { $0.problem = nil }
        }
        await sendAll(closed: closed)
        if replayed { await refresh() }
        return nil
    }

    /// Lệnh chưa rõ trước, rồi phần đang sửa; `closed` thì chỉ lệnh chưa rõ.
    private func sendAll(closed: Bool) async {
        if let lost = command, lost.maybeSent, await !send(lost) { return }
        if let next = gradesBody(s.rows, scale: s.scale) {
            if closed { return change { $0.saving = false } }
            if tooBig(next) { return change { ($0.saving, $0.problem) = (false, .tooBig) } }
            // Nội dung như lần chưa gửi được thì dùng lại khóa.
            let again = command.flatMap { $0.body == next ? $0 : nil }
            if await !send(again ?? GradesCommand(key: UUID().uuidString.lowercased(), body: next)) { return }
        }
        command = nil
        if let done = s.savedSoFar { message = savedText(done, now: now(), timeZone) }
        change { ($0.saving, $0.scaleFrom, $0.savedSoFar) = (false, nil, nil) }
    }

    private func send(_ c: GradesCommand) async -> Bool {
        // Ghi trước khi gửi: app bị dừng giữa chừng thì lần này cũng là chưa rõ.
        command = c
        command?.maybeSent = true
        await persist().value
        let failure: SendFailure
        do {
            await accepted(c, try await source.putGrades(s.item.id, key: c.key, body: c.body))
            return true
        } catch {
            failure = SendFailure(error as? APIError ?? APIError(kind: .invalidResponse))
        }
        let e = failure.error
        if c.maybeSent || failure.maybeApplied, !settlesLostWrite(e) {
            change { ($0.saving, $0.unsure) = (false, true) }
            return false
        }
        // Máy chủ đã trả lời: lần bấm sau là lệnh mới. 401, 429 chưa tới lệnh nên giữ khóa.
        command = e.retryable ? c : nil
        change {
            ($0.saving, $0.unsure) = (false, false)
            refused(&$0, e)
        }
        return false
    }

    private func accepted(_ c: GradesCommand, _ answer: PutGradesResultDTO) async {
        command = nil
        // Gửi lại cùng khóa thì máy chủ phát lại nguyên câu trả lời của lần đầu.
        replayed = c.maybeSent
        let rows = replayed && seesSent(s.rows, c.body) ? s.rows.map(\.row) : answer.rows
        let done = SavedSoFar(students: Set(c.body.cells.map(\.studentId)), parents: answer.parentsToNotify, notifyAt: answer.notifyAt)
        change {
            $0.item = counted($0.item, rows)
            $0.cells = afterGradesSaved($0.rows, c.body, rows)
            if !replayed { $0.loadedAt = now() }
            $0.unsure = false
            $0.savedSoFar = $0.savedSoFar.map { $0 + done } ?? done
        }
        if !replayed { await store(GradebookDTO(item: s.item, rows: answer.rows)) }
    }

    private func refused(_ s: inout GradeEntryState, _ e: APIError) {
        let reason = e.code == "CONFLICT_STALE" ? e.reason : nil
        if e.kind != .http {
            s.problem = .network
        } else if e.status == 404 {
            s.gone = true
        } else if s.closed {
            return
        } else if e.code == readOnlyPlanLimit {
            s.problem = .readOnly
        } else if reason == "class_archived" {
            s.problem = .archived
        } else if reason == "scale_changed", let scale = newScale(e) {
            (s.scaleFrom, s.scale, s.item.scale) = (s.scale, scale, scale)
        } else if reason == "cells_stale" {
            let found = applyConflicts(s.rows, conflictsOf(e))
            // Không có gì để hỏi mà vẫn còn ô chưa lưu, hoặc câu trả lời rỗng, hỏng: phải nói là chưa lưu.
            if found.conflicts.isEmpty, found.left.isEmpty, found.cells == s.rows || found.cells.contains(where: \.dirty) { s.problem = .later }
            (s.cells, s.conflicts, s.resolving, s.left) = (found.cells, found.conflicts, !found.conflicts.isEmpty, found.left)
        } else {
            s.problem = .later
        }
    }
}
