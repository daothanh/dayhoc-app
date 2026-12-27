import Foundation

// Luật của màn Chi tiết hóa đơn giáo viên (T10a), cùng ca kiểm thử với `InvoiceDetailRulesTest` bên Android.

/// Loại dòng hóa đơn (`InvoiceLineKind`); giá trị lạ → `.other`, hiện như dòng thường.
enum LineKind: String {
    case session, monthly, courseInstallment = "course_installment", carryOver = "carry_over", prevAdjustment = "prev_adjustment"
    case discount, surcharge, manualAdjustment = "manual_adjustment", other

    static func from(_ wire: String) -> LineKind { wire == "other" ? .other : LineKind(rawValue: wire) ?? .other }
}

/// Lý do buổi không tính tiền (`SessionNotChargedReason`).
enum NotCharged: String {
    case excused = "excused_not_charged", unexcused = "unexcused_not_charged", cancelled, makeup, notMarked = "not_marked"
}

/// Lý do không tính của dòng buổi; `nil` với dòng có tính tiền hoặc không phải dòng buổi.
func notCharged(_ line: InvoiceLineDTO) -> NotCharged? {
    guard LineKind.from(line.kind) == .session, !line.charged, let r = line.notChargedReason else { return nil }
    return NotCharged(rawValue: r)
}

/// Ba khối của T10a: TỪNG BUỔI, KHÁC (dòng gốc theo tháng/khóa, nợ kỳ trước), ĐIỀU CHỈNH. Giữ thứ tự server trong mỗi khối.
struct LineGroups: Equatable {
    let sessions: [InvoiceLineDTO]
    let other: [InvoiceLineDTO]
    let adjustments: [InvoiceLineDTO]
}

private let adjustmentKinds: Set<LineKind> = [.discount, .surcharge, .manualAdjustment, .prevAdjustment]

func groupLines(_ lines: [InvoiceLineDTO]) -> LineGroups {
    LineGroups(
        sessions: lines.filter { LineKind.from($0.kind) == .session },
        other: lines.filter { let k = LineKind.from($0.kind); return k != .session && !adjustmentKinds.contains(k) },
        adjustments: lines.filter { adjustmentKinds.contains(LineKind.from($0.kind)) }
    )
}

/// Số buổi hiện trước khi bấm "Xem N buổi khác".
let sessionsPreview = 5

func visibleSessions(_ sessions: [InvoiceLineDTO], expanded: Bool) -> [InvoiceLineDTO] {
    expanded ? sessions : Array(sessions.prefix(sessionsPreview))
}

/// N của "Xem N buổi khác"; 0 = không có nút.
func hiddenSessions(_ sessions: [InvoiceLineDTO], expanded: Bool) -> Int { expanded ? 0 : max(0, sessions.count - sessionsPreview) }

/// Nhãn thay cho `description` của dòng: Điều chỉnh kỳ trước, Đợt x/y. `nil` = tiêu đề là `description`.
/// Dòng có nhãn đưa `description` xuống phụ đề (`lineSubtitleParts`).
enum LineLabel: Equatable { case prevAdjustment, installment }

func lineLabel(_ line: InvoiceLineDTO, _ inv: TeacherInvoiceDTO) -> LineLabel? {
    switch LineKind.from(line.kind) {
    case .prevAdjustment: .prevAdjustment
    case .courseInstallment: inv.installmentNo != nil && inv.installmentCount != nil ? .installment : nil
    default: nil
    }
}

/// Phụ đề dòng không phải buổi: mô tả (khi tiêu đề là nhãn), lớp, lý do điều chỉnh; nối bằng " · ".
func lineSubtitleParts(_ line: InvoiceLineDTO, _ inv: TeacherInvoiceDTO) -> [String] {
    [lineLabel(line, inv) != nil ? line.description : nil, line.className, line.adjustmentReason]
        .compactMap { $0 }
        .filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
}

/// Dòng tiền ở thẻ tổng: bản nháp, đã hủy chỉ có Tổng (server trả còn nợ 0); đã phát hành thêm Đã trả, Còn nợ, Chuyển kỳ sau (khi có).
enum MoneyRow: Equatable { case total, paid, remaining, carried }

