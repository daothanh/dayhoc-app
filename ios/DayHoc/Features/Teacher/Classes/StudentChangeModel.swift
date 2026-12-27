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
    /// Lớp chuyển tới vừa lưu trữ, thành chỉ đọc hoặc đã có em: danh sách đã tải lại, phải chọn lại.
    case classChanged(String)
    case rejected(String)
}

/// [T07h] nghỉ hẳn, tạm nghỉ, rời lớp, [T07i] học lại và [T07d] chuyển lớp. Ngày, khoảng ngày, nợ và học phí dự kiến đều do server tính (`dryRun`);
/// nghỉ hẳn, rời lớp và chuyển lớp còn hỏi lại bằng số vừa tính lại. Máy còn điểm danh của em từ ngày hiệu lực thì phải gửi trước (C9).
/// Cùng ca kiểm thử với `StudentChangeViewModelTest` bên Android.
@Observable @MainActor
final class StudentChangeModel {
    let kind: ChangeKind
    /// Lớp muốn rời, khi rời lớp hoặc chuyển lớp.
    let enrollmentId: String?
    /// Hồ sơ vừa tải; `nil` = đang tải, trừ khi `loadFailed`.
    private(set) var profile: StudentProfileDTO?
    private(set) var loadFailed = false
    /// Lớp để học lại hoặc chuyển tới; `nil` = không phải chọn lớp (lệnh khác, và học lại từ tạm nghỉ).
    private(set) var classes: [ReturnClass]?
    private(set) var classId: String?
    /// Công tắc "Giữ giảm trừ" khi chuyển lớp; chỉ có nghĩa khi `asksDiscounts`.
    private(set) var keepDiscounts = true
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
    /// Bản xem trước của đúng `date`, `classId` và `keepDiscounts`.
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
    var leaving: StudentProfileEnrollmentDTO? { profile?.enrollments.first { $0.enrollmentId == enrollmentId } }
    var leavingName: String? { leaving?.className }
    /// Giảm trừ em đang có ở lớp sắp chuyển đi.
    var discounts: [FeeDiscountDTO] { kind == .transfer ? leaving?.feeOverride?.discounts ?? [] : [] }
    var asksDiscounts: Bool { !discounts.isEmpty && picked?.keepsDiscounts == true }
    var reasonRequired: Bool { kind == .leave }
    var reasonMissing: Bool { reasonRequired && (reason == nil || (reason == .other && reasonText.isBlank)) }
    var locked: Bool { saving || reloading || sending || result != nil }
    var dirty: Bool { datePicked || classId != nil || reason != nil || !reasonText.isBlank }
    var unsaved: Bool { dirty || unsure }
    /// Số xem trước đúng với ngày, lớp, giảm trừ đang chọn và không còn điểm danh chặn.
    var ready: Bool {
        guard let impact else { return false }
        return impact.effectiveOn == date && previewedClassId == classId && previewedKeepDiscounts == effectiveKeepDiscounts
            && !previewing && waiting.isEmpty && dateBlock == nil
    }
    var canSubmit: Bool { !locked && lockedClass == nil && (ready || overLimit) && problem != .readOnlyClass }

    /// Vượt gói nên server chưa trả ngày và học phí: nút vẫn bấm được để xem trước lại (P25).
    var overLimit: Bool { problem == .planLimit && impact == nil && !previewing }

    private var effectiveKeepDiscounts: Bool? { discounts.isEmpty ? nil : asksDiscounts && keepDiscounts }

    private let source: any ClassesDataSource
    private let attendance: any PendingAttendance
    private let studentId: String
    /// Hộp thoại chạm giới hạn gói.
    let gate: PlanGate
    /// 402 của lần xem trước gần nhất, để lấy số cho hộp thoại.
    @ObservationIgnored private var overLimitError: APIError?
    // shortcut: như Android, khóa chỉ sống theo form; đóng form hoặc tắt app thì tải lại hồ sơ.
    @ObservationIgnored private let keys = IdempotencyKeys()
    /// Lệnh đã gửi mà mất phản hồi: bấm lại đúng lệnh này thì gửi thẳng cùng khóa, không xem trước (xem trước sẽ thấy "đã đổi").
    /// `form` theo học phí tải muộn, còn `sent` giữ nguyên để gửi lại cùng khóa.
    @ObservationIgnored private var lost: (sent: StudentChangeRequest, form: StudentChangeRequest)?
    /// Xem trước vừa bị từ chối và đã tự tải lại hoặc tính lại: bị lần nữa thì dừng, chờ "Thử lại", không lặp mãi.
    @ObservationIgnored private var reloaded = false
    private var previewedClassId: String?
    private var previewedKeepDiscounts: Bool?
    /// Tải hồ sơ hoặc xem trước; lần mới hủy lần cũ nên kết quả muộn không ghi đè.
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var feeTasks: [Task<Void, Never>] = []

