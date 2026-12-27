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
    var name = ""
    var phone = ""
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

    private let api: OnboardingAPI
    @ObservationIgnored private let keys = IdempotencyKeys()
    @ObservationIgnored private var draftStudentId: String?
    @ObservationIgnored private var pendingStudentId: String?
    @ObservationIgnored private var pendingStudent: AddedStudent?
    /// Ngày vào lớp giáo viên đã đồng ý cho em đang chờ; `nil` = hôm nay.
    @ObservationIgnored private var pendingJoinedOn: String?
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

    /// "Cho vào lớp từ 01/01": gửi lại với ngày đề nghị; nội dung đổi nên khóa cũng mới.
    /// Nhận `block` từ hộp thoại: SwiftUI có thể đóng hộp (xóa `blocked`) trước khi nút chạy.
    func joinLater(_ block: EnrollBlock?) async {
        guard let from = block?.from, pendingStudentId != nil, !busy else { return }
        pendingJoinedOn = from
        blocked = nil
        busy = true
        await enroll()
    }

    /// "Để sau": thôi em này, phần đã nhập còn nguyên.
    func dismissBlocked() {
        forgetPending()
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
            enrolled = try await keys.run("enroll", "\(classId)|\(studentId)|\(joinedOn ?? "")") {
                try await api.enroll(classId: classId, studentId: studentId, joinedOn: joinedOn, key: $0)
            }
        } catch {
            let e = error as? APIError
            let dateError = e.flatMap { $0.fieldErrors["joinedOn"].flatMap(\.first) }
            if e?.retryable == true {
                busy = false
                enrollFailed = true
            } else if let dateError {
                // Đã gửi lại với ngày đề nghị mà vẫn bị chặn: chỉ báo, không đề nghị nữa.
                let from = pendingJoinedOn == nil ? earliestJoin(dateError, today: today()) : nil
                busy = false
                enrollFailed = false
                blocked = EnrollBlock(message: dateError, from: from)
            } else {
                // Server từ chối hẳn (hết hạn mức gói, lớp đã lưu trữ…): báo lý do, thôi giữ em này để thêm em khác.
                forgetPending()
                busy = false
                enrollFailed = false
                onMessage(Self.studentError(error))
            }
            return
        }
        let added = pendingStudent
        forgetPending()
        if let added { self.added.append(added) }
        // Thêm xong: form trống cho học viên tiếp theo.
        name = ""
        phone = ""
        busy = false
        if let added, let joined = enrolled.joinedOn, joined > today() {
            // Chưa tới ngày thì danh sách lớp chưa có em: nói rõ để giáo viên không thêm lại.
            onMessage(String(localized: "studentJoin.from \(added.name) \(dayMonth(joined))"))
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