struct MoneyLine: Equatable {
    let row: MoneyRow
    let amount: Int
}

func moneyRows(_ inv: TeacherInvoiceDTO) -> [MoneyLine] {
    switch InvoiceStatus(rawValue: inv.status) {
    case .draft, .void: return [MoneyLine(row: .total, amount: inv.totalAmount)]
    default:
        var rows = [MoneyLine(row: .total, amount: inv.totalAmount), MoneyLine(row: .paid, amount: inv.paidAmount), MoneyLine(row: .remaining, amount: inv.remainingAmount)]
        if inv.carriedAmount > 0 { rows.append(MoneyLine(row: .carried, amount: inv.carriedAmount)) }
        return rows
    }
}

/// Trần dòng điều chỉnh của server, tính chung giảm trừ tay và phụ thu.
let maxAdjustments = 20

func adjustmentCount(_ inv: TeacherInvoiceDTO) -> Int {
    inv.lines.filter { let k = LineKind.from($0.kind); return k == .manualAdjustment || k == .surcharge }.count
}

func isDraftInvoice(_ inv: TeacherInvoiceDTO) -> Bool { InvoiceStatus(rawValue: inv.status) == .draft }

/// Học viên để mở Công nợ từ T10a; `nil` = bản nháp hoặc server cũ, ẩn dòng.
func debtStudentId(_ inv: TeacherInvoiceDTO) -> String? { isDraftInvoice(inv) ? nil : inv.studentId }

/// Nút [+ Giảm trừ] [+ Phụ thu] hiện ở bản nháp.
func showAdjust(_ inv: TeacherInvoiceDTO) -> Bool { isDraftInvoice(inv) }

/// Bản nháp đã đủ `maxAdjustments` dòng: nút tắt kèm "Đã đạt tối đa 20 điều chỉnh".
func adjustLimitReached(_ inv: TeacherInvoiceDTO) -> Bool { isDraftInvoice(inv) && adjustmentCount(inv) >= maxAdjustments }

func canAdjust(_ inv: TeacherInvoiceDTO) -> Bool { showAdjust(inv) && !adjustLimitReached(inv) }

/// "Hủy hóa đơn" trong menu: ẩn, bật, hoặc tắt kèm "Hủy các khoản thu trước" (hủy khoản thu làm ở PR sau).
enum VoidAction: Equatable { case hidden, enabled, paymentsFirst }

/// Server chỉ hủy hóa đơn `issued` chưa có khoản thu, chưa chuyển nợ sang kỳ sau và không mang dòng nợ kỳ trước.
/// Bản nháp, đã hủy, đã trả đủ, chờ xác nhận chưa có khoản thu, có chuyển kỳ → ẩn; đã có khoản thu → tắt.
func voidAction(_ inv: TeacherInvoiceDTO) -> VoidAction {
    let status = InvoiceStatus(rawValue: inv.status)
    if status == .draft || status == .void || status == .paid { return .hidden }
    if inv.carriedAmount > 0 || inv.lines.contains(where: { LineKind.from($0.kind) == .carryOver }) { return .hidden }
    if inv.paidAmount > 0 { return .paymentsFirst }
    return status == .issued ? .enabled : .hidden
}

/// Giảm trừ → `manual_adjustment` số âm; Phụ thu → `surcharge` số dương.
enum AdjustType: String, Identifiable {
    case discount = "manual_adjustment", surcharge

    var id: String { rawValue }
}

let descriptionMax = 200
let reasonMax = 300
let adjustAmountMax = 1_000_000_000

enum AdjustField: Hashable { case amount, description, reason }

enum FieldProblem: Equatable { case required, tooLong, invalid }

/// Ô chữ bắt buộc: trống (sau khi bỏ khoảng trắng) hoặc dài quá `max` đơn vị UTF-16 (cùng cách đếm với server).
func textProblem(_ s: String, max: Int) -> FieldProblem? {
    let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
    if t.isEmpty { return .required }
    return t.utf16.count > max ? .tooLong : nil
}

