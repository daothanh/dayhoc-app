import Foundation
import Observation

struct ClassForm: Equatable {
    var name = ""
    var subject = ""
    var grade: Int?
    var feeType = FeeTypes.perSession
    var amount = ""
    var endDate: Date?

    var valid: Bool {
        !name.trimmingCharacters(in: .whitespaces).isEmpty && !subject.isEmpty && grade != nil
            && (1...classFeeMax).contains(parseVnd(amount) ?? 0)
            && (feeType != FeeTypes.course || endDate != nil)
    }
}

struct AddedStudent: Equatable {
    let name: String
    let phone: String?
}

/// [T02] Onboarding giáo viên 3 bước (US-0.2, Figma B07–B09). Server là nguồn sự thật: mỗi bước lưu
/// khi bấm nút chính rồi ghi `PATCH /onboarding/steps`; mở lại app thì `GET /onboarding` trả bước dở
/// và dữ liệu đã lưu được tải lại. Phần đang gõ mà chưa gửi thì mất (Owner chốt 23/11/2026).
/// Lệnh tạo lớp, học viên gửi `id` do app sinh và giữ `Idempotency-Key` khi thử lại: không tạo trùng.
@Observable @MainActor
final class OnboardingModel {
    static let maxRules = 14

    private(set) var loading = true
    private(set) var loadFailed = false
    private(set) var step: OnboardingStep?
    /// Đã xử lý hết 3 bước: màn đóng và vào không gian giáo viên.
    private(set) var finished = false
    /// Đang ghi bước hoặc đang lưu dữ liệu của bước.
    private(set) var saving = false
    /// Dữ liệu đã lưu nhưng ghi bước lỗi: "Đã lưu. Chưa ghi nhận được bước này." + Thử lại.
    private(set) var recordFailed = false
    /// Thông báo một lần (toast).
    var message: String?
    private(set) var stepLoading = false
    private(set) var stepLoadFailed = false
    /// Lớp đang làm. Bước 1: khác `nil` = lớp đã có, chỉ còn ghi bước.
    /// Bước 2, 3: nhiều lớp mà chưa chọn thì `classChoices` khác rỗng.
    private(set) var classItem: ClassDTO?
    private(set) var classChoices: [ClassDTO] = []
    private(set) var noClass = false

    var classForm = ClassForm()

    /// Bước hiện tại có phần đã gõ mà chưa gửi.
    var hasInput: Bool {
        switch step {
        case .createClass: classItem == nil && classForm != ClassForm()
        case .addStudents: !(adder.name.isBlank && adder.phone.isBlank)
        case .setSchedule: classItem.map { cls in
            let initial = Self.initialRules(cls)
            return rows.count != initial.count || zip(rows, initial).contains {
                $0.weekday != $1.weekday || $0.start != $1.startTime || $0.duration != $1.durationMin
            }
        } ?? false
        case nil: false
        }
    }

    func setAmount(_ v: String) { classForm.amount = amountInput(v, old: classForm.amount, max: classFeeMax) }

    /// Bước 2: thêm từng học viên vào lớp đang làm.
    let adder: StudentAdder

    /// Hộp thoại chạm giới hạn gói (bước 2).
    let gate: PlanGate

    // Bước 3
    var rows: [ScheduleRow] = []
    /// Học phí Trọn khóa đang chờ lịch của lớp này (nhắc giáo viên: bỏ qua thì chưa ghi học phí).
    private(set) var pendingCourseFee: Int?
    /// "Sửa lớp" ở hộp Thông tư 29: màn mở J02 của lớp này.
    private(set) var editClass: String?

