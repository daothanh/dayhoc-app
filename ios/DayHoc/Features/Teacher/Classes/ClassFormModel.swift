import Foundation
import Observation

/// Kết quả đóng màn: danh sách lớp báo một lần. `createdWithPro`: vừa bật dùng thử vì vượt gói. `archived` đến từ tab Cài đặt của chi tiết lớp.
enum ClassFormDone: Equatable, Sendable { case created, createdWithPro, saved, archived }

/// Vừa tạo lớp và đã trả lời hộp Thông tư 29: vào lớp đó, `edit` thì mở luôn J02. `pro`: vừa bật dùng thử vì vượt gói.
struct CreatedClass: Equatable, Sendable {
    let id: String
    let edit: Bool
    var pro = false
}

/// [T06c] Tạo và sửa lớp. Tạo: `POST /classes` (id do app sinh) → `PUT schedule-rules` → `PATCH` học phí.
/// Sửa: mỗi màn `ClassSection` chỉ sửa được khối của nó nên chỉ khối đó có thể khác bản đã lưu và được gửi
/// (thông tin: `PATCH` `infoPatch`, lịch: `PUT schedule-rules`, học phí: `PATCH` `feePatch`); lỗi ở khối khác không chặn lưu.
/// Bước nào thành công thì ghi nhận; lỗi giữa chừng, bấm lưu lần nữa chạy tiếp từ bước lỗi, không tạo trùng.
/// Sửa lịch và học phí chạy thử trước (`dryRun`): có tác động thì dừng ở sheet J04/J06, "Lưu …" mới gửi thật
/// (`confirmSchedule`, `confirmFee`); không có tác động thì lưu thẳng.
/// Cùng ca kiểm thử với `ClassFormViewModelTest` bên Android.
@Observable @MainActor
final class ClassFormModel {
    var fields = ClassFields() {
        didSet { if oldValue != fields { gate.edited() } }
    }
    /// Sửa lớp: đang tải lớp từ server.
    private(set) var loading: Bool
    private(set) var loadFailed = false
    /// Đã bấm lưu một lần: từ đó hiện lỗi theo trường.
    private(set) var showErrors = false
    private(set) var saving = false
    /// Thông báo một lần (toast); màn nhận rồi xóa.
    var message: String?
    private(set) var done: ClassFormDone?
    /// Vừa tạo lớp và đã trả lời hộp Thông tư 29: vào lớp đó, `CreatedClass.edit` thì mở luôn J02.
    private(set) var created: CreatedClass?
    /// Lớp đang mở khác, để cảnh báo trùng giờ.
    private(set) var others: [ClassListItemDTO] = []
    /// Lớp đã có buổi điểm danh: khóa ngày bắt đầu (J02, `firstAttendedOn` hoặc 409 `CLASS_HAS_ATTENDANCE`).
    private(set) var startLocked = false
    /// Sheet J04: tác động của lịch mới (chạy thử), chờ "Lưu lịch mới".
    private(set) var schedulePreview: ScheduleImpactDTO?
    /// Sheet J06: học phí cũ → mới (chạy thử), chờ "Lưu học phí mới".
    private(set) var feePreview: FeeChangeDTO?
    /// J06: bỏ giá riêng của học sinh (`feeOverrides = clear`); mặc định giữ, đặt lại mỗi lần chạy thử.
    var clearOverrides = false

    /// `nil` = tạo lớp mới.
    let classId: String?
    /// Màn sửa đang mở; `nil` = form đủ ba khối (tạo lớp).
    let section: ClassSection?
    var editing: Bool { classId != nil }
    var errors: [FormError] { showErrors ? formErrors(fields, section: section) : [] }

    private let source: any ClassesDataSource
    private let today: () -> Date
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var nextRowKey = 0
    @ObservationIgnored private var started = false
    /// Bản đã lưu trên server; so với form để biết phần nào cần gửi. `nil` khi tạo mà lớp chưa tồn tại.
    @ObservationIgnored private var saved: ClassFields?
    @ObservationIgnored private var id: String?
    @ObservationIgnored private var draftId: String?
    /// Cảnh báo Thông tư 29 lấy từ lần tạo/sửa gần nhất.
    @ObservationIgnored private var warnings: [ClassWarningDTO] = []
    /// Form lúc mới mở (tạo: điền sẵn; sửa: bản tải về). Khác bản này thì đóng màn phải hỏi (Figma J07).
    private var initial: ClassFields?
    /// Body giáo viên đã xác nhận ở sheet: lần lưu tiếp với đúng body này không chạy thử lại.
    @ObservationIgnored private var confirmedRules: [RuleDTO]?
    @ObservationIgnored private var confirmedFee: JSONBody?

