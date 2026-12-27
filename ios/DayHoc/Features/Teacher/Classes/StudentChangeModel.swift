import Foundation
import Observation

enum ChangeProblem: Equatable {
    case saveFailed
    /// Mất phản hồi: bấm lại thì gửi lại cùng khóa.
    case unsure
    case rateLimited
    /// Máy khác vừa đổi hồ sơ; form đã tải lại, lệnh vẫn còn hợp.
    case conflict
    /// Học lại vượt số học sinh của gói.
    case planLimit
    /// Lớp định học lại vừa thành chỉ đọc.
    case readOnlyClass
    case rejected(String)
}

/// [T07h] nghỉ hẳn, tạm nghỉ, rời lớp và [T07i] học lại. Ngày, khoảng ngày, nợ và học phí dự kiến đều do server tính (`dryRun`);
/// nghỉ hẳn và rời lớp còn hỏi lại bằng số vừa tính lại. Máy còn điểm danh của em từ ngày hiệu lực thì phải gửi trước (C9).
/// Cùng ca kiểm thử với `StudentChangeViewModelTest` bên Android.
@Observable @MainActor
final class StudentChangeModel {
    let kind: ChangeKind
    /// Lớp muốn rời.
    let enrollmentId: String?
    /// Hồ sơ vừa tải; `nil` = đang tải, trừ khi `loadFailed`.
    private(set) var profile: StudentProfileDTO?
    private(set) var loadFailed = false
    /// Lớp để học lại; `nil` = không phải chọn lớp (mọi lệnh khác, và học lại từ tạm nghỉ).
    private(set) var classes: [ReturnClass]?
    private(set) var classId: String?
    /// Đang tạm nghỉ mà lớp giữ chỗ chỉ đọc: chưa học lại được.
    private(set) var lockedClass: String?
    /// Ngày đang chọn `yyyy-MM-dd`; `nil` = chưa có ngày mặc định của server.
    private(set) var date: String?
    /// Giáo viên đã tự chọn ngày.
    private(set) var datePicked = false
    private(set) var earliestOn: String?
    private(set) var latestOn: String?
    private(set) var dateBlock: DateBlock?
    /// Đổi lớp làm ngày đang chọn hết hợp lệ nên về mặc định.
    private(set) var dateMoved = false
    private(set) var previewing = false
    private(set) var previewFailed = false
    /// Bản xem trước của đúng `date` và `classId`.
    private(set) var impact: StudentChangeImpactDTO?
    private(set) var reason: LeaveReason?
    private(set) var reasonText = ""
    private(set) var showErrors = false
    /// Điểm danh có em còn trên máy, từ `date` trở đi: phải gửi trước.
    private(set) var waiting: [WaitingSession] = []
    /// Ngày các buổi cũ hơn `date` mà chưa gửi được.
    private(set) var missing: [String] = []
    private(set) var sending = false
    private(set) var sendFailed = false
    /// Hộp xác nhận đang mở.
    private(set) var confirming = false
    private(set) var saving = false
    private var reloading = false
    /// Có lần gửi mất phản hồi: lệnh có thể đã vào server.
    private(set) var unsure = false
    private(set) var problem: ChangeProblem?
    private(set) var result: EditResult?

    var name: String { profile?.fullName ?? "" }
    var picked: ReturnClass? { classes?.first { $0.id == classId } }
    var leavingName: String? { profile?.enrollments.first { $0.enrollmentId == enrollmentId }?.className }
    var reasonRequired: Bool { kind == .leave }
    var reasonMissing: Bool { reasonRequired && (reason == nil || (reason == .other && reasonText.isBlank)) }
    var locked: Bool { saving || reloading || sending || result != nil }
    var dirty: Bool { datePicked || classId != nil || reason != nil || !reasonText.isBlank }
    var unsaved: Bool { dirty || unsure }
    /// Số xem trước đúng với ngày đang chọn và không còn điểm danh chặn.
    var ready: Bool {
        guard let impact else { return false }
        return impact.effectiveOn == date && previewedClassId == classId && !previewing && waiting.isEmpty && dateBlock == nil
    }
    var canSubmit: Bool { !locked && lockedClass == nil && ready && problem != .planLimit && problem != .readOnlyClass }

