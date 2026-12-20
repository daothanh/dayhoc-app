import Foundation
import Observation

/// Thêm từng học viên vào một lớp: `POST /students` (id do app sinh, hỏi lại khi trùng họ tên) rồi
/// `POST /classes/{id}/enrollments`. Dùng chung cho onboarding bước 2 (B08) và [T06a] nhập thủ công.
@Observable @MainActor
final class StudentAdder {
    var name = ""
    var phone = ""
    private(set) var showErrors = false
    var added: [AddedStudent] = []
    private(set) var busy = false
    private(set) var enrollFailed = false
    var duplicates: [StudentCandidate]?

    /// Lớp nhận học viên; `nil` thì chưa thêm được.
    @ObservationIgnored var classId: () -> String? = { nil }
    /// Thông báo một lần (toast) của màn chứa.
    @ObservationIgnored var onMessage: (String) -> Void = { _ in }

    private let api: OnboardingAPI
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var draftStudentId: String?
    @ObservationIgnored private var pendingStudentId: String?
    @ObservationIgnored private var pendingStudent: AddedStudent?
    @ObservationIgnored private var guardianName = ""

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
        guardianName = guardian
        let retry = draftStudentId != nil
        let id = draftStudentId ?? UUID().uuidString.lowercased()
        draftStudentId = id
        let body = CreateStudentRequest(
            id: id,
            fullName: fullName,
            guardians: phone.map { [GuardianInput(fullName: guardian, relation: "guardian", phone: $0)] },
            confirmNew: confirmNew ? true : nil
        )
        busy = true
        showErrors = false
        duplicates = nil
        let created: StudentDTO
        do {
            let api = api
            created = try await keys.run("student", body) { try await api.createStudent(body, key: $0) }
        } catch let error as APIError where retry && error.code == "CONFLICT_STALE" {
            // Lần trước lỗi mạng nhưng server đã tạo học viên với id này: ghi danh tiếp, không tạo thêm.
            created = StudentDTO(id: id, fullName: fullName, guardians: nil)
        } catch let error as APIError where error.code == "STUDENT_POSSIBLE_DUPLICATE" {
            busy = false
            duplicates = Self.candidates(error)
            return
        } catch {
            if (error as? APIError)?.retryable != true { draftStudentId = nil }
            busy = false
            onMessage(Self.studentError(error))
            return
        }
        draftStudentId = nil
        pendingStudentId = created.id
        pendingStudent = AddedStudent(name: created.fullName, phone: phone)
        await enroll()
    }

    /// "Đúng, là em này": ghi danh hồ sơ có sẵn, không tạo mới.
    func pickExisting(_ candidate: StudentCandidate) async {
        guard !busy, pendingStudentId == nil else { return }
        draftStudentId = nil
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

    private func enroll() async {
        guard let classId = classId(), let studentId = pendingStudentId else {
            busy = false
            return
        }
        do {
            let api = api
            try await keys.run("enroll", "\(classId)|\(studentId)") {
                try await api.enroll(classId: classId, studentId: studentId, key: $0)
            }
        } catch {
            busy = false
            if (error as? APIError)?.retryable == false {
                // Server từ chối hẳn (hết hạn mức gói, lớp đã lưu trữ…): báo lý do, thôi giữ em này để thêm em khác.
                pendingStudentId = nil
                pendingStudent = nil
                onMessage(Self.studentError(error))
            } else {
                enrollFailed = true
            }
            return
        }
        if let pendingStudent { added.append(pendingStudent) }
        pendingStudentId = nil
        pendingStudent = nil
        // Thêm xong: form trống cho học viên tiếp theo.
        name = ""
        phone = ""
        busy = false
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
