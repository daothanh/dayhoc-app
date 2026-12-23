import SwiftUI
import UIKit

/// Mở P03 cho một hóa đơn (màn đẩy từ tab Học phí hoặc thông báo).
struct InvoiceRoute: Hashable, Identifiable {
    let id: String
}

/// [P03] Thân tab Học phí: chip lọc theo con (khi có ≥ 2 con), thẻ hóa đơn mới nhất trước, nạp thêm khi cuộn tới cuối.
/// Nơi gọi tự gọi `refresh()` và hiện banner ngoại tuyến.
struct InvoicesList: View {
    let model: InvoicesModel
    let children: [FamilyStudentDTO]
    let timeZone: TimeZone
    let onOpen: (String) -> Void

    var body: some View {
        VStack(spacing: 0) {
            if children.count >= 2 { filter }
            if model.failed {
                ScrollView {
                    DhEmptyState(title: "invoices.loadFailed", actionTitle: "retry") { Task { await model.refresh() } }
                }
            } else if model.loading {
                VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                    ForEach(0..<3, id: \.self) { _ in DhSkeletonCard() }
                    Spacer(minLength: 0)
                }
                .padding(TeachHubTokens.Dimens.spacingPage)
                .accessibilityHidden(true)
            } else if model.items.isEmpty {
                ScrollView {
                    DhEmptyState(title: "invoices.empty.title", description: String(localized: "invoices.empty.body"), illustration: .wallet)
                        .containerRelativeFrame(.vertical)
                }
                .refreshable { await model.refresh() }
            } else {
                let today = dayString(Date(), timeZone)
                ScrollView {
                    LazyVStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                        ForEach(model.items) { inv in
                            InvoiceCard(invoice: inv, today: today) { onOpen(inv.id) }
                                .task { await model.loadMoreIfLast(inv.id) }
                        }
                        if model.loadingMore { DhSpinner() }
                    }
                    .padding(TeachHubTokens.Dimens.spacingPage)
                }
                .refreshable { await model.refresh() }
            }
        }
    }

    /// Chip "Tất cả" + mỗi con; chip đang chọn đặc (Filled).
    private var filter: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                chip(String(localized: "invoices.filter.all"), id: nil)
                ForEach(children) { chip($0.fullName, id: $0.id) }
            }
            .padding(.horizontal, TeachHubTokens.Dimens.spacingPage)
            .padding(.top, TeachHubTokens.Dimens.spacingContent)
        }
    }

    private func chip(_ text: String, id: String?) -> some View {
        let selected = model.studentId == id
        return Button { Task { await model.select(id) } } label: { DhChip(text: text, style: selected ? .filled : .outline) }
            .buttonStyle(.plain)
            .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// Một hóa đơn: kỳ, con · giáo viên, số tiền, chip trạng thái (quá hạn đổi tông).
private struct InvoiceCard: View {
    let invoice: FamilyInvoiceSummaryDTO
    let today: String
    let onTap: () -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let status = InvoiceStatus(rawValue: invoice.status)
        DhCard(onTap: onTap) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("invoice.period \(invoicePeriod(invoice.periodMonth))").dhText(TeachHubTokens.Typo.h3).foregroundStyle(colors.onSurface)
                    Text(verbatim: "\(invoice.studentName) · \(invoice.teacherName)")
                        .dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant).lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                DhChevron()
            }
            Text(verbatim: formatVnd(invoice.totalAmount)).dhText(TeachHubTokens.Typo.h2).foregroundStyle(colors.onSurface)
            HStack(spacing: TeachHubTokens.Dimens.spacingControl) {
                if let badge = invoiceBadge(status, dueDate: invoice.dueDate, remaining: invoice.remainingAmount, today: today) {
                    InvoiceBadgeChip(badge: badge, dueDate: invoice.dueDate, paidOn: nil)
                }
                if status == .partiallyPaid {
                    Text("invoice.remainingShort \(formatVnd(invoice.remainingAmount))")
                        .dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                }
            }
        }
    }
}