    private let source: any ClassesDataSource
    private let attendance: any PendingAttendance
    private let studentId: String
    // shortcut: như Android, khóa chỉ sống theo form; đóng form hoặc tắt app thì tải lại hồ sơ.
    @ObservationIgnored private let keys = IdempotencyKeys()
    /// Lệnh đã gửi mà mất phản hồi: bấm lại đúng lệnh này thì gửi thẳng cùng khóa, không xem trước (xem trước sẽ thấy "đã đổi").
    @ObservationIgnored private var lost: StudentChangeRequest?
    /// Xem trước vừa bị 409 và đã tải lại hồ sơ: bị lần nữa thì dừng, chờ "Thử lại", không lặp mãi.
    @ObservationIgnored private var reloaded = false
    private var previewedClassId: String?
    /// Tải hồ sơ hoặc xem trước; lần mới hủy lần cũ nên kết quả muộn không ghi đè.
    @ObservationIgnored private var task: Task<Void, Never>?

    init(source: any ClassesDataSource, attendance: any PendingAttendance, studentId: String, kind: ChangeKind, enrollmentId: String? = nil) {
        self.source = source
        self.attendance = attendance
        self.studentId = studentId
        self.kind = kind
        self.enrollmentId = enrollmentId
    }

    private func start(_ work: @escaping @MainActor () async -> Void) -> Task<Void, Never> {
        task?.cancel()
        let t = Task {
            guard !Task.isCancelled else { return }
            await work()
        }
        task = t
        return t
    }

    private func replace(_ work: @escaping @MainActor () async -> Void) async {
        guard !Task.isCancelled else { return }
        let t = start(work)
        await withTaskCancellationHandler { await t.value } onCancel: { t.cancel() }
    }

    func cancelWork() { task?.cancel() }

    func load() async {
        guard !locked, !Task.isCancelled else { return }
        impact = nil
        await replace { [self] in await loadProfile(conflict: false) }
    }

    private func loadProfile(conflict: Bool) async {
        loadFailed = false
        previewing = false
        do {
            try await reload(conflict: conflict)
        } catch {
            if Task.isCancelled || gone(error) { return }
            profile = nil
            loadFailed = true
        }
    }

    /// Lệnh không còn hợp với hồ sơ vừa tải thì về T07 kèm câu báo.
    private func reload(conflict: Bool) async throws {
        let p = try await source.studentProfile(studentId)
        try Task.checkCancellation()
        guard changeAllowed(p, kind, enrollmentId) else {
            // Lần gửi mất phản hồi có thể chính là thay đổi này: chỉ tải lại, T07 cho biết.
            result = lost != nil ? .unknown : .done(String(localized: "change.conflict \(p.fullName)"))
            return
        }
        var classes: [ReturnClass]?
        var lockedClass: String?
        if kind == .return {
            if p.status == "left" {
                classes = returnClasses(try await source.list(status: "active").items, past: p.pastEnrollments ?? [])
            } else {
                // Không tải được danh sách lớp thì thôi: server vẫn từ chối khi có lớp chỉ đọc.
                let readOnly = Set((try? await source.list(status: "active").items.filter(\.readOnly).map(\.id)) ?? [])
                let names = currentEnrollments(p).filter { $0.classId.map(readOnly.contains) == true }.map(\.className)
                lockedClass = names.isEmpty ? nil : names.joined(separator: ", ")
            }
            try Task.checkCancellation()
        }
        profile = p
        self.classes = classes
        self.lockedClass = lockedClass
        if classes?.contains(where: { $0.id == classId && !$0.readOnly }) != true { classId = nil }
        impact = nil
        dateBlock = nil
        previewFailed = false
        problem = conflict ? .conflict : nil
        for c in classes ?? [] where !c.readOnly { loadFee(c.id) }
        await preview(date, fallback: true)
    }

    /// Học phí của lớp chỉ để giáo viên dễ chọn: lỗi thì hàng đó không ghi.
    private func loadFee(_ id: String) {
        Task {
            guard let detail = try? await source.get(id), let i = classes?.firstIndex(where: { $0.id == id }) else { return }
            classes?[i].detail = detail
        }
    }

    private func gone(_ error: any Error) -> Bool {
        guard (error as? APIError)?.status == 404 else { return false }
        saving = false
        confirming = false
        previewing = false
        result = .unknown
        return true
    }

