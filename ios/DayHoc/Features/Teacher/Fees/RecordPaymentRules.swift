import Foundation

// Luật của sheet Đánh dấu đã thu (T11a) và lần ghi chưa rõ kết quả (L11–L16c), cùng ca kiểm thử với `RecordPaymentRulesTest` bên Android.

let paymentAmountMax = 100_000_000_000
let paymentNoteMax = 300

/// Backend giữ khóa 48 giờ; quá mốc này gửi lại có thể thành khoản thu thứ hai. Mili giây.
let resendWindowMs: Int64 = 47 * 60 * 60 * 1000

/// `note` trống thì bỏ hẳn khỏi JSON. `expectedRemainingAmount`: số còn nợ người dùng đang thấy, lệch thì server từ chối.
struct RecordPaymentRequest: Codable, Equatable, Sendable {
    let amount: Int
    let method: String
    let paidOn: String
    var note: String?
    let expectedRemainingAmount: Int
}

/// Body gửi đi luôn là chuỗi này đã lưu, kể cả lần đầu: bản app sau thêm trường vẫn gửi lại y nguyên.
func encodeBody(_ body: RecordPaymentRequest) throws -> String { String(decoding: try JSONEncoder().encode(body), as: UTF8.self) }

enum PayMethod: String { case transfer = "bank_transfer", cash }

/// L11: cùng điều kiện với gửi lời nhắc (L20).
func canRecord(_ inv: DebtInvoiceDTO) -> Bool { canRemind(inv) }

/// Ngày thu sớm nhất (`yyyy-MM-dd`) = ngày phát hành theo múi giờ tenant; `nil` = server cũ không trả, để server kiểm.
func firstPayDay(_ inv: DebtInvoiceDTO, _ zone: TimeZone) -> String? { inv.issuedAt.flatMap(parseInstant).map { dayString($0, zone) } }

/// Ngày thu trong khoảng cho phép: từ ngày phát hành tới hôm nay.
func canPayOn(_ inv: DebtInvoiceDTO, _ day: String, today: String, _ zone: TimeZone) -> Bool {
    day <= today && firstPayDay(inv, zone).map { day >= $0 } ?? true
}

enum RecordField { case amount, paidOn, note }

/// Lần gửi bị từ chối vì hóa đơn vừa đổi: đang tải số mới, hoặc tải chưa được.
enum Reload { case loading, failed }

/// Lỗi hiện trên nút ghi; không có lần ghi nào đang treo.
enum RecordError { case notSaved, rateLimited, generic }

struct RecordForm: Equatable, Identifiable {
    var invoice: DebtInvoiceDTO
    /// `yyyy-MM-dd`.
    var paidOn: String
    var full = true
    /// Chữ số của "Một phần".
    var typed = ""
    var method = PayMethod.transfer
    var note = ""
    /// Đã bấm ghi khi ô tiền trống.
    var missing = false
    /// Ô server báo sai.
    var rejected: Set<RecordField> = []
    var sending = false
    var error: RecordError?
    var reload: Reload?
    /// Hóa đơn vừa đổi nên chưa ghi; `changedFrom` = số còn nợ trước đó, `nil` khi số không đổi.
    var stale = false
    var changedFrom: Int?

    var id: String { invoice.id }
    var amount: Int { full ? invoice.remainingAmount : Int(typed) ?? 0 }
    var busy: Bool { sending || reload == .loading }
    var claimPending: Bool { recordBlock(invoice.status) == .claimPending }
}

/// Câu dưới ô số tiền.
enum AmountNote: Equatable {
    case full, short(missing: Int), exact
    /// Được phép thu thừa: báo ở banner, không báo ở ô.
    case over(excess: Int)
    case required, tooLarge
    /// L14a: phần thừa không trừ vào hóa đơn đã phát hành.
    case otherOpen
    /// L14b.
    case carriedMax(Int)
    case invalid

    /// Là lỗi, không cho ghi.
    var blocks: Bool {
        switch self {
        case .full, .short, .exact, .over: false
        case .required, .tooLarge, .otherOpen, .carriedMax, .invalid: true
        }
    }
}