    var dirty: Bool { initial.map { $0 != fields } ?? false }

    /// Thông tư 29 (V16): hỏi sau khi lớp, lịch và học phí đã lưu xong.
    let warning: WarningAsk

    /// Tạo lớp vượt gói.
    let gate: PlanGate

    init(source: any ClassesDataSource, plan: PlanClient, classId: String?, section: ClassSection? = nil, today: @escaping () -> Date = { .now }) {
        self.source = source
        self.classId = classId
        self.section = section
        self.today = today
        gate = PlanGate(client: plan)
        id = classId
        loading = classId != nil
        warning = WarningAsk { [source] classId, key, body in
            try await source.acknowledgeWarning(classId, key: key, body: body)
        }
    }

    func setAmount(_ v: String) { fields.amount = amountInput(v, old: fields.amount, max: classFeeMax) }

    /// Lần đầu hiện màn: điền sẵn form tạo hoặc tải lớp cần sửa, và tải lớp đang mở khác.
    func start() async {
        guard !started else { return }
        started = true
        if classId == nil {
            fields = ClassFields(startDate: Calendar(identifier: .gregorian).startOfDay(for: today()), rows: [newRow(weekday: nil)])
            initial = fields
        }
        async let list: Void = loadOthers()
        if classId != nil { await load() }
        await list
    }

    func load() async {
        guard let classId else { return }
        loading = true
        loadFailed = false
        do {
            let d = try await source.get(classId)
            let f = fieldsOf(d) { [self] in nextKey() }
            saved = f
            fields = f
            initial = f
            startLocked = d.firstAttendedOn != nil
            loading = false
        } catch {
            loading = false
            loadFailed = true
        }
    }

    /// Không có danh sách thì chỉ mất cảnh báo trùng giờ.
    private func loadOthers() async {
        if let page = try? await source.list(status: "active") { others = page.items }
    }

    private func nextKey() -> Int {
        nextRowKey += 1
        return nextRowKey
    }

    private func newRow(weekday: Int?, start: String = "17:30", duration: Int = 90) -> ScheduleRow {
        ScheduleRow(id: nextKey(), weekday: weekday, start: start, duration: duration)
    }

    func updateRow(_ index: Int, _ row: ScheduleRow) {
        if fields.rows.indices.contains(index) { fields.rows[index] = row }
    }

    /// Figma: hàng mới chép giờ và thời lượng của hàng cuối, thứ để trống.
    func addRow() {
        guard fields.rows.count < OnboardingModel.maxRules else { return }
        let last = fields.rows.last
        fields.rows.append(newRow(weekday: nil, start: last?.start ?? "17:30", duration: last?.duration ?? 90))
    }

    func removeRow(_ rowId: Int) { fields.rows.removeAll { $0.id == rowId } }

    /// Đóng sheet J04/J06 mà không lưu.
    func dismissPreview() {
        schedulePreview = nil
        feePreview = nil
    }

    /// "Lưu lịch mới" (J04): gửi thật đúng lịch vừa xem trước.
    func confirmSchedule() async {
        confirmedRules = rulesOf(fields)
        schedulePreview = nil
        await save()
    }

    /// "Lưu học phí mới" (J06): gửi thật kèm lựa chọn giá riêng.
    func confirmFee() async {
        confirmedFee = saved.flatMap { feePatch(old: $0, new: fields) }
        feePreview = nil
        await save()
    }