    private func request(_ date: String?, dryRun: Bool) -> StudentChangeRequest {
        let typed = reasonText.trimmingCharacters(in: .whitespacesAndNewlines)
        let why = reasonRequired && reason != nil && reason != .other ? reason?.label : typed.isEmpty ? nil : typed
        return StudentChangeRequest(kind: kind, effectiveOn: date, reason: dryRun ? nil : why, enrollmentId: enrollmentId, classId: classId, dryRun: dryRun)
    }

    /// Hỏi server cho `on` (`nil` = ngày mặc định). `fallback`: ngày không hợp lệ thì về mặc định. Chạy trong `task`.
    private func preview(_ on: String?, fallback: Bool = false) async {
        if classes != nil, classId == nil { return }
        let targetClass = classId
        previewing = true
        previewFailed = false
        impact = nil
        dateBlock = nil
        dateMoved = false
        waiting = []
        missing = []
        sendFailed = false
        do {
            var moved = false
            var fresh: StudentChangeImpactDTO
            do {
                fresh = try await dryRun(on)
            } catch let e as APIError where fallback && on != nil && dateBlockOf(e) != nil {
                moved = true
                fresh = try await dryRun(nil)
            }
            let day = fresh.effectiveOn
            date = day
            earliestOn = fresh.earliestOn
            latestOn = fresh.latestOn
            dateMoved = moved
            var left = try await attendance.of(studentId)
            // Buổi cũ hơn ngày hiệu lực: tự gửi rồi tính lại, vì số của tháng gồm cả buổi đó.
            if left.contains(where: { !$0.blocks(day) && !$0.planLimited }) {
                try Task.checkCancellation()
                try await attendance.send()
                let after = try await attendance.of(studentId)
                if after != left {
                    left = after
                    fresh = try await dryRun(day)
                }
            }
            try Task.checkCancellation()
            reloaded = false
            previewing = false
            previewedClassId = targetClass
            impact = fresh
            earliestOn = fresh.earliestOn
            latestOn = fresh.latestOn
            waiting = left.filter { $0.blocks(day) }
            missing = left.filter { !$0.blocks(day) }.compactMap(\.date)
            // Chưa chọn được ngày nào.
            if let earliest = fresh.earliestOn, earliest > fresh.latestOn { dateBlock = DateBlock(earliestOn: earliest, latestOn: fresh.latestOn) }
        } catch {
            if Task.isCancelled { return }
            if let e = error as? APIError { return await failed(e, saving: false) }
            // Outbox không đọc được: không biết còn điểm danh của em không nên không cho tiếp.
            previewing = false
            previewFailed = true
        }
    }

    private func dryRun(_ date: String?) async throws -> StudentChangeImpactDTO {
        try Task.checkCancellation()
        let impact = try await source.changeStudent(studentId, request(date, dryRun: true), key: nil).impact
        try Task.checkCancellation()
        return impact
    }

    func retryPreview() async {
        guard !locked else { return }
        reloaded = false
        await replace { [self] in await preview(date) }
    }

    @discardableResult
    func setDate(_ day: String) -> Task<Void, Never>? {
        guard !locked, !confirming, day != date else { return nil }
        impact = nil
        waiting = []
        date = day
        datePicked = true
        problem = nil
        return start { [self] in await preview(day) }
    }

    @discardableResult
    func pickClass(_ id: String) -> Task<Void, Never>? {
        guard !locked, !confirming, classId != id, classes?.contains(where: { $0.id == id && !$0.readOnly }) == true else { return nil }
        impact = nil
        waiting = []
        classId = id
        problem = nil
        return start { [self] in await preview(date, fallback: true) }
    }

    func setReason(_ r: LeaveReason) { if !locked { reason = r } }

    func setReasonText(_ text: String) { if !locked { reasonText = String(text.prefix(changeReasonMax)) } }

    /// "Gửi ngay".
    func sendWaiting() async { await clearWaiting { [attendance] _ in try await attendance.send() } }

    /// "Bỏ điểm danh này" đã xác nhận: chỉ bỏ lô bị từ chối vì vượt gói.
    func discardWaiting() async { await clearWaiting { [attendance] in try await attendance.discard($0) } }