/// `nil` = ô còn trống, chưa bấm ghi.
func amountNote(_ f: RecordForm, _ debt: StudentDebtDTO) -> AmountNote? {
    let remaining = f.invoice.remainingAmount
    if f.rejected.contains(.amount) { return .invalid }
    if f.full { return .full }
    if f.amount == 0 { return f.missing ? .required : nil }
    if f.amount > paymentAmountMax { return .tooLarge }
    if f.amount < remaining { return .short(missing: remaining - f.amount) }
    if f.amount == remaining { return .exact }
    if f.invoice.carriedAmount > 0 { return .carriedMax(remaining) }
    // So tổng của server nên đúng cả khi hóa đơn kia nằm ngoài `debtInvoicesMax` hóa đơn trả về.
    if debt.invoiceOutstandingAmount > remaining { return .otherOpen }
    return .over(excess: f.amount - remaining)
}

func recordHasProblem(_ f: RecordForm, _ debt: StudentDebtDTO) -> Bool { amountNote(f, debt)?.blocks == true || !f.rejected.isEmpty }

/// Tối đa một banner ở chân sheet; phản hồi của server thay banner nhập thừa.
enum RecordBanner: Equatable {
    case over(excess: Int), changed(from: Int?, to: Int, excess: Int?), reloadFailed
}

func recordBanner(_ f: RecordForm, _ debt: StudentDebtDTO) -> RecordBanner? {
    let excess: Int? = if case .over(let e) = amountNote(f, debt) { e } else { nil }
    if f.reload == .failed { return .reloadFailed }
    if f.stale { return .changed(from: f.changedFrom, to: f.invoice.remainingAmount, excess: excess) }
    return excess.map(RecordBanner.over)
}

func recordRequest(_ f: RecordForm) -> RecordPaymentRequest {
    let note = f.note.trimmingCharacters(in: .whitespacesAndNewlines)
    return RecordPaymentRequest(
        amount: f.amount, method: f.method.rawValue, paidOn: f.paidOn, note: note.isEmpty ? nil : note,
        expectedRemainingAmount: f.invoice.remainingAmount
    )
}

/// Trần 300 tính theo UTF-16 như server, không kể khoảng trắng hai đầu.
func noteTooLong(_ note: String) -> Bool { note.trimmingCharacters(in: .whitespacesAndNewlines).utf16.count > paymentNoteMax }

/// Số mới của hóa đơn về khi sheet đang mở: "Đủ" theo số mới, "Một phần" giữ số đã gõ.
func rebase(_ f: RecordForm, _ inv: DebtInvoiceDTO) -> RecordForm {
    let changed = inv.remainingAmount != f.invoice.remainingAmount
    var out = f
    out.invoice = inv
    out.reload = nil
    out.stale = f.stale || changed || f.reload != nil
    if changed { out.changedFrom = f.invoice.remainingAmount }
    return out
}

/// Vì sao hóa đơn không còn ghi thu được.
enum RecordBlock { case claimPending, paid, void, carried }

func recordBlock(_ status: String?) -> RecordBlock? {
    switch status.flatMap(InvoiceStatus.init) {
    case .pendingConfirmation: .claimPending
    case .paid: .paid
    case .void: .void
    // Chưa trả đủ mà hết còn nợ: phần còn lại đã sang hóa đơn kỳ sau.
    case .issued, .partiallyPaid: .carried
    case .draft, nil: nil
    }
}

private let inProgressCode = "IDEMPOTENCY_IN_PROGRESS"

/// Server đã trả lời dứt khoát là không ghi. 4xx không có mã đọc được (proxy, wifi công cộng), 5xx, mất mạng, chuyển hướng,
/// 2xx không giải mã được, `IDEMPOTENCY_IN_PROGRESS` thì không: chưa rõ kết quả, phải giữ dấu. Không dùng `APIError.retryable`: nó coi
/// 4xx không mã là dứt khoát.
private func isRefusal(_ e: APIError) -> Bool {
    e.kind == .http && (400..<500).contains(e.status ?? 0) && e.code?.isEmpty == false && e.code != inProgressCode
}

