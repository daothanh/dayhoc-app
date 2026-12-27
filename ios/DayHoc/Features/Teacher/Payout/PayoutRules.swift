import Foundation

/// Luật màn Tài khoản nhận tiền (T17), cùng ca kiểm thử với `PayoutRules.kt` bên Android.
let maxPayoutAccounts = 5
let maxAccountName = 50

/// Nội dung đang nhập; chỉ trong bộ nhớ, không lưu bền.
struct PayoutForm: Equatable, Redacted {
    var bankBin: String?
    var accountNo = ""
    var accountName = ""
}

enum PayoutField: Hashable { case bank, number, name }

/// Chỉ bỏ khoảng trắng. Ký tự khác giữ lại để báo lỗi: tự bỏ đi có thể thành một số sai mà vẫn đúng định dạng.
func cleanAccountNo(_ input: String) -> String { input.filter { !$0.isWhitespace } }

/// Viết hoa, bỏ dấu, gộp khoảng trắng như ngân hàng ghi.
func cleanAccountName(_ input: String) -> String {
    let marks: Set<Unicode.GeneralCategory> = [.nonspacingMark, .spacingMark, .enclosingMark]
    var plain = String.UnicodeScalarView()
    plain.append(contentsOf: input.decomposedStringWithCanonicalMapping.unicodeScalars.filter { !marks.contains($0.properties.generalCategory) })
    let words = String(plain).replacing("đ", with: "d").replacing("Đ", with: "D").split(whereSeparator: \.isWhitespace)
    return String(words.joined(separator: " ").uppercased().prefix(maxAccountName))
}

func isAccountNoValid(_ no: String) -> Bool { (6...19).contains(no.count) && no.allSatisfy { $0.isASCII && $0.isNumber } }

/// Đổi sang ngân hàng khác thì xóa số cũ: số của ngân hàng này không dùng cho ngân hàng kia.
func pickBank(_ form: PayoutForm, _ bin: String) -> PayoutForm {
    var next = form
    if let old = form.bankBin, old != bin { next.accountNo = "" }
    next.bankBin = bin
    return next
}

func nameChanged(_ form: PayoutForm, _ editing: PayoutAccountDTO) -> Bool { cleanAccountName(form.accountName) != editing.accountName }

/// Sửa `editing` có đổi nơi nhận tiền không: phải xem lại và nhập mã.
func changesTarget(_ form: PayoutForm, _ editing: PayoutAccountDTO) -> Bool { form.bankBin != editing.bankBin || !form.accountNo.isEmpty }

/// Có nội dung sẽ mất khi thoát. `editing` `nil` = đang thêm.
func isDirty(_ form: PayoutForm, _ editing: PayoutAccountDTO?) -> Bool {
    guard let editing else { return form != PayoutForm() }
    return changesTarget(form, editing) || nameChanged(form, editing)
}

/// Sửa mà đổi ngân hàng thì phải nhập lại số; không đổi thì để trống là giữ số cũ.
func numberRequired(_ form: PayoutForm, _ editing: PayoutAccountDTO?) -> Bool { editing == nil || form.bankBin != editing?.bankBin }

/// Các ô sai theo thứ tự trên màn.
func invalidFields(_ form: PayoutForm, _ editing: PayoutAccountDTO?) -> [PayoutField] {
    var fields: [PayoutField] = []
    if form.bankBin == nil { fields.append(.bank) }
    if numberRequired(form, editing) || !form.accountNo.isEmpty, !isAccountNoValid(form.accountNo) { fields.append(.number) }
    if cleanAccountName(form.accountName).isEmpty { fields.append(.name) }
    return fields
}

/// Đổi số hoặc ngân hàng thì gửi đủ bộ như màn xem lại, kể cả trường không đổi: máy khác có thể vừa sửa,
/// gửi thiếu là server ghép số mới với ngân hàng người dùng chưa duyệt. Chỉ đổi tên thì chỉ gửi tên.
func editBody(_ form: PayoutForm, _ editing: PayoutAccountDTO, otp: String?) -> UpdatePayoutRequest {
    let name = cleanAccountName(form.accountName)
    guard changesTarget(form, editing) else { return UpdatePayoutRequest(accountName: name) }
    return UpdatePayoutRequest(bankBin: form.bankBin, accountNo: form.accountNo, accountName: name, otpCode: otp)
}

func last4(_ masked: String) -> String { String(masked.suffix(4)) }

/// Tách nhóm 4 chỉ để hiển thị.
func groupAccountNo(_ no: String) -> String {
    stride(from: 0, to: no.count, by: 4).map { String(no.dropFirst($0).prefix(4)) }.joined(separator: " ")
}

/// VoiceOver đọc từng chữ số.
func spellDigits(_ no: String) -> String { no.map(String.init).joined(separator: " ") }

/// "•••• 5678".
func maskedNumber(_ last4: String) -> String { String(localized: "payout.masked \(last4)") }

func maskedSpoken(_ last4: String) -> String { String(localized: "payout.maskedSpoken \(spellDigits(last4))") }

/// Chỉ ngân hàng nhận được chuyển khoản VietQR; tìm không phân biệt dấu ở cả hai tên.
func searchBanks(_ banks: [BankDTO], _ query: String) -> [BankDTO] {
    let q = fold(query.trimmingCharacters(in: .whitespacesAndNewlines))
    return banks.filter { $0.transferSupported && (q.isEmpty || fold($0.shortName).contains(q) || fold($0.name).contains(q)) }
}

/// Tài khoản server đưa lên thay khi xóa `id`: cũ nhất còn lại. `nil` khi `id` không phải tài khoản chính hoặc là cái cuối.
func successorOf(_ items: [PayoutAccountDTO], _ id: String) -> PayoutAccountDTO? {
    items.contains { $0.id == id && $0.isPrimary } ? items.first { $0.id != id } : nil
}
