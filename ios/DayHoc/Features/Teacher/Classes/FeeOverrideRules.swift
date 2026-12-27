import Foundation

// [T07e] Học phí riêng của từng em: luật thuần để dựng form, tính "sau giảm" và câu xác nhận.
// Cùng ca kiểm thử với `FeeOverrideRulesTest` bên Android.

let maxDiscounts = 5
let discountNameMax = 100
let discountAmountMax = 1_000_000_000
let percentKind = "percent"

/// Form [T07e]. `chargeExcused`, `chargeUnexcused` `nil` = như lớp; `amount` là chữ số, trống = giá lớp.
struct FeeEdit: Equatable {
    var amount = ""
    var chargeExcused: Bool?
    var chargeUnexcused: Bool?
    var discounts: [FeeDiscountDTO] = []

    var custom: Bool { self != FeeEdit() }
}

func feeEditOf(_ o: FeeOverrideDTO) -> FeeEdit {
    FeeEdit(
        amount: o.feeAmount.map { String($0) } ?? "",
        chargeExcused: o.chargeExcused,
        chargeUnexcused: o.chargeUnexcused,
        discounts: o.discounts ?? []
    )
}

/// Sửa được khi lớp đã có học phí. Server chưa trả `classFeeRules` là bản chưa có `dryRun`: "xem trước" ở đó sẽ ghi thật.
func canEditFee(_ e: StudentProfileEnrollmentDTO) -> Bool {
    e.feeType != nil && e.classFeeAmount != nil && e.classFeeRules != nil
}

/// Mức riêng sau khi sửa: trường form không có (số đợt, trừ buổi hủy) giữ nguyên từ `base` (D2-38).
func overrideAfter(_ base: FeeOverrideDTO, _ e: FeeEdit) -> FeeOverrideDTO {
    FeeOverrideDTO(
        feeAmount: Int(e.amount),
        chargeExcused: e.chargeExcused,
        chargeUnexcused: e.chargeUnexcused,
        deductCancelled: base.deductCancelled,
        installments: base.installments,
        discounts: e.discounts
    )
}

/// Server trả `null` khi không còn mức riêng nào: không có giảm trừ và danh sách rỗng là một.
func sameOverride(_ a: FeeOverrideDTO, _ b: FeeOverrideDTO) -> Bool {
    var (a, b) = (a, b)
    a.discounts = a.discounts ?? []
    b.discounts = b.discounts ?? []
    return a == b
}

/// Body `PUT`: thay cả bộ, trường `nil` thì bỏ (= như lớp).
func feeOverrideBody(_ o: FeeOverrideDTO, dryRun: Bool = false) -> FeeOverrideBody {
    FeeOverrideBody(
        feeAmount: o.feeAmount,
        chargeExcused: o.chargeExcused,
        chargeUnexcused: o.chargeUnexcused,
        deductCancelled: o.deductCancelled,
        installments: o.installments,
        discounts: (o.discounts ?? []).map {
            FeeOverrideBody.Discount(kind: $0.kind ?? percentKind, description: $0.description ?? "", percent: $0.percent, amount: $0.amount)
        },
        dryRun: dryRun ? true : nil
    )
}

/// Nhập 0: muốn miễn phí thì phải dùng giảm trừ 100%.
func feeAmountWrong(_ e: FeeEdit) -> Bool {
    !e.amount.isEmpty && Int(e.amount).map { $0 <= 0 } != false
}

/// Gạt về giống lớp thì là "như lớp".
func ruleAfter(_ on: Bool, _ classRule: Bool) -> Bool? { on == classRule ? nil : on }

struct DiscountDraft: Equatable {
    var name = ""
    var percent = true
    var value = ""
    var showErrors = false

    var nameWrong: Bool { name.isBlank }
    var valueWrong: Bool { !(1...(percent ? 100 : discountAmountMax)).contains(Int(value) ?? 0) }
}

func discountOf(_ d: DiscountDraft) -> FeeDiscountDTO? {
    guard !d.nameWrong, !d.valueWrong else { return nil }
    if d.percent {
        return FeeDiscountDTO(kind: percentKind, description: d.name.trimmingCharacters(in: .whitespaces), percent: Int(d.value))
    }
    return FeeDiscountDTO(kind: "amount", description: d.name.trimmingCharacters(in: .whitespaces), amount: Int(d.value))
}

/// Khối "SAU GIẢM": tiền mỗi buổi, mỗi tháng hoặc mỗi đợt. `monthlyOff`: lớp theo buổi có giảm số tiền thì trừ thêm mỗi tháng.
/// `free`: lớp này không thu.
struct FeeAfter: Equatable {
    let base: Int
    let amount: Int
    let monthlyOff: Int
    let free: Bool

    var odd: Bool { amount % 1_000 != 0 }
}

private func round1000(_ x: Int) -> Int { (x + 500) / 1_000 * 1_000 }