/// Số tiền nhập (chỉ chữ số) → VND; trống hoặc quá dài → `nil`.
func parseAmount(_ digits: String) -> Int? {
    let d = digits.filter(\.isASCII).filter(\.isNumber)
    guard !d.isEmpty, d.count <= 12 else { return nil }
    return Int(d)
}

func adjustProblems(amount: String, description: String, reason: String) -> [AdjustField: FieldProblem] {
    var out: [AdjustField: FieldProblem] = [:]
    if let value = parseAmount(amount), value > 0 {
        if value > adjustAmountMax { out[.amount] = .tooLong }
    } else {
        out[.amount] = .required
    }
    if let p = textProblem(description, max: descriptionMax) { out[.description] = p }
    if let p = textProblem(reason, max: reasonMax) { out[.reason] = p }
    return out
}

/// Body của `POST invoices/{id}/adjustments`; gọi sau khi `adjustProblems` rỗng.
func adjustmentRequest(_ type: AdjustType, amount: Int, description: String, reason: String) -> AdjustmentRequest {
    AdjustmentRequest(
        amount: type == .discount ? -amount : amount,
        description: description.trimmingCharacters(in: .whitespacesAndNewlines),
        adjustmentReason: reason.trimmingCharacters(in: .whitespacesAndNewlines),
        kind: type.rawValue
    )
}

/// Lỗi ghi (điều chỉnh, hủy) → thông báo. `.network`: mất mạng, hết giờ, 5xx, 2xx không giải mã được — chưa rõ server đã nhận chưa.
/// Từ `.newerPeriod` tới `.alreadyVoid`: `details.reason` khi server từ chối hủy (`voidError`), hóa đơn giữ nguyên.
enum InvoiceWriteError: Equatable {
    case network, immutable, stale, validation, inProgress, rateLimited, notFound, generic
    case newerPeriod, nothingToBill, overLimit, notIssued, carryOver, alreadyVoid

    /// Lệnh có thể đã được lưu.
    var unsure: Bool { self == .network || self == .inProgress }
}

func invoiceWriteError(_ e: APIError) -> InvoiceWriteError {
    guard e.kind == .http else { return .network }
    switch (e.code, e.status) {
    case ("INVOICE_IMMUTABLE", _): return .immutable
    case ("CONFLICT_STALE", _): return .stale
    case ("IDEMPOTENCY_IN_PROGRESS", _): return .inProgress
    case ("VALIDATION_FAILED", _): return .validation
    case ("RATE_LIMITED", _), (_, 429): return .rateLimited
    case (_, 404): return .notFound
    case (_, let s?) where s >= 500: return .network
    default: return .generic
    }
}

/// Lỗi theo trường của 422 → ô của sheet điều chỉnh. Chữ của server không hiện (có thể tiếng Anh); trường lạ bỏ qua.
func adjustFieldErrors(_ e: APIError) -> [AdjustField: FieldProblem] {
    var out: [AdjustField: FieldProblem] = [:]
    for key in e.fieldErrors.keys {
        switch key {
        case "amount": out[.amount] = .invalid
        case "description": out[.description] = .invalid
        case "adjustmentReason": out[.reason] = .invalid
        default: break
        }
    }
    return out
}

// Hủy kèm hóa đơn thay thế (backend#239). A = hóa đơn đã hủy, B = hóa đơn thay thế.

/// Hai cách hủy, không chọn sẵn.
enum VoidChoice: CaseIterable { case replace, voidOnly }

func voidRequest(_ choice: VoidChoice, reason: String) -> VoidInvoiceRequest {
    VoidInvoiceRequest(reason: reason.trimmingCharacters(in: .whitespacesAndNewlines), createReplacementDraft: choice == .replace ? true : nil)
}

/// Lỗi của lệnh hủy. `reason` thiếu hoặc lạ → `.stale` (câu chung).
func voidError(_ e: APIError) -> InvoiceWriteError {
    let error = invoiceWriteError(e)
    guard error == .stale else { return error }
    return switch e.reason {
    case "newer_period": .newerPeriod
    case "nothing_to_bill": .nothingToBill
    case "over_limit": .overLimit
    case "not_issued": .notIssued
    case "carry_over": .carryOver
    case "already_void": .alreadyVoid
    default: .stale
    }
}

