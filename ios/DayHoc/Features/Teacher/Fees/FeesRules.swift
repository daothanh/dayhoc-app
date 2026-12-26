import Foundation

// Luật của tab Học phí giáo viên (T10, T10b), cùng ca kiểm thử với `FeesRulesTest` bên Android.

/// Chip lọc danh sách hóa đơn của kỳ → tham số `status` của `GET billing-periods/{id}`.
enum FeeChip: CaseIterable, Equatable {
    case all, draft, unpaid, partiallyPaid, paid

    var status: InvoiceStatus? {
        switch self {
        case .all: nil
        case .draft: .draft
        case .unpaid: .issued
        case .partiallyPaid: .partiallyPaid
        case .paid: .paid
        }
    }
}

func chipStatus(_ chip: FeeChip) -> String? { chip.status?.rawValue }

/// Kỳ còn bản nháp có tiền chưa chốt.
func isDrafting(_ p: BillingPeriodDTO) -> Bool { p.status == "drafting" }

/// "Tổng phải thu" của thẻ kỳ: đang soạn = bản nháp + đã phát hành (có thể đã chốt một phần), đã chốt = đã phát hành.
func periodTotal(_ p: BillingPeriodDTO) -> Int { isDrafting(p) ? p.draftTotalAmount + p.issuedTotalAmount : p.issuedTotalAmount }

/// Số "Hóa đơn" của thẻ kỳ, cùng cách chọn với `periodTotal`.
func periodInvoiceCount(_ p: BillingPeriodDTO) -> Int { isDrafting(p) ? p.draftCount + p.issuedCount : p.issuedCount }

/// N của nút "Chốt & gửi N hóa đơn"; 0 = nút không có số.
func issueCount(_ p: BillingPeriodDTO?) -> Int {
    guard let p, isDrafting(p) else { return 0 }
    return p.draftCount
}

/// Nút "Chốt & gửi" bật khi kỳ đang soạn, còn bản nháp và không đang gửi.
func canIssue(_ p: BillingPeriodDTO?, sending: Bool) -> Bool { !sending && issueCount(p) > 0 }

/// Banner hóa đơn thay thế chưa chốt: `count` của mọi kỳ được xét; `periodId`, `periodMonth` là kỳ cũ nhất, "Mở" vào kỳ này.
/// `studentName` tải riêng, `nil` khi chưa tải được.
struct ReplacementBanner: Equatable {
    let count: Int
    let periodId: String
    let periodMonth: String
    var studentName: String?
}

/// `periods` mới nhất trước. Kỳ mới nhất đang soạn thì không xét: nút chốt tất cả đã gồm hóa đơn thay thế của kỳ đó.
func replacementBanner(_ periods: [BillingPeriodDTO]) -> ReplacementBanner? {
    let pending = periods.enumerated().filter { i, p in p.replacementDraftCount > 0 && (i > 0 || !isDrafting(p)) }.map(\.element)
    guard let oldest = pending.last else { return nil }
    return ReplacementBanner(count: pending.map(\.replacementDraftCount).reduce(0, +), periodId: oldest.id, periodMonth: oldest.periodMonth)
}

/// Trạng thái một dòng hóa đơn; giá trị lạ coi như đã phát hành (contract).
func rowStatus(_ wire: String) -> InvoiceStatus { InvoiceStatus(rawValue: wire) ?? .issued }

/// Lỗi "Chốt & gửi" → thông báo cho giáo viên. `.network`: mất mạng, hết giờ, 5xx — chưa rõ server đã nhận chưa.
enum IssueError: Equatable { case network, payoutMissing, stale, inProgress, rateLimited, notFound, generic }

func issueError(_ e: APIError) -> IssueError {
    switch e.kind {
    case .offline, .timeout: return .network
    case .invalidResponse: return .generic
    case .http: break
    }
    switch (e.code, e.status) {
    case ("PAYOUT_ACCOUNT_MISSING", _): return .payoutMissing
    case ("CONFLICT_STALE", _): return .stale
    case ("IDEMPOTENCY_IN_PROGRESS", _): return .inProgress
    case ("RATE_LIMITED", _), (_, 429): return .rateLimited
    case (_, 404): return .notFound
    case (_, let s?) where s >= 500: return .network
    default: return .generic
    }
}

enum SkipReason: Equatable { case zeroAmount, notDraft, mixed }

/// Banner sau khi chốt mà có hóa đơn bị bỏ qua: `names` tối đa vài tên, `more` số tên còn lại.
struct SkippedSummary: Equatable {
    let count: Int
    let names: [String]
    let more: Int
    let reason: SkipReason
}

/// `changed` vừa đổi ở T10a thì bỏ khỏi banner bị bỏ qua khi đã chốt hoặc hủy; còn nháp (vừa điều chỉnh) thì chỉ bỏ hóa đơn thay thế,
/// vì banner hóa đơn thay thế nhắc nó rồi.
func dropSkipped(_ skipped: [IssueSkippedDTO], _ changed: TeacherInvoiceDTO) -> [IssueSkippedDTO] {
    isDraftInvoice(changed) && changed.replacesInvoiceId == nil ? skipped : skipped.filter { $0.invoiceId != changed.id }
}

func skippedSummary(_ skipped: [IssueSkippedDTO], maxNames: Int = 3) -> SkippedSummary? {
    guard !skipped.isEmpty else { return nil }
    let reasons = Set(skipped.map(\.reason))
    let reason: SkipReason = reasons == ["ZERO_AMOUNT"] ? .zeroAmount : reasons == ["NOT_DRAFT"] ? .notDraft : .mixed
    let names = Array(skipped.map(\.studentName).prefix(maxNames))
    return SkippedSummary(count: skipped.count, names: names, more: skipped.count - names.count, reason: reason)
}