    private let api: OnboardingAPI
    private let pendingFee: PendingFeeStore
    private let today: () -> Date
    /// Mở thẳng một bước đã bỏ qua (banner ở T03); chỉ áp cho lần tải đầu, sau đó theo server.
    @ObservationIgnored private var pendingStart: OnboardingStep?
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var createdClassId: String?
    @ObservationIgnored private var draftClassId: String?
    @ObservationIgnored private var nextRowId = 0
    /// Thông tư 29 (V16). Hỏi xong mới ghi bước 1 và sang bước 2.
    let warning: WarningAsk
    @ObservationIgnored private var warned = false
    @ObservationIgnored private var editing = false

    init(
        api: OnboardingAPI,
        plan: PlanClient,
        pendingFee: PendingFeeStore = PendingFeeStore(),
        startStep: OnboardingStep? = nil,
        today: @escaping () -> Date = { .now }
    ) {
        self.api = api
        pendingStart = startStep
        self.pendingFee = pendingFee
        self.today = today
        gate = PlanGate(client: plan)
        warning = WarningAsk { [api] classId, key, body in
            try await api.acknowledgeWarning(classId: classId, key: key, body: body)
        }
        adder = StudentAdder(api: api)
        adder.classId = { [weak self] in self?.classItem?.id }
        adder.onMessage = { [weak self] in self?.message = $0 }
        adder.today = { dayString(today(), .autoupdatingCurrent) }
        adder.gate = gate
    }

    func editClassShown() {
        editing = true
        editClass = nil
    }

    /// Màn hiện lại: vừa sửa lớp ở J02 thì tải lại tên, lịch của lớp. Đang ghi bước 1 thì bước sau tự tải.
    func shown() {
        if editing && !saving && step != .createClass { Task { await retryStep() } }
        editing = false
    }

    func load() async {
        loading = true
        loadFailed = false
        do {
            let start = pendingStart
            await show(try await api.get(), override: start)
            // Chỉ lần tải đầu: "Thử lại" hay tải lại sau đó theo server.
            if start != nil { pendingStart = nil }
        } catch is CancellationError {
            // View dựng lại hủy `.task`: lần chạy mới sẽ tải, không báo lỗi.
        } catch {
            loading = false
            loadFailed = true
        }
    }

    func skip() async {
        // Đang thêm học viên dở: chờ xong, kẻo kết quả về sau ghi vào bước kế.
        guard let step, step.skippable, !saving, adder.idle else { return }
        await mark(step, "skipped")
    }

    /// "Thử lại" khi dữ liệu đã lưu mà ghi bước lỗi.
    func retryRecord() async {
        guard !saving, let step else { return }
        await mark(step, "done")
    }

    func retryStep() async {
        if let step { await enter(step) }
    }

    // MARK: Bước 1

    func createClass() async {
        let f = classForm
        guard f.valid, !saving, let amount = parseVnd(f.amount), let grade = f.grade else { return }
        let course = f.feeType == FeeTypes.course
        saving = true
        let id: String
        do {
            if let createdClassId {
                id = createdClassId
            } else {
                let retry = draftClassId != nil
                let draftId = draftClassId ?? UUID().uuidString.lowercased()
                draftClassId = draftId
                let body = CreateClassRequest(
                    id: draftId,
                    name: f.name.trimmingCharacters(in: .whitespaces),
                    subject: f.subject,
                    grade: grade,
                    mode: "offline",
                    startDate: isoDate(today()),
                    endDate: course ? f.endDate.map(isoDate) : nil
                )
                let api = api
                do {
                    let created = try await keys.run("class", body) { try await api.createClass(body, key: $0) }
                    warned = needsAcknowledge(created.warnings)
                } catch let error as APIError where retry && error.code == "CONFLICT_STALE" {
                    // Lần trước lỗi mạng nhưng server đã tạo lớp với id này; giáo viên sửa form nên body khác
                    // và server trả CONFLICT_STALE: coi như đã tạo, không sinh lớp thứ hai.
                }
                createdClassId = draftId
                id = draftId
            }
            if course {
                // Trọn khóa cần lịch để server tính tổng buổi: ghi ở bước 3.
                pendingFee.set(classId: id, amount: amount)
            } else {
                let fee = FeePatch(feeType: f.feeType, feeAmount: amount)
                let api = api
                let updated = try await keys.run("fee", "\(id)|\(fee)") { try await api.setFee(classId: id, fee, key: $0) }
                warned = needsAcknowledge(updated.warnings)
            }
        } catch {
            // Server từ chối hẳn lệnh tạo: lần bấm sau là lớp mới (id mới).
            if createdClassId == nil, (error as? APIError)?.retryable != true { draftClassId = nil }
            saving = false
            message = Self.classError(error)
            return
        }
        // Lớp đã có: ẩn form để không tạo lần nữa, chỉ còn ghi bước.
        let cls = ClassDTO(id: id, name: f.name.trimmingCharacters(in: .whitespaces), startDate: isoDate(today()))
        classItem = cls
        if warned {
            warning.ask(WarningPrompt(classId: cls.id, className: cls.name, created: true)) { [weak self] answer in
                guard let self else { return }
                if answer == .edit { self.editClass = cls.id }
                Task { await self.mark(.createClass, "done") }
            }
        } else {
            await mark(.createClass, "done")
        }
    }

