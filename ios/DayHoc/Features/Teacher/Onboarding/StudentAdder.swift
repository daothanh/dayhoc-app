import Foundation
import Observation

/// Server không nhận ngày vào lớp: hộp thoại hỏi hoặc báo lý do. `from`: ngày đề nghị; `nil` = chỉ báo.
struct EnrollBlock: Equatable {
    let message: String
    let from: String?
}

/// Thêm từng học viên vào một lớp: `POST /students` (id do app sinh, hỏi lại khi trùng họ tên) rồi
/// `POST /classes/{id}/enrollments`. Dùng chung cho onboarding bước 2 (B08) và [T06a] nhập thủ công.
@Observable @MainActor
final class StudentAdder {
    var name = "" { didSet { if name != oldValue { edited(oldValue, phone) } } }
    var phone = "" { didSet { if phone != oldValue { edited(name, oldValue) } } }
    private(set) var showErrors = false
    var added: [AddedStudent] = []
    private(set) var busy = false
    private(set) var enrollFailed = false
    var duplicates: [StudentCandidate]?
    /// Server từ chối ngày vào lớp: hộp thoại hỏi "cho vào từ tháng sau".
    private(set) var blocked: EnrollBlock?

    /// Lớp nhận học viên; `nil` thì chưa thêm được.
    @ObservationIgnored var classId: () -> String? = { nil }
    /// Thông báo một lần (toast) của màn chứa.
    @ObservationIgnored var onMessage: (String) -> Void = { _ in }
    /// Hôm nay `yyyy-MM-dd` theo múi giờ tenant.
    @ObservationIgnored var today: () -> String = { dayString(.now, .autoupdatingCurrent) }
    /// Hộp thoại chạm giới hạn gói của màn chứa.
    @ObservationIgnored var gate: PlanGate?
    /// Số em khác còn chờ lưu trong cùng lượt.
    @ObservationIgnored var waitingCount: () -> Int = { 0 }
    /// Vừa có Pro: chạy lại lệnh của em đang dở, rồi lưu nốt các em còn chờ.
    @ObservationIgnored var resume: ((@escaping @Sendable () async -> Void) async -> Void)?
    /// Màn chứa cần biết form vừa đổi (em từ danh bạ đang ở form có thể bị xóa sạch).
    @ObservationIgnored var onFormEdited: () -> Void = {}

    /// Em đang chờ vừa vào lớp.
    @ObservationIgnored var onAdded: () -> Void = {}

    private let api: OnboardingAPI
    @ObservationIgnored private let keys = IdempotencyKeys()
    /// Hồ sơ của em trong form: id gửi lên, và server đã tạo chưa. Đổi sang em khác thì bỏ.
    @ObservationIgnored private var creation: (id: String, created: Bool)?
    @ObservationIgnored private var pendingStudentId: String?
    @ObservationIgnored private var pendingStudent: AddedStudent?
    /// Ngày vào lớp giáo viên đã đồng ý cho em đang chờ; `nil` = hôm nay.
    @ObservationIgnored private var pendingJoinedOn: String?
    @ObservationIgnored private var guardianName = ""

    /// Hồ sơ đã tạo nhưng bị chặn khi vào lớp; dùng lại nếu gửi đúng form này.
    private struct LimitedEnrollment {
        let classId: String
        let name: String
        let phone: String?
        let studentId: String
        let student: AddedStudent?
        let joinedOn: String?
    }

    @ObservationIgnored private var limitedEnrollment: LimitedEnrollment?

    init(api: OnboardingAPI) {
        self.api = api
    }

    /// Không còn học viên đang tạo dở hay chờ ghi danh.
    var idle: Bool { !busy && pendingStudentId == nil }

    var normalizedPhone: String? { normalizePhone(phone) }
    var nameError: Bool { showErrors && name.trimmingCharacters(in: .whitespaces).isEmpty }
    var phoneError: Bool {
        showErrors && !phone.trimmingCharacters(in: .whitespaces).isEmpty && normalizedPhone.map(isValidPhone) != true
    }

    /// Giáo viên sửa form: đổi tên hoặc số là em khác, không dùng lại hồ sơ đang dở.
    private func edited(_ oldName: String, _ oldPhone: String) {
        if busy || enrollFailed { return }
        let sameName = oldName.trimmingCharacters(in: .whitespaces) == name.trimmingCharacters(in: .whitespaces)
        if !sameName || normalizePhone(oldPhone) != normalizedPhone {
            limitedEnrollment = nil
            creation = nil
        }
        gate?.edited()
        onFormEdited()
    }

    /// Số chọn từ danh bạ; liên hệ không có số dùng được thì báo, vẫn gõ tay được.
    func pickedPhone(_ raw: String?) {
        if let p = normalizePhone(raw) {
            phone = p
        } else {
            onMessage(String(localized: "contacts.noPhone"))
        }
    }

