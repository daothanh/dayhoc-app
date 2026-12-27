import Foundation
import Observation

/// [T07c] Nhập học sinh từ Excel/CSV (US-1.5): đọc file trên máy → server kiểm tra, trả bản xem trước (không ghi gì)
/// → giáo viên sửa dòng lỗi hoặc "Nhập n học sinh" (chỉ gửi dòng hợp lệ; dòng đã trong lớp bỏ qua).
/// Cùng ca kiểm thử với `StudentImportViewModelTest` bên Android.
@Observable @MainActor
final class StudentImportModel {
    private(set) var fileName: String?
    private(set) var rows: [ImportRow] = []
    private(set) var preview: StudentImportResultDTO?
    /// Đang chờ bản xem trước.
    private(set) var loading = false
    private(set) var saving = false
    /// Lỗi đọc file (chưa có bản xem trước).
    private(set) var fileError: ImportFileResult.Reason?
    /// Lỗi mạng khi xem trước: hiện "Thử lại".
    private(set) var previewFailed = false
    /// Đã nhập xong: số học sinh vào lớp.
    private(set) var done: Int?
    /// Thông báo một lần; màn hiện rồi xóa.
    var message: String?

    let classId: String
    private let source: any ClassesDataSource
    /// Hộp thoại chạm giới hạn gói.
    let gate: PlanGate
    @ObservationIgnored private let keys = IdempotencyKeys()
    /// Tăng mỗi lần xem trước: kết quả của lần cũ về muộn thì bỏ.
    @ObservationIgnored private var generation = 0

    init(source: any ClassesDataSource, plan: PlanClient, classId: String) {
        self.source = source
        self.classId = classId
        gate = PlanGate(client: plan)
    }

    private func results(_ status: Set<String>) -> [ImportRowResultDTO] { (preview?.rows ?? []).filter { status.contains($0.status) } }
    var invalid: [ImportRowResultDTO] { results(["invalid"]) }
    var enrolled: [ImportRowResultDTO] { results(["already_enrolled"]) }
    var valid: [ImportRowResultDTO] { results(["new", "existing"]) }
    func row(_ n: Int) -> ImportRow? { rows.first { $0.row == n } }

    func load(_ data: Data, fileName: String) async { await load(fileName: fileName) { data } }

    /// `read` trả `nil` khi file quá lớn.

    /// Đọc và phân tích file ngoài main actor (file lớn, iCloud phải tải về); trong lúc đó màn hiện vòng quay.
    func load(fileName: String, read: @escaping @Sendable () -> Data?) async {
        guard !loading, !saving else { return }
        loading = true
        let result = await Task.detached { read().map { readImportFile($0, fileName: fileName) } ?? .failed(.tooLarge) }.value
        loading = false
        switch result {
        case .failed(let reason):
            self.fileName = fileName
            rows = []
            preview = nil
            fileError = reason
            previewFailed = false
            done = nil
        case .ok(let parsed):
            self.fileName = fileName
            rows = parsed
            preview = nil
            fileError = nil
            done = nil
            await refreshPreview()
        }
    }

    /// Sửa một dòng lỗi rồi kiểm tra lại cả danh sách.
    func edit(_ updated: ImportRow) async {
        guard !saving else { return }
        gate.edited()
        rows = rows.map { $0.row == updated.row ? updated : $0 }
        await refreshPreview()
    }

    /// Xem trước không ghi gì: mỗi lần một khóa mới.
    func refreshPreview() async {
        guard !rows.isEmpty else { return }
        generation += 1
        let mine = generation
        loading = true
        previewFailed = false
        do {
            let result = try await source.importStudents(classId, StudentImportRequest(commit: false, rows: rows), key: UUID().uuidString.lowercased())
            guard mine == generation else { return }
            loading = false
            preview = result
        } catch {
            guard mine == generation else { return }
            loading = false
            previewFailed = true
            message = Self.errorText(error)
        }
    }

    /// "Nhập n học sinh": gửi các dòng hợp lệ; thử lại cùng nội dung dùng lại khóa (không nhập hai lần).
    func commit() async {
        await commit(recheckLimit: true)
    }

    private func commit(recheckLimit: Bool) async {
        let keep = Set(valid.map(\.row))
        let body = StudentImportRequest(commit: true, rows: rows.filter { keep.contains($0.row) })
        guard !saving, !loading, !previewFailed, !body.rows.isEmpty else { return }
        gate.edited()
        let over = (preview?.plan).flatMap { $0.exceeds && !gate.autoSaving ? $0 : nil }
        if over != nil, recheckLimit {
            // Chỗ trống có thể đã thay đổi từ lúc xem trước.
            await refreshPreview()
            await commit(recheckLimit: false)
            return
        }
        saving = true
        if let over {
            let limit = over.limit ?? 0
            let saveNow = await gate.open(
                PlanLimit(kind: .import, limit: limit, current: over.current, over: over.current + over.adding - limit, count: over.adding)
            ) { [weak self] in await self?.commit() }
            if !saveNow {
                saving = false
                return
            }
        }
        do {
            let result = try await keys.run("import", (classId, body)) { key in
                try await gate.waiting { try await source.importStudents(classId, body, key: key) }
            }
            let pro = await gate.saved()
            saving = false
            done = result.enrolled
            if pro { message = String(localized: "plan.savedImport") }
        } catch {
            let e = error as? APIError
            if let e, isPlanLimit(e) {
                let saveNow = await gate.open(planLimit(e, kind: .import)) { [weak self] in await self?.commit() }
                saving = false
                if saveNow { await commit() }
                return
            }
            let reason = Self.errorText(error)
            let noted = e.map { gate.failed($0, reason: reason) } == true
            saving = false
            if !noted { message = reason }
            // Dữ liệu trên server đổi sau bản xem trước (vd em khác vừa vào lớp): xem lại.
            if let status = e?.status, status == 422 { await refreshPreview() }
        }
    }

    private static func errorText(_ error: any Error) -> String {
        let e = error as? APIError
        if e?.kind == .offline || e?.kind == .timeout { return String(localized: "error.offline") }
        if e?.code == "PLAN_LIMIT_EXCEEDED" { return String(localized: "students.errorLimit") }
        if e?.code == "READONLY_PLAN_LIMIT" { return String(localized: "classSettings.readOnly") }
        if e?.code == "CONFLICT_STALE" { return String(localized: "import.errorArchived") }
        if e?.status == 422 { return String(localized: "import.errorChanged") }
        return String(localized: "onboarding.errorGeneric")
    }
}