/// Như `calculateInvoice` của server: mỗi dòng % tính trên học phí gốc, trừ lần lượt, không quá phần còn lại.
func feeAfter(_ e: StudentProfileEnrollmentDTO, _ o: FeeOverrideDTO) -> FeeAfter {
    let type = e.feeType ?? FeeTypes.perSession
    let fee = o.feeAmount ?? e.classFeeAmount ?? 0
    let perSession = type != FeeTypes.monthly && type != FeeTypes.course
    let parts = type == FeeTypes.course ? max(o.installments ?? e.classFeeRules?.installments ?? 1, 1) : 1
    let base = parts == 1 ? fee : min(round1000(fee / parts), fee)
    var room = base
    for d in o.discounts ?? [] {
        let off: Int
        if d.percent == 100 {
            off = base
        } else if let percent = d.percent, perSession {
            off = (base * percent + 50) / 100
        } else if let percent = d.percent {
            // Chia một lần để không làm tròn hai lượt.
            off = (base * percent + 50_000) / 100_000 * 1_000
        } else if perSession {
            off = 0
        } else {
            off = d.amount ?? 0
        }
        room -= min(off, room)
    }
    let discounts = o.discounts ?? []
    return FeeAfter(
        base: base,
        amount: room,
        monthlyOff: perSession ? discounts.reduce(0) { $0 + ($1.amount ?? 0) } : 0,
        // Các đợt lệch nhau vì làm tròn: giảm bằng số tiền chưa chắc phủ hết đợt cuối.
        free: room == 0 && (type != FeeTypes.course || discounts.reduce(0) { $0 + ($1.percent ?? 0) } >= 100)
    )
}

private func ruleText(_ on: Bool, _ excused: Bool) -> String {
    if excused {
        return on ? String(localized: "feeOverride.excusedOn") : String(localized: "feeOverride.excusedOff")
    }
    return on ? String(localized: "feeOverride.unexcusedOn") : String(localized: "feeOverride.unexcusedOff")
}

/// "Giá riêng 150.000 đ/buổi · giảm 20% · vắng có phép không thu" (T07); `short` cho T07g: không có "Giá riêng" và quy tắc vắng.
func feeText(_ e: StudentProfileEnrollmentDTO, short: Bool = false) -> String {
    let o = overrideOf(e)
    guard let fee = o.feeAmount ?? e.classFeeAmount else { return String(localized: "studentProfile.feeNone") }
    let type = e.feeType ?? FeeTypes.perSession
    let price = formatVnd(fee) + "/" + feeUnitText(type)
    let discounts = o.discounts ?? []
    var parts = [o.feeAmount != nil && !short ? String(localized: "feeOverride.ownPrice \(price)") : price]
    if discounts.count == 1, let percent = discounts[0].percent {
        parts.append(String(localized: "feeOverride.offPercent \(percent)"))
    } else if discounts.count == 1, let amount = discounts[0].amount {
        parts.append(String(localized: "feeOverride.offAmount \(formatVnd(amount)) \(discountUnit(type))"))
    } else if !discounts.isEmpty {
        parts.append(String(localized: "feeOverride.offCount \(discounts.count)"))
    }
    if !short { parts += ruleParts(e, o) }
    return parts.joined(separator: " · ")
}

/// Quy tắc vắng riêng vừa bỏ: "vắng có phép không thu → vắng có phép có thu, như lớp".
private func droppedRules(_ e: StudentProfileEnrollmentDTO, _ after: FeeOverrideDTO) -> [String] {
    guard e.feeType == FeeTypes.perSession, let c = e.classFeeRules else { return [] }
    let before = overrideOf(e)
    func line(_ old: Bool?, _ new: Bool?, _ classRule: Bool, _ excused: Bool) -> String? {
        guard let old, old != classRule, (new ?? classRule) == classRule else { return nil }
        return ruleText(old, excused) + " → " + ruleText(classRule, excused) + String(localized: "feeOverride.asClass")
    }
    return [
        line(before.chargeExcused, after.chargeExcused, c.chargeExcused, true),
        line(before.chargeUnexcused, after.chargeUnexcused, c.chargeUnexcused, false),
    ].compactMap { $0 }
}

/// Các dòng ở sheet xác nhận: giá hiện tại → giá mới sau giảm, tiền trừ thêm mỗi tháng, quy tắc vắng riêng; nêu cả thứ vừa bỏ.
func feeChangeText(_ e: StudentProfileEnrollmentDTO, _ after: FeeOverrideDTO) -> [String] {
    let type = e.feeType ?? FeeTypes.perSession
    let unit = switch type {
    case FeeTypes.monthly: feeUnitText(FeeTypes.monthly)
    case FeeTypes.course: String(localized: "feeOverride.unitInstallment")
    default: feeUnitText(FeeTypes.perSession)
    }
    let old = feeAfter(e, overrideOf(e))
    let new = feeAfter(e, after)
    let suffix = if !feeEditOf(after).custom {
        String(localized: "feeOverride.asClass")
    } else if (after.discounts ?? []).contains(where: { $0.percent != nil || type != FeeTypes.perSession }) {
        String(localized: "feeOverride.afterOff")
    } else {
        ""
    }
    let price = formatVnd(new.amount) + "/" + unit + suffix
    var lines = [old.amount == new.amount ? price : formatVnd(old.amount) + "/" + unit + " → " + price]
    if old.monthlyOff != 0 || new.monthlyOff != 0 {
        let off = formatVnd(new.monthlyOff)
        let text = old.monthlyOff == 0 || old.monthlyOff == new.monthlyOff ? off : formatVnd(old.monthlyOff) + " → " + off
        lines.append(String(localized: "feeOverride.monthlyOff \(text)"))
    }
    return lines + ruleParts(e, after) + droppedRules(e, after)
}

/// Tháng đầu tính theo mức mới sau các tháng đã nêu ở sheet.
func nextPeriod(_ r: FeeOverrideResultDTO) -> String? {
    let p = (r.refreshedPeriods.last ?? r.appliesFromMonth).split(separator: "-", omittingEmptySubsequences: false)
    guard p.count == 2, p[0].count == 4, p[1].count == 2, let y = Int(p[0]), let m = Int(p[1]), (1...12).contains(m) else { return nil }
    let n = y * 12 + (m - 1) + 1
    return String(format: "%04d-%02d", n / 12, n % 12 + 1)
}