    /// `guardian` = "Phụ huynh của <tên>": form chỉ hỏi SĐT (Figma B08).
    func add(guardian: String, confirmNew: Bool = false) async {
        // Còn học viên đã tạo mà chưa ghi danh: xử lý xong (Thử lại) rồi mới thêm em khác.
        guard !busy, classId() != nil, pendingStudentId == nil else { return }
        let fullName = name.trimmingCharacters(in: .whitespaces)
        let typed = !phone.trimmingCharacters(in: .whitespaces).isEmpty
        let phone = typed ? normalizedPhone : nil
        guard !fullName.isEmpty, !typed || phone.map(isValidPhone) == true else {
            showErrors = true
            return
        }
        // Hồ sơ đã tạo mà chưa vào được lớp vì vượt gói: gửi đúng form này thì chỉ ghi danh, không tạo em thứ hai.
        let limited = limitedEnrollment
        limitedEnrollment = nil
        if let limited, limited.classId == classId(), limited.name == fullName, limited.phone == phone {
            guardianName = guardian
            pendingStudentId = limited.studentId
            pendingStudent = limited.student
            pendingJoinedOn = limited.joinedOn
            gate?.edited()
            busy = true
            showErrors = false
            duplicates = nil
            await enroll()
            return
        }
        guardianName = guardian
        let retry = creation != nil
        let id = creation?.id ?? UUID().uuidString.lowercased()
        let alreadyCreated = creation?.created == true
        creation = (id, alreadyCreated)
        let body = CreateStudentRequest(
            id: id,
            fullName: fullName,
            guardians: phone.map { [GuardianInput(fullName: guardian, relation: "guardian", phone: $0)] },
            confirmNew: confirmNew ? true : nil
        )
        gate?.edited()
        busy = true
        showErrors = false
        duplicates = nil
        let created: StudentDTO
        do {
            let api = api
            created = if alreadyCreated {
                StudentDTO(id: id, fullName: fullName, guardians: nil)
            } else {
                try await keys.run("student", body) { key in try await waiting { try await api.createStudent(body, key: key) } }
            }
        } catch let error as APIError where retry && error.code == "CONFLICT_STALE" {
            // Lần trước lỗi mạng nhưng server đã tạo học viên với id này: ghi danh tiếp, không tạo thêm.
            created = StudentDTO(id: id, fullName: fullName, guardians: nil)
        } catch let error as APIError where error.code == "STUDENT_POSSIBLE_DUPLICATE" && Self.candidates(error).contains(where: { $0.id == id }) {
            // Server kiểm trùng tên trước khi chèn: thấy đúng id đang gửi thì hồ sơ đã được tạo.
            created = StudentDTO(id: id, fullName: fullName, guardians: nil)
        } catch let error as APIError where error.code == "STUDENT_POSSIBLE_DUPLICATE" {
            pause()
            busy = false
            duplicates = Self.candidates(error)
            return
        } catch let error as APIError where isPlanLimit(error) {
            // Server chưa tạo hồ sơ: lần gửi sau là hồ sơ mới.
            creation = nil
            await overLimit(error) { [weak self] in await self?.add(guardian: guardian, confirmNew: confirmNew) }
            return
        } catch {
            if (error as? APIError)?.retryable != true { creation = nil }
            busy = false
            failed(error)
            return
        }
        creation = (created.id, true)
        pendingStudentId = created.id
        pendingStudent = AddedStudent(name: created.fullName, phone: phone)
        await enroll()
    }

    /// "Đúng, là em này": ghi danh hồ sơ có sẵn, không tạo mới.
    func pickExisting(_ candidate: StudentCandidate) async {
        guard !busy, pendingStudentId == nil else { return }
        creation = nil
        pendingStudentId = candidate.id
        pendingStudent = AddedStudent(name: candidate.fullName, phone: normalizedPhone)
        duplicates = nil
        busy = true
        await enroll()
    }

    func confirmNew() async { await add(guardian: guardianName, confirmNew: true) }

    func retryEnroll() async {
        guard pendingStudentId != nil, !busy else { return }
        busy = true
        enrollFailed = false
        await enroll()
    }

    /// "Cho vào lớp từ 01/01": gửi lại với ngày đề nghị; nội dung đổi nên khóa cũng mới.
    /// Nhận `block` từ hộp thoại: SwiftUI có thể đóng hộp (xóa `blocked`) trước khi nút chạy.
    func joinLater(_ block: EnrollBlock?) async {
        guard let from = block?.from, pendingStudentId != nil, !busy else { return }
        pendingJoinedOn = from
        blocked = nil
        busy = true
        await enroll()
    }

    /// "Để sau": thôi em này, phần đã nhập còn nguyên; lưu lại đúng tên và số thì chỉ ghi danh hồ sơ đã có.
    func dismissBlocked() {
        keepLimited()
        blocked = nil
    }

    /// Hộp thoại vừa đóng; bỏ em hay gửi lại là do nút.
    func closeBlocked() { blocked = nil }

    private func forgetPending() {
        pendingStudentId = nil
        pendingStudent = nil
        pendingJoinedOn = nil
    }