private struct InvoiceBadgeChip: View {
    let badge: InvoiceBadge
    let dueDate: String
    let paidOn: String?

    var body: some View {
        let due = invoiceDayMonth(dueDate)
        let (text, style): (String, DhChipStyle) = switch badge {
        case .due: (String(localized: "invoice.badge.due \(due)"), .warningFilled)
        case .partial: (String(localized: "invoice.badge.partial \(due)"), .warningFilled)
        case .overdue: (String(localized: "invoice.badge.overdue \(due)"), .dangerFilled)
        case .pending: (String(localized: "invoice.badge.pending"), .filled)
        case .paid: (paidOn.map { String(localized: "invoice.badge.paidOn \(invoiceDayMonth($0))") } ?? String(localized: "invoice.badge.paid"), .success)
        case .carried: (String(localized: "invoice.badge.carried"), .outline)
        case .void: (String(localized: "invoice.badge.void"), .outline)
        }
        DhChip(text: text, style: style)
    }
}

/// [P03] Chi tiết hóa đơn (Figma C07 chưa trả, C09 chờ xác nhận, C10 đã thanh toán, C23 lỗi tạo QR; bản web chuyển sang màn native).
/// Hủy: không có QR và tài khoản nhận. Thanh dưới: "Tôi đã chuyển khoản" mở `PaymentClaimSheetView` (#46b); chờ xác nhận thì nút tắt.
/// "Lưu ảnh QR" và "Tải biên nhận (PDF)" chưa làm.
struct InvoiceDetailView: View {
    let model: InvoiceDetailModel
    @Bindable var claim: PaymentClaimModel
    let timeZone: TimeZone
    /// Ảnh biên lai giả cho UI test (thay PhotosPicker).
    var testReceipt: PickedFile?
    let onToast: (String) -> Void
    let onClose: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            DhAppBar(
                verbatimTitle: model.invoice.map { String(localized: "invoice.title \(invoicePeriod($0.periodMonth))") } ?? "",
                subtitle: model.invoice?.code,
                onBack: onClose,
                leading: { EmptyView() },
                trailing: { EmptyView() }
            )
            .accessibilityAddTraits(.isHeader)
            if model.offline { DhOfflineBanner(title: "parent.offline.title", description: "invoice.offline.body") }
            content.frame(maxHeight: .infinity, alignment: .top)
            if let invoice = model.invoice, showPaySection(invoice) {
                let pending = InvoiceStatus(rawValue: invoice.status) == .pendingConfirmation
                DhBottomActionBar {
                    DhPrimaryButton(title: pending ? "claim.alreadyButton" : "claim.open", identifier: "claim.open") {
                        claim.open(remaining: invoice.remainingAmount)
                    }
                    .disabled(pending)
                }
            }
        }
        .sheet(isPresented: $claim.isOpen) { PaymentClaimSheetView(model: claim, testReceipt: testReceipt) }
        .onChange(of: claim.noticeCount) {
            guard let notice = claim.notice else { return }
            // Hóa đơn đổi trạng thái (chờ xác nhận, đã thu, đã hủy): tải lại; tab Học phí tự làm mới khi quay về.
            Task { await model.load() }
            let key: String.LocalizationValue = switch notice {
            case .sent: "claim.sent"
            case .alreadyClaimed: "claim.already"
            case .notPayable: "claim.notPayable"
            }
            onToast(String(localized: key))
        }
        .onChange(of: claim.consentRequired) { if claim.consentRequired { onClose() } }
        .toolbar(.hidden, for: .navigationBar)
        .navigationBarBackButtonHidden()
        .dhScreen()
        .task { await model.load() }
        .onChange(of: model.consentRequired) { if model.consentRequired { onClose() } }
        .onChange(of: model.copyCount) {
            guard let field = model.copied else { return }
            let key: String.LocalizationValue = switch field {
            case .account: "invoice.copied.account"
            case .amount: "invoice.copied.amount"
            case .note: "invoice.copied.note"
            }
            onToast(String(localized: key))
        }
    }

    @ViewBuilder private var content: some View {
        if let invoice = model.invoice {
            InvoiceBody(invoice: invoice, timeZone: timeZone, onRetryQr: { Task { await model.load() } }) { field in
                if let value = model.copy(field) { UIPasteboard.general.string = value }
            }
        } else if model.loading {
            VStack(spacing: TeachHubTokens.Dimens.spacingContent) {
                DhSkeletonText()
                DhSkeletonCard()
                DhSkeletonCard()
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        } else if model.notFound {
            DhEmptyState(title: "invoice.notFound", description: String(localized: "invoice.notFound.body"), actionTitle: "back", action: onClose)
        } else {
            DhEmptyState(title: "invoices.loadFailed", actionTitle: "retry") { Task { await model.load() } }
        }
    }
}