    private func clearWaiting(_ act: @escaping @Sendable (Set<String>) async throws -> Void) async {
        guard let on = date, !locked, !waiting.isEmpty else { return }
        sending = true
        sendFailed = false
        await replace { [self] in
            var left = waiting
            do {
                try await act(Set(waiting.map(\.sessionId)))
                left = try await attendance.of(studentId).filter { $0.blocks(on) }
            } catch {}
            if Task.isCancelled { return }
            sending = false
            waiting = left
            sendFailed = !left.isEmpty
            if left.isEmpty { await preview(on) }
        }
    }

    /// Nút chính. Nghỉ hẳn, rời lớp: tính lại rồi mở hộp xác nhận; tạm nghỉ, học lại: gửi luôn.
    func submit() async {
        guard canSubmit else { return }
        guard !reasonMissing else {
            showErrors = true
            return
        }
        let body = request(date, dryRun: false)
        if body == lost || (kind != .leave && kind != .leaveClass) { return await send(body) }
        await replace { [self] in
            await preview(date)
            if !Task.isCancelled, ready, !locked { confirming = true }
        }
    }

    /// "Xem lại".
    func dismissConfirm() { if !saving { confirming = false } }

    func confirm() async { if confirming, canSubmit { await send(request(date, dryRun: false)) } }

    private func send(_ body: StudentChangeRequest) async {
        let (name, className) = (name, leavingName)
        saving = true
        problem = nil
        var posted = false
        do {
            // Lô vừa lưu trên máy sau lần xem trước vẫn phải gửi trước.
            if body != lost, let on = body.effectiveOn {
                let blocking = try await attendance.of(studentId).filter { $0.blocks(on) }
                if !blocking.isEmpty {
                    saving = false
                    confirming = false
                    waiting = blocking
                    return
                }
            }
            try Task.checkCancellation()
            let (source, id) = (source, studentId)
            let impact = try await keys.run("change", body) {
                posted = true
                return try await source.changeStudent(id, body, key: $0)
            }.impact
            saving = false
            confirming = false
            result = .done(doneText(kind, name, className: className, impact))
        } catch let e as APIError where posted {
            await failed(e, saving: true, sent: body)
        } catch is CancellationError where posted {
            lost = body
            unsure = true
            saving = false
            confirming = false
            problem = .unsure
        } catch {
            saving = false
            confirming = false
            problem = .saveFailed
        }
    }

    private func failed(_ e: APIError, saving wasSaving: Bool, sent: StudentChangeRequest? = nil) async {
        if gone(e) { return }
        // 401 và 429 bị chặn trước khi tới lệnh: lần này chắc chắn chưa lưu.
        let blocked = e.status == 401 || e.status == 429
        let lostReply = wasSaving && e.retryable && !blocked
        if lostReply { lost = sent }
        if e.code == "CONFLICT_STALE", wasSaving || !reloaded {
            if wasSaving {
                lost = nil
                unsure = false
            }
            if !wasSaving { reloaded = true }
            saving = false
            confirming = false
            impact = nil
            let alreadyReloading = reloading
            reloading = true
            defer { reloading = alreadyReloading }
            if wasSaving {
                await replace { [self] in await loadProfile(conflict: true) }
            } else {
                await loadProfile(conflict: true)
            }
            return
        }
        // Server trả lời rõ là không nhận: lệnh trước cũng không vào.
        if wasSaving, !lostReply, !blocked { lost = nil }
        let block = dateBlockOf(e)
        let limited = e.code == "PLAN_LIMIT_EXCEEDED" || e.code == readOnlyPlanLimit
        saving = false
        previewing = false
        // Hộp xác nhận không có chỗ nêu lỗi: đóng lại, lỗi nằm ngay trên nút.
        confirming = false
        unsure = lost != nil
        problem = if block != nil {
            nil
        } else if limited {
            e.code == readOnlyPlanLimit ? .readOnlyClass : .planLimit
        } else if e.status == 429 {
            .rateLimited
        } else if !wasSaving {
            nil
        } else if lostReply {
            .unsure
        } else {
            (e.status == 422 ? e.firstFieldError : nil).map(ChangeProblem.rejected) ?? .saveFailed
        }
        previewFailed = !wasSaving && block == nil && !limited
        dateBlock = block
        if let block {
            impact = nil
            earliestOn = block.earliestOn
            latestOn = block.latestOn ?? latestOn
        }
    }
}