private struct RecordErrorBody: Decodable {
    struct Details: Decodable {
        var status: String?
        var remainingAmount: Int?
    }

    var details: Details?
}

private func details(_ e: APIError) -> RecordErrorBody.Details? {
    e.body.flatMap { try? JSONDecoder().decode(RecordErrorBody.self, from: $0) }?.details
}

/// Trạng thái hóa đơn server gửi kèm lời từ chối.
func refusedStatus(_ e: APIError) -> String? { details(e)?.status }

/// Lần gửi đầu bị từ chối hẳn: không ghi gì, xóa dấu.
enum RecordRejection: Equatable {
    /// Số còn nợ đã khác: giữ sheet, tải số mới.
    case stale
    /// `nil` khi server không cho biết trạng thái.
    case blocked(RecordBlock?)
    case gone
    case fields(Set<RecordField>)
    case failed(RecordError)
}

/// `nil` = chưa rõ kết quả.
func recordRejection(_ e: APIError) -> RecordRejection? {
    guard isRefusal(e) else { return nil }
    let known: [String: RecordField] = ["amount": .amount, "paidOn": .paidOn, "note": .note]
    let fields = Set(e.fieldErrors.keys.compactMap { known[$0] })
    if e.code == "CONFLICT_STALE" { return e.reason == "claim_pending" ? .blocked(.claimPending) : .stale }
    if e.code == "INVOICE_NOT_PAYABLE" { return .blocked(recordBlock(details(e)?.status)) }
    if e.status == 404 { return .gone }
    if e.code == "VALIDATION_FAILED", !fields.isEmpty { return .fields(fields) }
    return .failed(e.status == 429 ? .rateLimited : .generic)
}

/// Kết quả của lần gửi lại chưa thành công; dấu luôn còn.
enum ResendProblem: Equatable {
    /// `to` `nil` khi server không cho biết.
    case remainingChanged(from: Int, to: Int?)
    case blocked(RecordBlock)
    case gone, other, rateLimited, inProgress

    /// Server không nhận: dẫn sang mục Khoản thu. Hai loại kia chỉ cần đợi rồi gửi lại.
    var refused: Bool { self != .rateLimited && self != .inProgress }
}

/// `nil` = lại mất phản hồi, vẫn như trước.
func resendProblem(_ e: APIError, _ body: RecordPaymentRequest) -> ResendProblem? {
    if e.code == inProgressCode { return .inProgress }
    switch recordRejection(e) {
    case nil: return nil
    case .stale: return .remainingChanged(from: body.expectedRemainingAmount, to: details(e)?.remainingAmount)
    case .blocked(let why): return why.map(ResendProblem.blocked) ?? .other
    case .gone: return .gone
    case .failed(.rateLimited): return .rateLimited
    case .fields, .failed: return .other
    }
}

/// Đồng hồ máy lùi trước lần gửi đầu thì không tính được đã qua bao lâu: không cho gửi lại.
// shortcut: tin đồng hồ máy, chỉnh lùi sau lần gửi đầu thì có thể gửi lại khi server đã quên khóa (48 giờ); cần chặt hơn thì so giờ server.
func canResend(createdAt: Int64, now: Int64) -> Bool { (0..<resendWindowMs).contains(now - createdAt) }

/// Lần ghi chưa rõ kết quả, như màn hiện. `resendable` tính lúc đọc và tính lại khi bấm gửi.
struct UnsureAttempt: Equatable, Identifiable {
    let mark: PaymentAttempt
    let body: RecordPaymentRequest
    let resendable: Bool
    var problem: ResendProblem?

    var id: String { mark.idempotencyKey }
}

func unsureAttempt(_ mark: PaymentAttempt, now: Int64) throws -> UnsureAttempt {
    UnsureAttempt(
        mark: mark, body: try JSONDecoder().decode(RecordPaymentRequest.self, from: Data(mark.bodyJson.utf8)),
        resendable: canResend(createdAt: mark.createdAt, now: now)
    )
}