    // MARK: Bước 2

    func finishStudents() async {
        guard !adder.added.isEmpty, adder.idle, !saving else { return }
        await mark(.addStudents, "done")
    }

    // MARK: Bước 3

    func chooseClass(_ c: ClassDTO) async {
        guard let step else { return }
        classChoices = []
        await use(c, for: step)
    }

    /// Figma: hàng mới chép giờ và thời lượng của hàng cuối, thứ để trống; tối đa 14 buổi một tuần.
    func addRow() {
        guard rows.count < Self.maxRules else { return }
        rows.append(ScheduleRow(id: nextId(), weekday: nil, start: rows.last?.start ?? "17:30", duration: rows.last?.duration ?? 90))
    }

    func removeRow(_ id: Int) {
        guard rows.count > 1 else { return }
        rows.removeAll { $0.id == id }
    }

    func saveSchedule() async {
        guard let cls = classItem, !saving, rowsValid(rows) else { return }
        let rules = rows.map { RuleDTO(weekday: $0.weekday ?? 1, startTime: $0.start, durationMin: $0.duration) }
        saving = true
        do {
            let api = api
            try await keys.run("rules", "\(cls.id)|\(rules)") { try await api.putRules(classId: cls.id, rules, key: $0) }
            // Học phí Trọn khóa chọn ở bước 1 ghi cùng lịch (cần lịch để tính).
            if let amount = pendingFee.get(classId: cls.id) {
                let fee = FeePatch(feeType: FeeTypes.course, feeAmount: amount)
                try await keys.run("fee", "\(cls.id)|\(fee)") { try await api.setFee(classId: cls.id, fee, key: $0) }
                pendingFee.clear()
            }
        } catch {
            saving = false
            message = Self.classError(error)
            return
        }
        await mark(.setSchedule, "done")
    }

    // MARK: Chung

    private func mark(_ step: OnboardingStep, _ status: String) async {
        saving = true
        recordFailed = false
        do {
            // `PATCH /onboarding/steps` bắt buộc `Idempotency-Key`; thử lại cùng bước, cùng trạng thái dùng lại khóa.
            let api = api
            await show(try await keys.run("step", "\(step.rawValue)|\(status)") { try await api.setStep(step, status, key: $0) })
        } catch {
            saving = false
            // Bỏ qua lỗi: toast. Ghi `done` lỗi (dữ liệu đã lưu): thông báo kèm Thử lại.
            if status == "done" { recordFailed = true } else { message = Self.stepError(error) }
        }
    }

    private func show(_ onboarding: OnboardingDTO, override: OnboardingStep? = nil) async {
        let next = override ?? onboarding.current
        let changed = next != step
        loading = false
        loadFailed = false
        saving = false
        recordFailed = false
        step = next
        finished = next == nil
        if let next, changed { await enter(next) }
    }