private struct InvoiceBody: View {
    let invoice: FamilyInvoiceDTO
    let timeZone: TimeZone
    let onRetryQr: () -> Void
    let onCopy: (CopyField) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        let status = InvoiceStatus(rawValue: invoice.status)
        ScrollView {
            VStack(alignment: .leading, spacing: TeachHubTokens.Dimens.spacingContent) {
                DhCard {
                    Text(verbatim: "\(invoice.studentName) · \(invoice.teacherName)")
                        .dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
                    Text(verbatim: formatVnd(invoice.totalAmount)).dhText(TeachHubTokens.Typo.h1).foregroundStyle(colors.onSurface)
                    // shortcut: múi giờ máy vì vai trò phụ huynh không gắn tenant; ngày tính lại mỗi lần vẽ.
                    if let badge = invoiceBadge(status, dueDate: invoice.dueDate, remaining: invoice.remainingAmount, today: dayString(Date(), timeZone)) {
                        InvoiceBadgeChip(badge: badge, dueDate: invoice.dueDate, paidOn: lastPaidOn(invoice))
                    }
                }
                switch status {
                case .pendingConfirmation:
                    DhInfoBanner(title: "invoice.pending.title", description: String(localized: "invoice.pending.body"))
                case .paid:
                    DhInfoBanner(
                        title: "invoice.paid.title \(invoice.teacherName) \(formatVnd(invoice.paidAmount))",
                        description: String(localized: "invoice.paid.body")
                    )
                case .void:
                    let at = invoice.voidedAt.flatMap(parseInstant).map { "\(formatTime($0, timeZone)) \(formatShortDay($0, timeZone))" }
                    DhInfoBanner(
                        title: "invoice.void.title",
                        description: at.map { String(localized: "invoice.void.bodyAt \($0)") } ?? String(localized: "invoice.void.body")
                    )
                default:
                    // Còn nợ 0 mà chưa `paid`: phần nợ đã chuyển sang hóa đơn kỳ sau, không còn gì để trả ở hóa đơn này.
                    if invoice.remainingAmount <= 0, invoice.carriedAmount > 0 {
                        DhInfoBanner(title: "invoice.carried.title", description: String(localized: "invoice.carried.body \(formatVnd(invoice.carriedAmount))"))
                    } else if invoice.remainingAmount > 0, invoice.remainingAmount < invoice.totalAmount {
                        DhInfoBanner(title: "invoice.partial.title", description: String(localized: "invoice.partial.body"))
                    }
                }
                if showPaySection(invoice) { PaySection(invoice: invoice, onRetryQr: onRetryQr, onCopy: onCopy) }
                section("invoice.section.details")
                DhListGroup {
                    ForEach(Array(invoice.lines.enumerated()), id: \.offset) { _, line in
                        DhListRow(title: "\(line.description)", subtitle: line.className) { amount(signedVnd(line.amount)) }
                    }
                    DhListRow(title: "invoice.total") { amount(formatVnd(invoice.totalAmount), bold: true) }
                    if invoice.paidAmount > 0 { DhListRow(title: "invoice.paid") { amount(formatVnd(invoice.paidAmount)) } }
                    if invoice.carriedAmount > 0 { DhListRow(title: "invoice.carried") { amount(formatVnd(invoice.carriedAmount)) } }
                    if status != .void { DhListRow(title: "invoice.remaining") { amount(formatVnd(invoice.remainingAmount), bold: true) } }
                    DhListRow(title: "invoice.due") { amount(invoiceDayMonthYear(invoice.dueDate)) }
                }
                if !invoice.payments.isEmpty {
                    section("invoice.section.payments")
                    DhListGroup {
                        ForEach(invoice.payments) { p in
                            let method = String(localized: p.method == "cash" ? "invoice.method.cash" : "invoice.method.transfer")
                            DhListRow(title: "\(formatVnd(p.amount))", subtitle: "\(method) · \(invoiceDayMonthYear(p.paidOn))") {
                                if p.voidedAt != nil { DhChip(text: String(localized: "invoice.payment.voided")) }
                            }
                        }
                    }
                }
            }
            .padding(TeachHubTokens.Dimens.spacingPage)
        }
    }

    private func section(_ key: LocalizedStringResource) -> some View {
        Text(String(localized: key).uppercased()).dhText(TeachHubTokens.Typo.section).foregroundStyle(colors.onSurfaceVariant)
    }

    private func amount(_ text: String, bold: Bool = false) -> some View {
        Text(verbatim: text).dhText(bold ? TeachHubTokens.Typo.bodyBold : TeachHubTokens.Typo.body).foregroundStyle(colors.onSurface)
    }
}