    /// Trả `false` khi form còn lỗi (màn cuộn tới lỗi đầu tiên).
    @discardableResult
    func save() async -> Bool {
        if saving || loading { return true }
        showErrors = true
        let f = fields
        if !formErrors(f, section: section).isEmpty { return false }
        gate.edited()
        saving = true
        do {
            let base: ClassFields
            if let s = saved { base = s } else { base = try await createClass(f) }
            guard let cid = id else { throw APIError(kind: .invalidResponse) }
            let source = source
            if let body = infoPatch(old: base, new: f) {
                let updated = try await keys.run("info", body) { key in try await gate.waiting { try await source.update(cid, body, key: key) } }
                warnings = updated.warnings
                var s = base
                s.name = f.name
                s.subject = f.subject
                s.grade = f.grade
                s.online = f.online
                s.location = f.location
                s.capacity = f.capacity
                s.startDate = f.startDate
                s.endDate = f.endDate
                saved = s
            }
            let rules = rulesOf(f)
            if let current = saved, rules != rulesOf(current) {
                if editing && rules != confirmedRules {
                    // Chạy thử không cần Idempotency-Key; lần thật dưới dùng khóa riêng của "rules".
                    let impact = try await source.putRules(cid, RulesRequest(rules: rules, dryRun: true), key: nil).impact
                    if let impact, impact.changesAnything {
                        saving = false
                        schedulePreview = impact
                        return true
                    }
                }
                _ = try await keys.run("rules", rules) { key in
                    try await gate.waiting { try await source.putRules(cid, RulesRequest(rules: rules), key: key) }
                }
                var withRows = current
                withRows.rows = f.rows
                saved = withRows
            }
            if let current = saved, let body = feePatch(old: current, new: f) {
                if editing && body != confirmedFee {
                    var dry = body
                    dry.fields["dryRun"] = .bool(true)
                    if let change = try await source.update(cid, dry, key: nil).feeChange {
                        saving = false
                        clearOverrides = false
                        feePreview = change
                        return true
                    }
                }
                var real = body
                if clearOverrides && body == confirmedFee { real.fields["feeOverrides"] = .string("clear") }
                _ = try await keys.run("fee", real) { key in try await gate.waiting { try await source.update(cid, real, key: key) } }
                saved = f
            }
            let pro = await gate.saved()
            if !editing && needsAcknowledge(warnings) {
                saving = false
                warning.ask(WarningPrompt(classId: cid, className: f.name.trimmingCharacters(in: .whitespaces), created: true)) { [weak self] answer in
                    self?.created = CreatedClass(id: cid, edit: answer == .edit, pro: pro)
                }
                return true
            }
            saving = false
            done = editing ? .saved : (pro ? .createdWithPro : .created)
        } catch {
            let e = error as? APIError
            if !editing, let e, isPlanLimit(e) {
                let saveNow = await gate.open(planLimit(e, kind: .class)) { [weak self] in await self?.save() }
                saving = false
                if saveNow { await save() }
                return true
            }
            if e?.code == "CLASS_HAS_ATTENDANCE" {
                // Server khóa ngày bắt đầu: trả về ngày đã lưu và khóa ô, các trường khác giữ nguyên.
                startLocked = true
                fields.startDate = saved?.startDate ?? fields.startDate
            }
            let reason = Self.errorText(error)
            let noted = e.map { gate.failed($0, reason: reason, partly: saved != nil) } == true
            saving = false
            if !noted { message = reason }
        }
        return true
    }

    /// Tạo lớp với phần thông tin; lịch và học phí đi tiếp như khi sửa. Trả bản server đang giữ.
    private func createClass(_ f: ClassFields) async throws -> ClassFields {
        let retry = draftId != nil
        let newId = draftId ?? UUID().uuidString.lowercased()
        draftId = newId
        let body = createBody(id: newId, f)
        let source = source
        do {
            let created = try await keys.run("create", body) { key in try await gate.waiting { try await source.create(body, key: key) } }
            warnings = created.warnings
        } catch {
            // Lần trước mất mạng nhưng server đã tạo lớp id này; form đã sửa nên body khác → CONFLICT_STALE: coi như đã tạo.
            guard retry, (error as? APIError)?.code == "CONFLICT_STALE" else {
                if (error as? APIError)?.retryable != true { draftId = nil }
                throw error
            }
            // Server giữ body cũ: lấy bản đó làm gốc để bước sửa gửi đúng phần khác. Tải lỗi thì ném ra;
            // bấm lưu lần nữa lại vào nhánh này.
            let dto = try await source.get(newId)
            warnings = dto.warnings
            let server = fieldsOf(dto) { [self] in nextKey() }
            id = newId
            saved = server
            return server
        }
        id = newId
        var s = f
        s.rows = []
        s.amount = ""
        saved = s
        return s
    }

    private static func errorText(_ error: any Error) -> String {
        guard let e = error as? APIError else { return String(localized: "onboarding.errorGeneric") }
        if e.code == "PLAN_LIMIT_EXCEEDED" { return String(localized: "classForm.errorLimit") }
        if e.code == "CLASS_HAS_ATTENDANCE" { return String(localized: "classForm.startLocked") }
        if e.code == "READONLY_PLAN_LIMIT" { return String(localized: "classSettings.readOnly") }
        if e.status == 422 { return e.firstFieldError ?? String(localized: "onboarding.errorValidation") }
        if e.status == 409 { return String(localized: "classForm.errorArchived") }
        if e.kind == .offline || e.kind == .timeout { return String(localized: "error.offline") }
        return String(localized: "onboarding.errorGeneric")
    }
}