    /// Vào một bước: tải lại phần server đã lưu cho bước đó.
    private func enter(_ step: OnboardingStep) async {
        stepLoading = true
        stepLoadFailed = false
        classItem = nil
        classChoices = []
        noClass = false
        adder.added = []
        let classes: [ClassDTO]
        do {
            classes = try await api.classes()
        } catch {
            stepLoading = false
            stepLoadFailed = true
            return
        }
        switch step {
        case .createClass:
            // Lớp đã tạo mà chưa ghi được bước (kill app giữa chừng): chỉ ghi lại bước, không tạo lớp thứ hai.
            stepLoading = false
            classItem = classes.first
            if !classes.isEmpty { await mark(.createClass, "done") }
        default:
            if classes.isEmpty {
                stepLoading = false
                noClass = true
            } else if classes.count == 1 {
                await use(classes[0], for: step)
            } else {
                stepLoading = false
                classChoices = classes
            }
        }
    }

    private func use(_ cls: ClassDTO, for step: OnboardingStep) async {
        classItem = cls
        switch step {
        case .setSchedule:
            rows = Self.initialRules(cls).map { ScheduleRow(id: nextId(), weekday: $0.weekday, start: $0.startTime, duration: $0.durationMin) }
            pendingCourseFee = pendingFee.get(classId: cls.id)
            stepLoading = false
        case .addStudents:
            stepLoading = true
            do {
                adder.added = try await api.students(classId: cls.id).map {
                    AddedStudent(name: $0.fullName, phone: $0.guardians?.compactMap(\.phone).first)
                }
                stepLoading = false
            } catch {
                stepLoading = false
                stepLoadFailed = true
            }
        case .createClass:
            stepLoading = false
        }
    }

    /// Figma: mặc định "T2 · 17:30 · 90 phút".
    private static func initialRules(_ cls: ClassDTO) -> [RuleDTO] {
        cls.scheduleRules.isEmpty ? [RuleDTO(weekday: 1, startTime: "17:30", durationMin: 90)] : cls.scheduleRules
    }

    private func nextId() -> Int {
        nextRowId += 1
        return nextRowId
    }

    private static func classError(_ error: any Error) -> String {
        (error as? APIError)?.firstFieldError ?? stepError(error)
    }

    private static func stepError(_ error: any Error) -> String {
        let e = error as? APIError
        if e?.kind == .offline || e?.kind == .timeout { return String(localized: "error.offline") }
        switch e?.status {
        case 409: return String(localized: "onboarding.errorBusy")
        case 422: return String(localized: "onboarding.errorValidation")
        default: return String(localized: "onboarding.errorGeneric")
        }
    }
}

/// `Idempotency-Key` theo lệnh ghi: thử lại cùng nội dung dùng lại khóa (server phát lại kết quả, không ghi hai lần);
/// nội dung đổi, server từ chối hẳn, hoặc thành công thì lần sau là khóa mới.
@MainActor
final class IdempotencyKeys {
    private var pending: [String: (payload: String, key: String)] = [:]

    func run<T>(_ op: String, _ payload: Any, _ call: (String) async throws -> T) async throws -> T {
        let signature = String(describing: payload)
        let key = pending[op].flatMap { $0.payload == signature ? $0.key : nil } ?? UUID().uuidString.lowercased()
        pending[op] = (signature, key)
        do {
            let result = try await call(key)
            pending[op] = nil
            return result
        } catch {
            // Bị hủy giữa chừng (không phải `APIError`) cũng chưa rõ server đã ghi chưa: giữ khóa.
            if (error as? APIError)?.retryable == false { pending[op] = nil }
            throw error
        }
    }

    /// Đã biết lệnh trước vào rồi (tải lại thấy): lần sau là lệnh mới, không nhận lại kết quả cũ.
    func forget(_ op: String) { pending[op] = nil }
}
