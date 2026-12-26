import Testing
@testable import DayHoc

/// Cùng ca với `FormatsTest` bên Android, thêm ca sửa tay trong ô đang hiện dấu chấm (Android giữ chữ số trơn trong ô).
struct FormatsTests {
    private let max = 1_000_000_000

    @Test(arguments: ["500.000,00", "500,000.00", "500000.0", "500.000,00 đ", "500.000đ", "500,000", " 0500 000 "])
    func amountDigitsDropsDecimalsAndSeparators(text: String) {
        #expect(amountDigits(text, max: max) == "500000")
    }

    @Test func amountDigitsKeepsZeroAndOverflowVisible() {
        #expect(amountDigits("1.000.000.000", max: max) == "1000000000")
        #expect(amountDigits("100000000000000000000", max: max) == "10000000000")
        for zero in ["0", "000"] { #expect(amountDigits(zero, max: max) == "0") }
        for empty in ["", "đ", "٣"] { #expect(amountDigits(empty, max: max) == "") }
    }

    @Test func typingInGroupedFieldNeverReadsOurDotsAsDecimals() {
        func edit(_ text: String, _ shown: String) -> String { amountDigits(typedAmount(text, shown: shown), max: max) }
        #expect(edit("500.00", "500.000") == "50000") // xóa một số
        #expect(edit("5.00", "5.000") == "500")
        #expect(edit("1.5", "1.000") == "15") // bôi đen "000" rồi gõ 5
        #expect(edit("500.0005", "500.000") == "5000005")
        #expect(edit("", "500.000") == "")
        #expect(edit("500.000,00", "") == "500000") // dán
        #expect(edit("500.000,00", "1.200.000") == "500000") // dán đè
        #expect(edit("500000.00", "500.000") == "500000")
    }
}