/// Khối "Quét để chuyển khoản" (C07): QR, rồi số tài khoản, số tiền, nội dung kèm nút Sao chép. Lỗi tạo QR → banner C23.
private struct PaySection: View {
    let invoice: FamilyInvoiceDTO
    let onRetryQr: () -> Void
    let onCopy: (CopyField) -> Void

    @Environment(\.dhColors) private var colors

    var body: some View {
        Text(String(localized: "invoice.section.pay").uppercased()).dhText(TeachHubTokens.Typo.section).foregroundStyle(colors.onSurfaceVariant)
        let payload = qrToShow(invoice)
        // Đã trả một phần, chờ xác nhận: không có QR, chỉ chép thông tin chuyển khoản bên dưới.
        if let qr = payload.flatMap(vietQrImage) {
            DhCard {
                // Màu cố định, không lấy token: nền trắng, mô-đun đen ở cả theme tối vì app ngân hàng cần tương phản tối đa để quét.
                // Vùng trắng 4 mô-đun; cạnh 256 pt (≥ 4 pt/mô-đun).
                let side: CGFloat = 256
                let code = side * CGFloat(qr.width) / CGFloat(qr.width + 8)
                Image(decorative: qr, scale: 1)
                    .interpolation(.none)
                    .resizable()
                    .frame(width: code, height: code)
                    .frame(width: side, height: side)
                    .background(Color.white, in: RoundedRectangle(cornerRadius: TeachHubTokens.Dimens.fieldRadius))
                    .frame(maxWidth: .infinity)
                    .accessibilityElement()
                    .accessibilityLabel(Text("invoice.qr.desc \(invoice.transferNote)"))
                    .accessibilityIdentifier("invoice.qr")
                Text("invoice.qr.hint").dhText(TeachHubTokens.Typo.caption).foregroundStyle(colors.onSurfaceVariant)
            }
        } else if payload != nil {
            DhInfoBanner(
                title: "invoice.qr.failed.title",
                description: String(localized: "invoice.qr.failed.body"),
                actionTitle: "retry",
                onAction: onRetryQr,
                warning: true
            )
        }
        DhListGroup {
            if let p = invoice.payout {
                copyRow("invoice.account", "\(bankLabel(p)) · \(p.accountNo) · \(p.accountName)", .account)
            }
            copyRow("invoice.amount", formatVnd(invoice.remainingAmount), .amount)
            copyRow("invoice.note", invoice.transferNote, .note)
        }
    }

    private func copyRow(_ label: LocalizedStringKey, _ value: String, _ field: CopyField) -> some View {
        DhListRow(title: label, subtitle: value) {
            DhSecondaryButton(title: "invoice.copy", fullWidth: false, small: true, identifier: "invoice.copy.\(field)") { onCopy(field) }
        }
    }
}