/// Lỗi báo ngay trong hộp thoại hủy: thử lại cùng nội dung, hoặc đổi sang "Chỉ hủy". Lỗi khác đóng hộp thoại.
func keepsVoidDialog(_ e: InvoiceWriteError) -> Bool {
    switch e {
    case .network, .inProgress, .rateLimited, .newerPeriod, .nothingToBill, .overLimit: true
    default: false
    }
}

/// Điểm danh chỉ sửa được tới hết ngày thứ 7 sau buổi (luật của server).
private let attendanceEditDays = 7

/// Có dòng buổi mà `today` (`YYYY-MM-DD`, múi giờ trung tâm) không còn sửa điểm danh được.
func hasLockedSession(_ inv: TeacherInvoiceDTO, today: String) -> Bool {
    var cal = Calendar(identifier: .gregorian)
    cal.timeZone = .gmt
    return inv.lines.contains { l in
        guard LineKind.from(l.kind) == .session, let day = l.sessionDate.flatMap(parseDay),
              let last = cal.date(from: DateComponents(year: day.year, month: day.month, day: (day.day ?? 0) + attendanceEditDays)) else { return false }
        return today > dayString(last, .gmt)
    }
}

/// Phát sinh: tổng các dòng ngoài `carry_over`.
func incurred(_ inv: TeacherInvoiceDTO) -> Int { inv.lines.filter { LineKind.from($0.kind) != .carryOver }.map(\.amount).reduce(0, +) }

/// `.send`: còn phải thu, gửi kèm VietQR. `.settle`: 0 đ do số dư hoặc điều chỉnh kỳ trước, chốt thành đã thanh toán.
/// `.blocked`: không có gì để chốt.
enum IssueMode: Equatable { case send, settle, blocked }

/// Chốt được hay không theo `issuable` của server; server cũ không trả thì phát sinh 0 đ là không chốt được.
func issueMode(_ inv: TeacherInvoiceDTO) -> IssueMode {
    guard inv.issuable ?? (incurred(inv) != 0) else { return .blocked }
    return inv.totalAmount > 0 ? .send : .settle
}

/// Nút chốt riêng ở bản nháp, không xét trạng thái kỳ. Không có phát sinh: nháp thường không có nút, hóa đơn thay thế có nút khóa.
func showIssue(_ inv: TeacherInvoiceDTO) -> Bool {
    isDraftInvoice(inv) && inv.periodId != nil && (inv.replacesInvoiceId != nil || issueMode(inv) != .blocked)
}

/// Server không chốt vì tổng tính lại khác `expectedTotalAmount`.
func totalChanged(_ e: APIError) -> Bool { e.code == "CONFLICT_STALE" && e.reason == "total_changed" }

/// Dòng tay của `original` chưa có ở `replacement`: khớp theo loại và số tiền, mỗi dòng chỉ khớp một lần.
func missingAdjustments(original: TeacherInvoiceDTO, replacement: TeacherInvoiceDTO) -> [InvoiceLineDTO] {
    func manual(_ inv: TeacherInvoiceDTO) -> [InvoiceLineDTO] {
        inv.lines.filter { let k = LineKind.from($0.kind); return k == .manualAdjustment || k == .surcharge }
    }
    var added = manual(replacement)
    return manual(original).filter { line in
        guard let i = added.firstIndex(where: { $0.kind == line.kind && $0.amount == line.amount }) else { return true }
        added.remove(at: i)
        return false
    }
}

func duePassed(_ dueDate: String, today: String) -> Bool { parseDay(dueDate) != nil && today > dueDate }

enum IssueOutcome: Equatable { case sent, settled, zeroAmount, notDraft, failed }

/// Kết quả chốt một hóa đơn: xét `skipped` trước khi báo thành công.
func issueOutcome(_ r: IssueResultDTO) -> IssueOutcome {
    if r.skipped.contains(where: { $0.reason == "ZERO_AMOUNT" }) { return .zeroAmount }
    if r.skipped.contains(where: { $0.reason == "NOT_DRAFT" }) { return .notDraft }
    if r.issuedCount != 1 { return .failed }
    return r.totalAmount == 0 ? .settled : .sent
}