    private func enroll() async {
        guard let classId = classId(), let studentId = pendingStudentId else {
            busy = false
            return
        }
        let enrolled: EnrollmentDTO
        do {
            let api = api
            let joinedOn = pendingJoinedOn
            enrolled = try await keys.run("enroll", "\(classId)|\(studentId)|\(joinedOn ?? "")") { key in
                try await waiting { try await api.enroll(classId: classId, studentId: studentId, joinedOn: joinedOn, key: key) }
            }
        } catch {
            let e = error as? APIError
            let dateError = e.flatMap { $0.fieldErrors["joinedOn"].flatMap(\.first) }
            if e?.retryable == true {
                pause()
                busy = false
                enrollFailed = true
            } else if let dateError {
                // Đã gửi lại với ngày đề nghị mà vẫn bị chặn: chỉ báo, không đề nghị nữa.
                pause()
                let from = pendingJoinedOn == nil ? earliestJoin(dateError, today: today()) : nil
                busy = false
                enrollFailed = false
                blocked = EnrollBlock(message: dateError, from: from)
            } else if let e, isPlanLimit(e) {
                // Hồ sơ đã tạo: giữ lại để bấm lại chỉ ghi danh, không tạo em thứ hai.
                keepLimited()
                await overLimit(e) { [weak self] in await self?.add(guardian: self?.guardianName ?? "") }
            } else {
                // Server từ chối hẳn (lớp đã lưu trữ…): báo lý do, thôi giữ em này để thêm em khác.
                forgetPending()
                busy = false
                enrollFailed = false
                failed(error)
            }
            return
        }
        let added = pendingStudent
        forgetPending()
        if let added { self.added.append(added) }
        onAdded()
        // Thêm xong: form trống cho học viên tiếp theo.
        name = ""
        phone = ""
        creation = nil
        busy = false
        // Còn em chờ thì chưa xong lượt: giữ trạng thái "vừa bật Pro" cho các em sau.
        let pro = waitingCount() == 0 ? await gate?.saved() ?? false : false
        if let added, let joined = enrolled.joinedOn, joined > today() {
            // Chưa tới ngày thì danh sách lớp chưa có em: nói rõ để giáo viên không thêm lại.
            onMessage(pro
                ? String(localized: "plan.savedStudentFrom \(added.name) \(dayMonth(joined))")
                : String(localized: "studentJoin.from \(added.name) \(dayMonth(joined))"))
        } else if pro {
            onMessage(String(localized: "plan.savedStudent"))
        }
    }

    /// Vượt gói khi tạo hồ sơ hoặc ghi danh: mở hộp thoại, có Pro thì chạy lại `again`.
    private func overLimit(_ e: APIError, again: @escaping @Sendable () async -> Void) async {
        guard let gate else {
            busy = false
            failed(e)
            return
        }
        let resume = self.resume
        let saveNow = await gate.open(planLimit(e, kind: .student, unsaved: waitingCount() + 1)) {
            if let resume { await resume(again) } else { await again() }
        }
        busy = false
        if saveNow { await again() }
    }

    private func waiting<T: Sendable>(_ call: () async throws -> T) async throws -> T {
        if let gate { try await gate.waiting(call) } else { try await call() }
    }

    /// Dừng lại hỏi giáo viên giữa lúc tự lưu.
    private func pause() {
        gate?.paused(note: waitingCount() > 0 ? .partly : nil)
    }

    /// Hồ sơ đã có mà chưa vào được lớp: nhớ theo form hiện tại để `add` dùng lại, không tạo trùng.
    private func keepLimited() {
        if let classId = classId(), let studentId = pendingStudentId {
            limitedEnrollment = LimitedEnrollment(
                classId: classId, name: name.trimmingCharacters(in: .whitespaces), phone: normalizedPhone,
                studentId: studentId, student: pendingStudent, joinedOn: pendingJoinedOn
            )
        }
        forgetPending()
    }

    private func failed(_ error: any Error) {
        let reason = Self.studentError(error)
        if !(gate?.failed(error as? APIError ?? APIError(kind: .invalidResponse), reason: reason) ?? false) {
            onMessage(reason)
        }
    }

    private static func candidates(_ error: APIError) -> [StudentCandidate] {
        struct Body: Decodable {
            struct Details: Decodable { let candidates: [StudentCandidate]? }
            let details: Details?
        }
        return error.body.flatMap { try? JSONDecoder().decode(Body.self, from: $0) }?.details?.candidates ?? []
    }

    private static func studentError(_ error: any Error) -> String {
        let e = error as? APIError
        if e?.code == "PLAN_LIMIT_EXCEEDED" { return String(localized: "students.errorLimit") }
        if e?.code == "READONLY_PLAN_LIMIT" { return String(localized: "classSettings.readOnly") }
        if e?.status == 422 { return e?.firstFieldError ?? String(localized: "onboarding.errorValidation") }
        if e?.kind == .offline || e?.kind == .timeout { return String(localized: "error.offline") }
        if e?.status == 409 { return String(localized: "onboarding.errorBusy") }
        return String(localized: "onboarding.errorGeneric")
    }
}
