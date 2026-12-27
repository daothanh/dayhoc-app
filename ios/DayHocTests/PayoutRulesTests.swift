import Foundation
import Testing
@testable import DayHoc

let vcb = BankDTO(bin: "970436", shortName: "Vietcombank", name: "Ngân hàng TMCP Ngoại Thương Việt Nam", transferSupported: true)
let tcb = BankDTO(bin: "970407", shortName: "Techcombank", name: "Ngân hàng TMCP Kỹ Thương Việt Nam", transferSupported: true)
let oldBank = BankDTO(bin: "970400", shortName: "Ngân hàng cũ", name: "Không nhận VietQR", transferSupported: false)
let payout1 = PayoutAccountDTO(id: "a1", bankBin: "970436", accountNoMasked: "******6789", accountName: "NGUYEN THI LAN", isPrimary: true)
let payout2 = PayoutAccountDTO(id: "a2", bankBin: "970407", accountNoMasked: "******1111", accountName: "NGUYEN THI LAN")
let payout3 = PayoutAccountDTO(id: "a3", bankBin: "970407", accountNoMasked: "******2222", accountName: "NGUYEN THI LAN")

/// Cùng ca kiểm thử với `PayoutRulesTest` bên Android.
@MainActor
struct PayoutRulesTests {
    private let filled = PayoutForm(bankBin: "970436", accountNo: "0123456789", accountName: "NGUYEN THI LAN")
    private let untouched = PayoutForm(bankBin: "970436", accountName: "NGUYEN THI LAN")

    @Test func accountNumberDropsSpacesOnlyAndRejectsOddCharacters() {
        #expect(cleanAccountNo(" 0123 456\u{00A0}789\n") == "0123456789")
        #expect(cleanAccountNo("012-345678") == "012-345678")
        #expect(!isAccountNoValid("012-345678"))
        #expect(!isAccountNoValid("12345"))
        #expect(isAccountNoValid("123456"))
        #expect(isAccountNoValid(String(repeating: "1", count: 19)))
        #expect(!isAccountNoValid(String(repeating: "1", count: 20)))
        // Chữ số của bộ chữ khác, chữ số kèm dấu: không phải 0-9.
        #expect(!isAccountNoValid("١٢٣٤٥٦"))
        #expect(!isAccountNoValid("12345\u{0301}6"))
    }

    @Test func accountNameIsUppercasedWithoutMarksAndCapped() {
        #expect(cleanAccountName("  Nguyễn  thị Đào ") == "NGUYEN THI DAO")
        #expect(cleanAccountName("Nguye\u{0302}\u{0303}n") == "NGUYEN")
        #expect(cleanAccountName(String(repeating: "a", count: 80)).count == 50)
    }

    @Test func changingBankClearsNumberSameBankKeepsIt() {
        #expect(pickBank(filled, "970407").accountNo == "")
        #expect(pickBank(filled, "970436") == filled)
        #expect(pickBank(PayoutForm(accountNo: "123456"), "970436").accountNo == "123456")
    }

    @Test func addingReportsMissingFieldsInScreenOrder() {
        #expect(invalidFields(PayoutForm(accountName: " "), nil) == [.bank, .number, .name])
        #expect(invalidFields(filled, nil).isEmpty)
    }

    @Test func editingKeepsOldNumberWhenBlankButNewBankNeedsIt() {
        func with(_ change: (inout PayoutForm) -> Void) -> PayoutForm {
            var f = untouched
            change(&f)
            return f
        }
        #expect(invalidFields(untouched, payout1).isEmpty)
        #expect(invalidFields(with { $0.accountNo = "12" }, payout1) == [.number])
        #expect(invalidFields(pickBank(untouched, "970407"), payout1) == [.number])
        #expect(!isDirty(untouched, payout1))
        #expect(!isDirty(with { $0.accountName = "Nguyễn Thị Lan" }, payout1))
        #expect(isDirty(with { $0.accountName = "LE LAN" }, payout1))
        #expect(!changesTarget(with { $0.accountName = "LE LAN" }, payout1))
        #expect(changesTarget(with { $0.accountNo = "1" }, payout1))
        #expect(changesTarget(pickBank(untouched, "970407"), payout1))
    }

    @Test func nameOnlySendsNameTargetChangeSendsWholeReviewedSet() {
        let renamed = PayoutForm(bankBin: "970436", accountName: "Lê Lan ")
        #expect(editBody(renamed, payout1, otp: nil) == UpdatePayoutRequest(accountName: "LE LAN"))
        for bin in ["970436", "970407"] {
            let form = PayoutForm(bankBin: bin, accountNo: "123456", accountName: "NGUYEN THI LAN")
            #expect(editBody(form, payout1, otp: "000000")
                == UpdatePayoutRequest(bankBin: bin, accountNo: "123456", accountName: "NGUYEN THI LAN", otpCode: "000000"))
        }
    }

    @Test func numberIsGroupedByFourAndSpelledOut() {
        #expect(groupAccountNo("0123456789") == "0123 4567 89")
        #expect(spellDigits("012") == "0 1 2")
        #expect(last4("******6789") == "6789")
        #expect(maskedNumber("6789") == "•••• 6789")
        #expect(maskedSpoken("6789") == "số cuối 6 7 8 9")
    }

    @Test func bankSearchIgnoresMarksAndHidesBanksWithoutVietQR() {
        let all = [vcb, tcb, oldBank]
        #expect(searchBanks(all, " ") == [vcb, tcb])
        #expect(searchBanks(all, "ky thuong") == [tcb])
        #expect(searchBanks(all, "VIETCOM") == [vcb])
        #expect(searchBanks(all, "không nhận").isEmpty)
        // Tra tên để hiện thì dùng cả danh mục.
        #expect(bankShortName(all, "970400") == "Ngân hàng cũ")
        #expect(bankShortName(all, "111111") == nil)
        #expect(bankShortName(nil, "970436") == nil)
    }

    @Test func successorIsNextRowOnlyWhenDeletingPrimary() {
        #expect(successorOf([payout1, payout2, payout3], "a1") == payout2)
        #expect(successorOf([payout1, payout2], "a2") == nil)
        #expect(successorOf([payout1], "a1") == nil)
    }

    @Test func numberAndCodeNeverPrinted() {
        let create = CreatePayoutRequest(id: "i", bankBin: "970436", accountNo: "0123456789", accountName: "A", otpCode: "654321")
        let update = UpdatePayoutRequest(accountNo: "0123456789", otpCode: "654321")
        let delete = DeletePayoutRequest(otpCode: "654321")
        let values: [Any] = [
            filled, create, update, delete, PayoutWrite.create(create), PayoutWrite.update(id: "a", update), PayoutWrite.delete(id: "a", delete),
            PayoutCommand(op: .add(id: "i"), write: .create(create)),
        ]
        for value in values {
            var dumped = ""
            dump(value, to: &dumped)
            for text in ["\(value)", String(reflecting: value), "\([value])", dumped] {
                #expect(!text.contains("0123456789") && !text.contains("654321"))
            }
        }
    }
}
