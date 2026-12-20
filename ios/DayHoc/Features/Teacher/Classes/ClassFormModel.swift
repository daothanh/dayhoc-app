import Foundation
import Observation

/// Kết quả đóng màn: danh sách lớp báo một lần.
enum ClassFormDone: Equatable, Sendable { case created, saved, archived }

/// [T06c] Tạo và sửa lớp. Tạo: `POST /classes` (id do app sinh) → `PUT schedule-rules` → `PATCH` học phí.
/// Sửa: chỉ gửi phần đã đổi, theo thứ tự thông tin → lịch → học phí (Trọn khóa cần ngày kết thúc và lịch đã lưu).
/// Bước nào thành công thì ghi nhận; lỗi giữa chừng, bấm lưu lần nữa chạy tiếp từ bước lỗi, không tạo trùng.
/// Cùng ca kiểm thử với `ClassFormViewModelTest` bên Android.
@Observable @MainActor
final class ClassFormModel {
    var fields = ClassFields()
    /// Sửa lớp: đang tải lớp từ server.
    private(set) var loading: Bool
    private(set) var loadFailed = false
    /// Đã bấm lưu một lần: từ đó hiện lỗi theo trường.
    private(set) var showErrors = false
    private(set) var saving = false
    /// Thông báo một lần (toast); màn nhận rồi xóa.
    var message: String?
    private(set) var done: ClassFormDone?
    /// Lớp đang mở khác, để cảnh báo trùng giờ.
    private(set) var others: [ClassListItemDTO] = []

    /// `nil` = tạo lớp mới.
    let classId: String?
    var editing: Bool { classId != nil }
    var errors: [FormError] { showErrors ? formErrors(fields) : [] }

    private let source: any ClassesDataSource
    private let today: () -> Date
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var nextRowKey = 0
    @ObservationIgnored private var started = false
    /// Bản đã lưu trên server; so với form để biết phần nào cần gửi. `nil` khi tạo mà lớp chưa tồn tại.
    @ObservationIgnored private var saved: ClassFields?
    @ObservationIgnored private var id: String?
    @ObservationIgnored private var draftId: String?
    /// Form lúc mới mở (tạo: điền sẵn; sửa: bản tải về). Khác bản này thì đóng màn phải hỏi (Figma J07).
    private var initial: ClassFields?

    var dirty: Bool { initial.map { $0 != fields } ?? false }

    init(source: any ClassesDataSource, classId: String?, today: @escaping () -> Date = { .now }) {
        self.source = source
        self.classId = classId
        self.today = today
        id = classId
        loading = classId != nil
    }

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
            let f = fieldsOf(try await source.get(classId)) { [self] in nextKey() }
            saved = f
            fields = f
            initial = f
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

    /// Trả `false` khi form còn lỗi (màn cuộn tới lỗi đầu tiên).
    @discardableResult
    func save() async -> Bool {
        if saving || loading { return true }
        showErrors = true
        let f = fields
        if !formErrors(f).isEmpty { return false }
        saving = true
        do {
            let base: ClassFields
            if let s = saved { base = s } else { base = try await createClass(f) }
            guard let cid = id else { throw APIError(kind: .invalidResponse) }
            let source = source
            if let body = infoPatch(old: base, new: f) {
                try await keys.run("info", body) { try await source.update(cid, body, key: $0) }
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
                try await keys.run("rules", rules) { try await source.putRules(cid, rules, key: $0) }
                saved?.rows = f.rows
            }
            if let current = saved, let body = feePatch(old: current, new: f) {
                try await keys.run("fee", body) { try await source.update(cid, body, key: $0) }
                saved = f
            }
            saving = false
            done = editing ? .saved : .created
        } catch {
            saving = false
            message = Self.errorText(error)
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
            try await keys.run("create", body) { try await source.create(body, key: $0) }
        } catch {
            // Lần trước mất mạng nhưng server đã tạo lớp id này; form đã sửa nên body khác → CONFLICT_STALE: coi như đã tạo.
            guard retry, (error as? APIError)?.code == "CONFLICT_STALE" else {
                if (error as? APIError)?.retryable != true { draftId = nil }
                throw error
            }
            // Server giữ body cũ: lấy bản đó làm gốc để bước sửa gửi đúng phần khác. Tải lỗi thì ném ra;
            // bấm lưu lần nữa lại vào nhánh này.
            let server = fieldsOf(try await source.get(newId)) { [self] in nextKey() }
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

    func archive() async {
        guard let cid = classId, !saving else { return }
        saving = true
        do {
            let source = source
            try await keys.run("archive", cid) { try await source.archive(cid, key: $0) }
            saving = false
            done = .archived
        } catch {
            saving = false
            message = Self.errorText(error)
        }
    }

    private static func errorText(_ error: any Error) -> String {
        guard let e = error as? APIError else { return String(localized: "onboarding.errorGeneric") }
        if e.code == "PLAN_LIMIT_EXCEEDED" { return String(localized: "classForm.errorLimit") }
        if e.status == 422 { return e.firstFieldError ?? String(localized: "onboarding.errorValidation") }
        if e.status == 409 { return String(localized: "classForm.errorArchived") }
        if e.kind == .offline || e.kind == .timeout { return String(localized: "error.offline") }
        return String(localized: "onboarding.errorGeneric")
    }
}
