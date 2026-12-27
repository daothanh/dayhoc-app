import Foundation

// [T07f] Luật của form sửa hồ sơ học sinh. Cùng ca kiểm thử với `StudentEditRulesTest` bên Android.

let maxGuardians = 2
let nameMax = 120
let schoolMax = 120
let schoolClassMax = 40
let studentNoteMax = 1000
let phoneMax = 20
let emailMax = 254

/// Một thẻ phụ huynh của form. `original` `nil` = vừa thêm; `removed` = sẽ gỡ khi lưu, giữ nguyên nội dung để hoàn tác.
struct GuardianEdit: Equatable, Identifiable {
    let key: Int
    var original: GuardianDTO?
    var fullName = ""
    var relation = "guardian"
    var phone = ""
    var email = ""
    var removed = false
    var id: Int { key }
}

/// `dob` là ngày ISO của API, rỗng = chưa có.
struct StudentEdit: Equatable {
    var fullName: String
    var dob: String
    var school: String
    var schoolClass: String
    var note: String
    var guardians: [GuardianEdit]

    /// Danh sách sẽ gửi, đúng thứ tự: `guardians.N` trong lỗi 422 là chỉ số ở đây.
    var kept: [GuardianEdit] { guardians.filter { !$0.removed } }
}

func studentEditOf(_ p: StudentProfileDTO) -> StudentEdit {
    StudentEdit(
        fullName: p.fullName, dob: p.dob ?? "", school: p.school ?? "", schoolClass: p.schoolClass ?? "", note: p.note ?? "",
        guardians: p.guardians.enumerated().map { i, g in
            GuardianEdit(key: i, original: g, fullName: g.fullName, relation: g.relation, phone: g.phone ?? "", email: g.email ?? "")
        }
    )
}

/// Em chỉ còn lớp đã lưu trữ thì không sửa được (L5); lớp chỉ đọc vì vượt gói vẫn sửa được.
func canEditProfile(_ p: StudentProfileDTO) -> Bool { p.enrollments.isEmpty || p.enrollments.contains { $0.classStatus != "archived" } }

private func trimmed(_ s: String) -> String { s.trimmingCharacters(in: .whitespacesAndNewlines) }
private func orNil(_ s: String) -> String? { trimmed(s).isEmpty ? nil : trimmed(s) }
private func json(_ s: String?) -> JSONValue { s.map(JSONValue.string) ?? .null }

/// Số sẽ gửi. Chỉ khác cách viết thì giữ đúng chuỗi cũ: server so nguyên văn, khác một dấu cách là thu hồi link mời.
func phoneOf(_ g: GuardianEdit) -> String? {
    let phone = normalizePhone(g.phone)
    if let old = g.original?.phone, phone == normalizePhone(old) { return old }
    return phone
}

func phoneChanged(_ g: GuardianEdit) -> Bool { phoneOf(g) != g.original?.phone }

func emailChanged(_ g: GuardianEdit) -> Bool { orNil(g.email) != g.original?.email }

/// Lưu thì link đang chờ của người này hết hiệu lực (A3).
func losesInvite(_ g: GuardianEdit) -> Bool {
    !g.removed && g.original?.inviteStatus == "invited" && (phoneChanged(g) || emailChanged(g))
}

/// Người đã kích hoạt sắp bị gỡ: phải hỏi lại (A4).
func removedActivated(_ e: StudentEdit) -> [GuardianEdit] { e.guardians.filter { $0.removed && $0.original?.inviteStatus == "activated" } }

func keepsActivated(_ e: StudentEdit) -> Bool { e.kept.contains { $0.original?.inviteStatus == "activated" } }

/// Một ô của form; `name` trùng tên trường của API, `guardian` là `GuardianEdit.key`.
struct EditField: Hashable {
    let name: String
    var guardian: Int?

    init(_ name: String, _ guardian: Int? = nil) {
        self.name = name
        self.guardian = guardian
    }
}

private let studentFields = ["fullName", "dob", "schoolClass", "school", "note"]
private let guardianFields = ["fullName", "relation", "phone", "email"]

/// Ô sai, theo thứ tự trên màn.
func editErrors(_ e: StudentEdit) -> [EditField] {
    var out: [EditField] = []
    if trimmed(e.fullName).isEmpty { out.append(EditField("fullName")) }
    for g in e.kept {
        if trimmed(g.fullName).isEmpty { out.append(EditField("fullName", g.key)) }
        if !trimmed(g.phone).isEmpty, phoneOf(g).map({ phoneChanged(g) && !isValidPhone($0) }) ?? true { out.append(EditField("phone", g.key)) }
        if !trimmed(g.email).isEmpty, emailChanged(g), !isValidEmail(g.email) { out.append(EditField("email", g.key)) }
    }
    return out
}

/// Body của `PATCH`. Có `guardians` là thay cả danh sách nên luôn gửi đủ mọi người còn giữ, kèm SĐT và email. Phụ huynh không đổi gì
/// và `withGuardians` = `false` thì bỏ hẳn khóa này, để không gỡ nhầm người vừa thêm ở máy khác.
func studentPatch(_ base: StudentProfileDTO, _ e: StudentEdit, withGuardians: Bool) -> JSONBody {
    var fields: [String: JSONValue] = [
        "fullName": .string(trimmed(e.fullName)), "dob": json(orNil(e.dob)), "school": json(orNil(e.school)),
        "schoolClass": json(orNil(e.schoolClass)), "note": json(orNil(e.note)),
    ]
    if withGuardians || e.guardians != studentEditOf(base).guardians {
        fields["guardians"] = .array(e.kept.map { g in
            var item: [String: JSONValue] = [
                "fullName": .string(trimmed(g.fullName)), "relation": .string(g.relation), "phone": json(phoneOf(g)), "email": json(orNil(g.email)),
            ]
            if let id = g.original?.id { item["id"] = .string(id) }
            return .object(item)
        })
    }
    return JSONBody(fields)
}

private func guardianPath(_ path: String) -> (index: Int, field: String)? {
    guard let m = path.wholeMatch(of: #/guardians\.(\d+)\.(\w+)/#), let i = Int(m.1) else { return nil }
    return (i, String(m.2))
}

/// Phụ huynh trong form không còn thuộc học sinh: danh sách vừa được sửa ở máy khác.
func guardiansStale(_ errors: [String: [String]]) -> Bool { errors.keys.contains { guardianPath($0)?.field == "id" } }

/// Lỗi 422 theo trường, đưa về đúng ô; trường form không có thì bỏ.
func serverFieldErrors(_ errors: [String: [String]], sent: [GuardianEdit]) -> [EditField: String] {
    var out: [EditField: String] = [:]
    for (path, texts) in errors {
        let text = texts.first ?? ""
        if let g = guardianPath(path) {
            if sent.indices.contains(g.index), guardianFields.contains(g.field) { out[EditField(g.field, sent[g.index].key)] = text }
        } else if studentFields.contains(path) {
            out[EditField(path)] = text
        }
    }
    return out
}

/// Ô đầu tiên trên màn trong `fields`: lỗi của server là từ điển, không có thứ tự.
func firstField(_ fields: Set<EditField>, _ e: StudentEdit) -> EditField? {
    (studentFields.map { EditField($0) } + e.guardians.flatMap { g in guardianFields.map { EditField($0, g.key) } }).first(where: fields.contains)
}
