import Foundation
import Observation

/// [P04] Báo vắng: buổi tuần này và tuần sau (hai lần gọi `attendance?week=`), đánh dấu buổi đã báo (`absence-requests`).
/// Chỉ gửi khi có mạng. `Idempotency-Key` giữ khi thử lại sau lỗi có thể đã tới server (mạng, 5xx, đang xử lý), đổi sau lỗi khác.
/// Cùng ca kiểm thử với `AbsenceViewModelTest` bên Android.
@Observable @MainActor
final class AbsenceModel {
    enum Phase: Equatable { case loading, failed, form, done }

    private(set) var phase: Phase = .loading
    private(set) var options: [AbsenceOption] = []
    private(set) var selectedId: String?
    var reason: AbsenceReason?
    /// Cắt ở 300 đơn vị UTF-16 như backend (zod `max(300)`), bỏ trọn ký tự cuối, không cắt đôi emoji.
    var note = "" { didSet { if note.utf16.count > absenceNoteMax { note = truncatedNote(note) } } }
    private(set) var sending = false
    /// Lỗi gửi gần nhất; màn báo một lần rồi gọi `errorShown()`.
    private(set) var error: AbsenceError?
    private(set) var offline = false
    /// Báo vắng vừa ghi nhận (P04a).
    private(set) var done: AbsenceDTO?
    /// 403 `CONSENT_REQUIRED`: đóng màn, tab Con tải lại và mở P01a.
    private(set) var consentRequired = false
    /// classId → buổi vắng có phép có tính học phí không; lớp thiếu trường (backend cũ) không có ở đây.
    private(set) var chargeExcused: [String: Bool] = [:]

    let studentId: String
    let timeZone: TimeZone
    private let preferred: String?
    private let source: any ParentDataSource
    private let connectivity: any ConnectivityMonitor
    private let now: () -> Date
    private var key: String?
    /// Body của lần gửi gần nhất: chỉ dùng lại `key` khi body y hệt (đổi lý do/ghi chú mà giữ khóa thì server trả bản cũ hoặc 422).
    private var lastBody: AbsenceBody?
    private var loading = false

    init(
        source: any ParentDataSource,
        studentId: String,
        preferredSessionId: String? = nil,
        connectivity: any ConnectivityMonitor,
        now: @escaping () -> Date = Date.init,
        timeZone: TimeZone = .current
    ) {
        self.source = source
        self.studentId = studentId
        preferred = preferredSessionId
        self.connectivity = connectivity
        self.now = now
        self.timeZone = timeZone
        offline = !connectivity.isOnline
    }

    var selected: AbsenceOption? { options.first { $0.sessionId == selectedId } }
    var feeNotice: LocalizedStringResource { absenceFeeNotice(selected.flatMap { chargeExcused[$0.classId] }) }
    var canSubmit: Bool { !offline && !sending && DayHoc.canSubmit(selected, reason: reason, note: note) }
    /// Đã chọn lý do hoặc gõ ghi chú: đóng màn phải hỏi (Figma C13). Buổi chọn sẵn không tính.
    var hasInput: Bool { phase == .form && (reason != nil || !note.isEmpty) }

    /// Theo dõi mạng suốt đời màn.
    func watchConnectivity() async {
        for await online in connectivity.updates() { offline = !online }
    }

    func load(keepSelection: Bool = false) async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        if !keepSelection { phase = .loading }
        do {
            // Chỉ để hiện dòng học phí theo lớp, chạy song song; lỗi thì giữ bản trước (lần đầu: câu chung).
            async let students = softStudents()
            let reported = Set(try await source.absences(studentId: studentId).map(\.sessionId))
            let current = try await source.attendance(studentId: studentId, week: nil)
            let next = try await source.attendance(studentId: studentId, week: Self.plusWeek(current.weekStart))
            let list = absenceOptions([current, next], reported: reported, now: now())
            if let list = try await students {
                let classes = list.first { $0.id == studentId }?.classes ?? []
                chargeExcused = Dictionary(classes.compactMap { c in c.chargeExcused.map { (c.id, $0) } }, uniquingKeysWith: { a, _ in a })
            }
            let keep = keepSelection ? selectedId : preferred
            options = list
            selectedId = nextBookable(list, preferred: keep ?? preferred)?.sessionId
            phase = .form
        } catch {
            if error is CancellationError { return }
            if (error as? APIError)?.consentTermsVersion != nil {
                consentRequired = true
            } else if !keepSelection {
                phase = .failed
            }
        }
    }

    /// `nil` khi lỗi (trừ hủy: ném tiếp để `load` dừng).
    private func softStudents() async throws -> [FamilyStudentDTO]? {
        do {
            return try await source.students()
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            return nil
        }
    }

    func select(_ id: String) {
        if options.contains(where: { $0.sessionId == id && !$0.reported }) { selectedId = id }
    }

    func errorShown() { error = nil }

    /// "Gửi báo vắng" và "Thử lại" của thông báo lỗi.
    func submit() async {
        guard canSubmit, let option = selected, let reason else { return }
        let trimmed = note.trimmingCharacters(in: .whitespacesAndNewlines)
        let body = AbsenceBody(sessionId: option.sessionId, studentId: studentId, reason: reason.rawValue, note: trimmed.isEmpty ? nil : trimmed)
        let k = (body == lastBody ? key : nil) ?? UUID().uuidString.lowercased()
        key = k
        lastBody = body
        sending = true
        error = nil
        do {
            done = try await source.reportAbsence(body, key: k)
            key = nil
            sending = false
            phase = .done
        } catch {
            sending = false
            let api = error as? APIError ?? APIError(kind: .invalidResponse)
            if !api.retryable { key = nil }
            if api.consentTermsVersion != nil {
                consentRequired = true
                return
            }
            let e = AbsenceError(api)
            self.error = e
            if e.needsRefresh { await load(keepSelection: true) }
        }
    }

    /// "YYYY-MM-DD" + 7 ngày (lịch Gregorian, không phụ thuộc múi giờ).
    nonisolated static func plusWeek(_ day: String) -> String? {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(secondsFromGMT: 0)!
        let p = day.split(separator: "-").compactMap { Int($0) }
        guard p.count == 3, let d = cal.date(from: DateComponents(year: p[0], month: p[1], day: p[2])),
              let n = cal.date(byAdding: .day, value: 7, to: d) else { return nil }
        let c = cal.dateComponents([.year, .month, .day], from: n)
        return String(format: "%04d-%02d-%02d", c.year!, c.month!, c.day!)
    }
}