    /// Lý do 409 nói về lớp chuyển tới.
    private static let targetChanged: Set<String> = ["already_in_class", "class_archived"]

    init(source: any ClassesDataSource, attendance: any PendingAttendance, plan: PlanClient, studentId: String, kind: ChangeKind, enrollmentId: String? = nil) {
        self.source = source
        self.attendance = attendance
        self.studentId = studentId
        self.kind = kind
        self.enrollmentId = enrollmentId
        gate = PlanGate(client: plan)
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

    func cancelWork() {
        task?.cancel()
        feeTasks.forEach { $0.cancel() }
        feeTasks = []
    }

    func awaitFees() async {
        for t in feeTasks { await t.value }
    }

    func load() async {
        guard !locked, !Task.isCancelled else { return }
        impact = nil
        await replace { [self] in await loadProfile(problem: nil) }
    }

    private func loadProfile(problem: ChangeProblem?) async {
        loadFailed = false
        previewing = false
        do {
            try await reload(problem: problem)
        } catch {
            if Task.isCancelled || gone(error) { return }
            profile = nil
            loadFailed = true
        }
    }

    /// Lệnh không còn hợp với hồ sơ vừa tải thì về T07 kèm câu báo.
    private func reload(problem: ChangeProblem?) async throws {
        let p = try await source.studentProfile(studentId)
        try Task.checkCancellation()
        guard changeAllowed(p, kind, enrollmentId) else {
            // Lần gửi mất phản hồi có thể chính là thay đổi này: chỉ tải lại, T07 cho biết.
            result = lost != nil ? .unknown : .done(String(localized: "change.conflict \(p.fullName)"))
            return
        }
        var classes: [ReturnClass]?
        var lockedClass: String?
        if kind == .transfer {
            let studying = currentEnrollments(p)
            let leaving = studying.first { $0.enrollmentId == enrollmentId }?.classId
            classes = returnClasses(
                try await source.list(status: "active").items,
                past: studiedClasses(p),
                leaving: leaving,
                studying: Set(studying.compactMap(\.classId))
            )
            try Task.checkCancellation()
        } else if kind == .return {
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
        let classChanged = if case .classChanged = problem { true } else { false }
        if classChanged || classes?.contains(where: { $0.id == classId && $0.open }) != true { classId = nil }
        impact = nil
        dateBlock = nil
        previewFailed = false
        self.problem = problem
        feeTasks.forEach { $0.cancel() }
        feeTasks = (classes ?? []).filter(\.open).map { loadFee($0.id) }
        await preview(date, fallback: true)
    }

    /// Học phí của lớp chỉ để giáo viên dễ chọn: lỗi thì hàng đó không ghi.
    private func loadFee(_ id: String) -> Task<Void, Never> {
        Task {
            guard !Task.isCancelled, let detail = try? await source.get(id), !Task.isCancelled,
                  let i = classes?.firstIndex(where: { $0.id == id }) else { return }
            // Lỗi 422 đã báo lớp này chưa có học phí, hoặc đang gửi chính lớp này: bỏ kết quả cũ.
            if classes?[i].noFee == true || (saving && classId == id) { return }
            let before = request(date, dryRun: false)
            let wasReady = ready
            classes?[i].detail = detail
            classes?[i].noFee = detail.feeType == nil
            let after = request(date, dryRun: false)
            if before == after { return }
            if let lost, lost.form == before {
                self.lost = (lost.sent, after)
                // Nút vẫn bấm được để gửi lại đúng lệnh cũ.
                if wasReady { previewedKeepDiscounts = effectiveKeepDiscounts }
            } else if !sending {
                confirming = false
                impact = nil
                await start { [self] in await preview(date, fallback: true) }.value
            }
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
        return StudentChangeRequest(
            kind: kind,
            effectiveOn: date,
            reason: dryRun ? nil : why,
            enrollmentId: enrollmentId,
            classId: kind == .return ? classId : nil,
            toClassId: kind == .transfer ? classId : nil,
            keepDiscounts: effectiveKeepDiscounts,
            dryRun: dryRun
        )
    }

    /// Hỏi server cho `on` (`nil` = ngày mặc định). `fallback`: ngày không hợp lệ thì về mặc định. Chạy trong `task`.
    private func preview(_ on: String?, fallback: Bool = false) async {
        if classes != nil, classId == nil { return }
        let targetClass = classId
        let targetKeep = effectiveKeepDiscounts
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
            previewedKeepDiscounts = targetKeep
            impact = fresh
            if problem == .planLimit { problem = nil }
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
        gate.edited()
        impact = nil
        waiting = []
        date = day
        datePicked = true
        problem = nil
        return start { [self] in await preview(day) }
    }

    @discardableResult
    func pickClass(_ id: String) -> Task<Void, Never>? {
        guard !locked, !confirming, classId != id, classes?.contains(where: { $0.id == id && $0.open }) == true else { return nil }
        gate.edited()
        impact = nil
        waiting = []
        classId = id
        problem = nil
        return start { [self] in await preview(date, fallback: true) }
    }

    @discardableResult
    func setKeepDiscounts(_ keep: Bool) -> Task<Void, Never>? {
        guard !locked, !confirming, asksDiscounts, keepDiscounts != keep else { return nil }
        impact = nil
        waiting = []
        keepDiscounts = keep
        problem = nil
        return start { [self] in await preview(date) }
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
        let before = request(on, dryRun: true)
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
            // Học phí lớp đích về trong lúc gửi có thể đổi khoảng ngày.
            if left.isEmpty { await preview(on, fallback: request(on, dryRun: true) != before) }
        }
    }

    /// Nút chính. Nghỉ hẳn, rời lớp, chuyển lớp: tính lại rồi mở hộp xác nhận; tạm nghỉ, học lại: gửi luôn.
    func submit() async {
        guard canSubmit, !confirming, !gate.opening else { return }
        if overLimit {
            gate.edited()
            await start { [self] in await preview(date, fallback: true) }.value
            // Ngoài tác vụ xem trước: có Pro thì xem trước lại, lệnh mới hủy tác vụ cũ.
            if overLimit { await askPlan() }
            return
        }
        guard !reasonMissing else {
            showErrors = true
            return
        }
        let body = request(date, dryRun: false)
        if let lost, body == lost.form { return await send(lost.sent) }
        if kind == .pause || kind == .return { return await send(body) }
        await replace { [self] in
            await preview(date)
            if !Task.isCancelled, ready, !locked { confirming = true }
        }
    }

    /// Có Pro rồi chỉ xem trước lại: giáo viên chưa thấy ngày và học phí nên không tự lưu.
    private func askPlan() async {
        guard let e = overLimitError else { return }
        let saveNow = await gate.open(planLimit(e, kind: .returnPreview)) { [weak self] in await self?.retryPreview() }
        if saveNow { await retryPreview() }
    }

    /// "Xem lại".
    func dismissConfirm() { if !saving { confirming = false } }

    func confirm() async { if confirming, canSubmit { await send(request(date, dryRun: false)) } }

    private func remember(lost sent: StudentChangeRequest) { if lost?.sent != sent { lost = (sent, sent) } }

    private func send(_ body: StudentChangeRequest) async {
        let (name, className) = (name, kind == .transfer ? picked?.name : leavingName)
        gate.edited()
        saving = true
        problem = nil
        var posted = false
        do {
            // Lô vừa lưu trên máy sau lần xem trước vẫn phải gửi trước.
            if body != lost?.sent, let on = body.effectiveOn {
                let blocking = try await attendance.of(studentId).filter { $0.blocks(on) }
                if !blocking.isEmpty {
                    gate.paused()
                    saving = false
                    confirming = false
                    waiting = blocking
                    return
                }
            }
            try Task.checkCancellation()
            let (source, id) = (source, studentId)
            let impact = try await keys.run("change", body) { key in
                posted = true
                return try await gate.waiting { try await source.changeStudent(id, body, key: key) }
            }.impact
            // saved() luôn gọi để xóa trạng thái gói; câu "đã lưu lịch học lại" chỉ đúng với học lại.
            let pro = await gate.saved()
            saving = false
            confirming = false
            result = .done(pro && kind == .return ? String(localized: "plan.savedReturn") : doneText(kind, name, className: className, impact))
        } catch let e as APIError where posted {
            if isPlanLimit(e) {
                lost = nil
                let saveNow = await gate.open(planLimit(e, kind: .return)) { [weak self] in await self?.send(body) }
                saving = false
                confirming = false
                unsure = false
                if saveNow { await send(body) }
                return
            }
            await failed(e, saving: true, sent: body)
            gate.paused()
        } catch is CancellationError where posted {
            gate.paused()
            remember(lost: body)
            unsure = true
            saving = false
            confirming = false
            problem = .unsure
        } catch {
            gate.paused()
            saving = false
            confirming = false
            problem = .saveFailed
        }
    }

    private func reloadKeepingLock(problem: ChangeProblem, fromSave: Bool) async {
        let alreadyReloading = reloading
        reloading = true
        defer { reloading = alreadyReloading }
        if fromSave {
            await replace { [self] in await loadProfile(problem: problem) }
        } else {
            await loadProfile(problem: problem)
        }
    }

    private func failed(_ e: APIError, saving wasSaving: Bool, sent: StudentChangeRequest? = nil) async {
        if gone(e) { return }
        // 401 và 429 bị chặn trước khi tới lệnh: lần này chắc chắn chưa lưu.
        let blocked = e.status == 401 || e.status == 429
        let lostReply = wasSaving && e.retryable && !blocked
        if lostReply, let sent { remember(lost: sent) }
        let picked = kind == .transfer ? self.picked : nil
        if let picked, e.code == readOnlyPlanLimit || e.reason.map(Self.targetChanged.contains) == true {
            // Server trả lời rõ là không nhận: lệnh trước cũng không vào.
            if wasSaving { lost = nil }
            saving = false
            confirming = false
            impact = nil
            unsure = lost != nil
            await reloadKeepingLock(problem: .classChanged(picked.name), fromSave: wasSaving)
            return
        }
        if let picked, e.status == 422, e.fieldErrors["keepDiscounts"] != nil, wasSaving || !reloaded {
            if wasSaving { lost = nil } else { reloaded = true }
            saving = false
            confirming = false
            impact = nil
            unsure = lost != nil
            if let i = classes?.firstIndex(where: { $0.id == picked.id }) {
                classes?[i].noFee = true
            }
            if wasSaving, let msg = e.firstFieldError {
                problem = .rejected(msg)
            }
            if wasSaving {
                let alreadyReloading = reloading
                reloading = true
                defer { reloading = alreadyReloading }
                await replace { [self] in await preview(date) }
            } else {
                await preview(date)
            }
            return
        }
        if e.code == "CONFLICT_STALE", wasSaving || !reloaded {
            if wasSaving {
                lost = nil
                unsure = false
            }
            if !wasSaving { reloaded = true }
            saving = false
            confirming = false
            impact = nil
            await reloadKeepingLock(problem: .conflict, fromSave: wasSaving)
            return
        }
        // Server trả lời rõ là không nhận: lệnh trước cũng không vào.
        if wasSaving, !lostReply, !blocked { lost = nil }
        let block = dateBlockOf(e)
        if isPlanLimit(e) { overLimitError = e }
        let limited = e.code == "PLAN_LIMIT_EXCEEDED" || e.code == readOnlyPlanLimit
        saving = false
        previewing = false
        // Hộp xác nhận không có chỗ nêu lỗi: đóng lại, lỗi nằm ngay trên nút.
        confirming = false
        unsure = lost != nil
        let problem: ChangeProblem? = if block != nil {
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
        // Vừa bật Pro rồi tự lưu mà hỏng: dòng báo của gói nói cả hai việc.
        let reason: String = if case .rejected(let message)? = problem { message } else { String(localized: "feeOverride.saveFailed") }
        let noted = wasSaving && block == nil && problem != .readOnlyClass && gate.failed(e, reason: reason)
        self.problem = noted ? nil : problem
        previewFailed = !wasSaving && block == nil && !limited
        dateBlock = block
        if let block {
            impact = nil
            earliestOn = block.earliestOn
            latestOn = block.latestOn ?? latestOn
        }
    }
}
