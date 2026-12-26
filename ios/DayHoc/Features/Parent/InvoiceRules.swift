import Foundation

/// Luật của P03 (#46a), cùng ca kiểm thử với `InvoicesTest` bên Android. Phần dùng chung với giáo viên ở `Core/Billing`.

/// Trạng thái còn chuyển khoản được (chờ xác nhận vẫn giữ thông tin chuyển khoản, Figma C09).
func isPayable(_ status: InvoiceStatus?) -> Bool { status == .issued || status == .partiallyPaid || status == .pendingConfirmation }

/// Hiện khối chuyển khoản (tài khoản, số tiền, nội dung): trạng thái còn trả được và còn nợ.
func showPaySection(_ invoice: FamilyInvoiceDTO) -> Bool { isPayable(InvoiceStatus(rawValue: invoice.status)) && invoice.remainingAmount > 0 }

/// Chuỗi VietQR để vẽ. Chỉ khi chưa trả đồng nào (còn nợ = tổng) và chưa báo chuyển khoản: mã ghi tổng tiền lúc phát hành.
/// `nil` khi đã trả một phần, chờ xác nhận, đã thu đủ (contract: client ẩn), đã hủy (server không gửi) hoặc rỗng.
/// shortcut: QR theo tổng tiền nên ẩn khi trả một phần; hiện lại khi backend dựng VietQR theo số còn nợ (daothanh/teachhub-backend#236).
func qrToShow(_ invoice: FamilyInvoiceDTO) -> String? {
    let status = InvoiceStatus(rawValue: invoice.status)
    let unpaid = invoice.remainingAmount > 0 && invoice.remainingAmount == invoice.totalAmount
    guard let qr = invoice.qrPayload, !qr.isEmpty, unpaid, status == .issued || status == .partiallyPaid else { return nil }
    return qr
}

/// Đã thanh toán đủ mà không thu đồng nào (số dư trả hết): không có "đã xác nhận 0 đ".
func settledWithoutPayment(_ invoice: FamilyInvoiceDTO) -> Bool { InvoiceStatus(rawValue: invoice.status) == .paid && invoice.paidAmount == 0 }

/// Ngày thu (`YYYY-MM-DD`) của biên nhận chưa hủy mới nhất (chip "Đã thanh toán dd/MM").
func lastPaidOn(_ invoice: FamilyInvoiceDTO) -> String? {
    invoice.payments.filter { $0.voidedAt == nil && parseDay($0.paidOn) != nil }.map(\.paidOn).max()
}

/// Trường sao chép được ở P03.
enum CopyField: Equatable { case account, amount, note }

/// Giá trị đưa vào clipboard: số tiền là chữ số thuần (app ngân hàng không nhận dấu chấm), số tài khoản, nội dung CK.
func copyValue(_ invoice: FamilyInvoiceDTO, _ field: CopyField) -> String? {
    switch field {
    case .account: invoice.payout?.accountNo
    case .amount: String(invoice.remainingAmount)
    case .note: invoice.transferNote
    }
}
